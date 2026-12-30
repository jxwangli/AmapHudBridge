package com.amaphud.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import com.amaphud.bridge.core.AmapTargetResolver
import com.amaphud.bridge.core.BridgeBus
import com.amaphud.bridge.core.BridgeConfig
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.hud.HudCanvasView
import com.amaphud.bridge.net.NavLinkServer

/** 中文配置与 HUD 全屏预览入口；同一 APK 通过角色切换支持车机采集端与 HUD 显示端。 */
class MainActivity : Activity() {

    private lateinit var hudView: HudCanvasView
    private lateinit var configPanel: View
    private lateinit var statusText: TextView
    private lateinit var roleGroup: RadioGroup
    private lateinit var hostEdit: EditText
    private lateinit var portEdit: EditText
    private lateinit var amapPackageEdit: EditText
    private lateinit var demoCheck: CheckBox
    private lateinit var autoStartCheck: CheckBox
    private lateinit var autoDiscoverCheck: CheckBox
    private var updatingAutoStart = false
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnRetry: Button

    private var running = false
    private var currentFrame: HudFrame = HudFrame.EMPTY
    private var lastStatus: String = "等待启动"
    private val logs = ArrayDeque<String>()

    private val listener: (HudFrame, String) -> Unit = { frame, status ->
        runOnUiThread {
            if (frame.type == HudFrame.TYPE_NAV) currentFrame = frame
            appendLog(status)
            hudView.update(currentFrame, statusLine())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        hudView = findViewById(R.id.hudView)
        configPanel = findViewById(R.id.configPanel)
        statusText = findViewById(R.id.statusText)
        roleGroup = findViewById(R.id.roleGroup)
        hostEdit = findViewById(R.id.hostEdit)
        portEdit = findViewById(R.id.portEdit)
        amapPackageEdit = findViewById(R.id.amapPackageEdit)
        demoCheck = findViewById(R.id.demoCheck)
        autoStartCheck = findViewById(R.id.autoStartCheck)
        autoDiscoverCheck = findViewById(R.id.autoDiscoverCheck)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnRetry = findViewById(R.id.btnRetry)

        loadConfig()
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
        autoStartIfAllowed()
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
        appendLog("已填入 ${suggested.packageName}，可手动修改；清空则自动识别")
    }

    override fun onResume() {
        super.onResume()
        BridgeBus.subscribe(listener)
    }

    override fun onPause() {
        BridgeBus.unsubscribe(listener)
        super.onPause()
    }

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
            appendLog("高德包名格式无效，已改为自动识别")
            amapPackageEdit.setText("")
        }
        saveConfig()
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
        hudView.update(currentFrame, lastStatus)
        configPanel.visibility = View.VISIBLE
        btnStop.isEnabled = false
        btnRetry.isEnabled = false
    }

    private fun appendLog(msg: String) {
        if (msg.isBlank()) return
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
        amapPackageEdit.setText(prefs.getString(BridgeConfig.KEY_AMAP_PACKAGE, ""))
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
            .putString(BridgeConfig.KEY_AMAP_PACKAGE, amapPackageEdit.text.toString().trim())
            .putBoolean(BridgeConfig.KEY_DEMO, demoCheck.isChecked)
            .putBoolean(BridgeConfig.KEY_AUTO_DISCOVER, autoDiscoverCheck.isChecked)
            .apply()
    }
}
