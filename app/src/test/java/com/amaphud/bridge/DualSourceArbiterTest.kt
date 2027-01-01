package com.amaphud.bridge

import com.amaphud.bridge.core.DualSourceArbiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavMode

/** 双高德来源仲裁：主源导航优先、主源未导航兜底接管、恢复导航夺回。 */
class DualSourceArbiterTest {

    private val standby = ClusterNavSnapshot(mode = NavMode.STANDBY)
    private val cruise = ClusterNavSnapshot(mode = NavMode.CRUISE)
    private val navigating = ClusterNavSnapshot(mode = NavMode.NAVIGATING)

    @Test
    fun `单源配置时主源快照恒发布且不切源`() {
        val arbiter = DualSourceArbiter()
        val d1 = arbiter.onPrimary(standby, fallbackEnabled = false, "高德1", "高德2")
        val d2 = arbiter.onPrimary(cruise, fallbackEnabled = false, "高德1", "高德2")
        val d3 = arbiter.onPrimary(navigating, fallbackEnabled = false, "高德1", "高德2")
        assertTrue(d1.publish && d2.publish && d3.publish)
        assertTrue(arbiter.usingPrimary)
        assertNull(d3.switchMessage)
    }

    @Test
    fun `双源启动主源待机即切兜底并提示`() {
        val arbiter = DualSourceArbiter()
        val d = arbiter.onPrimary(standby, fallbackEnabled = true, "高德1", "高德2")
        assertFalse(arbiter.usingPrimary)
        assertTrue(d.publish)
        assertEquals(standby, d.snapshot)
        assertEquals("主源 高德1 未导航，兜底来源 高德2 接管导航与巡航", d.switchMessage)
    }

    @Test
    fun `主源导航中整帧夺回并提示`() {
        val arbiter = DualSourceArbiter()
        arbiter.onPrimary(standby, true, "高德1", "高德2")
        val d = arbiter.onPrimary(navigating, true, "高德1", "高德2")
        assertTrue(arbiter.usingPrimary)
        assertTrue(d.publish)
        assertEquals(navigating, d.snapshot)
        assertEquals("主源恢复导航，切回 高德1", d.switchMessage)
        // 已在主源时的后续导航帧不再重复提示
        val d2 = arbiter.onPrimary(navigating, true, "高德1", "高德2")
        assertNull(d2.switchMessage)
    }

    @Test
    fun `主源退出导航切兜底并发布兜底最新帧`() {
        val arbiter = DualSourceArbiter()
        arbiter.onPrimary(standby, true, "高德1", "高德2")
        // 已在兜底源：巡航帧正常发布并缓存
        val fb = arbiter.onFallback(cruise)
        assertTrue(fb.publish)
        // 主源恢复导航夺回
        arbiter.onPrimary(navigating, true, "高德1", "高德2")
        assertTrue(arbiter.usingPrimary)
        // 主源退出导航 → 立即切到兜底缓存的最新帧（兜底无需再发新事件）
        val d = arbiter.onPrimary(standby, true, "高德1", "高德2")
        assertFalse(arbiter.usingPrimary)
        assertTrue(d.publish)
        assertEquals(cruise, d.snapshot)
        assertEquals("主源 高德1 未导航，兜底来源 高德2 接管导航与巡航", d.switchMessage)
    }

    @Test
    fun `兜底期间主源非导航更新不发布`() {
        val arbiter = DualSourceArbiter()
        arbiter.onPrimary(standby, true, "高德1", "高德2")
        val d = arbiter.onPrimary(cruise, true, "高德1", "高德2")
        assertFalse(d.publish)
        assertNull(d.snapshot)
        // 兜底帧正常发布
        val fb = arbiter.onFallback(navigating)
        assertTrue(fb.publish)
        assertEquals(navigating, fb.snapshot)
    }

    @Test
    fun `兜底尚无数据时切源先发布主源帧保持画面连续`() {
        val arbiter = DualSourceArbiter()
        val d = arbiter.onPrimary(standby, true, "高德1", "高德2")
        assertTrue(d.publish)
        assertEquals(standby, d.snapshot)
    }
}
