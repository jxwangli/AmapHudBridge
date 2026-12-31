package com.amaphud.bridge

import com.amaphud.bridge.net.LanBeacon
import com.amaphud.bridge.net.LanDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets

class LanDiscoveryTest {

    @Test
    fun beacon往返解析保留端口角色和手机网页端口() {
        val beacon = LanBeacon.parseBeacon(LanBeacon.encodeBeacon(8899, 8890, "车机采集端"))
        assertNotNull(beacon)
        assertEquals(LanDiscovery.ROLE_COLLECTOR, beacon!!.role)
        assertEquals(8899, beacon.tcpPort)
        assertEquals(8890, beacon.httpPort)
        assertEquals("车机采集端", beacon.name)
        assertEquals(0, LanBeacon.parseBeacon("""{"t":"BEACON","v":1,"role":"collector","tcp":8899}""")!!.httpPort)
    }

    @Test
    fun discover报文可识别且不被误判为信标() {
        val raw = LanBeacon.encodeDiscover()
        assertTrue(LanBeacon.isDiscover(raw))
        assertNull(LanBeacon.parseBeacon(raw))
        assertFalse(LanBeacon.isDiscover(LanBeacon.encodeBeacon(8899)))
    }

    @Test
    fun 非法信标一律拒绝() {
        assertNull(LanBeacon.parseBeacon(""))
        assertNull(LanBeacon.parseBeacon("not-json"))
        assertNull(LanBeacon.parseBeacon("x".repeat(LanBeacon.MAX_RAW_BYTES + 1)))
        assertNull(LanBeacon.parseBeacon("""{"t":"OTHER","v":1,"role":"collector","tcp":8899}"""))
        assertNull(LanBeacon.parseBeacon("""{"t":"BEACON","v":2,"role":"collector","tcp":8899}"""))
        assertNull(LanBeacon.parseBeacon("""{"t":"BEACON","v":1,"role":"collector","tcp":0}"""))
        assertNull(LanBeacon.parseBeacon("""{"t":"BEACON","v":1,"role":"collector","tcp":65536}"""))
        assertNull(LanBeacon.parseBeacon("""{"t":"BEACON","v":1,"tcp":8899}"""))
    }

    @Test
    fun 自身地址过滤避免一体模式自连() {
        val local = setOf("192.168.1.50", "10.0.2.15")
        assertTrue(LanBeacon.isSelfAddress("127.0.0.1", local))
        assertTrue(LanBeacon.isSelfAddress("192.168.1.50", local))
        assertTrue(LanBeacon.isSelfAddress("", local))
        assertFalse(LanBeacon.isSelfAddress("192.168.1.100", local))
        assertTrue(LanBeacon.localIpv4Addresses().contains("127.0.0.1"))
        assertTrue(LanBeacon.broadcastTargets().contains("255.255.255.255"))
    }

    @Test
    fun 采集端设备键按地址和端口区分() {
        val a = LanDiscovery.CollectorDevice("192.168.1.100", 8899)
        val b = LanDiscovery.CollectorDevice("192.168.1.100", 8899, "更新名称")
        val c = LanDiscovery.CollectorDevice("192.168.1.101", 8899)
        assertEquals(a.key(), b.key())
        assertEquals("192.168.1.100:8899", a.key())
        assertFalse(a.key() == c.key())
    }

    @Test
    fun 多采集端交替信标不重复回调且超时后自动过期() {
        val discovery = LanDiscovery()
        val a = LanDiscovery.CollectorDevice("192.168.1.100", 8899)
        val b = LanDiscovery.CollectorDevice("192.168.1.101", 8899)
        assertTrue(discovery.trackDevice(a, nowMs = 1_000L))
        assertFalse(discovery.trackDevice(a, nowMs = 1_500L))
        assertTrue(discovery.trackDevice(b, nowMs = 1_600L))
        assertFalse(discovery.trackDevice(a, nowMs = 2_000L))
        assertEquals(2, discovery.discovered().size)

        // b 持续在线、a 超出 TTL 后被清理；a 再次广播视为新设备
        assertFalse(discovery.trackDevice(b, nowMs = 6_200L))
        assertFalse(discovery.trackDevice(b, nowMs = 7_100L))
        assertEquals(listOf(b.key()), discovery.discovered().map { it.key() })
        assertTrue(discovery.trackDevice(a, nowMs = 7_200L))
        assertEquals(2, discovery.discovered().size)
    }

    @Test
    fun udp环回可传输并解析信标() {
        val receiver = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        receiver.soTimeout = 2_000
        val port = receiver.localPort
        val sender = DatagramSocket()
        try {
            sender.send(
                LanBeacon.datagram(
                    LanBeacon.encodeBeacon(8899),
                    InetAddress.getByName("127.0.0.1"),
                    port,
                )
            )
            val packet = DatagramPacket(ByteArray(512), 512)
            receiver.receive(packet)
            val raw = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
            assertEquals(8899, LanBeacon.parseBeacon(raw)!!.tcpPort)
        } finally {
            sender.close()
            receiver.close()
        }
    }
}
