package com.amaphud.bridge.net

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * HUD 显示端 TCP 客户端：断线自动重连，重试次数严格上限 8 次，
 * 达到上限后停止并等待用户点击「重新连接」，不无限重连。
 */
class NavLinkClient(
    private val host: String,
    private val port: Int,
    private val onFrame: (HudFrame) -> Unit,
    private val onStatus: (String, Int, Int) -> Unit = { _, _, _ -> },
) {
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var attempt = 0
    private var worker: Thread? = null

    fun start() {
        if (running) return
        running = true
        attempt = 0
        worker = Thread({ loop() }, "amap-hud-link-client").apply { isDaemon = true; start() }
    }

    fun retryNow() {
        stop()
        start()
    }

    private fun loop() {
        while (running) {
            val current = attempt
            if (current >= MAX_RETRIES) {
                onStatus("重连已达上限（$MAX_RETRIES 次），请检查车机网络后点击「重新连接」", attempt, MAX_RETRIES)
                running = false
                return
            }
            attempt = current + 1
            onStatus("正在连接车机 $host:$port（第 $attempt/$MAX_RETRIES 次）", attempt, MAX_RETRIES)
            val s = try {
                Socket().also {
                    it.tcpNoDelay = true
                    it.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    it.soTimeout = READ_TIMEOUT_MS
                }
            } catch (e: Exception) {
                onStatus("连接失败：${e.message ?: "网络不可达"}（$attempt/$MAX_RETRIES）", attempt, MAX_RETRIES)
                if (!sleepBackoff(current)) return
                continue
            }
            socket = s
            attempt = 0
            onStatus("已连接车机 $host:$port", 0, MAX_RETRIES)
            try {
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                while (running) {
                    val line = reader.readLine() ?: break
                    if (line.length > NavSnapshotCodec.MAX_LINE_LENGTH) continue
                    val frame = NavSnapshotCodec.decode(line) ?: continue
                    // 心跳只用于保活与断链检测，不上抛 UI，避免每秒空转重绘一次 HUD
                    if (frame.type == HudFrame.TYPE_PING) continue
                    onFrame(frame)
                }
            } catch (e: Exception) {
                if (running) onStatus("接收中断：${e.message ?: "连接断开"}", attempt, MAX_RETRIES)
            } finally {
                runCatching { s.close() }
                socket = null
            }
            if (!running) return
            onStatus("与车机断开，准备重连", attempt, MAX_RETRIES)
            if (!sleepBackoff(0)) return
        }
    }

    /** 返回 false 表示线程被要求停止。 */
    private fun sleepBackoff(index: Int): Boolean {
        val delay = BACKOFF_MS[index.coerceIn(0, BACKOFF_MS.lastIndex)]
        val steps = (delay / 100L).toInt()
        for (i in 0 until steps) {
            if (!running) return false
            try {
                Thread.sleep(100L)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return running
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        runCatching { worker?.interrupt() }
        worker = null
    }

    companion object {
        const val MAX_RETRIES = 8
        private val BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 25_000L, 30_000L, 30_000L)
        private const val CONNECT_TIMEOUT_MS = 5_000
        // 采集端每秒一次心跳，读超时取 8 秒：半开连接/车机卡死可在 8 秒内被发现并进入重连
        private const val READ_TIMEOUT_MS = 8_000
    }
}
