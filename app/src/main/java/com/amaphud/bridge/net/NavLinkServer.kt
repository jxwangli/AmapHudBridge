package com.amaphud.bridge.net

import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 车机采集端 TCP 服务：把高德导航帧以行分隔 JSON 推给已连接的车萝卜 HUD。
 * 单帧上限 8 KB；最多同时挂 2 个显示端；每秒心跳保活。
 *
 * 每个显示端拥有独立的有界发送队列与写线程：显示端网络变慢、卡死或半开连接时，
 * 只丢弃该显示端的旧帧（永远保留最新状态），不会阻塞采集端导航线程与本地 HUD。
 */
class NavLinkServer(
    private val port: Int,
    private val onStatus: (String) -> Unit = {},
) {
    private val clients = CopyOnWriteArrayList<ClientConn>()
    @Volatile private var running = false
    @Volatile private var lastSentMs = 0L
    @Volatile private var lastKey = ""
    @Volatile private var lastLine: String? = null
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var heartbeatThread: Thread? = null

    private class ClientConn(val socket: Socket) {
        val queue = ArrayBlockingQueue<String>(MAX_PENDING_FRAMES)
        @Volatile var closed = false
        @Volatile var writerThread: Thread? = null
        @Volatile var readerThread: Thread? = null
    }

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
                        runCatching { socket.close() }
                        continue
                    }
                    runCatching { socket.tcpNoDelay = true }
                    socket.soTimeout = 0
                    val conn = ClientConn(socket)
                    clients.add(conn)
                    onStatus("HUD 已连接（${clients.size}/$MAX_CLIENTS）")
                    // 新接入立即补发最后一帧，显示端无需等下一次导航更新或心跳
                    lastLine?.let { enqueue(conn, it) }
                    startWriter(conn)
                    startReader(conn)
                }
            } catch (e: Exception) {
                if (running) onStatus("监听失败：${e.message}")
            } finally {
                running = false
            }
        }, "amap-hud-link-accept").apply { isDaemon = true; start() }

        heartbeatThread = Thread({
            try {
                while (running) {
                    Thread.sleep(HEARTBEAT_MS)
                    broadcastLine(PING_LINE)
                }
            } catch (_: InterruptedException) {
                // stop() 主动中断心跳线程，正常退出即可，切勿让异常逃逸导致进程崩溃
            } catch (_: Exception) {
                Unit
            }
        }, "amap-hud-link-heartbeat").apply { isDaemon = true; start() }
    }

    private fun startWriter(conn: ClientConn) {
        val t = Thread({
            try {
                val writer = BufferedWriter(
                    OutputStreamWriter(conn.socket.getOutputStream(), StandardCharsets.UTF_8)
                )
                while (running && !conn.closed) {
                    val line = conn.queue.take()
                    writer.write(line)
                    writer.write("\n")
                    writer.flush()
                }
            } catch (_: InterruptedException) {
                Unit
            } catch (_: Exception) {
                Unit
            } finally {
                remove(conn)
            }
        }, "amap-hud-link-writer").apply { isDaemon = true }
        conn.writerThread = t
        t.start()
    }

    private fun startReader(conn: ClientConn) {
        // 只写不读的单向通道，读线程用于感知对端断开
        val t = Thread({
            val buf = ByteArray(64)
            try {
                while (running && !conn.closed && conn.socket.inputStream.read(buf) != -1) Unit
            } catch (_: Exception) {
                Unit
            } finally {
                remove(conn)
            }
        }, "amap-hud-link-read").apply { isDaemon = true }
        conn.readerThread = t
        t.start()
    }

    /** 变化立即推送；高频率重复帧按 10 Hz 限频。 */
    fun publish(frame: HudFrame) {
        if (!running) return
        val key = frame.visualKey()
        val now = System.currentTimeMillis()
        if (key == lastKey && now - lastSentMs < MIN_INTERVAL_MS) return
        lastKey = key
        lastSentMs = now
        val line = NavSnapshotCodec.encode(frame)
        lastLine = line
        if (clients.isEmpty()) return
        for (c in clients) enqueue(c, line)
    }

    /** 心跳等非导航帧直接下发原始行，不重复做整帧 JSON 序列化。 */
    private fun broadcastLine(line: String) {
        if (clients.isEmpty()) return
        for (c in clients) enqueue(c, line)
    }

    /** 有界队列：显示端来不及消费时丢弃最旧帧，永远不阻塞采集端线程。 */
    private fun enqueue(conn: ClientConn, line: String) {
        if (conn.closed) return
        while (!conn.queue.offer(line)) {
            if (conn.queue.poll() == null) break
        }
    }

    private fun remove(conn: ClientConn) {
        if (conn.closed) return
        conn.closed = true
        val removed = clients.remove(conn)
        runCatching { conn.socket.close() }
        conn.queue.clear()
        runCatching { conn.writerThread?.interrupt() }
        runCatching { conn.readerThread?.interrupt() }
        if (removed && running) onStatus("HUD 已断开（剩余 ${clients.size}）")
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        for (c in clients) {
            c.closed = true
            runCatching { c.socket.close() }
            c.queue.clear()
            runCatching { c.writerThread?.interrupt() }
            runCatching { c.readerThread?.interrupt() }
        }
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
        private const val MAX_PENDING_FRAMES = 8
        internal const val PING_LINE = """{"type":"ping"}"""
    }
}
