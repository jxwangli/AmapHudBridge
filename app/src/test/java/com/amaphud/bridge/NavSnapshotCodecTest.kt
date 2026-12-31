package com.amaphud.bridge

import com.amaphud.bridge.core.DemoFrameGenerator
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.HudTurnGlyph
import com.amaphud.bridge.core.NavSnapshotCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem

class NavSnapshotCodecTest {

    @Test
    fun navigatingSnapshotRoundTripKeepsGuidanceAndPerception() {
        val snap = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            guide = NavGuideData(
                curRoadName = "民族大道", nextRoadName = "金湖路",
                newTurnIcon = 3, segRemainDis = 180, routeRemainDis = 4600,
                etaText = "14:28", limitedSpeed = 60,
            ),
            trafficLight = NavTrafficLightData(
                status = 1, redCountDownSec = 18, anchorElapsedMs = 1000L,
                expiresAtElapsedMs = 20_000L,
                items = listOf(NavTrafficLightItem(status = 1, redCountDownSec = 18)),
            ),
            camera = NavCameraAlertData(active = true, cameraType = 1, distanceMeters = 280),
            lanes = NavLaneData(enabled = true, items = listOf(NavLaneItem(0, 0, false), NavLaneItem(1, 3, true))),
            location = NavLocationData(valid = true, speedKmh = 48f),
        )
        val frame = NavSnapshotCodec.toHudFrame(snap, nowElapsedMs = 1_000L)
        val decoded = NavSnapshotCodec.decode(NavSnapshotCodec.encode(frame))!!
        assertEquals(NavMode.NAVIGATING, decoded.mode)
        assertEquals("民族大道", decoded.road)
        assertEquals("金湖路", decoded.nextRoad)
        assertEquals(3, decoded.turnIcon)
        assertEquals(180, decoded.segRemainDis)
        assertEquals(60, decoded.limitedSpeed)
        assertEquals(1, decoded.lightStatus)
        assertEquals(18, decoded.lightCountdownSec)
        assertEquals(280, decoded.cameraDistanceMeters)
        assertEquals(listOf(0, 3), decoded.laneIcons)
        assertEquals(listOf(false, true), decoded.laneAdvised)
        assertEquals(48, decoded.speedKmh)
        assertEquals(frame.visualKey(), decoded.visualKey())
    }

    @Test
    fun cruiseSnapshotDropsRouteFieldsButKeepsPerception() {
        val snap = ClusterNavSnapshot(
            mode = NavMode.CRUISE,
            guide = NavGuideData(curRoadName = "东长安街", limitedSpeed = 60, roadType = 2),
            camera = NavCameraAlertData(active = true, cameraType = 1, distanceMeters = 180),
            location = NavLocationData(valid = true, speedKmh = 48f),
        )
        val decoded = NavSnapshotCodec.decode(NavSnapshotCodec.encode(NavSnapshotCodec.toHudFrame(snap)))!!
        assertEquals(NavMode.CRUISE, decoded.mode)
        assertEquals("东长安街", decoded.road)
        assertEquals(60, decoded.limitedSpeed)
        assertEquals("", decoded.nextRoad)
        assertEquals(0, decoded.turnIcon)
        assertEquals(0, decoded.segRemainDis)
        assertEquals(180, decoded.cameraDistanceMeters)
    }

    @Test
    fun invalidOrOversizedLineIsRejected() {
        assertNull(NavSnapshotCodec.decode(""))
        assertNull(NavSnapshotCodec.decode("not-json"))
        assertNull(NavSnapshotCodec.decode("x".repeat(NavSnapshotCodec.MAX_LINE_LENGTH + 1)))
        val ping = NavSnapshotCodec.decode(NavSnapshotCodec.encode(HudFrame(type = HudFrame.TYPE_PING)))!!
        assertEquals(HudFrame.TYPE_PING, ping.type)
    }

    @Test
    fun readBoundedLineCapsOversizedLineAndDetectsEof() {
        val normal = java.io.BufferedReader(java.io.StringReader("{\"type\":\"nav\"}\n"))
        assertEquals("""{"type":"nav"}""", NavSnapshotCodec.readBoundedLine(normal, 64))
        assertNull(NavSnapshotCodec.readBoundedLine(normal, 64))

        val oversized = java.io.BufferedReader(java.io.StringReader("x".repeat(200) + "\n{\"type\":\"ping\"}\n"))
        assertEquals("", NavSnapshotCodec.readBoundedLine(oversized, 64))
        assertEquals("""{"type":"ping"}""", NavSnapshotCodec.readBoundedLine(oversized, 64))
    }

    @Test
    fun turnGlyphMappingCoversAmapWhitelist() {
        assertEquals(HudTurnGlyph.LEFT, HudTurnGlyph.fromIcon(2))
        assertEquals(HudTurnGlyph.RIGHT, HudTurnGlyph.fromIcon(3))
        assertEquals(HudTurnGlyph.STRAIGHT, HudTurnGlyph.fromIcon(20))
        assertEquals(HudTurnGlyph.ROUNDABOUT, HudTurnGlyph.fromIcon(11))
        assertEquals(HudTurnGlyph.KEEP_RIGHT, HudTurnGlyph.fromIcon(66))
        assertEquals(HudTurnGlyph.ROUNDABOUT, HudTurnGlyph.fromIcon(999, roundAboutNum = 2))
        assertTrue(HudTurnGlyph.fromIcon(999) == HudTurnGlyph.UNKNOWN)
    }

    @Test
    fun demoFramesCycleThroughCruiseCityAndHighway() {
        val cruise = DemoFrameGenerator.frame(1_000L)
        val city = DemoFrameGenerator.frame(13_000L)
        val highway = DemoFrameGenerator.frame(25_000L)
        assertEquals(NavMode.CRUISE, cruise.mode)
        assertEquals(NavMode.NAVIGATING, city.mode)
        assertEquals("金湖路", city.nextRoad)
        assertEquals("G75 兰海高速", highway.road)
        assertEquals(120, highway.limitedSpeed)
        assertEquals(highway.visualKey(),
            NavSnapshotCodec.decode(NavSnapshotCodec.encode(highway))!!.visualKey())
    }
}
