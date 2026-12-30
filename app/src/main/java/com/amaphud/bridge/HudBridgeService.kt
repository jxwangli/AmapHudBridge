package com.amaphud.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import com.amaphud.bridge.core.BridgeBus
import com.amaphud.bridge.core.BridgeConfig
import com.amaphud.bridge.core.DemoFrameGenerator
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import com.amaphud.bridge.net.HudWebServer
import com.amaphud.bridge.net.LanDiscovery
import com.amaphud.bridge.net.NavLinkClient
import com.amaphud.bridge.net.NavLinkServer
import org.json.JSONObject
import org.wulingcluster.hub.nav.AmapNavBridgeClient

/** 常驻前台服务：按角色运行「高德采集 + TCP/网页服务」或「TCP 客户端」，并支持手机网页下发控制。 */
class HudBridgeService : Service() {

    private var navClient: AmapNavBridgeClient? = null
    private var server: NavLinkServer? = null
    private var web: HudWebServer? = null
    private var cachedHudHtml: String? = null
    private var linkClient: NavLinkClient? = null
    private var discovery: LanDiscovery? = null
    private var connectedKey: String = ""
    private var demoThread: HandlerThread? = null
    private var demoHandler: Handler? = null
    private var demoTick: Runnable? = null
    private var overrideFrame: HudFrame? = null
    private var lastRealFrame: HudFrame? = null
    private var currentRole: String = ROLE_COLLECTOR
    private var currentPort: Int = NavLinkServer.DEFAULT_PORT
    private var currentHost: String = ""
    private var currentAmapPackage: String? = null
    private var currentDemo: Boolean = false
    private var currentAutoDiscover: Boolean = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY
        stopAll()
        startForeground(NOTIFY_ID, buildNotification())

        currentRole = intent.getStringExtra(EXTRA_ROLE) ?: ROLE_COLLECTOR
        currentHost = intent.getStringExtra(EXTRA_HOST)?.trim().orEmpty()
        currentPort = intent.getIntExtra(EXTRA_PORT, NavLinkServer.DEFAULT_PORT)
        currentAmapPackage = intent.getStringExtra(EXTRA_AMAP_PACKAGE)?.trim().orEmpty().ifEmpty { null }
        currentAutoDiscover = intent.getBooleanExtra(EXTRA_AUTO_DISCOVER, true)
        currentDemo = intent.getBooleanExtra(EXTRA_DEMO, false)
        connectedKey = ""

