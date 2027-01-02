package com.amaphud.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.amaphud.bridge.core.BridgeBus
import com.amaphud.bridge.core.BridgeConfig
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.hud.HudCanvasView
import com.amaphud.bridge.theme.ThemeManager

/** 纯 HUD 接收端主界面：全屏导航画面，点画面呼出精简设置（发现方式 / 连接控制 / 主题入口）。 */
class DispMainActivity : Activity() {

    private lateinit var hudView: HudCanvasView
    private lateinit var settingsPanel: View
    private lateinit var statusText: TextView
    private lateinit var autoDiscoverCheck: CheckBox
    private lateinit var hostEdit: EditText
    private lateinit var portEdit: EditText

    private lateinit var themeManager: ThemeManager
    private var currentFrame: HudFrame = HudFrame.EMPTY
    private val logs = ArrayDeque<String>()
    private var lastStatus = ""

    private val listener: (HudFrame, String) -> Unit = { frame, status ->
        runOnUiThread {
            if (frame.type == HudFrame.TYPE_NAV) currentFrame = frame
            appendLog(status)
            hudView.update(currentFrame, statusLine(), themeManager.current())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_disp_main)
        themeManager = ThemeManager(this)

        hudView = findViewById(R.id.hudView)
        settingsPanel = findViewById(R.id.settingsPanel)
        statusText = findViewById(R.id.statusText)
        autoDiscoverCheck = findViewById(R.id.autoDiscoverCheck)
        hostEdit = findViewById(R.id.hostEdit)
        portEdit = findViewById(R.id.portEdit)

        loadConfig()
        hudView.update(currentFrame, statusLine(), themeManager.current())
        hudView.setOnClickListener { togglePanel() }
        findViewById<Button>(R.id.btnConnect).setOnClickListener { applyAndStart() }
        findViewById<Button>(R.id.btnRetry).setOnClickListener { restartService() }
        findViewById<Button>(R.id.btnTheme).setOnClickListener {
            startActivity(ThemeStudioActivity.intent(this, themeManager.current().id))
        }
        autoDiscoverCheck.setOnCheckedChangeListener { _, checked -> hostEdit.isEnabled = !checked }
        findViewById<Button>(R.id.btnHide).setOnClickListener { settingsPanel.visibility = View.GONE }
        // 纯接收端主题为本地绘制：工作室应用主题后立即重绘
        com.amaphud.bridge.core.ThemeChangeNotifier.onThemeChanged = {
            hudView.update(currentFrame, statusLine(), themeManager.current())
        }

        // 已有配置（或默认自动发现）直接启动服务全屏显示；首次使用先展示设置面板
        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(BridgeConfig.KEY_HOST) || prefs.contains(BridgeConfig.KEY_AUTO_DISCOVER)) {
            settingsPanel.visibility = View.GONE
            startService(DispService.intent(this))
        }
    }

    override fun onResume() {
        super.onResume()
        BridgeBus.subscribe(listener)
        themeManager.reload()
        hudView.update(currentFrame, statusLine(), themeManager.current())
    }

    override fun onPause() {
        BridgeBus.unsubscribe(listener)
        super.onPause()
    }

    override fun onBackPressed() {
        if (settingsPanel.visibility == View.GONE) settingsPanel.visibility = View.VISIBLE
        else super.onBackPressed()
    }

    private fun togglePanel() {
        settingsPanel.visibility =
            if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    /** 保存配置并（重）启动接收服务；车机侧无需任何配置改动。 */
    private fun applyAndStart() {
        val auto = autoDiscoverCheck.isChecked
        val port = portEdit.text.toString().trim().toIntOrNull() ?: BridgeConfig.DEFAULT_PORT
        getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(BridgeConfig.KEY_AUTO_DISCOVER, auto)
            .putString(BridgeConfig.KEY_HOST, if (auto) "" else hostEdit.text.toString().trim())
            .putString(BridgeConfig.KEY_PORT, port.toString())
            .apply()
        Toast.makeText(this, "配置已保存，正在启动", Toast.LENGTH_SHORT).show()
        restartService()
        settingsPanel.visibility = View.GONE
    }

    private fun restartService() {
        stopService(DispService.intent(this))
        startService(DispService.intent(this))
    }

    private fun loadConfig() {
        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        val auto = prefs.getBoolean(BridgeConfig.KEY_AUTO_DISCOVER, true)
        autoDiscoverCheck.isChecked = auto
        hostEdit.isEnabled = !auto
        hostEdit.setText(prefs.getString(BridgeConfig.KEY_HOST, ""))
        portEdit.setText(
            prefs.getString(BridgeConfig.KEY_PORT, BridgeConfig.DEFAULT_PORT.toString())
        )
    }

    private fun appendLog(msg: String) {
        if (msg.isBlank() || msg == lastStatus) return
        lastStatus = msg
        logs.addFirst(msg)
        while (logs.size > 4) logs.removeLast()
        statusText.text = logs.joinToString("\n")
    }

    private fun statusLine(): String = when {
        lastStatus.contains("已连接车机") -> "已连接"
        lastStatus.contains("上限") -> lastStatus
        lastStatus.contains("已接收") -> "运行中"
        else -> if (lastStatus.isEmpty()) "等待启动" else lastStatus
    }
}
