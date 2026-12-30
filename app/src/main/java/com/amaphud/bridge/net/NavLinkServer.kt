package com.amaphud.bridge.net

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 车机采集端 TCP 服务：把高德导航帧以行分隔 JSON 推给已连接的车萝卜 HUD。
 * 单帧上限 8 KB；最多同时挂 2 个显示端；每秒心跳保活。
 */
class NavLinkServer(
    private val port: Int,
    private val onStatus: (String) -> Unit = {},
) {
    private val clients = CopyOnWriteArrayList<ClientConn>()
    @Volatile private var running = false
    @Volatile private var lastSentMs = 0L
    @Volatile private var lastKey = ""
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var heartbeatThread: Thread? = null

    private class ClientConn(val socket: Socket, val writer: BufferedWriter)

    fun start() {
        if (running) return
        running = true
        acceptThread = Thread({
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                onStatus("采集端已监听 TCP $port，等待 HUD 连接")
                while (running) {
                    val socket = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    if (clients.size >= MAX_CLIENTS) {
                        socket.close()
                        continue
                    }
                    socket.soTimeout = 0
                    val writer = BufferedWriter(
                        OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)
                    )
                    clients.add(ClientConn(socket, writer))
                    onStatus("HUD 已连接（${clients.size}/$MAX_CLIENTS）")
                    // 只写不读的单向通道，读线程用于感知对端断开
                    Thread({
                        val buf = ByteArray(64)
                        try {
                            while (running && socket.inputStream.read(buf) != -1) Unit
                        } catch (_: Exception) {
                            Unit
                        } finally {
                            remove(socket)
                        }
                    }, "amap-hud-link-read").apply { isDaemon = true; start() }
                }
            } catch (e: Exception) {
                if (running) onStatus("监听失败：${e.message}")
            } finally {
                running = false
            }
        }, "amap-hud-link-accept").apply { isDaemon = true; start() }

        heartbeatThread = Thread({
            while (running) {
                Thread.sleep(HEARTBEAT_MS)
                broadcast(HudFrame(type = HudFrame.TYPE_PING))
            }
        }, "amap-hud-link-heartbeat").apply { isDaemon = true; start() }
    }

    /** 变化立即推送；高频率重复帧按 10 Hz 限频。 */
    fun publish(frame: HudFrame) {
        if (!running) return
        val key = frame.visualKey()
        val now = System.currentTimeMillis()
        if (key == lastKey && now - lastSentMs < MIN_INTERVAL_MS) return
        lastKey = key
        lastSentMs = now
        broadcast(frame)
    }

    private fun broadcast(frame: HudFrame) {
        if (clients.isEmpty()) return
        val line = NavSnapshotCodec.encode(frame)
        val iterator = clients.iterator()
        while (iterator.hasNext()) {
            val c = iterator.next()
            try {
                synchronized(c.writer) {
                    c.writer.write(line)
                    c.writer.write("\n")
                    c.writer.flush()
                }
            } catch (_: Exception) {
                remove(c.socket)
            }
        }
    }

    private fun remove(socket: Socket) {
        val removed = clients.removeAll { it.socket === socket }
        runCatching { socket.close() }
        if (removed && running) onStatus("HUD 已断开（剩余 ${clients.size}）")
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        for (c in clients) runCatching { c.socket.close() }
        clients.clear()
        runCatching { acceptThread?.interrupt() }
        runCatching { heartbeatThread?.interrupt() }
        acceptThread = null
        heartbeatThread = null
    }

    companion object {
        const val DEFAULT_PORT = 8899
        private const val MAX_CLIENTS = 2
        private const val MIN_INTERVAL_MS = 100L
        private const val HEARTBEAT_MS = 1_000L
    }
}
