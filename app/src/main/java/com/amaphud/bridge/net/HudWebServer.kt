package com.amaphud.bridge.net

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import org.json.JSONObject
import org.wulingcluster.sdk.NavMode
import java.io.BufferedWriter
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore

/**
 * 采集端内置 HTTP + SSE 服务：手机浏览器免装 App，访问 http://车机IP:8890/ 即可看实时 HUD，
 * 还可下发手动覆盖帧、修改采集配置、切换/编辑/V2 导入导出主题。
 * 纯 JDK 实现，仅局域网监听，路径白名单与请求体上限防滥用。
 */
class HudWebServer(
    private val port: Int = DEFAULT_PORT,
    private val htmlProvider: () -> String = { "" },
    private val onStatus: (String) -> Unit = {},
    private val stateProvider: () -> JSONObject = { JSONObject() },
    private val onOverride: (HudFrame?) -> Unit = {},
    private val onConfig: (JSONObject) -> Unit = {},
    private val themeStateProvider: () -> JSONObject = { JSONObject() },
    private val onThemeSettings: (JSONObject) -> Unit = {},
    private val onThemeImport: (ByteArray) -> Unit = {},
    private val themeExportProvider: (String?) -> ByteArray = { ByteArray(0) },
    private val themeEditProvider: (String?) -> JSONObject = { JSONObject() },
    private val onThemeEdit: (JSONObject, Boolean) -> String = { obj, _ -> obj.optString("id") },
    private val onThemeDelete: (String) -> Boolean = { false },
    /** ThemeStudio 草稿与应用隔离接口：草稿保存不改变线上主题，仅 apply 显式生效。 */
    private val studioStateProvider: () -> JSONObject = { JSONObject() },
    private val onStudioDraft: (JSONObject) -> Unit = {},
    private val onStudioApply: (JSONObject) -> String = { "" },
    private val onStudioReset: () -> Unit = {},
) {
    private val sseClients = CopyOnWriteArrayList<SseClient>()
    private val sseLock = Any()
    /** 并发连接上限：SSE 长连接会一直占用许可，超限时直接关闭新连接，避免线程数无限膨胀。 */
    private val connectionSlots = Semaphore(MAX_CONNECTIONS)
    @Volatile private var running = false
    @Volatile private var lastLine: String? = null
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    private class SseClient(
        val socket: Socket,
        val writer: BufferedWriter,
        val queue: LinkedBlockingQueue<String>,
    )

    fun boundPort(): Int = serverSocket?.localPort ?: port

    fun start() {
        if (running) return
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port))
            }
        } catch (e: Exception) {
            onStatus("手机网页服务端口 $port 启动失败：${e.message}")
            return
        }
        running = true
        serverSocket = ss
        onStatus("手机网页 HUD 已开启：http://车机IP:${ss.localPort}/")
        acceptThread = Thread({
            while (running) {
                val socket = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                if (!running) break
                if (!connectionSlots.tryAcquire()) {
                    runCatching { socket.close() }
                    continue
                }
                socket.soTimeout = 5_000
                Thread({
                    try {
                        handle(socket)
                    } finally {
                        connectionSlots.release()
                    }
                }, "amap-hud-web-req").apply { isDaemon = true; start() }
            }
        }, "amap-hud-web-accept").apply { isDaemon = true; start() }
    }

    private fun handle(socket: Socket) {
        try {
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val requestLine = readLimitedLine(input) ?: return
            val parsed = parseRequestLine(requestLine) ?: run {
                respondRaw(output, 400, "Bad Request", "text/plain; charset=utf-8", "Bad Request".toByteArray(StandardCharsets.UTF_8))
                return
            }
            val rawPath = requestLine.trim().split(' ').getOrNull(1).orEmpty()
            val query = rawPath.substringAfter('?', "")
            val headers = HashMap<String, String>(8)
            var headerLines = 0
            while (headerLines < 64) {
                val line = readLimitedLine(input) ?: break
                if (line.isEmpty()) break
                headerLines++
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val (method, path) = parsed
            if (!isAllowedPath(path, method)) {
                val knownPath = path in READ_PATHS || path in WRITE_PATHS
                respondRaw(
                    output,
                    if (knownPath) 405 else 404,
                    if (knownPath) "Method Not Allowed" else "Not Found",
                    "text/plain; charset=utf-8",
                    ByteArray(0),
                )
                return
            }
            when {
                method == "GET" && path in READ_PATHS -> handleGet(socket, output, path, query)
                method == "POST" && path in WRITE_PATHS -> handlePost(input, output, path, headers)
                else -> respondRaw(output, 405, "Method Not Allowed", "text/plain; charset=utf-8", ByteArray(0))
            }
        } catch (_: Exception) {
            Unit
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun handleGet(socket: Socket, output: OutputStream, path: String, query: String) {
        when (path) {
            "/", "/index.html" -> respondText(output, 200, "OK", "text/html; charset=utf-8", htmlProvider())
            "/health" -> respondJson(output, """{"ok":true,"port":${boundPort()},"clients":${sseClients.size}}""")
            "/api/state" -> respondJson(output, stateProvider().toString())
            "/api/theme" -> respondJson(output, themeStateProvider().toString())
            "/api/theme/edit" -> {
                val id = queryParam(query, "id")
                respondJson(output, themeEditProvider(id).toString())
            }
            "/api/studio" -> respondJson(output, studioStateProvider().toString())
            "/api/theme/export" -> {
                val id = queryParam(query, "id")
                val bytes = runCatching { themeExportProvider(id) }.getOrDefault(ByteArray(0))
                if (bytes.isEmpty()) respondJson(output, """{"ok":false,"error":"主题不存在"}""")
                else respondRaw(output, 200, "OK", "application/zip", bytes, "attachment; filename=\"${safeFileName(id ?: "theme")}.wctheme.zip\"")
            }
            "/stream" -> {
                // 原子检查并登记 SSE 配额，避免并发接入同时通过 size 检查导致超额长连接
                val client = synchronized(sseLock) {
                    if (!running || sseClients.size >= MAX_SSE_CLIENTS) null
                    else SseClient(
                        socket,
                        BufferedWriter(OutputStreamWriter(output, StandardCharsets.UTF_8)),
                        LinkedBlockingQueue(4),
                    ).also { sseClients.add(it) }
                }
                if (client == null) {
                    respondRaw(output, 503, "Service Unavailable", "text/plain; charset=utf-8", ByteArray(0))
                    return
                }
                client.writer.write(
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/event-stream; charset=utf-8\r\n" +
                        "Cache-Control: no-cache\r\n" +
                        "Connection: keep-alive\r\n\r\n"
                )
                client.writer.flush()
                socket.soTimeout = 0
                lastLine?.let { client.queue.offer(sseData(it)) }
                onStatus("手机网页已连接（${sseClients.size}/$MAX_SSE_CLIENTS）")
                sseLoop(client)
            }
        }
    }

    private fun handlePost(input: InputStream, output: OutputStream, path: String, headers: Map<String, String>) {
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val limit = if (path in IMPORT_PATHS) MAX_IMPORT_BODY else MAX_BODY
        if (length <= 0 || length > limit) {
            respondRaw(
                output,
                if (length > limit) 413 else 400,
                if (length > limit) "Payload Too Large" else "Bad Request",
                "text/plain; charset=utf-8", ByteArray(0),
            )
            return
        }
        val bodyBytes = readExact(input, length)
        if (bodyBytes == null) {
            respondRaw(output, 400, "Bad Request", "text/plain; charset=utf-8", ByteArray(0))
            return
        }
        val body = String(bodyBytes, StandardCharsets.UTF_8)
        when (path) {
            "/api/frame" -> {
                val frame = normalizeFrameOverride(body)
                if (frame == null) {
                    respondJson(output, """{"ok":false,"error":"帧数据无效"}""")
                    return
                }
                onOverride(frame)
                onStatus("手机网页已下发手动覆盖帧，全部显示端同步")
                respondJson(output, """{"ok":true,"override":true}""")
            }
            "/api/restore" -> {
                onOverride(null)
                onStatus("手机网页已恢复高德实时数据")
                respondJson(output, """{"ok":true,"override":false}""")
            }
            "/api/config" -> {
                val obj = runCatching { JSONObject(body) }.getOrNull()
                if (obj == null) {
                    respondJson(output, """{"ok":false,"error":"配置 JSON 无效"}""")
                    return
                }
                val applied = sanitizeConfig(obj)
                if (applied.isEmpty()) {
                    respondJson(output, """{"ok":false,"error":"没有可更改的配置项"}""")
                    return
                }
                onConfig(obj)
                onStatus("手机网页已修改配置：${applied.joinToString("、")}，服务重启生效")
                respondJson(output, """{"ok":true,"applied":${org.json.JSONArray(applied)}}""")
            }
            "/api/theme" -> {
                val obj = sanitizeThemeSettings(body)
                if (obj == null || obj.length() == 0) {
                    respondJson(output, """{"ok":false,"error":"主题设置无效"}""")
                    return
                }
                onThemeSettings(obj)
                onStatus("手机网页已切换主题/显示设置，全部显示端同步")
                respondJson(output, """{"ok":true,"applied":${org.json.JSONArray(obj.keys().asSequence().toList())}}""")
            }
            "/api/theme/import" -> {
                runCatching { onThemeImport(bodyBytes) }.fold(
                    onSuccess = {
                        onStatus("已导入 V2 主题包并立即生效")
                        respondJson(output, """{"ok":true,"bytes":${bodyBytes.size}}""")
                    },
                    onFailure = { respondJson(output, """{"ok":false,"error":"主题包无效：${it.message?.take(80)}"}""") },
                )
            }
            "/api/theme/edit" -> {
                if (bodyBytes.size > MAX_STUDIO_BYTES) {
                    respondRaw(output, 413, "Payload Too Large", "text/plain; charset=utf-8", ByteArray(0))
                    return
                }
                val obj = runCatching { JSONObject(body) }.getOrNull()
                if (obj == null || !obj.has("id")) {
                    respondJson(output, """{"ok":false,"error":"主题编辑内容无效"}""")
                    return
                }
                val asNew = obj.optBoolean("asNew", false)
                obj.remove("asNew")
                obj.remove("kind")
                runCatching { onThemeEdit(obj, asNew) }.fold(
                    onSuccess = {
                        onStatus(if (asNew) "已另存自定义主题并生效" else "已保存主题编辑并生效")
                        respondJson(output, """{"ok":true,"id":${JSONObject.quote(it)}}""")
                    },
                    onFailure = { respondJson(output, """{"ok":false,"error":"保存失败：${it.message?.take(80)}"}""") },
                )
            }
            "/api/theme/delete" -> {
                val obj = runCatching { JSONObject(body) }.getOrNull()
                val id = obj?.optString("themeId", "")?.trim().orEmpty()
                val deleted = if (id.isEmpty()) false else runCatching { onThemeDelete(id) }.getOrDefault(false)
                if (deleted) {
                    onStatus("已删除自定义主题：$id")
                    respondJson(output, """{"ok":true}""")
                } else {
                    respondJson(output, """{"ok":false,"error":"主题不存在或不可删除"}""")
                }
            }
            "/api/studio/draft" -> {
                if (bodyBytes.size > MAX_STUDIO_BYTES) {
                    respondRaw(output, 413, "Payload Too Large", "text/plain; charset=utf-8", ByteArray(0))
                    return
                }
                val obj = runCatching { JSONObject(body) }.getOrNull()
                if (obj == null || !obj.has("id")) {
                    respondJson(output, """{"ok":false,"error":"草稿内容无效"}""")
                    return
                }
                runCatching { onStudioDraft(obj) }.fold(
                    onSuccess = { respondJson(output, """{"ok":true,"applied":false}""") },
                    onFailure = { respondJson(output, """{"ok":false,"error":"${it.message?.take(80)}"}""") },
                )
            }
            "/api/studio/apply" -> {
                if (bodyBytes.size > MAX_STUDIO_BYTES) {
                    respondRaw(output, 413, "Payload Too Large", "text/plain; charset=utf-8", ByteArray(0))
                    return
                }
                val obj = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
                runCatching { onStudioApply(obj) }.fold(
                    onSuccess = { respondJson(output, """{"ok":true,"id":${JSONObject.quote(it)},"applied":true}""") },
                    onFailure = { respondJson(output, """{"ok":false,"error":"应用失败：${it.message?.take(80)}"}""") },
                )
            }
            "/api/studio/reset" -> {
                onStudioReset()
                respondJson(output, """{"ok":true}""")
            }
        }
    }

    private fun sseLoop(client: SseClient) {
        try {
            while (running) {
                val payload = client.queue.poll(HEARTBEAT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                synchronized(client.writer) {
                    if (payload != null) client.writer.write(payload)
                    else client.writer.write(": ping\n\n")
                    client.writer.flush()
                }
            }
        } catch (_: Exception) {
            Unit
        } finally {
            val removed = sseClients.remove(client)
            runCatching { client.socket.close() }
            if (removed && running) onStatus("手机网页已断开（剩余 ${sseClients.size}）")
        }
    }

    /** 与 TCP 链路同源推帧；编码与去重由 publishLine 统一完成。 */
    fun publish(frame: HudFrame) = publishLine(NavSnapshotCodec.encode(frame))

    /** 推送已编码的帧行：内容相同的帧不重复推给 SSE；慢客户端队列满时丢弃最旧帧。 */
    fun publishLine(line: String) {
        if (line == lastLine) return
        lastLine = line
        if (sseClients.isEmpty()) return
        val payload = sseData(line)
        for (c in sseClients) {
            if (!c.queue.offer(payload)) {
                c.queue.poll()
                c.queue.offer(payload)
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        for (c in sseClients) runCatching { c.socket.close() }
        sseClients.clear()
        runCatching { acceptThread?.interrupt() }
        acceptThread = null
    }

    companion object {
        const val DEFAULT_PORT = 8890
        private const val MAX_SSE_CLIENTS = 4
        private const val MAX_CONNECTIONS = 24
        private const val HEARTBEAT_MS = 1_000L
        private const val MAX_HEADER_LINE = 8 * 1024
        private const val MAX_BODY = 8 * 1024
        private const val MAX_IMPORT_BODY = 2 * 1024 * 1024
        private const val MAX_STUDIO_BYTES = 48 * 1024

        private val READ_PATHS = setOf(
            "/", "/index.html", "/stream", "/health", "/api/state",
            "/api/theme", "/api/theme/edit", "/api/theme/export", "/api/studio",
        )
        private val WRITE_PATHS = setOf(
            "/api/frame", "/api/restore", "/api/config",
            "/api/theme", "/api/theme/import", "/api/theme/edit", "/api/theme/delete",
            "/api/studio/draft", "/api/studio/apply", "/api/studio/reset",
        )
        private val IMPORT_PATHS = setOf("/api/theme/import", "/api/theme/edit")

        fun parseRequestLine(line: String): Pair<String, String>? {
            val parts = line.trim().split(' ')
            if (parts.size != 3) return null
            val method = parts[0].uppercase()
            val rawPath = parts[1]
            if (!rawPath.startsWith("/")) return null
            val path = rawPath.substringBefore('?')
            return method to path
        }

        fun isAllowedPath(path: String, method: String = "GET"): Boolean =
            (method == "GET" && path in READ_PATHS) || (method == "POST" && path in WRITE_PATHS)

        /** 读取并 URL 解码查询参数；缺失或编码非法时返回 null。 */
        fun queryParam(query: String, key: String): String? =
            query.split('&').firstOrNull { it == key || it.startsWith("$key=") }
                ?.substringAfter('=', "")
                ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }

        fun sseData(json: String): String = "data: $json\n\n"

        /** 手机网页下发的帧字段白名单与范围钳制，避免非法值破坏车机 HUD。 */
        fun normalizeFrameOverride(json: String): HudFrame? {
            if (json.isBlank() || json.length > MAX_IMPORT_BODY) return null
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val decoded = NavSnapshotCodec.decode(json) ?: return null
            val mode = if (obj.has("mode")) decoded.mode else NavMode.NAVIGATING
            val lanes = decoded.laneIcons.take(5)
            val advised = decoded.laneAdvised.take(5)
            return decoded.copy(
                type = HudFrame.TYPE_NAV,
                mode = mode,
                road = decoded.road.take(32),
                nextRoad = decoded.nextRoad.take(32),
                etaText = decoded.etaText.take(24),
                turnIcon = decoded.turnIcon.coerceIn(0, 100),
                roundAboutNum = decoded.roundAboutNum.coerceIn(0, 8),
                segRemainDis = decoded.segRemainDis.coerceIn(0, 999_999),
                routeRemainDis = decoded.routeRemainDis.coerceIn(0, 9_999_999),
                limitedSpeed = decoded.limitedSpeed.coerceIn(0, 300),
                lightStatus = decoded.lightStatus.coerceIn(0, 3),
                lightCountdownSec = decoded.lightCountdownSec.coerceIn(0, 999),
                cameraType = decoded.cameraType.coerceIn(0, 100),
                cameraDistanceMeters = decoded.cameraDistanceMeters.coerceIn(0, 999_999),
                safetyType = decoded.safetyType.coerceIn(0, 100),
                safetyDistanceMeters = decoded.safetyDistanceMeters.coerceIn(0, 999_999),
                laneIcons = lanes.map { it.coerceIn(0, 89) },
                laneAdvised = advised,
                speedKmh = decoded.speedKmh.coerceIn(0, 300),
                connectionState = "网页手动覆盖",
                lastError = "",
                ts = System.currentTimeMillis(),
                themeSpec = decoded.themeSpec.take(6_000),
                dayNight = decoded.dayNight,
                tmcSegments = decoded.tmcSegments.take(64),
                tmcTraveledPercent = decoded.tmcTraveledPercent,
                lightDirs = decoded.lightDirs.take(8),
                lightItems = decoded.lightItems.take(8),
                exitName = decoded.exitName.take(32),
                exitDirection = decoded.exitDirection.take(24),
                exitDistanceMeters = decoded.exitDistanceMeters.coerceIn(0, 999_999),
                lat = decoded.lat,
                lon = decoded.lon,
                bearingDeg = decoded.bearingDeg,
                turnProgressPercent = decoded.turnProgressPercent,
            )
        }

        /** 采集端配置字段白名单；返回实际生效的中文名称列表。 */
        private val CONFIG_KEYS = setOf(
            "role", "port", "host", "amapPackage", "amapNavPackage", "amapCruisePackage",
            "demo", "autoDiscover", "autoStart",
        )

        fun sanitizeConfig(obj: JSONObject): List<String> {
            val labels = ArrayList<String>()
            val keys = obj.keys().asSequence().toList()
            for (key in keys) if (key !in CONFIG_KEYS) obj.remove(key)
            if (obj.has("role")) {
                val role = obj.optString("role")
                if (role in setOf("collector", "display", "all")) labels.add("角色")
                else obj.remove("role")
            }
            if (obj.has("port")) {
                val port = obj.optInt("port", -1)
                if (port in 1..65535) labels.add("TCP 端口")
                else obj.remove("port")
            }
            if (obj.has("host")) {
                obj.put("host", obj.optString("host").trim().take(64))
                labels.add("车机地址")
            }
            for ((key, label) in listOf(
                "amapPackage" to "指定高德包名",
                "amapNavPackage" to "导航来源",
                "amapCruisePackage" to "巡航来源",
            )) {
                if (!obj.has(key)) continue
                val pkg = obj.optString(key).trim().take(128)
                if (pkg.isEmpty() || pkg.matches(PKG_REGEX)) {
                    obj.put(key, pkg)
                    labels.add(label)
                } else obj.remove(key)
            }
            for (key in listOf("demo", "autoDiscover", "autoStart")) {
                if (obj.has(key)) {
                    val v = obj.optBoolean(key)
                    obj.put(key, v)
                    labels.add(
                        when (key) {
                            "demo" -> "演示数据"
                            "autoDiscover" -> "局域网自动发现"
                            "autoStart" -> "自动运行"
                            else -> key
                        }
                    )
                }
            }
            return labels
        }

        /** /api/theme 设置白名单；非法值剔除，不重启采集服务。 */
        private val THEME_KEYS = setOf(
            "themeId", "name", "layout", "scale", "mirror", "rotation180", "brightness",
            "showTmc", "showExit", "dayNight", "accentIndex",
        )

        fun sanitizeThemeSettings(json: String): JSONObject? {
            if (json.isBlank() || json.length > MAX_BODY) return null
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
            for (key in obj.keys().asSequence().toList()) if (key !in THEME_KEYS) obj.remove(key)
            if (obj.has("themeId")) {
                val id = obj.optString("themeId").trim().take(128)
                if (id.isEmpty() || !SAFE_ID.matches(id)) obj.remove("themeId")
                else obj.put("themeId", id)
            }
            if (obj.has("name")) obj.put("name", obj.optString("name").take(48))
            if (obj.has("layout") && obj.optString("layout").uppercase() !in setOf("BAND", "FULL", "MINIMAL", "PILL")) obj.remove("layout")
            if (obj.has("dayNight") && obj.optString("dayNight").uppercase() !in setOf("AUTO", "DAY", "NIGHT")) obj.remove("dayNight")
            if (obj.has("scale")) {
                val s = obj.optDouble("scale", Double.NaN)
                if (s.isFinite() && s in 0.5..2.0) obj.put("scale", s) else obj.remove("scale")
            }
            if (obj.has("brightness")) {
                val b = obj.optInt("brightness", -1)
                if (b in 20..100) obj.put("brightness", b) else obj.remove("brightness")
            }
            if (obj.has("accentIndex")) {
                val a = obj.optInt("accentIndex", -1)
                if (a in -1..12) obj.put("accentIndex", a) else obj.remove("accentIndex")
            }
            for (key in listOf("mirror", "rotation180", "showTmc", "showExit")) {
                if (obj.has(key)) obj.put(key, obj.optBoolean(key))
            }
            return obj
        }

        private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,128}$")
        private val UNSAFE_FILENAME = Regex("[^A-Za-z0-9_-]")
        private val PKG_REGEX = Regex("[A-Za-z0-9_.]+")

        private fun safeFileName(raw: String): String =
            raw.replace(UNSAFE_FILENAME, "_").take(64).ifEmpty { "theme" }

        private fun readLimitedLine(input: InputStream): String? {
            val sb = StringBuilder()
            var ch: Int
            while (input.read().also { ch = it } != -1) {
                if (ch == '\n'.code) break
                if (ch != '\r'.code) sb.append(ch.toChar())
                if (sb.length > MAX_HEADER_LINE) return null
            }
            if (ch == -1 && sb.isEmpty()) return null
            return sb.toString()
        }

        private fun readExact(input: InputStream, length: Int): ByteArray? {
            val out = ByteArray(length)
            var off = 0
            while (off < length) {
                val n = input.read(out, off, length - off)
                if (n <= 0) return null
                off += n
            }
            return out
        }

        private fun respondJson(output: OutputStream, body: String) =
            respondRaw(output, 200, "OK", "application/json; charset=utf-8", body.toByteArray(StandardCharsets.UTF_8))

        private fun respondText(output: OutputStream, code: Int, reason: String, contentType: String, body: String) =
            respondRaw(output, code, reason, contentType, body.toByteArray(StandardCharsets.UTF_8))

        private fun respondRaw(
            output: OutputStream,
            code: Int,
            reason: String,
            contentType: String,
            body: ByteArray,
            contentDisposition: String = "",
        ) {
            val header = StringBuilder()
                .append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                .append("Content-Type: ").append(contentType).append("\r\n")
                .append("Content-Length: ").append(body.size).append("\r\n")
                .append("X-Content-Type-Options: nosniff\r\n")
                .append("Cache-Control: no-store\r\n")
            if (contentDisposition.isNotEmpty()) header.append("Content-Disposition: ").append(contentDisposition).append("\r\n")
            header.append("Connection: close\r\n\r\n")
            output.write(header.toString().toByteArray(StandardCharsets.UTF_8))
            if (body.isNotEmpty()) output.write(body)
            output.flush()
        }
    }
}
