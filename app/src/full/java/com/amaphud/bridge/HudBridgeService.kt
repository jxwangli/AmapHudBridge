package com.amaphud.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import com.amaphud.bridge.core.BridgeBus
import com.amaphud.bridge.core.BridgeConfig
import com.amaphud.bridge.core.DemoFrameGenerator
import com.amaphud.bridge.core.DualSourceArbiter
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import com.amaphud.bridge.net.HudWebServer
import com.amaphud.bridge.theme.ThemeManager
import com.amaphud.bridge.theme.ThemeSpec
import com.amaphud.bridge.theme.themeFromEditableJson
import com.amaphud.bridge.theme.toEditableJson
import com.amaphud.bridge.theme.withBaselineNodes
import com.amaphud.bridge.net.LanDiscovery
import com.amaphud.bridge.net.NavLinkClient
import com.amaphud.bridge.net.NavLinkServer
import org.json.JSONObject
import org.wulingcluster.hub.nav.AmapNavBridgeClient
import org.wulingcluster.sdk.ClusterNavSnapshot

/** 常驻前台服务：按角色运行「高德采集 + TCP/网页服务」或「TCP 客户端」，并支持手机网页下发控制。 */
class HudBridgeService : Service() {

    private var navClient: AmapNavBridgeClient? = null
    private var fallbackNavClient: AmapNavBridgeClient? = null
    private val sourceArbiter = DualSourceArbiter()
    /** 切源瞬间两个归约线程可能并发发布，统一串行化。 */
    private val sourceLock = Any()
    private var primaryNavLabel: String = ""
    private var fallbackNavLabel: String = ""
    private var server: NavLinkServer? = null
    private var web: HudWebServer? = null
    private var cachedHudHtml: String? = null
    private var cachedThemeSpec: ThemeSpec? = null
    private var cachedThemeJson: String = ""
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
    private var currentCruiseAmapPackage: String? = null
    private var currentDemo: Boolean = false
    private var currentAutoDiscover: Boolean = true
    private val themeManager by lazy { ThemeManager(applicationContext) }
    @Volatile private var dayNight: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY
        stopAll()
        sourceArbiter.reset()
        activeService = this
        startForeground(NOTIFY_ID, buildNotification())

