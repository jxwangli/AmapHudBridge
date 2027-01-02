package com.amaphud.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.amaphud.bridge.core.AmapTargetResolver
import com.amaphud.bridge.core.BridgeBus
import com.amaphud.bridge.core.BridgeConfig
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.hud.HudCanvasView
import com.amaphud.bridge.net.HudWebServer
import com.amaphud.bridge.net.NavLinkServer
import com.amaphud.bridge.theme.BuiltinThemes
import com.amaphud.bridge.theme.DayNightMode
import com.amaphud.bridge.theme.HudLayout
import com.amaphud.bridge.theme.ThemeManager
import com.amaphud.bridge.theme.ThemeSpec

/** 中文配置与 HUD 全屏预览入口；同一 APK 通过角色切换支持车机采集端与 HUD 显示端。 */
class MainActivity : Activity() {

    private lateinit var hudView: HudCanvasView
    private lateinit var webAddrText: TextView
    private lateinit var wizardPanel: View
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
        webAddrText = findViewById(R.id.webAddrText)
        webAddrText.setOnClickListener { copyWebAddr() }
        wizardPanel = findViewById(R.id.wizardPanel)
        findViewById<View>(R.id.cardCollector).setOnClickListener { chooseRole(HudBridgeService.ROLE_COLLECTOR) }
        findViewById<View>(R.id.cardDisplay).setOnClickListener { chooseRole(HudBridgeService.ROLE_DISPLAY) }
        findViewById<View>(R.id.cardAll).setOnClickListener { chooseRole(HudBridgeService.ROLE_ALL) }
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
        adaptWizardForTinyScreen()
        hudView.update(currentFrame, statusLine(), themeManager.current())
        hudView.setOnClickListener { if (running) toggleConfig() }
        applyPhaseUi()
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
        themeSpinner.adapter = lightAdapter(names)
        layoutSpinner.adapter = lightAdapter(arrayOf("三层带", "全数据", "精简", "灵动岛胶囊").toList())
        accentSpinner.adapter = lightAdapter(BuiltinThemes.ACCENT_LABELS.toList())
        dayNightSpinner.adapter = lightAdapter(arrayOf("自动跟随高德", "强制日间", "强制夜间").toList())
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

    /** 浅色面板上的 Spinner 适配器：收起态深字、弹层白底深字 */
    private fun lightAdapter(items: List<String>): ArrayAdapter<String> =
        ArrayAdapter(this, R.layout.spinner_item_light, items).apply {
            setDropDownViewResource(R.layout.spinner_dropdown_item_light)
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

    /** 首次使用先全屏选运行角色；车萝卜等小屏选「显示端」后直接全屏大字 HUD，不再弹小字表单。 */
    private fun autoStartIfAllowed() {
        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(BridgeConfig.KEY_ROLE)) {
            configPanel.visibility = View.GONE
            wizardPanel.visibility = View.VISIBLE
            refreshWebAddr()
            return
        }
        if (!BootStartReceiver.isEnabled(this)) {
            appendLog("自动运行已关闭，需点「应用设置」手动启动")
            return
        }
        startBridge(fromAuto = true)
    }

