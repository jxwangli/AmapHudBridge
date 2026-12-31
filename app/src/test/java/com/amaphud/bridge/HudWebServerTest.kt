package com.amaphud.bridge

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.net.HudWebServer
import com.amaphud.bridge.theme.ThemePackCodec
import com.amaphud.bridge.theme.ThemeSpec
import com.amaphud.bridge.theme.toEditableJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class HudWebServerTest {

    @Test
    fun 请求行解析支持带查询参数并拒绝非法格式() {
        assertEquals("GET" to "/", HudWebServer.parseRequestLine("GET / HTTP/1.1"))
        assertEquals("GET" to "/stream", HudWebServer.parseRequestLine("get /stream?ts=1 HTTP/1.1"))
        assertNull(HudWebServer.parseRequestLine("GET"))
        assertNull(HudWebServer.parseRequestLine("GET relative HTTP/1.1"))
    }

    @Test
    fun 查询参数读取支持URL解码与空值() {
        assertEquals("amber_classic", HudWebServer.queryParam("id=amber_classic", "id"))
        assertEquals("a b", HudWebServer.queryParam("x=1&id=a%20b", "id"))
        assertEquals("", HudWebServer.queryParam("id=", "id"))
        assertNull(HudWebServer.queryParam("x=1", "id"))
        assertNull(HudWebServer.queryParam("id=%E0%A4%A", "id"))
    }

    @Test
    fun 路径白名单按方法区分读写接口并拒绝目录穿越() {
        assertTrue(HudWebServer.isAllowedPath("/", "GET"))
        assertTrue(HudWebServer.isAllowedPath("/index.html", "GET"))
        assertTrue(HudWebServer.isAllowedPath("/stream", "GET"))
        assertTrue(HudWebServer.isAllowedPath("/health", "GET"))
        assertTrue(HudWebServer.isAllowedPath("/api/state", "GET"))
        assertTrue(HudWebServer.isAllowedPath("/api/frame", "POST"))
        assertTrue(HudWebServer.isAllowedPath("/api/restore", "POST"))
        assertTrue(HudWebServer.isAllowedPath("/api/config", "POST"))
        assertFalse(HudWebServer.isAllowedPath("/api/frame", "GET"))
        assertFalse(HudWebServer.isAllowedPath("/", "POST"))
        assertFalse(HudWebServer.isAllowedPath("/../secret", "GET"))
        assertFalse(HudWebServer.isAllowedPath("/assets/hud.html", "GET"))
        assertFalse(HudWebServer.isAllowedPath("/api/../../etc", "POST"))
    }

    @Test
    fun sse数据行符合浏览器事件流格式() {
        assertEquals("data: {\"speedKmh\":48}\n\n", HudWebServer.sseData("{\"speedKmh\":48}"))
    }

    @Test
    fun 手动覆盖帧钳制非法数值并截断字符串() {
        val frame = HudWebServer.normalizeFrameOverride(
            """{"speedKmh":9999,"limitedSpeed":-5,"lightStatus":9,"lightCountdownSec":5000,"road":"这是一条非常非常长的道路名称专门用于测试三十二字截断长度上限是否生效以及不破坏中文显示","nextRoad":"金湖路","laneIcons":[999,2]}"""
        )
        assertTrue(frame != null)
        assertEquals(300, frame!!.speedKmh)
        assertEquals(0, frame.limitedSpeed)
        assertEquals(3, frame.lightStatus)
        assertEquals(999, frame.lightCountdownSec)
        assertEquals(32, frame.road.length)
        assertEquals("金湖路", frame.nextRoad)
        assertEquals(listOf(89, 2), frame.laneIcons)
        assertEquals("网页手动覆盖", frame.connectionState)
        assertNull(HudWebServer.normalizeFrameOverride("not-json"))
    }

    @Test
    fun 配置白名单保留合法字段并剔除非法项() {
        val obj = JSONObject(
            """{"role":"collector","port":8899,"amapPackage":"com.autonavi.amapauto","demo":true,"autoStart":false,"evil":1,"portBad":0}"""
        )
        val labels = HudWebServer.sanitizeConfig(obj)
        assertEquals(listOf("角色", "TCP 端口", "指定高德包名", "演示数据", "自动运行"), labels)
        assertEquals("collector", obj.getString("role"))
        assertEquals(8899, obj.getInt("port"))
        assertFalse(obj.has("evil"))

        val bad = JSONObject("""{"role":"hacker","port":99999,"amapPackage":"bad;rm -rf /"}""")
        assertTrue(HudWebServer.sanitizeConfig(bad).isEmpty())

        val sources = JSONObject(
            """{"amapNavPackage":"com.autonavi.amapauto","amapCruisePackage":"com.autonavi.minimap","evil":1}"""
        )
        assertEquals(listOf("导航来源", "巡航来源"), HudWebServer.sanitizeConfig(sources))
        assertEquals("com.autonavi.amapauto", sources.getString("amapNavPackage"))
        assertEquals("com.autonavi.minimap", sources.getString("amapCruisePackage"))
        assertFalse(sources.has("evil"))
    }

    @Test
    fun 本地环回可返回网页与状态并推送实时帧() {
        val html = "<meta charset=\"utf-8\"><h1>手机网页HUD</h1>"
        val server = HudWebServer(port = 0, htmlProvider = { html })
        server.start()
        try {
            val port = server.boundPort()
            assertTrue(port > 0)
            val health = httpGet(port, "/health")
            assertTrue(health.startsWith("HTTP/1.1 200 OK"))
            assertTrue(health.contains("\"ok\":true"))
            assertTrue(health.contains("X-Content-Type-Options: nosniff"))

            val index = httpGet(port, "/")
            assertTrue(index.startsWith("HTTP/1.1 200 OK"))
            assertTrue(index.contains("手机网页HUD"))

            val denied = httpGet(port, "/../secret")
            assertTrue(denied.startsWith("HTTP/1.1 404 Not Found"))

            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 3_000
                s.getOutputStream().write("GET /stream HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                s.getOutputStream().flush()
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                var status = ""
                while (true) {
                    val line = reader.readLine() ?: break
                    status += line + "\n"
                    if (line.isEmpty()) break
                }
                assertTrue(status.contains("text/event-stream"))
                server.publish(HudFrame(type = HudFrame.TYPE_NAV, speedKmh = 66, limitedSpeed = 80))
                var payload = ""
                for (i in 0 until 10) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("data: ")) {
                        payload = line.removePrefix("data: ")
                        break
                    }
                }
                assertTrue(payload.contains("\"speedKmh\":66"))
                assertTrue(payload.contains("\"limitedSpeed\":80"))

                // 相同帧重复发布不应再推送 SSE 数据行，跳过上一事件的空行后应为心跳
                server.publish(HudFrame(type = HudFrame.TYPE_NAV, speedKmh = 66, limitedSpeed = 80))
                var next = reader.readLine()
                while (next != null && next.isEmpty()) next = reader.readLine()
                assertEquals(": ping", next)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun 本地环回支持网页下发覆盖恢复与配置修改() {
        val overrides = CopyOnWriteArrayList<HudFrame?>()
        val configs = CopyOnWriteArrayList<JSONObject>()
        var overridden = false
        val server = HudWebServer(
            port = 0,
            htmlProvider = { "" },
            stateProvider = { JSONObject().put("override", overridden).put("port", 8899) },
            onOverride = { frame -> overridden = frame != null; overrides.add(frame) },
            onConfig = { obj -> configs.add(obj) },
        )
        server.start()
        try {
            val port = server.boundPort()
            val state = httpGet(port, "/api/state")
            assertTrue(state.contains("\"override\":false"))

            val frameRes = httpPost(port, "/api/frame", """{"speedKmh":88,"limitedSpeed":60,"lightStatus":1,"lightCountdownSec":9}""")
            assertTrue(frameRes.contains("\"ok\":true"))
            assertTrue(frameRes.contains("\"override\":true"))
            assertEquals(1, overrides.size)
            assertEquals(88, overrides[0]!!.speedKmh)
            assertTrue(httpGet(port, "/api/state").contains("\"override\":true"))

            val restoreRes = httpPost(port, "/api/restore", "{}")
            assertTrue(restoreRes.contains("\"override\":false"))
            assertEquals(2, overrides.size)
            assertNull(overrides[1])
            assertTrue(httpGet(port, "/api/state").contains("\"override\":false"))

            val cfgRes = httpPost(port, "/api/config", """{"role":"all","port":8901,"demo":true}""")
            assertTrue(cfgRes.contains("\"ok\":true"))
            assertEquals(1, configs.size)
            assertEquals("all", configs[0].getString("role"))
            assertEquals(8901, configs[0].getInt("port"))

            val tooLarge = httpPost(port, "/api/frame", "x".repeat(9 * 1024))
            assertTrue(tooLarge.startsWith("HTTP/1.1 413 Payload Too Large"))
            val wrongMethod = httpGet(port, "/api/frame")
            assertTrue(wrongMethod.startsWith("HTTP/1.1 405 Method Not Allowed"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun 主题设置白名单保留跟随主题强调色并剔除非法键() {
        val obj = JSONObject(
            """{"themeId":"amber_classic","layout":"pill","dayNight":"night","accentIndex":-1,"scale":1.4,"brightness":55,"compact":true,"evil":"x"}"""
        )
        val cleaned = HudWebServer.sanitizeThemeSettings(obj.toString())!!
        assertEquals("pill", cleaned.getString("layout"))
        assertFalse(cleaned.has("compact"))
        assertEquals("night", cleaned.getString("dayNight"))
        assertEquals(-1, cleaned.getInt("accentIndex"))
        assertEquals(1.4, cleaned.getDouble("scale"), 0.001)
        assertFalse(cleaned.has("evil"))

        val bad = JSONObject("""{"layout":"unknown","dayNight":"FOG","scale":9,"brightness":1,"accentIndex":99}""")
        val badCleaned = HudWebServer.sanitizeThemeSettings(bad.toString())!!
        assertFalse(badCleaned.has("layout"))
        assertFalse(badCleaned.has("dayNight"))
        assertFalse(badCleaned.has("scale"))
        assertFalse(badCleaned.has("brightness"))
        assertFalse(badCleaned.has("accentIndex"))
        val traversal = HudWebServer.sanitizeThemeSettings("""{"themeId":"../draft","layout":"band"}""")!!
        assertFalse(traversal.has("themeId"))
        assertEquals("band", traversal.getString("layout"))
        assertNull(HudWebServer.sanitizeThemeSettings("not-json"))
    }

    @Test
    fun 本地环回支持主题导入导出() {
        val settings = CopyOnWriteArrayList<JSONObject>()
        val imports = CopyOnWriteArrayList<ByteArray>()
        var exported: ByteArray = ByteArray(0)
        val server = HudWebServer(
            port = 0,
            onThemeSettings = { settings.add(it) },
            onThemeImport = { imports.add(it) },
            themeStateProvider = { JSONObject().put("theme", """{"id":"web_import"}""").put("accents", listOf("跟随主题配色")) },
            themeExportProvider = { exported },
        )
        server.start()
        try {
            val port = server.boundPort()
            val setRes = httpPost(port, "/api/theme", """{"themeId":"amber_classic","layout":"FULL","accentIndex":-1}""")
            assertTrue(setRes.contains("\"ok\":true"))
            assertEquals("FULL", settings[0].getString("layout"))

            val zip = ThemePackCodec.exportZip(ThemeSpec(id = "web_import", name = "网页导入主题"))
            val importRes = httpPostBytes(port, "/api/theme/import", zip, "application/zip")
            assertTrue(importRes.contains("\"ok\":true"))
            assertEquals("web_import", ThemePackCodec.parse(imports[0]).spec.id)

            exported = zip
            val download = httpGetBytes(port, "/api/theme/export?id=web_import")
            assertTrue(download.startsWith("HTTP/1.1 200 OK"))
            assertTrue(download.contains("application/zip"))
            assertEquals("web_import", ThemePackCodec.parse(afterHeaders(download)).spec.id)

            assertTrue(httpGet(port, "/api/theme").contains("\"accents\""))
        } finally {
            server.stop()
        }
    }

    @Test
    fun 本地环回支持主题编辑保存与删除() {
        var edited: JSONObject? = null
        var asNew = false
        var deletedId = ""
        val editable = ThemeSpec(id = "my_edit", name = "编辑主题").toEditableJson().put("kind", "custom")
        val server = HudWebServer(
            port = 0,
            themeEditProvider = { editable },
            onThemeEdit = { obj, new -> edited = obj; asNew = new; obj.optString("id") },
            onThemeDelete = { id -> deletedId = id; true },
        )
        server.start()
        try {
            val port = server.boundPort()
            assertTrue(httpGet(port, "/api/theme/edit?id=my_edit").contains("nightPalette"))
            val payload = editable.put("name", "新名字").put("asNew", true).toString()
            assertTrue(httpPost(port, "/api/theme/edit", payload).contains("\"ok\":true"))
            assertEquals("新名字", edited!!.getString("name"))
            assertTrue(asNew)
            assertFalse(edited!!.has("asNew"))
            assertFalse(edited!!.has("kind"))
            assertTrue(httpPost(port, "/api/theme/delete", """{"themeId":"my_edit"}""").contains("\"ok\":true"))
            assertEquals("my_edit", deletedId)
        } finally {
            server.stop()
        }
    }

    @Test
    fun 本地环回支持工作室草稿与应用分离() {
        val applied = ThemeSpec(id = "live_theme", name = "线上主题")
        var savedDraft: JSONObject? = null
        var appliedTheme: JSONObject? = null
        var resetCalled = false
        val server = HudWebServer(
            port = 0,
            studioStateProvider = {
                JSONObject().put("draft", savedDraft ?: applied.toEditableJson())
                    .put("applied", applied.toEditableJson().put("kind", "builtin"))
                    .put("appliedKind", "builtin")
                    .put("hasDraft", savedDraft != null)
            },
            onStudioDraft = { obj -> savedDraft = obj },
            onStudioApply = { obj -> appliedTheme = obj.optJSONObject("theme"); "studio_applied" },
            onStudioReset = { savedDraft = null; resetCalled = true },
        )
        server.start()
        try {
            val port = server.boundPort()
            val draft = applied.toEditableJson().put("name", "工作室草稿")
            assertEquals(false, JSONObject(String(afterHeaders(httpPost(port, "/api/studio/draft", draft.toString())), StandardCharsets.UTF_8))
                .getBoolean("applied"))
            assertEquals("工作室草稿", savedDraft!!.getString("name"))
            assertTrue(httpGet(port, "/api/studio").contains("\"hasDraft\":true"))
            val res = JSONObject(String(afterHeaders(httpPost(port, "/api/studio/apply", """{"theme":$draft}""")), StandardCharsets.UTF_8))
            assertTrue(res.getBoolean("ok"))
            assertEquals("studio_applied", res.getString("id"))
            assertEquals("工作室草稿", appliedTheme!!.getString("name"))
            assertTrue(httpPost(port, "/api/studio/reset", "{}").contains("\"ok\":true"))
            assertTrue(resetCalled)
        } finally {
            server.stop()
        }
    }

    private fun afterHeaders(raw: String): ByteArray {
        val split = raw.indexOf("\r\n\r\n")
        return raw.substring(split + 4).toByteArray(StandardCharsets.ISO_8859_1)
    }

    private fun httpGetBytes(port: Int, path: String): String = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 3_000
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
        s.getOutputStream().flush()
        val out = java.io.ByteArrayOutputStream()
        s.getInputStream().copyTo(out)
        out.toString(StandardCharsets.ISO_8859_1.name())
    }

    private fun httpPostBytes(port: Int, path: String, body: ByteArray, contentType: String): String =
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3_000
            val req = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: $contentType\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            s.getOutputStream().write(req.toByteArray(StandardCharsets.UTF_8))
            s.getOutputStream().write(body)
            s.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
            val sb = StringBuilder()
            var ch: Int
            while (reader.read().also { ch = it } != -1) sb.append(ch.toChar())
            sb.toString()
        }

    private fun httpGet(port: Int, path: String): String = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 3_000
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
        s.getOutputStream().flush()
        val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
        val sb = StringBuilder()
        var ch: Int
        while (reader.read().also { ch = it } != -1) sb.append(ch.toChar())
        sb.toString()
    }

    private fun httpPost(port: Int, path: String, body: String): String = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 3_000
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val req = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        s.getOutputStream().write(req.toByteArray(StandardCharsets.UTF_8))
        s.getOutputStream().write(bytes)
        s.getOutputStream().flush()
        val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
        val sb = StringBuilder()
        var ch: Int
        while (reader.read().also { ch = it } != -1) sb.append(ch.toChar())
        sb.toString()
    }
}
