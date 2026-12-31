package com.amaphud.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.amaphud.bridge.core.AmapTargetResolver
import com.amaphud.bridge.core.BridgeBus
import com.amaphud.bridge.core.BridgeConfig
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.hud.HudCanvasView
import com.amaphud.bridge.net.NavLinkServer
import com.amaphud.bridge.theme.BuiltinThemes
import com.amaphud.bridge.theme.DayNightMode
import com.amaphud.bridge.theme.HudLayout
import com.amaphud.bridge.theme.HudPalette
import com.amaphud.bridge.theme.ThemeManager
import com.amaphud.bridge.theme.ThemeNodeSpec
import com.amaphud.bridge.theme.ThemeSpec
import com.amaphud.bridge.theme.nightVariant
import com.amaphud.bridge.theme.toEditableJson
import org.json.JSONArray
import org.json.JSONObject

/** 中文配置与 HUD 全屏预览入口；同一 APK 通过角色切换支持车机采集端与 HUD 显示端。 */
class MainActivity : Activity() {

    private lateinit var hudView: HudCanvasView
    private lateinit var configPanel: View
    private lateinit var statusText: TextView
    private lateinit var roleGroup: RadioGroup
    private lateinit var hostEdit: EditText
    private lateinit var portEdit: EditText
    private lateinit var amapPackageEdit: EditText
    private lateinit var cruisePackageEdit: EditText
    private lateinit var demoCheck: CheckBox
    private lateinit var autoStartCheck: CheckBox
    private lateinit var autoDiscoverCheck: CheckBox
    private var updatingAutoStart = false
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnRetry: Button

    private lateinit var themeManager: ThemeManager
    private lateinit var themePanel: View
    private lateinit var themeSpinner: Spinner
    private lateinit var layoutSpinner: Spinner
    private lateinit var accentSpinner: Spinner
    private lateinit var dayNightSpinner: Spinner
    private lateinit var scaleSeek: SeekBar
    private lateinit var brightnessSeek: SeekBar
    private lateinit var mirrorCheck: CheckBox
    private lateinit var rotateCheck: CheckBox
    private lateinit var tmcCheck: CheckBox
    private lateinit var exitCheck: CheckBox
    private var themeIds = ArrayList<String>()
    private var updatingThemeUi = false
    private var pendingImport: String = ""

    private var running = false
    private var currentFrame: HudFrame = HudFrame.EMPTY
    private var lastStatus: String = "等待启动"
    private val logs = ArrayDeque<String>()