    /** 车萝卜等 240×120 级小屏：隐藏描述与说明、压缩卡片，保证三个角色一屏内可点。 */
    private fun adaptWizardForTinyScreen() {
        if ((resources.configuration.smallestScreenWidthDp) >= 400) return
        findViewById<TextView>(R.id.wizardTitle).textSize = 14f
        findViewById<View>(R.id.wizardDesc).visibility = View.GONE
        for (id in listOf(R.id.cardCollectorDesc, R.id.cardDisplayDesc, R.id.cardAllDesc)) {
            findViewById<View>(id).visibility = View.GONE
        }
        for (id in listOf(R.id.cardCollector, R.id.cardDisplay, R.id.cardAll)) {
            val card = findViewById<View>(id)
            card.setPadding(10, 4, 10, 4)
            (card.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let {
                it.topMargin = 4
                card.layoutParams = it
            }
            card.findViewById<TextView>(cardTitleOf(id)).textSize = 15f
        }
    }

    private fun cardTitleOf(cardId: Int): Int = when (cardId) {
        R.id.cardCollector -> R.id.cardCollectorTitle
        R.id.cardDisplay -> R.id.cardDisplayTitle
        else -> R.id.cardAllTitle
    }

    private fun chooseRole(role: String) {
        when (role) {
            HudBridgeService.ROLE_DISPLAY -> roleGroup.check(R.id.roleDisplay)
            HudBridgeService.ROLE_ALL -> roleGroup.check(R.id.roleAll)
            else -> roleGroup.check(R.id.roleCollector)
        }
        getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE).edit()
            .putString(BridgeConfig.KEY_ROLE, role).apply()
        wizardPanel.visibility = View.GONE
        appendLog(
            "已选择角色：" + when (role) {
                HudBridgeService.ROLE_DISPLAY -> "HUD 显示端"
                HudBridgeService.ROLE_ALL -> "一体模式"
                else -> "车机采集端"
            }
        )
        startBridge()
        if (role != HudBridgeService.ROLE_DISPLAY) configPanel.visibility = View.VISIBLE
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
        appendLog("检测到 ${targets.size} 个高德：" + lines.joinToString("；"))
        if (targets.size == 1) {
            applyPrimaryAndFallback(targets[0], targets.drop(1))
            return
        }
        val labels = targets.map { target ->
            val capability = if (target.hasProtocolService) "支持导航协议" else "未检测到导航协议"
            "${amapLabel(target.packageName)}\n${target.packageName} · $capability"
        }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("选择导航来源（检测到 ${targets.size} 个高德）")
            .setItems(labels) { _, which ->
                val primary = targets[which]
                val others = targets.filter { it.packageName != primary.packageName }
                if (others.size <= 1) {
                    applyPrimaryAndFallback(primary, others)
                } else {
                    pickFallbackSource(primary, others)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 选主源后选择兜底来源：多个候选时列出对话框，一个候选直接套用。 */
    private fun pickFallbackSource(primary: com.amaphud.bridge.core.AmapTarget, others: List<com.amaphud.bridge.core.AmapTarget>) {
        val options = others.map { target ->
            val capability = if (target.hasProtocolService) "支持导航协议" else "未检测到导航协议"
            "${amapLabel(target.packageName)}（${target.packageName} · $capability）"
        } + "不设兜底（仅用主来源）"
        android.app.AlertDialog.Builder(this)
            .setTitle("选择兜底来源（主源未导航时接管导航与巡航）")
            .setItems(options.toTypedArray()) { _, which ->
                val chosen = others.getOrNull(which)
                applyPrimaryAndFallback(primary, listOfNotNull(chosen))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyPrimaryAndFallback(
        primary: com.amaphud.bridge.core.AmapTarget,
        fallback: List<com.amaphud.bridge.core.AmapTarget>,
    ) {
        amapPackageEdit.setText(primary.packageName)
        val picked = fallback.firstOrNull()
        cruisePackageEdit.setText(picked?.packageName.orEmpty())
        appendLog(
            if (picked != null) {
                "导航来源已设为 ${primary.packageName}；兜底来源已设为 ${picked.packageName}"
            } else {
                "导航来源已设为 ${primary.packageName}；无其它高德，兜底来源留空（跟随导航来源）"
            }
        )
    }

    private fun amapLabel(pkg: String): String = when (pkg) {
        "com.autonavi.amapauto" -> "高德地图车机版"
        "com.autonavi.minimap" -> "高德地图"
        "com.autonavi.amapautolite" -> "高德地图车机轻量版"
        else -> "高德相关应用"
    }

    /** 常驻显示手机网页控制地址；点击复制，解决"用户不知道车机 IP"的连接断点。 */
    private fun refreshWebAddr() {
        val ip = localIpv4()
        val url = if (ip != null) "http://$ip:${HudWebServer.DEFAULT_PORT}/" else null
        webAddrText.text = when {
            url != null -> "📱 手机浏览器打开 $url 即可控制 HUD（点击复制）"
            running -> "未接入局域网，手机控制暂不可用"
            else -> "启动服务后，手机浏览器可远程控制 HUD"
        }
    }

    private fun copyWebAddr() {
        val ip = localIpv4() ?: run {
            appendLog("未获取到局域网 IP，请先连接同一 Wi-Fi")
            return
        }
        val url = "http://$ip:${HudWebServer.DEFAULT_PORT}/"
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("hud_web", url))
        Toast.makeText(this, "已复制 $url", Toast.LENGTH_SHORT).show()
    }

    private fun localIpv4(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<java.net.Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }?.hostAddress
    }.getOrNull()

    override fun onResume() {
        super.onResume()
        BridgeBus.subscribe(listener)
        // 从主题工作室/设置返回时重读持久化主题并立即重绘，避免界面停留在旧主题直到下一帧
        themeManager.reload()
        setupThemeUi()
        refreshWebAddr()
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

    /** 什么界面只显示该界面有用的数据：启动前 = 角色与来源配置；运行中 = 停止/重连、状态与显示调节。 */
    private fun applyPhaseUi() {
        findViewById<View>(R.id.configSetupSection).visibility = if (running) View.GONE else View.VISIBLE
        btnStart.visibility = if (running) View.GONE else View.VISIBLE
        btnStop.visibility = if (running) View.VISIBLE else View.GONE
        btnRetry.visibility = if (running) View.VISIBLE else View.GONE
    }

    private fun role(): String = when (roleGroup.checkedRadioButtonId) {
        R.id.roleDisplay -> HudBridgeService.ROLE_DISPLAY
        R.id.roleAll -> HudBridgeService.ROLE_ALL
        else -> HudBridgeService.ROLE_COLLECTOR
    }

    private fun startBridge(fromAuto: Boolean = false) {
        var port = portEdit.text.toString().trim().toIntOrNull() ?: NavLinkServer.DEFAULT_PORT
        if (port !in 1..65535) {
            appendLog("端口无效，已使用默认端口 ${NavLinkServer.DEFAULT_PORT}")
            port = NavLinkServer.DEFAULT_PORT
            portEdit.setText(port.toString())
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
        applyPhaseUi()
        btnStop.isEnabled = true
        btnRetry.isEnabled = true
        refreshWebAddr()
    }

    private fun stopBridge() {
        stopService(Intent(this, HudBridgeService::class.java))
        running = false
        currentFrame = HudFrame.EMPTY
        lastStatus = "已停止"
        appendLog("已停止")
        hudView.update(currentFrame, lastStatus, themeManager.current())
        configPanel.visibility = View.VISIBLE
        applyPhaseUi()
        btnStop.isEnabled = false
        btnRetry.isEnabled = false
        refreshWebAddr()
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
    }
}
