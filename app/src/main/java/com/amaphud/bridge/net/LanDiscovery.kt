package com.amaphud.bridge.net

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 局域网自连发现：采集端周期性 UDP 广播信标并应答 DISCOVER；
 * 显示端监听信标并主动探测，拿到采集端 IP/端口后自动建立 TCP 连接。
 * 使用 255.255.255.255 定向广播，不依赖组播权限，同一 WiFi 或车机 USB-CDC-NCM 网段可用。
 */
class LanDiscovery(
    private val onStatus: (String) -> Unit = {},
) {
    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    private var thread: Thread? = null
    private val devices = CopyOnWriteArrayList<CollectorDevice>()
    private val lastSeen = HashMap<String, Long>()

    /** 采集端：广播自身 TCP 服务地址，并应答显示端的主动探测。 */
    fun startCollector(tcpPort: Int, httpPort: Int = 0) {
        start(isCollector = true, tcpPort = tcpPort, httpPort = httpPort, onFound = null)
    }

    /** 显示端：监听信标 + 主动探测；每发现一个新采集端回调一次。 */
    fun startDisplay(onFound: (CollectorDevice) -> Unit) {
        start(isCollector = false, tcpPort = 0, onFound = onFound)
    }

    private fun start(
        isCollector: Boolean,
        tcpPort: Int,
        httpPort: Int = 0,
        onFound: ((CollectorDevice) -> Unit)?,
    ) {
        if (running) return
        val sock = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress("0.0.0.0", if (isCollector) DISCOVERY_PORT else 0))
                soTimeout = RECEIVE_TIMEOUT_MS.toInt()
            }
        } catch (e: Exception) {
            onStatus("局域网发现端口启动失败：${e.message}")
            return
        }
        running = true
        socket = sock
        devices.clear()
        lastSeen.clear()
        val localIps = LanBeacon.localIpv4Addresses()
        val broadcastTargets = LanBeacon.broadcastTargets(localIps)
        thread = Thread({
            var lastBroadcastMs = 0L
            while (running) {
                val now = System.currentTimeMillis()
                if (now - lastBroadcastMs >= (if (isCollector) BEACON_INTERVAL_MS else DISCOVER_INTERVAL_MS)) {
                    lastBroadcastMs = now
                    val msg = if (isCollector) LanBeacon.encodeBeacon(tcpPort, httpPort) else LanBeacon.encodeDiscover()
                    for (target in broadcastTargets) {
                        runCatching { sock.send(LanBeacon.datagram(msg, target)) }
                    }
                }
                val buf = ByteArray(MAX_PACKET_BYTES)
                val incoming = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(incoming)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    if (running) continue else break
                }
                val raw = String(incoming.data, incoming.offset, incoming.length, StandardCharsets.UTF_8)
                val host = incoming.address.hostAddress.orEmpty()
                if (isCollector) {
                    if (LanBeacon.isDiscover(raw)) {
                        // 应答信标同样携带 httpPort，保证仅靠主动探测的显示端也能拿到网页端口
                        val reply = LanBeacon.datagram(
                            LanBeacon.encodeBeacon(tcpPort, httpPort),
                            incoming.address,
                            incoming.port,
                        )
                        runCatching { sock.send(reply) }
                    }
                } else {
                    val beacon = LanBeacon.parseBeacon(raw) ?: continue
                    if (!beacon.role.equals(ROLE_COLLECTOR, ignoreCase = true)) continue
                    if (LanBeacon.isSelfAddress(host, localIps)) continue
                    val device = CollectorDevice(host, beacon.tcpPort, beacon.name, beacon.httpPort)
                    if (trackDevice(device)) onFound?.invoke(device)
                }
            }
        }, if (isCollector) "amap-hud-lan-beacon" else "amap-hud-lan-discover").apply {
            isDaemon = true
            start()
        }
        if (isCollector) {
            onStatus("局域网发现已开启，TCP 服务端口 $tcpPort 可被自动发现")
        } else {
            onStatus("正在局域网内自动发现车机采集端…")
        }
    }

    fun discovered(): List<CollectorDevice> = devices.toList()

    /**
     * 记录一个采集端信标；仅首次发现（或超时后重新出现）返回 true。
     * 多个采集端交替广播时避免反复回调 onFound 导致显示端频繁重连。
     */
    fun trackDevice(
        device: CollectorDevice,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = DEVICE_TTL_MS,
    ): Boolean {
        val expired = lastSeen.filter { nowMs - it.value > ttlMs }.map { it.key }
        for (key in expired) {
            lastSeen.remove(key)
            devices.removeAll { it.key() == key }
        }
        val key = device.key()
        val isNew = lastSeen.put(key, nowMs) == null
        if (isNew) {
            devices.removeAll { it.key() == key }
            devices.add(device)
        }
        return isNew
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        runCatching { thread?.interrupt() }
        thread = null
    }

    data class CollectorDevice(
        val host: String,
        val port: Int,
        val name: String = "",
        val httpPort: Int = 0,
    ) {
        fun key(): String = "$host:$port"
    }

    companion object {
        const val DISCOVERY_PORT = 8898
        const val ROLE_COLLECTOR = "collector"
        private const val BEACON_INTERVAL_MS = 1_000L
        private const val DISCOVER_INTERVAL_MS = 1_500L
        private const val RECEIVE_TIMEOUT_MS = 400L
        private const val MAX_PACKET_BYTES = 512
        private const val DEVICE_TTL_MS = 5_000L
    }
}