    private val listener: (HudFrame, String) -> Unit = { frame, status ->
        runOnUiThread {
            if (frame.type == HudFrame.TYPE_NAV) currentFrame = frame
            appendLog(status)
            // 采集端随帧下发的 themeSpec 优先于本机主题，显示端跟随控制端的主题/布局/日夜切换。
            val themeOverride = if (currentFrame.themeSpec.isNotEmpty()) null else themeManager.current()
            hudView.update(currentFrame, statusLine(), themeOverride)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        themeManager = ThemeManager(this)

        hudView = findViewById(R.id.hudView)
        configPanel = findViewById(R.id.configPanel)
        statusText = findViewById(R.id.statusText)
        roleGroup = findViewById(R.id.roleGroup)
        hostEdit = findViewById(R.id.hostEdit)
        portEdit = findViewById(R.id.portEdit)
        amapPackageEdit = findViewById(R.id.amapPackageEdit)
        cruisePackageEdit = findViewById(R.id.cruisePackageEdit)
        demoCheck = findViewById(R.id.demoCheck)
        autoStartCheck = findViewById(R.id.autoStartCheck)
        autoDiscoverCheck = findViewById(R.id.autoDiscoverCheck)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnRetry = findViewById(R.id.btnRetry)

        themePanel = findViewById(R.id.themePanel)
        themeSpinner = findViewById(R.id.themeSpinner)
        layoutSpinner = findViewById(R.id.layoutSpinner)
        accentSpinner = findViewById(R.id.accentSpinner)
        dayNightSpinner = findViewById(R.id.dayNightSpinner)
        scaleSeek = findViewById(R.id.scaleSeek)
        brightnessSeek = findViewById(R.id.brightnessSeek)
        mirrorCheck = findViewById(R.id.mirrorCheck)
        rotateCheck = findViewById(R.id.rotateCheck)
        tmcCheck = findViewById(R.id.tmcCheck)
        exitCheck = findViewById(R.id.exitCheck)

        loadConfig()
        setupThemeUi()
        hudView.update(currentFrame, statusLine(), themeManager.current())
        hudView.setOnClickListener { if (running) toggleConfig() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { configPanel.visibility = View.VISIBLE }
        btnStart.setOnClickListener { startBridge() }
        btnStop.setOnClickListener { stopBridge() }
        btnRetry.setOnClickListener { startBridge() }
        findViewById<Button>(R.id.btnScanAmap).setOnClickListener { scanAmapTargets() }
        autoDiscoverCheck.setOnCheckedChangeListener { _, checked ->
            hostEdit.isEnabled = !checked
            if (checked) hostEdit.setText("")
        }
        autoStartCheck.setOnCheckedChangeListener { _, checked ->
            if (updatingAutoStart) return@setOnCheckedChangeListener
            try {
                BootStartReceiver.setEnabled(this, checked)
            } catch (e: SecurityException) {
                updatingAutoStart = true
                autoStartCheck.isChecked = !checked
                updatingAutoStart = false
                appendLog("系统拒绝修改自动运行开关：${e.message}")
            }
        }
        findViewById<Button>(R.id.btnImportTheme).setOnClickListener { pickDocument("theme", "application/zip") }
        findViewById<Button>(R.id.btnExportTheme).setOnClickListener { pickDocument("export_theme", "application/zip") }
        findViewById<Button>(R.id.btnEditTheme).setOnClickListener {
            startActivity(ThemeStudioActivity.intent(this, themeManager.current().id))
        }
        findViewById<Button>(R.id.btnEditTheme).setOnLongClickListener {
            openThemeEditor(); true
        }
        autoStartIfAllowed()
    }

    private fun pickDocument(kind: String, mime: String) {
        pendingImport = kind
        val intent = Intent(if (kind == "export_theme") Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime)
        if (kind == "export_theme") intent.putExtra(Intent.EXTRA_TITLE, "${themeManager.current().id}.wctheme.zip")
        runCatching { startActivityForResult(intent, REQ_DOC) }
            .onFailure { appendLog("无法打开文件选择器：${it.message}") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_DOC || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (pendingImport) {
            "theme" -> runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取文件")
                val spec = themeManager.importPack(bytes)
                setupThemeUi()
                refreshTheme()
                appendLog("已导入 V2 主题包：${spec.name}")
                Toast.makeText(this, "已导入主题：${spec.name}", Toast.LENGTH_SHORT).show()
            }.onFailure { appendLog("导入主题失败：${it.message}") }
            "export_theme" -> runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(themeManager.exportPack()) }
                    ?: error("无法写入文件")
                appendLog("已导出当前 V2 主题包")
                Toast.makeText(this, "主题包已导出", Toast.LENGTH_SHORT).show()
            }.onFailure { appendLog("导出主题失败：${it.message}") }
        }
    }