        when (currentRole) {
            ROLE_DISPLAY -> {
                if (currentAutoDiscover && currentHost.isEmpty()) {
                    BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "显示端已启动，局域网自动发现中")
                    discovery = LanDiscovery { msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) }
                        .also { d ->
                            d.startDisplay { device ->
                                connectDisplay(device.host, device.port, device.name, device.httpPort)
                            }
                        }
                } else {
                    val target = currentHost.ifEmpty { "192.168.1.100" }
                    BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "显示端已启动，目标车机 $target:$currentPort")
                    connectDisplay(target, currentPort, "手动指定", HudWebServer.DEFAULT_PORT)
                }
            }
            else -> {
                server = NavLinkServer(currentPort) { msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) }
                    .also { it.start() }
                web = HudWebServer(
                    port = HudWebServer.DEFAULT_PORT,
                    htmlProvider = { loadHudHtml() },
                    onStatus = { msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) },
                    stateProvider = { currentState() },
                    onOverride = { frame -> applyOverride(frame) },
                    onConfig = { json -> applyConfig(json) },
                ).also { it.start() }
                discovery = LanDiscovery { msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) }
                    .also { it.startCollector(currentPort, HudWebServer.DEFAULT_PORT) }
                if (currentDemo) {
                    startDemoFeed()
                } else {
                    BridgeBus.emit(
                        HudFrame(type = HudFrame.TYPE_STATUS),
                        if (currentAmapPackage == null) "采集端已启动，正在自动识别高德地图" else "采集端已启动，指定高德：$currentAmapPackage"
                    )
                    navClient = AmapNavBridgeClient(
                        context = applicationContext,
                        onSnapshotChanged = { snapshot ->
                            deliver(NavSnapshotCodec.toHudFrame(snapshot, SystemClock.elapsedRealtime()))
                        },
                        onLog = { _, msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) },
                        targetPackage = currentAmapPackage,
                    ).also { it.start() }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }

    /** 真实帧与手机网页手动覆盖帧在此仲裁；覆盖期间 TCP、网页与本地 HUD 全部同源。 */
    private fun deliver(real: HudFrame) {
        lastRealFrame = real
        val frame = overrideFrame?.copy(ts = System.currentTimeMillis()) ?: real
        server?.publish(frame)
        web?.publish(frame)
        BridgeBus.emit(
            frame,
            if (overrideFrame != null) "网页手动覆盖中（${frame.mode.name}）" else "已同步导航帧（${frame.mode.name}）",
        )
    }

    private fun applyOverride(frame: HudFrame?) {
        overrideFrame = frame
        if (frame != null) deliver(frame)
        else lastRealFrame?.let { deliver(it) }
    }

    private fun currentState(): JSONObject {
        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        return JSONObject()
            .put("role", currentRole)
            .put("port", currentPort)
            .put("host", currentHost)
            .put("amapPackage", currentAmapPackage.orEmpty())
            .put("demo", currentDemo)
            .put("autoDiscover", currentAutoDiscover)
            .put("autoStart", BootStartReceiver.isEnabled(this))
            .put("override", overrideFrame != null)
            .put("webPort", HudWebServer.DEFAULT_PORT)
    }

    private fun applyConfig(json: JSONObject) {
        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val role = if (json.has("role")) json.optString("role") else currentRole
        val port = if (json.has("port")) json.optInt("port") else currentPort
        val host = if (json.has("host")) json.optString("host") else currentHost
        val amapPackage = if (json.has("amapPackage")) json.optString("amapPackage") else currentAmapPackage.orEmpty()
        val demo = if (json.has("demo")) json.optBoolean("demo") else currentDemo
        val autoDiscover = if (json.has("autoDiscover")) json.optBoolean("autoDiscover") else currentAutoDiscover
        editor.putString(BridgeConfig.KEY_ROLE, role)
        editor.putString(BridgeConfig.KEY_PORT, port.toString())
        editor.putString(BridgeConfig.KEY_HOST, if (autoDiscover) "" else host)
        editor.putString(BridgeConfig.KEY_AMAP_PACKAGE, amapPackage)
        editor.putBoolean(BridgeConfig.KEY_DEMO, demo)
        editor.putBoolean(BridgeConfig.KEY_AUTO_DISCOVER, autoDiscover)
        editor.apply()
        if (json.has("autoStart")) {
            try {
                BootStartReceiver.setEnabled(this, json.optBoolean("autoStart"))
            } catch (e: SecurityException) {
                BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "系统拒绝修改自动运行开关：${e.message}")
            }
        }
        startService(
            intent(
                this, role, if (autoDiscover) "" else host, port,
                demo = demo,
                amapPackage = amapPackage.ifEmpty { null },
                autoDiscover = autoDiscover,
            )
        )
    }

    /** 同一车机地址已连接时不重建链路，避免信标刷新造成抖动。 */
    private fun connectDisplay(host: String, port: Int, label: String, httpPort: Int = 0) {
        val key = "$host:$port"
        if (connectedKey == key && linkClient != null) return
        connectedKey = key
        linkClient?.stop()
        val webHint = if (httpPort > 0) "；手机网页 http://$host:$httpPort/" else ""
        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "已发现车机 $key（$label），正在自动连接$webHint")
        linkClient = NavLinkClient(
            host = host,
            port = port,
            onFrame = { frame -> BridgeBus.emit(frame, "已接收车机导航帧") },
            onStatus = { msg, _, _ -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) },
        ).also { it.start() }
    }

    private fun startDemoFeed() {
        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "演示数据模式已启动（巡航/城市/高速循环）")
        val thread = HandlerThread("amap-hud-demo").apply { start() }
        val handler = Handler(thread.looper)
        val tick = object : Runnable {
            override fun run() {
                if (!handler.looper.thread.isAlive) return
                deliver(DemoFrameGenerator.frame(SystemClock.elapsedRealtime()))
                handler.postDelayed(this, DEMO_INTERVAL_MS)
            }
        }
        demoThread = thread
        demoHandler = handler
        demoTick = tick
        handler.post(tick)
    }

    private fun stopAll() {
        navClient?.stop()
        navClient = null
        demoTick?.let { demoHandler?.removeCallbacks(it) }
        demoTick = null
        demoHandler = null
        demoThread?.quitSafely()
        demoThread = null
        server?.stop()
        server = null
        web?.stop()
        web = null
        discovery?.stop()
        discovery = null
        linkClient?.stop()
        linkClient = null
        connectedKey = ""
        overrideFrame = null
        lastRealFrame = null
    }

    private fun loadHudHtml(): String {
        cachedHudHtml?.let { return it }
        val html = runCatching {
            assets.open("hud.html").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrElse { "<meta charset=\"utf-8\"><h1>网页资源加载失败</h1>" }
        cachedHudHtml = html
        return html
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "高德导航 HUD 投屏", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notify_title))
            .setContentText("高德导航数据实时同步中")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val EXTRA_ROLE = "role"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_DEMO = "demo"
        const val EXTRA_AMAP_PACKAGE = "amap_package"
        const val EXTRA_AUTO_DISCOVER = "auto_discover"
        const val ROLE_COLLECTOR = "collector"
        const val ROLE_DISPLAY = "display"
        const val ROLE_ALL = "all"
        private const val CHANNEL_ID = "amap_hud_bridge"
        private const val NOTIFY_ID = 1001
        private const val DEMO_INTERVAL_MS = 250L

        fun intent(
            context: Context,
            role: String,
            host: String,
            port: Int,
            demo: Boolean = false,
            amapPackage: String? = null,
            autoDiscover: Boolean = true,
        ): Intent = Intent(context, HudBridgeService::class.java)
            .putExtra(EXTRA_ROLE, role)
            .putExtra(EXTRA_HOST, host)
            .putExtra(EXTRA_PORT, port)
            .putExtra(EXTRA_DEMO, demo)
            .putExtra(EXTRA_AMAP_PACKAGE, amapPackage)
            .putExtra(EXTRA_AUTO_DISCOVER, autoDiscover)
    }
}