/** 发现协议编解码与自身地址过滤，独立为纯逻辑便于单元测试。 */
object LanBeacon {
    const val VERSION = 1
    const val TYPE_BEACON = "BEACON"
    const val TYPE_DISCOVER = "DISCOVER"
    const val MAX_RAW_BYTES = 256

    data class Beacon(val role: String, val tcpPort: Int, val httpPort: Int, val name: String)

    fun encodeBeacon(
        tcpPort: Int,
        httpPort: Int = 0,
        name: String = "amap-hud-collector",
    ): String = JSONObject()
        .put("t", TYPE_BEACON)
        .put("v", VERSION)
        .put("role", LanDiscovery.ROLE_COLLECTOR)
        .put("tcp", tcpPort)
        .put("http", httpPort)
        .put("name", name.take(32))
        .toString()

    fun encodeDiscover(): String =
        JSONObject().put("t", TYPE_DISCOVER).put("v", VERSION).toString()

    fun isDiscover(raw: String): Boolean = runCatching {
        val obj = JSONObject(raw)
        obj.optString("t") == TYPE_DISCOVER && obj.optInt("v", -1) == VERSION
    }.getOrDefault(false)

    fun parseBeacon(raw: String): Beacon? {
        if (raw.isEmpty() || raw.toByteArray(StandardCharsets.UTF_8).size > MAX_RAW_BYTES) return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (obj.optString("t") != TYPE_BEACON) return null
        if (obj.optInt("v", -1) != VERSION) return null
        val port = obj.optInt("tcp", -1)
        if (port !in 1..65535) return null
        val role = obj.optString("role")
        if (role.isEmpty()) return null
        val httpPort = obj.optInt("http", 0).takeIf { it in 1..65535 } ?: 0
        return Beacon(role, port, httpPort, obj.optString("name"))
    }

    fun datagram(text: String, address: String, port: Int = LanDiscovery.DISCOVERY_PORT): DatagramPacket {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        return DatagramPacket(bytes, bytes.size, InetAddress.getByName(address), port)
    }

    fun datagram(text: String, address: InetAddress, port: Int): DatagramPacket {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        return DatagramPacket(bytes, bytes.size, address, port)
    }

    /** 受限广播 + 各网卡子网定向广播，兼容 Android 对 255.255.255.255 的限制。 */
    fun broadcastTargets(localIps: Set<String> = localIpv4Addresses()): Set<String> {
        val result = HashSet<String>()
        result.add("255.255.255.255")
        runCatching {
            for (nic in NetworkInterface.getNetworkInterfaces()) {
                if (!nic.isUp || nic.isLoopback) continue
                for (ifc in nic.interfaceAddresses) {
                    val addr = ifc.address
                    val bcast = ifc.broadcast?.hostAddress ?: continue
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress &&
                        addr.hostAddress.orEmpty() in localIps
                    ) {
                        result.add(bcast)
                    }
                }
            }
        }
        return result
    }

    fun localIpv4Addresses(): Set<String> {
        val result = HashSet<String>()
        result.add("127.0.0.1")
        runCatching {
            for (nic in NetworkInterface.getNetworkInterfaces()) {
                if (!nic.isUp || nic.isLoopback) continue
                for (addr in nic.inetAddresses) {
                    val host = addr.hostAddress ?: continue
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) result.add(host)
                }
            }
        }
        return result
    }

    fun isSelfAddress(host: String, localIps: Set<String>): Boolean =
        host.isBlank() || host in localIps || host.startsWith("127.")
}
