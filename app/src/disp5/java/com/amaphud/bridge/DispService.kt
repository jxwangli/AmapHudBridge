package com.amaphud.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.amaphud.bridge.core.BridgeBus
import com.amaphud.bridge.core.BridgeConfig
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.net.LanDiscovery
import com.amaphud.bridge.net.NavLinkClient

/** 纯接收端前台服务：局域网自动发现车机或直连指定地址，收到导航帧后广播给 HUD 画布。 */
class DispService : Service() {

    private var discovery: LanDiscovery? = null
    private var linkClient: NavLinkClient? = null
    private var connectedKey = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY
        stopAll()
        startForeground(NOTIFY_ID, buildNotification())

        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        val host = prefs.getString(BridgeConfig.KEY_HOST, "").orEmpty().trim()
        val port = (prefs.getString(BridgeConfig.KEY_PORT, "")?.toIntOrNull()
            ?: BridgeConfig.DEFAULT_PORT).coerceIn(1, 65535)
        val autoDiscover = prefs.getBoolean(BridgeConfig.KEY_AUTO_DISCOVER, true)

        if (autoDiscover && host.isEmpty()) {
            BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "接收端已启动，局域网自动发现车机中")
            discovery = LanDiscovery { msg -> emit(msg) }.also { d ->
                d.startDisplay { device -> connectDisplay(device.host, device.port, device.name) }
            }
        } else {
            connectDisplay(host.ifEmpty { "192.168.1.100" }, port, "手动指定")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }

    private fun emit(msg: String) = BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg)

    /** 同一车机地址已连接时不重建链路，避免信标刷新造成抖动。 */
    private fun connectDisplay(host: String, port: Int, label: String) {
        val key = "$host:$port"
        if (connectedKey == key && linkClient != null) return
        connectedKey = key
        linkClient?.stop()
        emit("已发现车机 $key（$label），正在自动连接")
        linkClient = NavLinkClient(
            host = host,
            port = port,
            onFrame = { frame -> BridgeBus.emit(frame, "已接收车机导航帧") },
            onStatus = { msg, _, _ -> emit(msg) },
        ).also { it.start() }
    }

    private fun stopAll() {
        discovery?.stop()
        discovery = null
        linkClient?.stop()
        linkClient = null
        connectedKey = ""
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
        val builder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "HUD 接收端运行中", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.notify_title))
            .setContentText(getString(R.string.notify_text))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "amap_hud_disp"
        private const val NOTIFY_ID = 2027

        fun intent(context: Context): Intent = Intent(context, DispService::class.java)
    }
}
