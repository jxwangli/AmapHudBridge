package com.amaphud.bridge

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.net.NavLinkClient
import com.amaphud.bridge.net.NavLinkServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.NavMode
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** TCP 链路流水线：补发最后一帧、精简心跳、显示端过滤心跳、慢显示端不阻塞采集端。 */
class NavLinkPipelineTest {

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun connectWithRetry(port: Int, timeoutMs: Long = 3000): Socket {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: Exception? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress("127.0.0.1", port), 300)
                s.soTimeout = 4000
                return s
            } catch (e: Exception) {
                last = e
                Thread.sleep(20)
            }
        }
        throw AssertionError("无法连接本地服务：${last?.message}")
    }

    private fun nav(road: String): HudFrame = HudFrame(
        type = HudFrame.TYPE_NAV,
        mode = NavMode.NAVIGATING,
        road = road,
    )

    @Test
    fun lastFrameReplayCompactPingAndClientFiltersPing() {
        val port = freePort()
        val server = NavLinkServer(port)
        server.start()
        var raw: Socket? = null
        var client: NavLinkClient? = null
        try {
            // 采集端无显示端时先产生一帧：后接入的显示端应立即收到最后一帧
            server.publish(nav("首帧"))

            raw = connectWithRetry(port)
            val reader = BufferedReader(InputStreamReader(raw.getInputStream(), StandardCharsets.UTF_8))
            val first = reader.readLine()
            assertNotNull(first)
            assertTrue("新接入应补发最后一帧", first.contains("\"road\":\"首帧\""))

            // 心跳应为精简行，而不是整帧 JSON
            val ping = reader.readLine()
            assertEquals("""{"type":"ping"}""", ping)
            raw.close()
            raw = null

            // 客户端连接：心跳不上抛给 UI，导航帧正常送达
            val gotNav = CountDownLatch(1)
            val gotRoad = AtomicReference("")
            val frames = AtomicInteger(0)
            val connected = CountDownLatch(1)
            client = NavLinkClient(
                host = "127.0.0.1",
                port = port,
                onFrame = { f ->
                    frames.incrementAndGet()
                    gotRoad.set(f.road)
                    gotNav.countDown()
                },
                onStatus = { msg, _, _ -> if (msg.startsWith("已连接车机")) connected.countDown() },
            )
            client.start()
            assertTrue("客户端未在 3 秒内连上", connected.await(3, TimeUnit.SECONDS))
            assertTrue("客户端未收到补发的首帧", gotNav.await(3, TimeUnit.SECONDS))
            assertEquals("首帧", gotRoad.get())

            // 实时推送第二帧
            server.publish(nav("第二帧"))
            val deadline = System.currentTimeMillis() + 2000
            while (System.currentTimeMillis() < deadline && gotRoad.get() != "第二帧") {
                Thread.sleep(20)
            }
            assertEquals("第二帧", gotRoad.get())

            // 跨越至少一次心跳（1 秒一次），确认心跳不会触发 onFrame / HUD 重绘
            val before = frames.get()
            Thread.sleep(1300)
            assertEquals("心跳不应上抛给 UI", before, frames.get())
        } finally {
            client?.stop()
            runCatching { raw?.close() }
            server.stop()
        }
    }

    @Test
    fun identicalFrameIsDedupedAndSharedLineIsAccepted() {
        val port = freePort()
        val server = NavLinkServer(port)
        server.start()
        var raw: Socket? = null
        try {
            val line = """{"type":"nav","mode":"NAVIGATING","road":"同一帧"}"""
            server.publishLine(line)
            repeat(5) { server.publishLine(line) }

            raw = connectWithRetry(port)
            val reader = BufferedReader(InputStreamReader(raw.getInputStream(), StandardCharsets.UTF_8))
            assertEquals(line, reader.readLine())
            assertEquals("""{"type":"ping"}""", reader.readLine())

            // 同一帧重复发布不应再产生数据行，接下来只能看到心跳
            repeat(5) { server.publishLine(line) }
            var pings = 0
            val deadline = System.currentTimeMillis() + 2_500
            while (pings < 2 && System.currentTimeMillis() < deadline) {
                val next = reader.readLine() ?: break
                assertEquals("""{"type":"ping"}""", next)
                pings++
            }
            assertEquals(2, pings)
        } finally {
            runCatching { raw?.close() }
            server.stop()
        }
    }

    @Test
    fun slowDisplayClientDoesNotBlockPublish() {
        val port = freePort()
        val server = NavLinkServer(port)
        server.start()
        var raw: Socket? = null
        try {
            // 原始连接只连不读，模拟卡死/半开的显示端
            raw = connectWithRetry(port)
            val filler = "R".repeat(1000)
            val start = System.nanoTime()
            for (i in 0 until 2000) {
                server.publish(nav("$filler$i"))
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            assertTrue("publish 被慢显示端阻塞（耗时 ${elapsedMs}ms）", elapsedMs < 4000)
        } finally {
            runCatching { raw?.close() }
            server.stop()
        }
    }
}