        currentRole = intent.getStringExtra(EXTRA_ROLE) ?: ROLE_COLLECTOR
        currentHost = intent.getStringExtra(EXTRA_HOST)?.trim().orEmpty()
        currentPort = intent.getIntExtra(EXTRA_PORT, NavLinkServer.DEFAULT_PORT)
        currentAmapPackage = intent.getStringExtra(EXTRA_AMAP_PACKAGE)?.trim().orEmpty().ifEmpty { null }
        currentCruiseAmapPackage = intent.getStringExtra(EXTRA_AMAP_CRUISE_PACKAGE)?.trim().orEmpty().ifEmpty { null }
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
                    themeStateProvider = { themeManager.stateJson() },
                    onThemeSettings = { json ->
                        themeManager.applySettings(json)
                        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "主题设置已生效")
                        deliverLast()
                    },
                    onThemeImport = { bytes ->
                        val spec = themeManager.importPack(bytes)
                        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "已导入 V2 主题包：${spec.name}")
                        deliverLast()
                    },
                    themeExportProvider = { id -> themeManager.exportPack(id) },
                    themeEditProvider = { id -> themeManager.editableJson(id) },
                    onThemeEdit = { json, asNew ->
                        val spec = themeManager.saveCustom(json, asNew)
                        themeManager.clearDraft()
                        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "主题已保存：${spec.name}")
                        deliverLast()
                        spec.id
                    },
                    onThemeDelete = { id ->
                        val deleted = themeManager.deleteCustom(id)
                        if (deleted) {
                            BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "已删除自定义主题：$id")
                            deliverLast()
                        }
                        deleted
                    },
                    studioStateProvider = { studioStateJson() },
                    onStudioDraft = { obj ->
                        val spec = themeFromEditableJson(obj)
                            ?: throw IllegalArgumentException("草稿内容无效")
                        themeManager.saveDraft(spec)
                        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "工作室草稿已保存（未影响线上主题）")
                    },
                    onStudioApply = { obj ->
                        val draftObj = obj.optJSONObject("theme") ?: themeManager.loadDraft()?.toEditableJson()
                            ?: throw IllegalArgumentException("没有可应用的工作室草稿")
                        val spec = themeManager.saveCustom(draftObj, asNew = false)
                        themeManager.clearDraft()
                        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "工作室主题已应用：${spec.name}")
                        deliverLast()
                        spec.id
                    },
                    onStudioReset = {
                        themeManager.clearDraft()
                        BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), "工作室草稿已丢弃")
                    },
                ).also { it.start() }
                discovery = LanDiscovery { msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) }
                    .also { it.startCollector(currentPort, HudWebServer.DEFAULT_PORT) }
                if (currentDemo) {
                    startDemoFeed()
                } else {
                    val navLabel = currentAmapPackage ?: "自动识别"
                    val cruiseLabel = currentCruiseAmapPackage ?: "跟随导航来源"
                    // 双高德兜底：巡航来源配置为不同包名时另起兜底客户端，
                    // 主源未导航时导航与巡航数据整帧切到兜底来源。
                    val fallbackEnabled =
                        !currentCruiseAmapPackage.isNullOrEmpty() && currentCruiseAmapPackage != currentAmapPackage
                    primaryNavLabel = navLabel
                    fallbackNavLabel = currentCruiseAmapPackage.orEmpty()
                    BridgeBus.emit(
                        HudFrame(type = HudFrame.TYPE_STATUS),
                        if (fallbackEnabled) {
                            "采集端已启动，导航来源：$navLabel；兜底来源：$fallbackNavLabel（主源未导航时接管导航与巡航）"
                        } else {
                            "采集端已启动，导航来源：$navLabel；巡航来源：$cruiseLabel"
                        }
                    )
                    val onDayNightChange: (Int) -> Unit = { value ->
                        if (dayNight != value) {
                            dayNight = value
                            deliverLast()
                        }
                    }
                    navClient = AmapNavBridgeClient(
                        context = applicationContext,
                        onSnapshotChanged = { snapshot -> handlePrimarySnapshot(snapshot) },
                        onLog = { _, msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) },
                        targetPackage = currentAmapPackage,
                        onDayNight = onDayNightChange,
                        cruisePackage = currentCruiseAmapPackage,
                    ).also { it.start() }
                    if (fallbackEnabled) {
                        fallbackNavClient = AmapNavBridgeClient(
                            context = applicationContext,
                            onSnapshotChanged = { snapshot -> handleFallbackSnapshot(snapshot) },
                            onLog = { _, msg -> BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), msg) },
                            targetPackage = currentCruiseAmapPackage,
                            onDayNight = onDayNightChange,
                            cruisePackage = currentCruiseAmapPackage,
                        ).also { it.start() }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopAll()
        if (activeService === this) activeService = null
        super.onDestroy()
    }

    /** 双高德仲裁：主源快照经 DualSourceArbiter 决定发布帧与切源提示。 */
    private fun handlePrimarySnapshot(snapshot: ClusterNavSnapshot) {
        val decision = synchronized(sourceLock) {
            sourceArbiter.onPrimary(
                snapshot,
                fallbackEnabled = fallbackNavClient != null,
                primaryLabel = primaryNavLabel,
                fallbackLabel = fallbackNavLabel,
            )
        }
        decision.switchMessage?.let {
            BridgeBus.emit(HudFrame(type = HudFrame.TYPE_STATUS), it)
        }
        if (decision.publish && decision.snapshot != null) deliverSnapshot(decision.snapshot)
    }

    /** 兜底源快照：仅当前发布源为兜底时对外发布，其余缓存待切源。 */
    private fun handleFallbackSnapshot(snapshot: ClusterNavSnapshot) {
        val decision = synchronized(sourceLock) { sourceArbiter.onFallback(snapshot) }
        if (decision.publish && decision.snapshot != null) deliverSnapshot(decision.snapshot)
    }

    private fun deliverSnapshot(snapshot: ClusterNavSnapshot) {
        deliver(
            NavSnapshotCodec.toHudFrame(
                snapshot,
                SystemClock.elapsedRealtime(),
                dayNight = dayNight,
            )
        )
    }

    /** 真实帧与手机网页手动覆盖帧在此仲裁；覆盖期间 TCP、网页与本地 HUD 全部同源。 */
    private fun deliver(real: HudFrame) {
        lastRealFrame = real
        val ov = overrideFrame
        // 覆盖帧不能回写到 lastRealFrame，否则「恢复实时数据」会把覆盖帧当成真实帧重发；
        // 保持覆盖帧原有 ts，使真实帧持续到达时 TCP/SSE 同帧去重生效，不再反复编码推送。
        publish(ov ?: real)
    }

    /** 主题未变时复用上一帧的主题 JSON，避免每帧重建 JSONObject。 */
    private fun themeJson(): String {
        val spec = themeManager.current()
        if (spec !== cachedThemeSpec) {
            cachedThemeSpec = spec
            cachedThemeJson = spec.compactJson()
        }
        return cachedThemeJson
    }

    private fun publish(base: HudFrame) {
        val frame = base.copy(themeSpec = themeJson(), dayNight = dayNight)
        // 一次编码，TCP 与 SSE 共用同一帧行；两通道各自按内容去重
        val line = NavSnapshotCodec.encode(frame)
        server?.publishLine(line)
        web?.publishLine(line)
        BridgeBus.emit(
            frame,
            if (overrideFrame != null) "网页手动覆盖中（${frame.mode.name}）" else "已同步导航帧（${frame.mode.name}）",
        )
    }

    /** 主题/昼夜变化后立即重发最后一帧，无需等下一条高德导航数据。 */
    private fun deliverLast() {
        val ov = overrideFrame
        if (ov != null) {
            publish(ov)
            return
        }
        lastRealFrame?.let { publish(it) }
    }

    private fun applyOverride(frame: HudFrame?) {
        overrideFrame = frame
        // 恢复实时数据时回放最近一帧真实数据；此前从未收到真实帧则回到空帧（显示端回到等待态）。
        val base = frame ?: lastRealFrame ?: HudFrame.EMPTY
        publish(base.copy(ts = System.currentTimeMillis()))
    }

    private fun currentState(): JSONObject = JSONObject()
            .put("role", currentRole)
            .put("port", currentPort)
            .put("host", currentHost)
            .put("amapPackage", currentAmapPackage.orEmpty())
            .put("amapNavPackage", currentAmapPackage.orEmpty())
            .put("amapCruisePackage", currentCruiseAmapPackage.orEmpty())
            .put("demo", currentDemo)
            .put("autoDiscover", currentAutoDiscover)
            .put("autoStart", BootStartReceiver.isEnabled(this))
            .put("override", overrideFrame != null)
            .put("webPort", HudWebServer.DEFAULT_PORT)
            .put("theme", themeManager.current().compactJson())
            .put("themeId", themeManager.current().id)
            .put("themes", themeManager.listThemes().let { org.json.JSONArray(it) })

    private fun studioStateJson(): JSONObject {
        val applied = themeManager.current()
        val draft = (themeManager.loadDraft() ?: applied).withBaselineNodes()
        val kind = themeManager.listThemes()
            .firstOrNull { it.optString("id") == applied.id }?.optString("kind") ?: "builtin"
        return JSONObject()
            .put("draft", draft.toEditableJson().put("kind", "draft"))
            .put("applied", applied.toEditableJson().put("kind", kind))
            .put("appliedKind", kind)
            .put("hasDraft", themeManager.hasDraft())
    }

    private fun applyConfig(json: JSONObject) {
        val prefs = getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val role = if (json.has("role")) json.optString("role") else currentRole
        val port = if (json.has("port")) json.optInt("port") else currentPort
        val host = if (json.has("host")) json.optString("host") else currentHost
        val amapPackage = when {
            json.has("amapNavPackage") -> json.optString("amapNavPackage")
            json.has("amapPackage") -> json.optString("amapPackage")
            else -> currentAmapPackage.orEmpty()
        }
        val cruisePackage = if (json.has("amapCruisePackage")) {
            json.optString("amapCruisePackage")
        } else currentCruiseAmapPackage.orEmpty()
        val demo = if (json.has("demo")) json.optBoolean("demo") else currentDemo
        val autoDiscover = if (json.has("autoDiscover")) json.optBoolean("autoDiscover") else currentAutoDiscover
        editor.putString(BridgeConfig.KEY_ROLE, role)
        editor.putString(BridgeConfig.KEY_PORT, port.toString())
        editor.putString(BridgeConfig.KEY_HOST, if (autoDiscover) "" else host)
        editor.putString(BridgeConfig.KEY_AMAP_NAV_PACKAGE, amapPackage)
        editor.putString(BridgeConfig.KEY_AMAP_CRUISE_PACKAGE, cruisePackage)
        editor.putString(BridgeConfig.KEY_AMAP_PACKAGE, amapPackage)
        editor.putBoolean(BridgeConfig.KEY_DEMO, demo)
        editor.putBoolean(BridgeConfig.KEY_AUTO_DISCOVER, autoDiscover)
        // 同步落盘后再重启服务，避免 startService 与新进程读配置发生竞态
        editor.commit()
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
                cruisePackage = cruisePackage.ifEmpty { null },
                autoDiscover = autoDiscover,
            )
        )
    }

    /** 同一车机地址已连接时不重建链路，避免信标刷新造成抖动。 */
    private fun connectDisplay(host: String, port: Int, label: String, httpPort: Int = 0) {
        val key = "$host:$port:$httpPort"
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
        fallbackNavClient?.stop()
        fallbackNavClient = null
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
        cachedThemeSpec = null
        cachedThemeJson = ""
    }

    private fun loadHudHtml(): String {
        cachedHudHtml?.let { return it }
        val html = runCatching {
            assets.open("hud.html").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrElse { "<meta charset=\"utf-8\"><h1>网页资源加载失败</h1>" }
        cachedHudHtml = html
        return html
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
        val builder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            // minSdk 26 起通知渠道为必需；disp5（Android 5 显示端）走旧版构造
            val channel = NotificationChannel(
                CHANNEL_ID, "高德导航 HUD 投屏", NotificationManager.IMPORTANCE_LOW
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
        const val EXTRA_ROLE = "role"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_DEMO = "demo"
        const val EXTRA_AMAP_PACKAGE = "amap_package"
        const val EXTRA_AMAP_CRUISE_PACKAGE = "amap_cruise_package"
        const val EXTRA_AUTO_DISCOVER = "auto_discover"
        const val ROLE_COLLECTOR = "collector"
        const val ROLE_DISPLAY = "display"
        const val ROLE_ALL = "all"
        private const val CHANNEL_ID = "amap_hud_bridge"
        private const val NOTIFY_ID = 1001
        private const val DEMO_INTERVAL_MS = 250L
        @Volatile private var activeService: HudBridgeService? = null

        /** 供设置界面/工作室在修改主题后立即同步所有显示端；先重读持久化主题，避免服务实例缓存旧值。 */
        init {
            com.amaphud.bridge.core.ThemeChangeNotifier.onThemeChanged = { refreshTheme() }
        }

        fun refreshTheme() {
            activeService?.let { svc ->
                svc.themeManager.reload()
                svc.deliverLast()
            }
        }

        fun intent(
            context: Context,
            role: String,
            host: String,
            port: Int,
            demo: Boolean = false,
            amapPackage: String? = null,
            cruisePackage: String? = null,
            autoDiscover: Boolean = true,
        ): Intent = Intent(context, HudBridgeService::class.java)
            .putExtra(EXTRA_ROLE, role)
            .putExtra(EXTRA_HOST, host)
            .putExtra(EXTRA_PORT, port)
            .putExtra(EXTRA_DEMO, demo)
            .putExtra(EXTRA_AMAP_PACKAGE, amapPackage)
            .putExtra(EXTRA_AMAP_CRUISE_PACKAGE, cruisePackage)
            .putExtra(EXTRA_AUTO_DISCOVER, autoDiscover)
    }
}
