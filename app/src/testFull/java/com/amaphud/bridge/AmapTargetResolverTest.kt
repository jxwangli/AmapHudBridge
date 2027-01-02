package com.amaphud.bridge

import com.amaphud.bridge.core.AmapSourceFilter
import com.amaphud.bridge.core.AmapTarget
import com.amaphud.bridge.core.AmapTargetResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapTargetResolverTest {

    @Test
    fun normalizePackageValidatesAndroidPackageName() {
        assertEquals("com.autonavi.amapauto", AmapTargetResolver.normalizePackage("  com.autonavi.amapauto  "))
        assertNull(AmapTargetResolver.normalizePackage(""))
        assertNull(AmapTargetResolver.normalizePackage("autonavi"))
        assertNull(AmapTargetResolver.normalizePackage("com.autonavi..amapauto"))
        assertNull(AmapTargetResolver.normalizePackage("com.autonavi.amapauto;pm"))
    }

    @Test
    fun preferredPackageWinsOverAutoDiscovery() {
        val discovered = listOf(
            AmapTarget("com.autonavi.amapauto", "com.autonavi.amapauto.protocol.service.JsonProtocolService", true),
            AmapTarget("com.autonavi.minimap", null, false),
        )
        val picked = AmapTargetResolver.pickPreferred(discovered, "com.autonavi.minimap")
        assertEquals("com.autonavi.minimap", picked?.packageName)
        assertEquals(
            "com.autonavi.minimap.protocol.service.JsonProtocolService",
            picked?.serviceClassName(),
        )
    }

    @Test
    fun missingPreferredPackageIsStillReturnedForExplicitFeedback() {
        val picked = AmapTargetResolver.pickPreferred(
            listOf(AmapTarget("com.autonavi.amapauto", null, true)),
            "com.autonavi.custom.map",
        )
        assertEquals("com.autonavi.custom.map", picked?.packageName)
        assertFalse(picked?.hasProtocolService == true)
    }

    @Test
    fun autoModePrefersPackageWithProtocolService() {
        val picked = AmapTargetResolver.pickPreferred(
            listOf(
                AmapTarget("com.autonavi.minimap", null, false),
                AmapTarget("com.autonavi.custom.map", "com.autonavi.custom.map.JsonProtocolService", true),
            ),
            null,
        )
        assertEquals("com.autonavi.custom.map", picked?.packageName)
        assertEquals("com.autonavi.custom.map.JsonProtocolService", picked?.serviceClassName())
    }

    @Test
    fun autoModeFallsBackToDefaultWhenNothingInstalled() {
        val picked = AmapTargetResolver.pickPreferred(emptyList(), null)
        assertEquals(AmapTargetResolver.DEFAULT_PACKAGE, picked?.packageName)
    }

    @Test
    fun broadcastSourceFilterIsolatesForeignAmapWhenAidlIsActive() {
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast(null, null, true))
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast("com.autonavi.amapauto", "com.autonavi.amapauto", true))
        assertFalse(AmapSourceFilter.shouldAcceptBroadcast("com.autonavi.minimap", "com.autonavi.amapauto", true))
        assertFalse(AmapSourceFilter.shouldAcceptBroadcast(null, "com.autonavi.amapauto", true))
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast(null, "com.autonavi.amapauto", false))
        assertFalse(AmapSourceFilter.shouldAcceptBroadcast("com.autonavi.minimap", "com.autonavi.amapauto", false))
    }

    @Test
    fun navAndCruiseSourcesAreSeparatedByBroadcastType() {
        val nav = "com.autonavi.amapauto"
        val cruise = "com.autonavi.minimap"
        val guide = org.wulingcluster.hub.nav.AmapNavProtocolParser.BC_GUIDE
        val cruiseInfo = org.wulingcluster.hub.nav.AmapNavProtocolParser.BC_CRUISE_INFO

        // 引导/车道/路线类广播只认导航来源
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast(nav, nav, cruise, true, guide))
        assertFalse(AmapSourceFilter.shouldAcceptBroadcast(cruise, nav, cruise, true, guide))

        // 巡航信息/当前道路/定位/状态类广播两个来源都接受
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast(cruise, nav, cruise, true, cruiseInfo))
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast(nav, nav, cruise, true, cruiseInfo))

        // 第三方高德包仍被隔离，无名广播在 AIDL 活跃时丢弃
        assertFalse(AmapSourceFilter.shouldAcceptBroadcast("com.autonavi.other", nav, cruise, true, cruiseInfo))
        assertFalse(AmapSourceFilter.shouldAcceptBroadcast(null, nav, cruise, true, cruiseInfo))
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast(null, nav, cruise, false, cruiseInfo))

        // 巡航来源留空时跟随导航来源，等同单来源行为
        assertTrue(AmapSourceFilter.shouldAcceptBroadcast(nav, nav, null, true, guide))
        assertFalse(AmapSourceFilter.shouldAcceptBroadcast(cruise, nav, null, true, cruiseInfo))
    }
}