    private fun setupThemeUi() {
        updatingThemeUi = true
        themeIds.clear()
        val names = ArrayList<String>()
        for (t in themeManager.listThemes()) {
            themeIds.add(t.optString("id"))
            names.add(t.optString("name"))
        }
        themeSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        layoutSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            arrayOf("三层带", "全数据", "精简", "灵动岛胶囊"),
        )
        accentSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            BuiltinThemes.ACCENT_LABELS,
        )
        dayNightSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            arrayOf("自动跟随高德", "强制日间", "强制夜间"),
        )
        val t = themeManager.current()
        themeSpinner.setSelection(themeIds.indexOf(t.id).coerceAtLeast(0))
        layoutSpinner.setSelection(HudLayout.entries.indexOf(t.layout).coerceAtLeast(0))
        accentSpinner.setSelection((t.accentIndex + 1).coerceIn(0, BuiltinThemes.ACCENTS.lastIndex))
        dayNightSpinner.setSelection(DayNightMode.entries.indexOf(t.dayNight).coerceAtLeast(0))
        scaleSeek.progress = ((t.scale - 0.5f) * 100f).toInt().coerceIn(0, 150)
        brightnessSeek.progress = (t.brightness - 20).coerceIn(0, 80)
        mirrorCheck.isChecked = t.mirror
        rotateCheck.isChecked = t.rotation180
        tmcCheck.isChecked = t.showTmc
        exitCheck.isChecked = t.showExit
        updatingThemeUi = false

        val onSelect = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!updatingThemeUi) saveThemeSettings()
            }
        }
        themeSpinner.onItemSelectedListener = onSelect
        layoutSpinner.onItemSelectedListener = onSelect
        accentSpinner.onItemSelectedListener = onSelect
        dayNightSpinner.onItemSelectedListener = onSelect
        val onSeek = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && !updatingThemeUi) saveThemeSettings()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        }
        scaleSeek.setOnSeekBarChangeListener(onSeek)
        brightnessSeek.setOnSeekBarChangeListener(onSeek)
        for (cb in listOf(mirrorCheck, rotateCheck, tmcCheck, exitCheck)) {
            cb.setOnCheckedChangeListener { _, _ -> if (!updatingThemeUi) saveThemeSettings() }
        }
    }

    private fun saveThemeSettings() {
        val selectedId = themeIds.getOrNull(themeSpinner.selectedItemPosition)
        val base: ThemeSpec = (selectedId?.let { themeManager.byId(it) } ?: themeManager.current()).let { target ->
            target.copy(
                mirror = mirrorCheck.isChecked,
                rotation180 = rotateCheck.isChecked,
                brightness = brightnessSeek.progress + 20,
                scale = 0.5f + scaleSeek.progress / 100f,
                dayNight = DayNightMode.entries.getOrNull(dayNightSpinner.selectedItemPosition) ?: DayNightMode.AUTO,
                accentIndex = (accentSpinner.selectedItemPosition - 1).coerceIn(-1, BuiltinThemes.ACCENTS.lastIndex),
                showTmc = tmcCheck.isChecked,
                showExit = exitCheck.isChecked,
                layout = HudLayout.entries.getOrNull(layoutSpinner.selectedItemPosition) ?: HudLayout.BAND,
            )
        }
        themeManager.save(base)
        refreshTheme()
    }

    private fun refreshTheme() {
        hudView.update(currentFrame, statusLine(), themeManager.current())
        HudBridgeService.refreshTheme()
    }

    /** 主题编辑器：编辑日夜配色与 V2 节点，保存为自定义主题并即时生效。 */
    private fun openThemeEditor() {
        val base = themeManager.current()
        val edit = base.toEditableJson()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 12)
        }
        val scroll = ScrollView(this).apply { addView(form) }

        fun title(text: String) {
            form.addView(TextView(this).apply {
                this.text = text
                setTextColor(Color.parseColor("#FF4CE8A8"))
                textSize = 13f
                setPadding(0, 12, 0, 4)
            })
        }
        fun field(label: String, value: String): EditText {
            form.addView(TextView(this).apply {
                this.text = label
                textSize = 11f
                setTextColor(Color.parseColor("#FFC8D4E0"))
            })
            return EditText(this).apply {
                setText(value)
                textSize = 12f
                setTextColor(Color.WHITE)
                form.addView(this)
            }
        }
        fun paletteValue(pal: HudPalette, key: String): String = when (key) {
            "primary" -> pal.primary
            "secondary" -> pal.secondary
            "guide" -> pal.guide
            "danger" -> pal.danger
            "camera" -> pal.camera
            "ribbon" -> pal.ribbon
            "ribbonActive" -> pal.ribbonActive
            "background" -> pal.background
            "surface" -> pal.surface
            else -> pal.muted
        }

        title("主题信息")
        val nameEdit = field("主题名称", base.name)
        val dayPal = HudPalette.fromJson(edit.optJSONObject("palette"), base.palette)
        val nightPal = HudPalette.fromJson(
            edit.optJSONObject("nightPalette"),
            base.nightPalette ?: base.palette.nightVariant(),
        )
        title("日间配色（#RRGGBB 或 #AARRGGBB）")
        val dayFields = LinkedHashMap<String, EditText>()
        for ((key, label) in PALETTE_LABELS) dayFields[key] = field(label, paletteValue(dayPal, key))
        title("夜间配色（#RRGGBB 或 #AARRGGBB）")
        val nightFields = LinkedHashMap<String, EditText>()
        for ((key, label) in PALETTE_LABELS) nightFields[key] = field(label, paletteValue(nightPal, key))

        title("V2 节点覆盖（240×120 坐标；留空色表示跟随配色）")
        val nodes = ArrayList(base.nodes)
        val nodeSpinner = Spinner(this)
        form.addView(nodeSpinner)
        val compSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item, ThemeNodeSpec.COMPONENTS,
            )
        }
        form.addView(compSpinner)
        val nodeX = field("X", "8")
        val nodeY = field("Y", "8")
        val nodeW = field("宽度", "40")
        val nodeH = field("高度", "24")
        val nodeAnchor = field("锚点 0..8（0=左上，4=居中）", "0")
        val nodeTextSize = field("字号（0=跟随默认）", "0")
        val nodeColorDay = field("日间覆盖色（可留空）", "")
        val nodeColorNight = field("夜间覆盖色（可留空）", "")
        val nodeCondition = field("显示条件（可留空）", "")
        val nodeVisible = CheckBox(this).apply { text = "可见"; isChecked = true }
        form.addView(nodeVisible)
        val nodeActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnApplyNode = Button(this).apply { text = "应用节点"; textSize = 11f }
        val btnRemoveNode = Button(this).apply { text = "删除节点"; textSize = 11f }
        nodeActions.addView(btnApplyNode, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        nodeActions.addView(btnRemoveNode, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        form.addView(nodeActions)

        var updatingNode = false
        var nodeDirty = false
        fun refreshNodeSpinner(select: Int = nodes.lastIndex) {
            val labels = nodes.mapIndexed { i, n -> "${i + 1}. ${n.component} (${n.x.toInt()},${n.y.toInt()})" } +
                "<新增节点>"
            updatingNode = true
            nodeSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
            nodeSpinner.setSelection(select.coerceIn(0, labels.lastIndex))
            updatingNode = false
        }
        fun loadNode(n: ThemeNodeSpec) {
            updatingNode = true
            compSpinner.setSelection(ThemeNodeSpec.COMPONENTS.indexOf(n.component).coerceAtLeast(0))
            nodeX.setText(n.x.toInt().toString())
            nodeY.setText(n.y.toInt().toString())
            nodeW.setText(n.width.toInt().toString())
            nodeH.setText(n.height.toInt().toString())
            nodeAnchor.setText(n.anchor.toString())
            nodeTextSize.setText(n.textSize.toInt().toString())
            nodeColorDay.setText(n.colorDay)
            nodeColorNight.setText(n.colorNight)
            nodeCondition.setText(n.condition)
            nodeVisible.isChecked = n.visible
            updatingNode = false
        }
        fun markDirty() { if (!updatingNode) nodeDirty = true }
        listOf(nodeX, nodeY, nodeW, nodeH, nodeAnchor, nodeTextSize, nodeColorDay, nodeColorNight, nodeCondition)
            .forEach { it.setOnFocusChangeListener { _, _ -> markDirty() } }
        compSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = markDirty()
        }
        nodeVisible.setOnCheckedChangeListener { _, _ -> markDirty() }
        nodeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingNode) return
                if (position in nodes.indices) {
                    loadNode(nodes[position])
                    btnRemoveNode.isEnabled = true
                } else {
                    loadNode(ThemeNodeSpec("new", "GUIDE_ARROW", 8f, 8f, 40f, 24f))
                    btnRemoveNode.isEnabled = false
                }
                nodeDirty = false
            }
        }
        fun commitNode() {
            val idx = nodeSpinner.selectedItemPosition
            val node = ThemeNodeSpec(
                id = if (idx in nodes.indices) nodes[idx].id else "node_${System.currentTimeMillis() % 100_000}",
                component = ThemeNodeSpec.COMPONENTS[compSpinner.selectedItemPosition.coerceIn(0, ThemeNodeSpec.COMPONENTS.lastIndex)],
                x = nodeX.text.toString().toFloatOrNull() ?: 0f,
                y = nodeY.text.toString().toFloatOrNull() ?: 0f,
                width = nodeW.text.toString().toFloatOrNull() ?: 40f,
                height = nodeH.text.toString().toFloatOrNull() ?: 24f,
                anchor = nodeAnchor.text.toString().toIntOrNull() ?: 0,
                zIndex = if (idx in nodes.indices) nodes[idx].zIndex else 0,
                visible = nodeVisible.isChecked,
                condition = nodeCondition.text.toString().trim(),
                colorDay = nodeColorDay.text.toString().trim(),
                colorNight = nodeColorNight.text.toString().trim(),
                textSize = nodeTextSize.text.toString().toFloatOrNull() ?: 0f,
            )
            if (idx in nodes.indices) nodes[idx] = node
            else if (nodes.size < ThemeNodeSpec.MAX_NODES) nodes.add(node)
            refreshNodeSpinner(if (idx in nodes.indices) idx else nodes.lastIndex)
            nodeDirty = false
        }
        btnApplyNode.setOnClickListener { commitNode() }
        btnRemoveNode.setOnClickListener {
            val idx = nodeSpinner.selectedItemPosition
            if (idx in nodes.indices) {
                nodes.removeAt(idx)
                refreshNodeSpinner((idx - 1).coerceAtLeast(0))
                nodeDirty = false
            }
        }
        refreshNodeSpinner(nodes.lastIndex)

        val btnRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSave = Button(this).apply { text = "保存并生效"; textSize = 11f }
        val btnSaveAs = Button(this).apply { text = "另存为新主题"; textSize = 11f }
        btnRow1.addView(btnSave, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow1.addView(btnSaveAs, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        form.addView(btnRow1)
        val btnRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnDelete = Button(this).apply { text = "删除自定义主题"; textSize = 11f }
        val btnCancel = Button(this).apply { text = "取消"; textSize = 11f }
        btnRow2.addView(btnDelete, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow2.addView(btnCancel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        form.addView(btnRow2)

        val isCustom = themeManager.listThemes()
            .firstOrNull { it.optString("id") == base.id }?.optString("kind") == "custom"
        btnDelete.isEnabled = isCustom
        var dialog: AlertDialog? = null
        fun commit(asNew: Boolean) {
            if (nodeDirty) commitNode()
            edit.put("name", nameEdit.text.toString().trim().ifEmpty { base.name })
            edit.put("palette", JSONObject().apply {
                for ((key, et) in dayFields) put(key, et.text.toString().trim())
            })
            edit.put("nightPalette", JSONObject().apply {
                for ((key, et) in nightFields) put(key, et.text.toString().trim())
            })
            edit.put("nodes", JSONArray().apply { nodes.take(ThemeNodeSpec.MAX_NODES).forEach { put(it.toJson()) } })
            try {
                val saved = themeManager.saveCustom(edit, asNew || !isCustom)
                setupThemeUi()
                refreshTheme()
                appendLog("已保存自定义主题：${saved.name}（${saved.id}）")
                Toast.makeText(this, "主题已生效：${saved.name}", Toast.LENGTH_SHORT).show()
                dialog?.dismiss()
            } catch (e: Exception) {
                Toast.makeText(this, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
        btnSave.setOnClickListener { commit(false) }
        btnSaveAs.setOnClickListener { commit(true) }
        btnDelete.setOnClickListener {
            if (themeManager.deleteCustom(base.id)) {
                setupThemeUi()
                refreshTheme()
                appendLog("已删除自定义主题：${base.id}")
                Toast.makeText(this, "已删除自定义主题", Toast.LENGTH_SHORT).show()
                dialog?.dismiss()
            }
        }
        btnCancel.setOnClickListener { dialog?.dismiss() }
        dialog = AlertDialog.Builder(this)
            .setTitle("编辑主题 · ${base.name}")
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .show()
    }

    /** 打开应用时按已保存角色自动拉起服务；首次安装保留设置面板便于配置。 */
    private fun autoStartIfAllowed() {
        if (!BootStartReceiver.isEnabled(this)) {
            appendLog("自动运行已关闭，需点「应用设置」手动启动")
            return
        }
        val configured = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
            .contains(BridgeConfig.KEY_ROLE)
        startBridge(fromAuto = true)
        if (!configured) configPanel.visibility = View.VISIBLE
    }

    private fun scanAmapTargets() {
        val targets = AmapTargetResolver.discover(this)
        if (targets.isEmpty()) {
            appendLog("未检测到已安装的高德地图，可直接输入包名或留空自动识别")
            return
        }
        val lines = targets.map { target ->
            val capability = if (target.hasProtocolService) "支持导航协议" else "未检测到导航协议"
            "${target.packageName}（$capability）"
        }
        appendLog("检测到高德：" + lines.joinToString("；"))
        val suggested = targets.firstOrNull { it.hasProtocolService } ?: targets.first()
        amapPackageEdit.setText(suggested.packageName)
        val other = targets.firstOrNull { it.packageName != suggested.packageName }
        cruisePackageEdit.setText(other?.packageName.orEmpty())
        appendLog("导航来源已填入 ${suggested.packageName}；巡航来源" +
            (if (other != null) "已填入 ${other.packageName}" else "留空（跟随导航来源）"))
    }

    override fun onResume() {
        super.onResume()
        BridgeBus.subscribe(listener)
        // 从主题工作室/设置返回时重读持久化主题并立即重绘，避免界面停留在旧主题直到下一帧
        themeManager.reload()
        setupThemeUi()
        val themeOverride = if (currentFrame.themeSpec.isNotEmpty()) null else themeManager.current()
        hudView.update(currentFrame, statusLine(), themeOverride)
    }

    override fun onPause() {
        BridgeBus.unsubscribe(listener)
        super.onPause()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (running && configPanel.visibility == View.GONE) {
            configPanel.visibility = View.VISIBLE
        } else {
            super.onBackPressed()
        }
    }

    private fun toggleConfig() {
        configPanel.visibility = if (configPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun role(): String = when (roleGroup.checkedRadioButtonId) {
        R.id.roleDisplay -> HudBridgeService.ROLE_DISPLAY
        R.id.roleAll -> HudBridgeService.ROLE_ALL
        else -> HudBridgeService.ROLE_COLLECTOR
    }

    private fun startBridge(fromAuto: Boolean = false) {
        val port = portEdit.text.toString().trim().toIntOrNull() ?: NavLinkServer.DEFAULT_PORT
        if (port !in 1..65535) {
            appendLog("端口无效，已使用默认端口 ${NavLinkServer.DEFAULT_PORT}")
            portEdit.setText(NavLinkServer.DEFAULT_PORT.toString())
        }
        val rawAmap = amapPackageEdit.text.toString().trim()
        val amapPackage = if (rawAmap.isEmpty()) null else AmapTargetResolver.normalizePackage(rawAmap)
        if (rawAmap.isNotEmpty() && amapPackage == null) {
            appendLog("导航来源包名格式无效，已改为自动识别")
            amapPackageEdit.setText("")
        }
        val rawCruise = cruisePackageEdit.text.toString().trim()
        val cruisePackage = if (rawCruise.isEmpty()) null else AmapTargetResolver.normalizePackage(rawCruise)
        if (rawCruise.isNotEmpty() && cruisePackage == null) {
            appendLog("巡航来源包名格式无效，已改为跟随导航来源")
            cruisePackageEdit.setText("")
        }
        saveConfig()
        themePanel.visibility = if (role() == HudBridgeService.ROLE_DISPLAY) View.GONE else View.VISIBLE
        currentFrame = HudFrame.EMPTY
        appendLog(
            if (fromAuto) "已按保存的角色自动启动，无需点「应用设置」"
            else "已按当前设置启动服务"
        )
        startService(
            HudBridgeService.intent(
                this, role(), hostEdit.text.toString().trim(), port,
                demo = demoCheck.isChecked,
                amapPackage = amapPackage,
                cruisePackage = cruisePackage,
                autoDiscover = autoDiscoverCheck.isChecked,
            )
        )
        running = true
        configPanel.visibility = View.GONE
        btnStop.isEnabled = true
        btnRetry.isEnabled = true
    }

    private fun stopBridge() {
        stopService(Intent(this, HudBridgeService::class.java))
        running = false
        currentFrame = HudFrame.EMPTY
        lastStatus = "已停止"
        appendLog("已停止")
        hudView.update(currentFrame, lastStatus, themeManager.current())
        configPanel.visibility = View.VISIBLE
        btnStop.isEnabled = false
        btnRetry.isEnabled = false
    }

    private fun appendLog(msg: String) {
        if (msg.isBlank()) return
        // 连续相同的状态（例如每秒一帧的“已接收车机导航帧”）不重复入队、不重复刷新状态栏
        if (msg == lastStatus && logs.isNotEmpty()) return
        lastStatus = msg
        logs.addFirst(msg)
        while (logs.size > 6) logs.removeLast()
        statusText.text = logs.joinToString("\n")
    }

    private fun statusLine(): String = when {
        lastStatus.contains("上限") -> lastStatus
        lastStatus.contains("已连接车机") -> "已连接"
        lastStatus.contains("重连") -> lastStatus
        running -> "运行中"
        else -> "未启动"
    }

    private fun loadConfig() {
        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        when (prefs.getString(BridgeConfig.KEY_ROLE, BridgeConfig.ROLE_COLLECTOR)) {
            BridgeConfig.ROLE_DISPLAY -> roleGroup.check(R.id.roleDisplay)
            BridgeConfig.ROLE_ALL -> roleGroup.check(R.id.roleAll)
            else -> roleGroup.check(R.id.roleCollector)
        }
        val autoDiscover = prefs.getBoolean(
            BridgeConfig.KEY_AUTO_DISCOVER, BridgeConfig.DEFAULT_AUTO_DISCOVER
        )
        autoDiscoverCheck.isChecked = autoDiscover
        hostEdit.isEnabled = !autoDiscover
        hostEdit.setText(prefs.getString(BridgeConfig.KEY_HOST, BridgeConfig.DEFAULT_HOST))
        portEdit.setText(prefs.getString(BridgeConfig.KEY_PORT, BridgeConfig.DEFAULT_PORT.toString()))
        amapPackageEdit.setText(
            prefs.getString(BridgeConfig.KEY_AMAP_NAV_PACKAGE, "")
                ?.ifEmpty { prefs.getString(BridgeConfig.KEY_AMAP_PACKAGE, "") }
        )
        cruisePackageEdit.setText(prefs.getString(BridgeConfig.KEY_AMAP_CRUISE_PACKAGE, ""))
        demoCheck.isChecked = prefs.getBoolean(BridgeConfig.KEY_DEMO, false)
        updatingAutoStart = true
        autoStartCheck.isChecked = BootStartReceiver.isEnabled(this)
        updatingAutoStart = false
    }

    private fun saveConfig() {
        getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE).edit()
            .putString(BridgeConfig.KEY_ROLE, role())
            .putString(
                BridgeConfig.KEY_HOST,
                if (autoDiscoverCheck.isChecked) "" else hostEdit.text.toString().trim()
            )
            .putString(BridgeConfig.KEY_PORT, portEdit.text.toString().trim())
            .putString(BridgeConfig.KEY_AMAP_NAV_PACKAGE, amapPackageEdit.text.toString().trim())
            .putString(BridgeConfig.KEY_AMAP_CRUISE_PACKAGE, cruisePackageEdit.text.toString().trim())
            .putString(BridgeConfig.KEY_AMAP_PACKAGE, amapPackageEdit.text.toString().trim())
            .putBoolean(BridgeConfig.KEY_DEMO, demoCheck.isChecked)
            .putBoolean(BridgeConfig.KEY_AUTO_DISCOVER, autoDiscoverCheck.isChecked)
            .apply()
    }

    companion object {
        private const val REQ_DOC = 2026
        private val PALETTE_LABELS = listOf(
            "primary" to "主文字", "secondary" to "次文字", "guide" to "引导/强调色",
            "danger" to "危险红", "camera" to "提醒黄", "ribbon" to "光毯底色",
            "ribbonActive" to "推荐车道光毯", "background" to "画布背景",
            "surface" to "面板底色", "muted" to "弱化灰",
        )
    }
}
