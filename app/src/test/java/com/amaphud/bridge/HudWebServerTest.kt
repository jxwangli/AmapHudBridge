package com.amaphud.bridge

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.net.HudWebServer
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
