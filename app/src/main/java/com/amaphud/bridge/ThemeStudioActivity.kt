package com.amaphud.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.amaphud.bridge.core.DemoFrameGenerator
import com.amaphud.bridge.theme.BuiltinThemes
import com.amaphud.bridge.theme.DayNightMode
import com.amaphud.bridge.theme.HudLayout
import com.amaphud.bridge.theme.HudPalette
import com.amaphud.bridge.theme.ThemeManager
import com.amaphud.bridge.theme.ThemeNodeSpec
import com.amaphud.bridge.theme.ThemeNodeTree
import com.amaphud.bridge.theme.ThemePackCodec
import com.amaphud.bridge.theme.ThemeStudioState
import com.amaphud.bridge.theme.nightVariant
import com.amaphud.bridge.theme.toEditableJson
import com.amaphud.bridge.theme.withBaselineNodes
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/** 独立主题工作室（移植 wuling_cluster ThemeStudio 核心工作流）：草稿编辑、节点树、拖拽缩放、撤销重做、场景预览。 */
class ThemeStudioActivity : Activity() {

    private lateinit var manager: ThemeManager
    private lateinit var state: ThemeStudioState
    private lateinit var canvas: com.amaphud.bridge.hud.ThemeStudioCanvasView
    private lateinit var treeList: LinearLayout
    private lateinit var props: LinearLayout
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var btnUndo: Button
    private lateinit var btnRedo: Button
    private lateinit var btnDayNight: Button
    private lateinit var btnScenario: Button

