package com.amaphud.bridge.net

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import org.json.JSONObject
import org.wulingcluster.sdk.NavMode
import java.io.BufferedWriter
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

/**
 * 采集端内置 HTTP + SSE 服务：手机浏览器免装 App，访问 http://车机IP:8890/ 即可看实时 HUD，
 * 还可通过网页下发手动覆盖帧或修改采集端配置。
 * GET / 返回 assets 中的单文件网页；GET /stream 以 text/event-stream 推送 HudFrame JSON；
 * POST /api/frame 覆盖显示数据、POST /api/restore 恢复高德实时数据、POST /api/config 修改配置。
 * 纯 JDK 实现，仅局域网监听，路径白名单与请求体上限防滥用。
 */
class HudWebServer(
    private val port: Int = DEFAULT_PORT,
    private val htmlProvider: () -> String = { "" },
    private val onStatus: (String) -> Unit = {},
    private val stateProvider: () -> JSONObject = { JSONObject() },
    private val onOverride: (HudFrame?) -> Unit = {},
    private val onConfig: (JSONObject) -> Unit = {},
) {
    private val sseClients = CopyOnWriteArrayList<SseClient>()
    @Volatile private var running = false
    @Volatile private var lastFrame: HudFrame? = null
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
                socket.soTimeout = 5_000
                Thread({ handle(socket) }, "amap-hud-web-req").apply { isDaemon = true; start() }
            }
        }, "amap-hud-web-accept").apply { isDaemon = true; start() }
    }

    private fun handle(socket: Socket) {
        try {
            val input = socket.getInputStream()
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
            val requestLine = readLimitedLine(input) ?: return
            val parsed = parseRequestLine(requestLine) ?: run {
                writeStatus(writer, 400, "Bad Request", "")
                return
            }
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
                writeStatus(writer, if (knownPath) 405 else 404, if (knownPath) "Method Not Allowed" else "Not Found", "")
                return
            }
            when {
                method == "GET" && path in READ_PATHS -> handleGet(socket, writer, path)
                method == "POST" && path in WRITE_PATHS -> handlePost(input, writer, path, headers)
                else -> writeStatus(writer, 405, "Method Not Allowed", "")
            }
        } catch (_: Exception) {
            Unit
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun handleGet(socket: Socket, writer: BufferedWriter, path: String) {
        when (path) {
            "/", "/index.html" -> {
                val html = htmlProvider()
                respond(writer, 200, "OK", "text/html; charset=utf-8", html, "no-store")
            }
            "/health" -> {
                val body = """{"ok":true,"port":${boundPort()},"clients":${sseClients.size}}"""
                respondJson(writer, body)
            }
            "/api/state" -> respondJson(writer, stateProvider().toString())
            "/stream" -> {
                if (sseClients.size >= MAX_SSE_CLIENTS) {
                    writeStatus(writer, 503, "Service Unavailable", "")
                    return
                }
                writer.write(
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/event-stream; charset=utf-8\r\n" +
                        "Cache-Control: no-cache\r\n" +
                        "Connection: keep-alive\r\n\r\n"
                )
                writer.flush()
                socket.soTimeout = 0
                val client = SseClient(socket, writer, LinkedBlockingQueue(4))
                sseClients.add(client)
                lastFrame?.let { client.queue.offer(sseData(NavSnapshotCodec.encode(it))) }
                onStatus("手机网页已连接（${sseClients.size}/$MAX_SSE_CLIENTS）")
                sseLoop(client)
            }
        }
    }

    private fun handlePost(input: InputStream, writer: BufferedWriter, path: String, headers: Map<String, String>) {
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length <= 0 || length > MAX_BODY) {
            writeStatus(writer, if (length > MAX_BODY) 413 else 400, if (length > MAX_BODY) "Payload Too Large" else "Bad Request", "")
            return
        }
        val bodyBytes = readExact(input, length)
        if (bodyBytes == null) {
            writeStatus(writer, 400, "Bad Request", "")
            return
        }
        val body = String(bodyBytes, StandardCharsets.UTF_8)
        when (path) {
            "/api/frame" -> {
                val frame = normalizeFrameOverride(body)
                if (frame == null) {
                    respondJson(writer, """{"ok":false,"error":"帧数据无效"}""")
                    return
                }
                onOverride(frame)
                onStatus("手机网页已下发手动覆盖帧，全部显示端同步")
                respondJson(writer, """{"ok":true,"override":true}""")
            }
            "/api/restore" -> {
                onOverride(null)
                onStatus("手机网页已恢复高德实时数据")
                respondJson(writer, """{"ok":true,"override":false}""")
            }
            "/api/config" -> {
                val obj = runCatching { JSONObject(body) }.getOrNull()
                if (obj == null) {
                    respondJson(writer, """{"ok":false,"error":"配置 JSON 无效"}""")
                    return
                }
                val applied = sanitizeConfig(obj)
                if (applied.isEmpty()) {
                    respondJson(writer, """{"ok":false,"error":"没有可更改的配置项"}""")
                    return
                }
                onConfig(obj)
                onStatus("手机网页已修改配置：${applied.joinToString("、")}，服务重启生效")
                respondJson(writer, """{"ok":true,"applied":${org.json.JSONArray(applied)}}""")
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

    /** 与 TCP 链路同源推帧；慢客户端队列满时丢弃最旧帧，不阻塞导航采集。 */
    fun publish(frame: HudFrame) {
        lastFrame = frame
        if (sseClients.isEmpty()) return
        val line = sseData(NavSnapshotCodec.encode(frame))
        for (c in sseClients) {
            if (c.queue.offer(line).not()) {
                c.queue.poll()
                c.queue.offer(line)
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
        private const val HEARTBEAT_MS = 1_000L
        private const val MAX_HEADER_LINE = 8 * 1024
        private const val MAX_BODY = 8 * 1024

        private val READ_PATHS = setOf("/", "/index.html", "/stream", "/health", "/api/state")
        private val WRITE_PATHS = setOf("/api/frame", "/api/restore", "/api/config")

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

        fun sseData(json: String): String = "data: $json\n\n"

        /** 手机网页下发的帧字段白名单与范围钳制，避免非法值破坏车机 HUD。 */
        fun normalizeFrameOverride(json: String): HudFrame? {
            if (json.isBlank() || json.length > MAX_BODY) return null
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
            )
        }

        /** 采集端配置字段白名单；返回实际生效的中文名称列表。 */
        private val CONFIG_KEYS = setOf("role", "port", "host", "amapPackage", "demo", "autoDiscover", "autoStart")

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
            if (obj.has("amapPackage")) {
                val pkg = obj.optString("amapPackage").trim().take(128)
                if (pkg.isEmpty() || pkg.matches(Regex("[A-Za-z0-9_.]+"))) {
                    obj.put("amapPackage", pkg)
                    labels.add("指定高德包名")
                } else obj.remove("amapPackage")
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

        private fun respondJson(writer: BufferedWriter, body: String) =
            respond(writer, 200, "OK", "application/json; charset=utf-8", body, "no-store")

        private fun respond(
            writer: BufferedWriter,
            code: Int,
            reason: String,
            contentType: String,
            body: String,
            cacheControl: String,
        ) {
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            writer.write(
                "HTTP/1.1 $code $reason\r\n" +
                    "Content-Type: $contentType\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Cache-Control: $cacheControl\r\n" +
                    "Connection: close\r\n\r\n$body"
            )
            writer.flush()
        }

        private fun writeStatus(writer: BufferedWriter, code: Int, reason: String, body: String) {
            respond(writer, code, reason, "text/plain; charset=utf-8", body.ifEmpty { reason }, "no-store")
        }
    }
}
