package com.amaphud.bridge

import com.amaphud.bridge.hud.GraphicMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphicMetricsTest {
    @Test
    fun 车道箭头默认尺寸保持历史视觉() {
        assertEquals(18f, GraphicMetrics.laneCell(94f, 3), 0.001f)
        assertEquals(1f, GraphicMetrics.laneScale(94f, 24f), 0.001f)
    }

    @Test
    fun 车道箭头调宽调高均真实放大() {
        val cell2 = GraphicMetrics.laneCell(188f, 3)
        val scaleW = GraphicMetrics.laneScale(188f, 24f)
        val scaleH = GraphicMetrics.laneScale(94f, 48f)
        assertTrue(cell2 > 18f)
        assertTrue(scaleW > 1f)
        assertTrue(scaleH > 1f)
        assertEquals(36f, cell2, 0.001f)
        assertEquals(2f, scaleW, 0.001f)
        assertEquals(2f, scaleH, 0.001f)
    }

    @Test
    fun 车道箭头缩小受下限约束() {
        assertEquals(0.35f, GraphicMetrics.laneScale(10f, 4f), 0.001f)
        assertTrue(GraphicMetrics.laneCell(30f, 3) <= 10f)
    }

    @Test
    fun 出口牌宽度双向可调且默认按文字自适应() {
        val textW = 80f
        assertEquals(80f, GraphicMetrics.exitWidth(118f, textW), 0.001f)
        assertEquals(60f, GraphicMetrics.exitWidth(60f, textW), 0.001f)
        assertEquals(160f, GraphicMetrics.exitWidth(160f, textW), 0.001f)
    }

    @Test
    fun 出口牌缩小后按宽度裁切文字() {
        assertTrue(GraphicMetrics.exitMaxChars(160f, 9f) > GraphicMetrics.exitMaxChars(60f, 9f))
        assertEquals(1, GraphicMetrics.exitMaxChars(8f, 9f))
    }

    @Test
    fun 等比图形调宽或调高任一维度均放大() {
        assertEquals(30f, GraphicMetrics.uniformSize(30f, 30f), 0.001f)
        assertTrue(GraphicMetrics.uniformSize(60f, 30f) > 30f)
        assertTrue(GraphicMetrics.uniformSize(30f, 60f) > 30f)
        assertEquals(GraphicMetrics.uniformSize(60f, 30f), GraphicMetrics.uniformSize(30f, 60f), 0.001f)
    }

    @Test
    fun 红绿灯调宽或调高任一维度均放大() {
        assertEquals(1f, GraphicMetrics.lightScale(57f, 30f), 0.001f)
        assertTrue(GraphicMetrics.lightScale(114f, 30f) > 1f)
        assertTrue(GraphicMetrics.lightScale(57f, 60f) > 1f)
    }
}