    private lateinit var nameEdit: EditText
    private lateinit var compSpinner: Spinner
    private lateinit var parentSpinner: Spinner
    private lateinit var nodeFields: LinkedHashMap<String, EditText>
    private lateinit var fontSizeRow: LinearLayout
    private lateinit var fontSizeHint: TextView
    private lateinit var visibleCheck: CheckBox
    private lateinit var lockedCheck: CheckBox
    private lateinit var ringOnlyCheck: CheckBox
    private lateinit var paletteSpinner: Spinner
    private lateinit var paletteFields: LinkedHashMap<String, EditText>
    private lateinit var layoutSpinner: Spinner
    private lateinit var accentDisplaySpinner: Spinner
    private lateinit var scaleSeek: SeekBar
    private lateinit var scaleValueText: TextView
    private lateinit var brightnessSeek: SeekBar
    private lateinit var brightnessValueText: TextView
    private lateinit var condButtons: Map<String, TextView>
    private val condTerms = linkedMapOf(
        "day" to "白天",
        "night" to "夜间",
        "navigating" to "导航中",
        "cruise" to "巡航中",
    )
    private lateinit var displayChecks: Map<String, CheckBox>
    private var updatingProps = false
    private var pendingExportBytes: ByteArray? = null
    /** 父节点下拉的真实 id 选项（显示为「中文名 · id」，提交时按下标映射回 id） */
    private var parentChoices: List<String> = listOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_theme_studio)
        manager = ThemeManager(applicationContext)
        val requestedId = intent.getStringExtra(EXTRA_THEME_ID)
        val existingDraft = manager.loadDraft()
        val source = requestedId?.let { manager.byId(it) } ?: manager.current()
        val loaded = (existingDraft ?: source).withBaselineNodes()
        state = ThemeStudioState(loaded)
        if (loaded != manager.current() || (existingDraft == null && source != manager.current())) {
            state.markApplied(manager.current(), baselineSeeded = existingDraft == null)
        }
        state.previewDayNight = loaded.dayNight
        state.scenario = 0

        title = findViewById(R.id.studioTitle)
        status = findViewById(R.id.studioStatus)
        btnUndo = findViewById(R.id.studioUndo)
        btnRedo = findViewById(R.id.studioRedo)
        btnDayNight = findViewById(R.id.studioDayNight)
        btnScenario = findViewById(R.id.studioScenario)
        treeList = findViewById(R.id.studioTree)
        props = findViewById(R.id.studioProps)
        canvas = findViewById(R.id.studioCanvas)

        buildPropertyPanel()
        wireCanvas()
        wireActions()
        renderAll()
        say(if (manager.hasDraft()) "已恢复上次未应用的工作室草稿" else "草稿与线上主题隔离，仅点「应用」才改变投屏")
    }

    private fun field(label: String, value: String = ""): EditText = EditText(this).apply {
        hint = label
        setText(value)
        textSize = 12f
        setTextColor(android.graphics.Color.parseColor("#17181C"))
        setHintTextColor(android.graphics.Color.parseColor("#98A1AE"))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 图像编辑式选色：点色块弹预设色板，选完即写入；仍支持直接手输色值。 */
    private fun showColorPicker(title: String, et: EditText) {
        val names = presetColors.keys.toList()
        val hexes = presetColors.values.toList()
        val options = names.mapIndexed { i, name -> "■ $name（${hexes[i]}）" } + "跟随配色（清空覆盖值）"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.toTypedArray()) { _, which ->
                et.setText(if (which == names.size) "" else hexes[which])
                // 点色板即生效，不再需要回头点「应用」
                if (et in nodeFields.values) applyPropertyPanel(structural = false)
                else if (et in paletteFields.values) applyPalettePanel()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private val presetColors = linkedMapOf(
        "白色" to "#FFFFFF",
        "夜幕黑" to "#101216",
        "深灰" to "#2A2E36",
        "浅灰" to "#C9CFD8",
        "品牌绿" to "#4CE8A8",
        "深绿" to "#2FA97C",
        "青色" to "#3DDCE0",
        "品牌蓝" to "#3D6EFF",
        "橙色" to "#FF9F43",
        "红色" to "#FF5252",
        "黄色" to "#FFD166",
        "琥珀" to "#FFB300",
        "紫色" to "#9B6DFF",
        "粉色" to "#FF7AB2",
    )

    /** 颜色输入行：左侧可点色块（弹出预设色板）+ 右侧色值输入框 */
    private fun colorRow(label: String): Pair<LinearLayout, EditText> {
        val et = field(label)
        val swatch = View(this).apply {
            setBackgroundColor(android.graphics.Color.parseColor("#D8DCE4"))
            setOnClickListener { showColorPicker(label, et) }
        }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                val t = s?.toString()?.trim().orEmpty()
                swatch.setBackgroundColor(
                    if (t.isEmpty()) android.graphics.Color.parseColor("#D8DCE4")
                    else try { android.graphics.Color.parseColor(t) } catch (e: Exception) {
                        android.graphics.Color.parseColor("#D8DCE4")
                    }
                )
            }
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(
                swatch,
                LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(8) }
            )
            addView(
                et,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            )
        }
        return row to et
    }

    private fun section(text: String) {
        props.addView(TextView(this).apply {
            this.text = text
            setTextColor(android.graphics.Color.parseColor("#3D6EFF"))
            textSize = 12f
            setPadding(0, 8, 0, 2)
        })
    }

    /** 调色板键 → 中文说明（hint 用）；数据键仍为 JSON 原键名。 */
    private val paletteLabels = linkedMapOf(
        "primary" to "主要文字（速度/距离等大字）",
        "secondary" to "次要文字（路名/说明）",
        "guide" to "引导色（箭头/转弯/导航主线）",
        "danger" to "警示色（超速/急弯提醒）",
        "camera" to "测速摄像头提示",
        "ribbon" to "路况条/地面光毯底色",
        "ribbonActive" to "路况条/推荐车道高亮色",
        "background" to "画布背景",
        "surface" to "卡片底色",
        "muted" to "弱化文字（刻度/间隔）",
    )

    /** 组件英文 id → 中文名（树与下拉显示用；存储仍是英文 id）。 */
    private fun compName(id: String): String = when (id) {
        "GROUP" -> "分组"
        "GUIDE_ARROW" -> "引导箭头"
        "GUIDE_DISTANCE" -> "引导距离"
        "GUIDE_ROAD" -> "路名"
        "LANE_ARROWS" -> "车道箭头"
        "SPEED_LIMIT" -> "限速牌"
        "SPEED_VALUE" -> "当前速度"
        "TMC_BAR" -> "路况条"
        "TRAFFIC_LIGHT" -> "红绿灯"
        "EXIT_SIGN" -> "高速出口牌"
        "TURN_PROGRESS" -> "转弯进度"
        "ROUTE_INFO" -> "路线信息"
        "GROUND_RIBBON" -> "地面光毯"
        else -> id
    }

    /** 图像编辑式数字步进条：[标签] [-] 值 [+]，点按立即生效，也可直接输入。 */
    private fun stepperRow(label: String, step: Int, min: Int, max: Int): Pair<LinearLayout, EditText> {
        val et = field(label).apply {
            hint = ""
            gravity = android.view.Gravity.CENTER
        }
        fun bump(delta: Int) {
            val v = (et.text.toString().toFloatOrNull()?.toInt() ?: return) + delta
            et.setText(v.coerceIn(min, max).toString())
            applyPropertyPanel(structural = false)
        }
        fun smallBtn(text: String, delta: Int) = Button(this).apply {
            this.text = text
            textSize = 13f
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(12), dp(2), dp(12), dp(2))
            setOnClickListener { bump(delta) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(
                TextView(this@ThemeStudioActivity).apply {
                    this.text = label
                    textSize = 12f
                    setTextColor(android.graphics.Color.parseColor("#565D68"))
                },
                LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            addView(smallBtn("−", -step))
            addView(
                et,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(smallBtn("+", step))
        }
        return row to et
    }

    private fun buildPropertyPanel() {
        section("主题名称")
        nameEdit = field("主题名称")
        props.addView(nameEdit)

        section("节点属性")
        props.addView(TextView(this).apply {
            text = "组件类型"
            textSize = 11f
            setTextColor(android.graphics.Color.parseColor("#565D68"))
        })
        compSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ThemeStudioActivity, android.R.layout.simple_spinner_dropdown_item,
                ThemeNodeSpec.COMPONENTS.map { compName(it) }
            )
        }
        props.addView(compSpinner)
        props.addView(TextView(this).apply {
            text = "所属分组（父节点）"
            textSize = 11f
            setTextColor(android.graphics.Color.parseColor("#565D68"))
        })
        val parents = mutableListOf("<根节点>")
        parentSpinner = Spinner(this).apply { adapter = ArrayAdapter(this@ThemeStudioActivity, android.R.layout.simple_spinner_dropdown_item, parents) }
        props.addView(parentSpinner)
        // 数字字段改步进条：点 +/- 立即生效；日/夜覆盖色走可点色板
        val xRow = stepperRow("X 位置", 2, -40, 280)
        val yRow = stepperRow("Y 位置", 2, -40, 160)
        val wRow = stepperRow("宽度", 2, 4, 240)
        val hRow = stepperRow("高度", 2, 4, 120)
        val anchorRow = stepperRow("锚点", 1, 0, 8)
        val zRow = stepperRow("层序", 1, -10, 10)
        val tsRow = stepperRow("字号", 1, 0, 60)
        fontSizeRow = tsRow.first
        fontSizeHint = TextView(this).apply {
            text = "0 = 跟随组件默认大小（仅文字组件可调）"
            textSize = 10f
            setTextColor(android.graphics.Color.parseColor("#7A8595"))
        }
        nodeFields = linkedMapOf(
            "X" to xRow.second, "Y" to yRow.second, "宽" to wRow.second, "高" to hRow.second,
            "锚点" to anchorRow.second, "层序" to zRow.second, "字号" to tsRow.second,
        )
        for (row in listOf(xRow, yRow, wRow, hRow, anchorRow, zRow, tsRow)) props.addView(row.first)
        props.addView(fontSizeHint)
        val dayRow = colorRow("日间覆盖色（留空=跟随配色）")
        nodeFields["日色"] = dayRow.second
        props.addView(dayRow.first)
        val nightRow = colorRow("夜间覆盖色（留空=跟随配色）")
        nodeFields["夜色"] = nightRow.second
        props.addView(nightRow.first)
        // 显示条件改可视化开关（白天/夜间/导航中/巡航中，可多选，全不选=总显示），不再手输英文
        props.addView(TextView(this).apply {
            text = "显示条件（可多选，全不选=总显示）"
            textSize = 11f
            setTextColor(android.graphics.Color.parseColor("#565D68"))
        })
        val condRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = LinkedHashMap<String, TextView>()
        for ((term, label) in condTerms) {
            val chip = TextView(this).apply {
                text = label
                textSize = 11f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(2), dp(6), dp(2), dp(6))
                setOnClickListener { toggleCondition(term) }
            }
            condRow.addView(
                chip,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(2)
                }
            )
            chips[term] = chip
        }
        condButtons = chips
        props.addView(condRow)
        visibleCheck = CheckBox(this).apply { text = "可见"; isChecked = true; textSize = 12f; setTextColor(android.graphics.Color.parseColor("#17181C")) }
        lockedCheck = CheckBox(this).apply { text = "锁定（禁止拖动）"; textSize = 12f; setTextColor(android.graphics.Color.parseColor("#17181C")) }
        ringOnlyCheck = CheckBox(this).apply {
            text = "只缩圈不改字（红绿灯：宽高只缩放圆环，方向符/倒计时字号不变）"
            textSize = 12f
            setTextColor(android.graphics.Color.parseColor("#17181C"))
            visibility = android.view.View.GONE
        }
        props.addView(visibleCheck)
        props.addView(lockedCheck)
        props.addView(ringOnlyCheck)
        // 仅红绿灯组件显示「只缩圈不改字」，切换组件时即时同步显隐
        compSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val show = ThemeNodeSpec.COMPONENTS.getOrNull(position) == "TRAFFIC_LIGHT"
                ringOnlyCheck.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        // 一键对齐：水平/垂直居中画布，或居中到父级容器（无父级时回退画布）
        val alignRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for ((label, axis, toParent) in listOf(
            Triple("水平居中", 0, false),
            Triple("垂直居中", 1, false),
            Triple("父级居中", 2, true),
        )) {
            alignRow.addView(Button(this).apply {
                text = label
                textSize = 10f
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(2), dp(2), dp(2), dp(2))
                setOnClickListener {
                    if (state.alignSelected(axis, toParent)) { renderAll(); say("已$label") }
                    else say("已对齐或无法对齐（无选中/无父级）")
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        props.addView(alignRow)
        props.addView(Button(this).apply {
            text = "应用组件与分组"
            textSize = 11f
            setOnClickListener { applyPropertyPanel() }
        })

        section("日夜配色")
        paletteSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@ThemeStudioActivity, android.R.layout.simple_spinner_dropdown_item, listOf("日间配色", "夜间配色"))
        }
        props.addView(paletteSpinner)
        paletteFields = LinkedHashMap<String, EditText>().also { fields ->
            for ((key, label) in paletteLabels) {
                val row = colorRow(label)
                fields[key] = row.second
                props.addView(row.first)
            }
        }
        props.addView(Button(this).apply {
            text = "应用配色"
            textSize = 11f
            setOnClickListener { applyPalettePanel() }
        })

        section("画布与显示")
        layoutSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ThemeStudioActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("三层带", "全数据", "精简", "灵动岛胶囊")
            )
        }
        props.addView(layoutSpinner)
        // 缩放/亮度改滑杆（松手即生效），强调色改中文下拉
        fun sliderRow(label: String): Triple<LinearLayout, SeekBar, TextView> {
            val value = TextView(this).apply {
                textSize = 11f
                setTextColor(android.graphics.Color.parseColor("#565D68"))
                setPadding(dp(4), 0, 0, 0)
            }
            val seek = SeekBar(this)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(
                    TextView(this@ThemeStudioActivity).apply {
                        text = label
                        textSize = 12f
                        setTextColor(android.graphics.Color.parseColor("#565D68"))
                    },
                    LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT)
                )
                addView(seek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(value, LinearLayout.LayoutParams(dp(36), LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            return Triple(row, seek, value)
        }
        val (scaleRow, scaleSeekView, scaleValue) = sliderRow("缩放")
        val (brightRow, brightSeekView, brightValue) = sliderRow("亮度")
        scaleSeek = scaleSeekView
        scaleValueText = scaleValue
        brightnessSeek = brightSeekView
        brightnessValueText = brightValue
        scaleSeek.max = 15
        brightnessSeek.max = 80
        props.addView(scaleRow)
        props.addView(brightRow)
        accentDisplaySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ThemeStudioActivity, android.R.layout.simple_spinner_dropdown_item,
                BuiltinThemes.ACCENT_LABELS,
            )
        }
        props.addView(accentDisplaySpinner)
        scaleSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                scaleValueText.text = String.format(Locale.US, "%.1f", 0.5f + progress * 0.1f)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) { applyDisplayPanel() }
        })
        brightnessSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                brightnessValueText.text = (20 + progress).toString()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) { applyDisplayPanel() }
        })
        displayChecks = linkedMapOf(
            "mirror" to CheckBox(this).apply { text = "镜像"; textSize = 12f },
            "rotation180" to CheckBox(this).apply { text = "旋转 180°"; textSize = 12f },
            "showTmc" to CheckBox(this).apply { text = "显示 TMC 路况"; textSize = 12f },
            "showExit" to CheckBox(this).apply { text = "显示高速出口"; textSize = 12f },
        )
        for (cb in displayChecks.values) {
            cb.setOnCheckedChangeListener { _, _ -> if (!updatingProps) applyDisplayPanel() }
            props.addView(cb)
        }
        val onDisplaySelect = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!updatingProps) applyDisplayPanel()
            }
        }
        layoutSpinner.onItemSelectedListener = onDisplaySelect
        accentDisplaySpinner.onItemSelectedListener = onDisplaySelect

        paletteSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!updatingProps) loadPalettePanel()
            }
        }
        // 组件/父节点下拉框不自动回写：Spinner 重建适配器后会异步回调旧的 0 号位，
        // 自动回写会把子节点误改成根节点。改为点「应用节点属性」时统一提交。
    }

    private fun wireCanvas() {
        canvas.onSelect = { id ->
            state.select(id)
            state.selectedNode?.let { syncSceneFor(it.component) }
            renderAll()
        }
        canvas.onGestureStart = { state.beginGesture() }
        canvas.onMove = { id, dx, dy ->
            if (state.moveByWorldDelta(id, dx, dy)) renderPreview()
        }
        canvas.onResize = { id, corner, dx, dy ->
            if (state.resizeByWorldDelta(id, corner, dx, dy)) renderPreview()
        }
        canvas.onGestureEnd = { state.commitGesture(); renderAll() }
    }

    private fun wireActions() {
        findViewById<Button>(R.id.studioBack).setOnClickListener { finish() }
        btnUndo.setOnClickListener { if (state.undo()) { renderAll(); say("已撤销") } }
        btnRedo.setOnClickListener { if (state.redo()) { renderAll(); say("已重做") } }
        findViewById<Button>(R.id.studioAddNode).setOnClickListener {
            val parent = state.selectedId.takeIf { it.isNotEmpty() && state.draft.nodes.none { n -> n.id == it && n.locked } }.orEmpty()
            val parentLabel = if (parent.isEmpty()) ""
                else state.draft.nodes.firstOrNull { it.id == parent }?.let { compName(it.component) } ?: ""
            val comps = ThemeNodeSpec.COMPONENTS
            AlertDialog.Builder(this)
                .setTitle(if (parentLabel.isEmpty()) "添加根级节点" else "添加子节点到「$parentLabel」")
                .setItems(comps.map { compName(it) }.toTypedArray()) { _, which ->
                    val id = state.addNode(comps[which], parent)
                    if (id != null) {
                        syncSceneFor(comps[which])
                        renderAll(); say("已添加${compName(comps[which])}：$id")
                    }
                    else say("无法添加：节点数已达上限")
                }
                .setNegativeButton("取消", null)
                .show()
        }
        findViewById<Button>(R.id.studioAddGroup).setOnClickListener {
            val parent = state.selectedId.takeIf { it.isNotEmpty() }.orEmpty()
            val id = state.addNode("GROUP", parent)
            if (id != null) { renderAll(); say("已添加分组：$id") } else say("无法添加分组")
        }
        findViewById<Button>(R.id.studioDup).setOnClickListener {
            val id = state.duplicateSelected()
            if (id != null) { renderAll(); say("已复制为：$id") } else say("无法复制（锁定或超出上限）")
        }
        findViewById<Button>(R.id.studioDel).setOnClickListener {
            if (state.deleteSelected()) { renderAll(); say("已删除选中节点及其子节点") }
            else say("无法删除：节点锁定或无选中")
        }
        findViewById<Button>(R.id.studioZoomOut).setOnClickListener { zoomBy(0.8f) }
        findViewById<Button>(R.id.studioZoomIn).setOnClickListener { zoomBy(1.25f) }
        findViewById<Button>(R.id.studioFit).setOnClickListener {
            state.zoom = 1f; state.panX = 0f; state.panY = 0f
            renderPreview()
        }
        btnDayNight.setOnClickListener {
            val next = when (state.previewDayNight) {
                DayNightMode.AUTO -> DayNightMode.DAY
                DayNightMode.DAY -> DayNightMode.NIGHT
                DayNightMode.NIGHT -> DayNightMode.AUTO
            }
            state.previewDayNight = next
            btnDayNight.text = "预览：" + when (next) {
                DayNightMode.AUTO -> "自动"
                DayNightMode.DAY -> "日间"
                DayNightMode.NIGHT -> "夜间"
            }
            renderPreview()
        }
        btnScenario.setOnClickListener {
            state.scenario = (state.scenario + 1) % 3
            btnScenario.text = "场景：" + listOf("巡航", "城市", "高速")[state.scenario]
            renderPreview()
        }
        findViewById<Button>(R.id.studioSaveDraft).setOnClickListener {
            manager.saveDraft(state.draft)
            say("已保存草稿（线上主题未改变）")
        }
        findViewById<Button>(R.id.studioApply).setOnClickListener {
            runCatching {
                val applied = state.apply()
                val saved = manager.saveCustom(applied.toEditableJson(), asNew = false)
                state.markSaved(saved)
                manager.clearDraft()
                com.amaphud.bridge.core.ThemeChangeNotifier.notify()
                renderAll()
                say("已应用主题：${saved.name}（${saved.id}）")
            }.onFailure { say("应用失败：${it.message}") }
        }
        findViewById<Button>(R.id.studioSaveAs).setOnClickListener {
            runCatching {
                val saved = manager.saveCustom(state.draft.toEditableJson(), asNew = true)
                state.markSaved(saved)
                manager.clearDraft()
                com.amaphud.bridge.core.ThemeChangeNotifier.notify()
                renderAll()
                say("已另存并应用：${saved.name}（${saved.id}）")
            }.onFailure { say("另存失败：${it.message}") }
        }
        findViewById<Button>(R.id.studioExport).setOnClickListener {
            runCatching {
                pendingExportBytes = ThemePackCodec.exportZip(state.draft)
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/zip")
                    .putExtra(Intent.EXTRA_TITLE, "${state.draft.id}.wctheme.zip")
                startActivityForResult(intent, REQ_EXPORT)
                say("请选择 V2 主题包保存位置")
            }.onFailure { say("导出失败：${it.message}") }
        }
        findViewById<Button>(R.id.studioReset).setOnClickListener {
            manager.clearDraft()
            state.replaceSpec(manager.current())
            renderAll()
            say("草稿已丢弃，恢复为当前线上主题")
        }
    }

    /** 组件 → 预览场景（0 巡航 / 1 城市 / 2 高速）：自动切到有演示数据的场景，避免"加了节点没效果"。 */
    private fun sceneForComponent(component: String): Int? = when (component) {
        "EXIT_SIGN" -> 2
        "GUIDE_ARROW", "GUIDE_DISTANCE", "GUIDE_ROAD", "LANE_ARROWS",
        "TURN_PROGRESS", "ROUTE_INFO", "GROUND_RIBBON" -> 1
        else -> null
    }

    private fun syncSceneFor(component: String) {
        val target = sceneForComponent(component) ?: return
        if (state.scenario == target) return
        state.scenario = target
        btnScenario.text = "场景：" + listOf("巡航", "城市", "高速")[target]
    }

    private fun zoomBy(factor: Float) {
        state.zoom = (state.zoom * factor).coerceIn(0.5f, 3f)
        renderPreview()
    }

    private fun say(text: String) {
        status.text = text
    }

    private fun previewFrame() = DemoFrameGenerator
        .frame(state.scenario * 12_000L + 1_000L)
        .copy(
            dayNight = when (state.previewDayNight) {
                DayNightMode.DAY -> 1
                DayNightMode.NIGHT -> 2
                DayNightMode.AUTO -> 1
            },
            themeSpec = state.draft.compactJson(),
        )

    private fun renderPreview() {
        canvas.setViewport(state.zoom, state.panX, state.panY)
        canvas.preview(state.draft, previewFrame(), state.selectedId)
        title.text = "${state.draft.name}${if (state.dirty) " · 草稿未应用" else " · 已同步"}"
        btnUndo.isEnabled = state.canUndo
        btnRedo.isEnabled = state.canRedo
    }

    private fun renderAll() {
        renderTree()
        renderPropertyPanel()
        renderPreview()
    }

    private fun renderTree() {
        treeList.removeAllViews()
        val rows = ArrayList<Pair<ThemeNodeSpec, Int>>()
        fun visit(parent: String, depth: Int) {
            for (n in ThemeNodeTree.children(parent, state.draft.nodes)) {
                rows.add(n to depth)
                visit(n.id, depth + 1)
            }
        }
        visit("", 0)
        for (root in state.draft.nodes) {
            if (root.parentId.isNotEmpty() && root.parentId !in state.draft.nodes.map { it.id }) {
                rows.add(root to 0)
                visit(root.id, 1)
            }
        }
        for ((node, depth) in rows) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val label = "  ".repeat(depth.coerceAtMost(8)) +
                "${if (node.locked) "[锁]" else if (node.visible) "●" else "○"}${compName(node.component)} ${node.id.take(8)}"
            row.addView(TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(
                    android.graphics.Color.parseColor(
                        when {
                            node.id == state.selectedId -> "#3D6EFF"
                            !node.visible -> "#98A1AE"
                            else -> "#17181C"
                        }
                    )
                )
                setPadding(4, 8, 4, 8)
                setOnClickListener { state.select(node.id); syncSceneFor(node.component); renderAll() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(layerToggle(if (node.visible) "显" else "隐", node.visible) {
                if (state.editNode(node.id) { it.copy(visible = !it.visible) }) {
                    renderAll(); say(if (node.visible) "已隐藏：${compName(node.component)}" else "已显示：${compName(node.component)}")
                }
            })
            row.addView(layerToggle(if (node.locked) "锁" else "开", node.locked) {
                if (state.editNode(node.id) { it.copy(locked = !it.locked) }) {
                    renderAll(); say(if (node.locked) "已解锁：${compName(node.component)}" else "已锁定：${compName(node.component)}")
                }
            })
            treeList.addView(row)
        }
    }

    /** 图层行快捷开关（显/隐、锁/开）：小字按钮，激活态用品牌蓝。 */
    private fun layerToggle(text: String, active: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 10f
        setTextColor(android.graphics.Color.parseColor(if (active) "#3D6EFF" else "#98A1AE"))
        setPadding(dp(4), dp(4), dp(4), dp(4))
        setOnClickListener { onClick() }
    }

    private fun renderPropertyPanel() {
        updatingProps = true
        val node = state.selectedNode
        nameEdit.setText(state.draft.name)
        val comps = ThemeNodeSpec.COMPONENTS
        compSpinner.setSelection(node?.let { comps.indexOf(it.component) }?.coerceAtLeast(0) ?: 0)
        val parentIds = listOf("") + state.draft.nodes
            .filter { it.id != node?.id }
            .map { it.id }
            .let { ids -> (ids + listOfNotNull(node?.parentId?.takeIf { it.isNotEmpty() })).distinct() }
        parentChoices = parentIds
        val parentLabels = parentIds.map { id ->
            if (id.isEmpty()) "<根节点>"
            else "${compName(state.draft.nodes.firstOrNull { n -> n.id == id }?.component ?: id)} · $id"
        }
        parentSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, parentLabels)
        val parentIdx = node?.let { parentIds.indexOf(it.parentId) }?.coerceAtLeast(0) ?: 0
        parentSpinner.setSelection(parentIdx)
        // 适配器替换后立即 setSelection 常在布局阶段被重置为 0，布局完成后再回显父节点
        parentSpinner.post { parentSpinner.setSelection(parentIdx) }
        nodeFields["X"]?.setText(node?.x?.roundToInt()?.toString().orEmpty())
        nodeFields["Y"]?.setText(node?.y?.roundToInt()?.toString().orEmpty())
        nodeFields["宽"]?.setText(node?.width?.roundToInt()?.toString().orEmpty())
        nodeFields["高"]?.setText(node?.height?.roundToInt()?.toString().orEmpty())
        nodeFields["锚点"]?.setText(node?.anchor?.toString().orEmpty())
        nodeFields["层序"]?.setText(node?.zIndex?.toString().orEmpty())
        val hasText = node?.component in ThemeNodeSpec.TEXT_COMPONENTS
        fontSizeRow.visibility = if (hasText) android.view.View.VISIBLE else android.view.View.GONE
        fontSizeHint.text = when (node?.component) {
            "GROUP" -> "分组容器仅作父子定位，宽高不缩放子项；请选中具体图形节点调大小"
            in ThemeNodeSpec.TEXT_COMPONENTS -> "0 = 跟随组件默认大小（仅文字组件可调字号）"
            else -> "纯图形组件：调上方「宽度 / 高度」或拖四角手柄即改变图形大小"
        }
        fontSizeHint.visibility = android.view.View.VISIBLE
        nodeFields["字号"]?.setText(node?.textSize?.roundToInt()?.toString().orEmpty())
        nodeFields["日色"]?.setText(node?.colorDay.orEmpty())
        nodeFields["夜色"]?.setText(node?.colorNight.orEmpty())
        val activeTerms = node?.condition?.split('+')?.map { it.trim() }?.toSet().orEmpty()
        for ((term, chip) in condButtons) {
            val on = term in activeTerms
            chip.setTextColor(android.graphics.Color.parseColor(if (on) "#FFFFFF" else "#565D68"))
            chip.setBackgroundColor(android.graphics.Color.parseColor(if (on) "#3D6EFF" else "#ECEFF5"))
        }
        visibleCheck.isChecked = node?.visible ?: true
        lockedCheck.isChecked = node?.locked ?: false
        ringOnlyCheck.isChecked = node?.ringOnly == true
        ringOnlyCheck.visibility = if (node?.component == "TRAFFIC_LIGHT") android.view.View.VISIBLE else android.view.View.GONE
        loadPalettePanel()
        layoutSpinner.setSelection(HudLayout.entries.indexOf(state.draft.layout).coerceAtLeast(0))
        scaleSeek.progress = ((state.draft.scale - 0.5f) * 10f).roundToInt().coerceIn(0, 15)
        scaleValueText.text = String.format(Locale.US, "%.1f", state.draft.scale)
        brightnessSeek.progress = (state.draft.brightness - 20).coerceIn(0, 80)
        brightnessValueText.text = state.draft.brightness.toString()
        accentDisplaySpinner.setSelection(
            (state.draft.accentIndex + 1).coerceIn(0, BuiltinThemes.ACCENT_LABELS.lastIndex)
        )
        displayChecks["mirror"]?.isChecked = state.draft.mirror
        displayChecks["rotation180"]?.isChecked = state.draft.rotation180
        displayChecks["showTmc"]?.isChecked = state.draft.showTmc
        displayChecks["showExit"]?.isChecked = state.draft.showExit
        updatingProps = false
    }

    private fun loadPalettePanel() {
        val pal = if (paletteSpinner.selectedItemPosition == 1) {
            state.draft.nightPalette ?: state.draft.palette.nightVariant()
        } else state.draft.palette
        val json = pal.toJson()
        for ((key, et) in paletteFields) et.setText(json.optString(key))
    }

    /** structural=false 时只提交数值/颜色/条件等属性，绝不动组件与父节点（步进按钮用，防回填竞态误改层级）。 */
    private fun applyPropertyPanel(structural: Boolean = true) {
        if (updatingProps) return
        val id = state.selectedId
        if (id.isEmpty()) return
        val current = state.selectedNode ?: return
        val comp = if (structural) {
            ThemeNodeSpec.COMPONENTS[compSpinner.selectedItemPosition.coerceIn(0, ThemeNodeSpec.COMPONENTS.lastIndex)]
        } else current.component
        val parentId = if (structural) parentChoices.getOrNull(parentSpinner.selectedItemPosition).orEmpty() else current.parentId
        val newName = nameEdit.text.toString().trim().take(48).ifEmpty { state.draft.name }
        val updated = current.copy(
            component = comp,
            parentId = parentId,
            x = num("X", current.x, -40f, 280f),
            y = num("Y", current.y, -40f, 160f),
            width = num("宽", current.width, 4f, 240f),
            height = num("高", current.height, 4f, 120f),
            anchor = num("锚点", current.anchor.toFloat(), 0f, 8f).toInt(),
            zIndex = num("层序", current.zIndex.toFloat(), -10f, 10f).toInt(),
            textSize = num("字号", current.textSize, 0f, 60f),
            colorDay = nodeFields["日色"]?.text?.toString()?.trim().orEmpty(),
            colorNight = nodeFields["夜色"]?.text?.toString()?.trim().orEmpty(),
            condition = current.condition,
            visible = visibleCheck.isChecked,
            locked = lockedCheck.isChecked,
            ringOnly = ringOnlyCheck.isChecked && comp == "TRAFFIC_LIGHT",
        )
        // Spinner 初始化/回填会异步回调一次，值未变化时静默返回，不误报校验失败
        if (updated == current && newName == state.draft.name) return
        val ok = state.mutate { spec ->
            spec.copy(name = newName, nodes = spec.nodes.map { if (it.id == id) updated else it })
        }
        if (ok) { syncSceneFor(updated.component); renderAll(); say("节点属性已应用") }
        else say("节点属性无效（可能形成父子循环或层级超限）")
    }

    private fun applyPalettePanel() {
        if (updatingProps) return
        val current = if (paletteSpinner.selectedItemPosition == 1) {
            state.draft.nightPalette ?: state.draft.palette.nightVariant()
        } else state.draft.palette
        val json = current.toJson()
        for ((key, et) in paletteFields) json.put(key, et.text.toString().trim().ifEmpty { json.optString(key) })
        val next = HudPalette.fromJson(json, current)
        val changed = if (paletteSpinner.selectedItemPosition == 1) state.draft.copy(nightPalette = next)
        else state.draft.copy(palette = next)
        state.replaceSpec(changed, keepHistory = true)
        renderPreview()
        say("配色已更新到草稿")
    }

    private fun applyDisplayPanel() {
        if (updatingProps) return
        val next = state.draft.copy(
            layout = HudLayout.entries[layoutSpinner.selectedItemPosition.coerceIn(0, HudLayout.entries.lastIndex)],
            scale = 0.5f + scaleSeek.progress * 0.1f,
            brightness = 20 + brightnessSeek.progress,
            accentIndex = accentDisplaySpinner.selectedItemPosition - 1,
            mirror = displayChecks["mirror"]?.isChecked ?: false,
            rotation180 = displayChecks["rotation180"]?.isChecked ?: false,
            showTmc = displayChecks["showTmc"]?.isChecked ?: true,
            showExit = displayChecks["showExit"]?.isChecked ?: true,
            name = nameEdit.text.toString().trim().take(48).ifEmpty { state.draft.name },
        )
        state.replaceSpec(next, keepHistory = true)
        renderPreview()
        say("显示设置已更新到草稿")
    }

    /** 显示条件 chip 开关：按 '+' 组合写入节点 condition；全部关闭=总显示。 */
    private fun toggleCondition(term: String) {
        val node = state.selectedNode ?: run { say("先选中一个节点"); return }
        val terms = node.condition.split('+').map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        if (!terms.remove(term)) terms.add(term)
        val next = (condTerms.keys.filter { it in terms } + terms.filter { it !in condTerms }).joinToString("+")
        if (state.editNode(node.id) { it.copy(condition = next) }) {
            renderAll()
            val label = if (next.isEmpty()) "总显示" else condTerms.keys.filter { it in terms }
                .joinToString(" + ") { condTerms[it] ?: it }
            say("显示条件：$label")
        }
    }

    private fun num(key: String, fallback: Float, min: Float, max: Float): Float =
        nodeFields[key]?.text?.toString()?.toFloatOrNull()?.coerceIn(min, max) ?: fallback

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_EXPORT) return
        val bytes = pendingExportBytes ?: return
        pendingExportBytes = null
        if (resultCode != RESULT_OK) { say("已取消导出"); return }
        val uri = data?.data ?: return
        runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("无法写入所选位置")
            Toast.makeText(this, "V2 主题包已导出", Toast.LENGTH_SHORT).show()
            say("V2 主题包已导出到所选文件")
        }.onFailure { say("导出失败：${it.message}") }
    }

    override fun onPause() {
        super.onPause()
        // 草稿自动保存，未点「应用」绝不影响线上主题
        if (state.dirty) runCatching { manager.saveDraft(state.draft) }
    }

    companion object {
        const val EXTRA_THEME_ID = "theme_id"
        const val REQ_EXPORT = 2001

        fun intent(context: android.content.Context, themeId: String? = null): Intent =
            Intent(context, ThemeStudioActivity::class.java).putExtra(EXTRA_THEME_ID, themeId)
    }
}
