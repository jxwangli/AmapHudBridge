package com.amaphud.bridge

import com.amaphud.bridge.hud.GraphicMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphicMetricsTest {
    @Test
    fun 车道箭头默认尺寸保持历史视觉() {
        assertEquals(18f, GraphicMetrics.laneCell(94f, 3), 0.001f)
        assertEquals(12f, GraphicMetrics.laneArrowWidth(94f, 3), 0.001f)
        assertEquals(12f, GraphicMetrics.laneArrowHeight(24f), 0.001f)
        assertEquals(2.1f, GraphicMetrics.laneArrowStroke(12f, 12f), 0.001f)
        assertEquals(1f, GraphicMetrics.laneScale(94f, 24f), 0.001f)
    }

    @Test
    fun 车道箭头调宽调高均真实放大() {
        val cell2 = GraphicMetrics.laneCell(188f, 3)
        val scaleW = GraphicMetrics.laneScale(188f, 24f)
        val scaleH = GraphicMetrics.laneScale(94f, 48f)
        assertEquals(36f, cell2, 0.001f)
        assertEquals(2f, scaleW, 0.001f)
        assertEquals(2f, scaleH, 0.001f)
        // 仅调宽：箭头横向变宽；仅调高：箭头纵向变高
        assertTrue(GraphicMetrics.laneArrowWidth(188f, 3) > GraphicMetrics.laneArrowWidth(94f, 3))
        assertTrue(GraphicMetrics.laneArrowHeight(48f) > GraphicMetrics.laneArrowHeight(24f))
        assertTrue(GraphicMetrics.laneArrowStroke(24f, 12f) > GraphicMetrics.laneArrowStroke(12f, 12f))
        assertTrue(GraphicMetrics.laneArrowStroke(12f, 24f) > GraphicMetrics.laneArrowStroke(12f, 12f))
    }

    @Test
    fun 车道箭头缩小受下限约束() {
        assertEquals(0.35f, GraphicMetrics.laneScale(10f, 4f), 0.001f)
        assertTrue(GraphicMetrics.laneCell(30f, 3) <= 10f)
        assertTrue(GraphicMetrics.laneArrowWidth(30f, 3) < 12f)
        assertTrue(GraphicMetrics.laneArrowHeight(4f) < 12f)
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
        for (count in 2..4) {
            assertTrue(
                "count=$count",
                GraphicMetrics.lightRingRadiusX(114f, count) > GraphicMetrics.lightRingRadiusX(57f, count),
            )
            assertTrue(
                "count=$count",
                GraphicMetrics.lightRingRadiusY(60f, count) > GraphicMetrics.lightRingRadiusY(30f, count),
            )
        }
        for (count in 2..3) {
            assertTrue(GraphicMetrics.lightStrokeScale(114f, 30f, count) > GraphicMetrics.lightStrokeScale(57f, 30f, count))
            assertTrue(GraphicMetrics.lightStrokeScale(57f, 60f, count) > GraphicMetrics.lightStrokeScale(57f, 30f, count))
        }
        for (count in 1..4) {
            assertTrue(GraphicMetrics.lightStrokeScale(114f, 30f, count) >= GraphicMetrics.lightStrokeScale(57f, 30f, count))
            assertTrue(GraphicMetrics.lightStrokeScale(57f, 60f, count) >= GraphicMetrics.lightStrokeScale(57f, 30f, count))
        }
    }

    @Test
    fun 多灯圆环默认正圆且单维度可调不重叠不溢出() {
        // 默认基线保持 2 灯半径 9、3 灯 7.98、4 灯 5.985，且横纵相等维持正圆
        for ((count, r) in listOf(2 to 9f, 3 to 7.98f, 4 to 5.985f)) {
            assertEquals("count=$count rx", r, GraphicMetrics.lightRingRadiusX(57f, count), 0.001f)
            assertEquals("count=$count ry", r, GraphicMetrics.lightRingRadiusY(30f, count), 0.001f)
        }
        assertEquals(1f, GraphicMetrics.lightStrokeScale(57f, 30f, 2), 0.001f)
        assertEquals(1f, GraphicMetrics.lightStrokeScale(57f, 30f, 3), 0.001f)
        for (count in 1..4) {
            for (w in listOf(4f, 30f, 57f, 96f, 114f, 240f)) {
                for (h in listOf(4f, 20f, 30f, 48f, 60f, 120f)) {
                    val rx = GraphicMetrics.lightRingRadiusX(w, count)
                    val ry = GraphicMetrics.lightRingRadiusY(h, count)
                    assertTrue("rx=$rx cell=${w / count}", 2f * rx <= w / count + 0.001f)
                    assertTrue("ry=$ry h=$h", ry <= h * 0.30f + 0.001f)
                    assertTrue("ry=$ry h=$h", ry <= h * 0.40f + 0.001f)
                }
            }
        }
    }

    @Test
    fun 转向箭头与徽标几何严格不溢出节点框() {
        assertEquals(0.30f, GraphicMetrics.arrowUnitX(30f), 0.001f)
        assertEquals(0.30f, GraphicMetrics.arrowUnitY(30f), 0.001f)
        assertEquals(5.4f, GraphicMetrics.arrowStroke(30f, 30f), 0.001f)
        assertEquals(15f, GraphicMetrics.badgeRadiusX(30f, 60f), 0.001f)
        assertEquals(30f, GraphicMetrics.badgeRadiusY(30f, 60f), 0.001f)
        assertEquals(3.2f, GraphicMetrics.badgeStroke(30f, 30f), 0.001f)
        for (w in listOf(4f, 30f, 57f, 114f, 240f)) {
            for (h in listOf(4f, 12f, 30f, 60f, 120f)) {
                assertTrue(GraphicMetrics.arrowUnitX(w) * 44f <= w / 2f + 0.001f)
                assertTrue(GraphicMetrics.arrowUnitY(h) * 48f <= h / 2f + 0.001f)
                assertTrue(GraphicMetrics.badgeRadiusX(w, h) <= w / 2f + 0.001f)
                assertTrue(GraphicMetrics.badgeRadiusY(w, h) <= h / 2f + 0.001f)
            }
        }
    }

    @Test
    fun 车道箭头与出口牌字号受格宽框高约束() {
        assertEquals(9f, GraphicMetrics.exitFontSize(12f, 9f), 0.001f)
        assertTrue(GraphicMetrics.exitFontSize(4f, 9f) < 4f)
        assertEquals(1f, GraphicMetrics.exitFontSize(4f, 0f), 1f)
        for (count in 1..5) {
            for (w in listOf(4f, 94f, 188f, 240f)) {
                for (h in listOf(4f, 24f, 48f, 120f)) {
                    val cell = GraphicMetrics.laneCell(w, count)
                    val aw = GraphicMetrics.laneArrowWidth(w, count)
                    val ah = GraphicMetrics.laneArrowHeight(h)
                    assertTrue("aw=$aw cell=$cell", aw <= cell * (2f / 3f) + 0.001f)
                    assertTrue("ah=$ah h=$h", ah <= h * 0.50f + 0.001f)
                    assertTrue(GraphicMetrics.laneUnderlineHalf(aw, cell) <= cell * 0.42f + 0.001f)
                }
            }
        }
    }

    @Test
    fun 红绿灯大字号受圆环与灯格硬约束() {
        // 默认基线（字号未设置时的 9/11）保持不变
        val ring2 = minOf(GraphicMetrics.lightRingRadiusX(57f, 2), GraphicMetrics.lightRingRadiusY(30f, 2))
        val ring3 = minOf(GraphicMetrics.lightRingRadiusX(57f, 3), GraphicMetrics.lightRingRadiusY(30f, 3))
        assertEquals(9f, GraphicMetrics.lightGlyphFontSize(9f, ring2), 0.001f)
        assertEquals(9f, GraphicMetrics.lightGlyphFontSize(9f, ring3), 0.001f)
        assertEquals(11f, GraphicMetrics.lightCountdownFontSize(11f, 57f / 2f, 2, 51f + 12f + ring2, 51f + 28.5f), 0.001f)
        assertEquals(11f, GraphicMetrics.lightCountdownFontSize(11f, 57f / 3f, 2, 51f + 12f + ring3, 51f + 28.5f), 0.001f)
        // 截图场景：75×52 三灯、节点字号 26 → 方向符缩回圆内，倒计时不压圆环也不挤入邻格
        val ry = GraphicMetrics.lightRingRadiusY(52f, 3)
        val ringMin = minOf(GraphicMetrics.lightRingRadiusX(75f, 3), ry)
        val glyph = GraphicMetrics.lightGlyphFontSize(26f, ringMin)
        assertTrue(glyph < 26f)
        assertTrue(glyph <= ringMin * 2f + 0.001f)
        val sec = GraphicMetrics.lightCountdownFontSize(26f, 75f / 3f, 2, 33f + 52f * 0.40f + ry, 33f + 52f * 0.95f)
        assertTrue(sec < 26f)
        assertTrue(sec * 0.6f * 2f <= 75f / 3f * 0.92f + 0.001f)
        assertTrue(33f + 52f * 0.95f - sec * 0.72f >= 33f + 52f * 0.40f + ry - 0.5f - 0.001f)
    }

    @Test
    fun 只缩圈不改字锁定字号基准且几何封顶仍生效() {
        assertEquals(1f, GraphicMetrics.lightTextScale(1.8f, true), 0.001f)
        assertEquals(1.8f, GraphicMetrics.lightTextScale(1.8f, false), 0.001f)
        // 3 灯放大到 114×60：关=字号随 k 放大；开=方向符/倒计时维持默认 9/11
        val w = 114f
        val h = 60f
        val count = 3
        val k = GraphicMetrics.lightStrokeScale(w, h, count)
        val ringMin = minOf(GraphicMetrics.lightRingRadiusX(w, count), GraphicMetrics.lightRingRadiusY(h, count))
        val cell = w / count
        val ringBottom = h * 0.40f + GraphicMetrics.lightRingRadiusY(h, count)
        val baseline = h * 0.95f
        val glyphOn = GraphicMetrics.lightGlyphFontSize(9f * GraphicMetrics.lightTextScale(k, true), ringMin)
        val glyphOff = GraphicMetrics.lightGlyphFontSize(9f * GraphicMetrics.lightTextScale(k, false), ringMin)
        assertEquals(9f, glyphOn, 0.001f)
        assertTrue(glyphOff > glyphOn)
        val secOn = GraphicMetrics.lightCountdownFontSize(
            11f * GraphicMetrics.lightTextScale(k, true), cell, 2, ringBottom, baseline,
        )
        val secOff = GraphicMetrics.lightCountdownFontSize(
            11f * GraphicMetrics.lightTextScale(k, false), cell, 2, ringBottom, baseline,
        )
        assertEquals(11f, secOn, 0.001f)
        assertTrue(secOff > secOn)
        // 单灯徽标：开=保持 19，关=随 k 放大；圆环变小仍封顶不溢出
        val badgeK = (minOf(w, h) / 30f).coerceIn(0.35f, 2.5f)
        assertEquals(
            19f,
            GraphicMetrics.badgeIconFontSize(w, h, badgeK, 19f * GraphicMetrics.lightTextScale(badgeK, true)),
            0.001f,
        )
        val big = GraphicMetrics.badgeIconFontSize(w, h, badgeK, 19f * GraphicMetrics.lightTextScale(badgeK, false))
        assertTrue(big > 19f)
        for (ww in listOf(30f, 57f, 240f)) {
            for (hh in listOf(20f, 30f, 120f)) {
                val rk = GraphicMetrics.lightStrokeScale(ww, hh, 3)
                val rm = minOf(GraphicMetrics.lightRingRadiusX(ww, 3), GraphicMetrics.lightRingRadiusY(hh, 3))
                assertTrue(
                    GraphicMetrics.lightGlyphFontSize(9f * GraphicMetrics.lightTextScale(rk, true), rm) <= rm * 1.3f + 0.001f,
                )
            }
        }
    }

    @Test
    fun 红绿灯任意尺寸任意字号都不溢出() {
        for (count in 1..4) {
            for (w in listOf(30f, 57f, 75f, 120f, 240f)) {
                for (h in listOf(20f, 30f, 52f, 90f, 120f)) {
                    for (base in listOf(9f, 26f, 60f)) {
                        val rx = GraphicMetrics.lightRingRadiusX(w, count)
                        val ry = GraphicMetrics.lightRingRadiusY(h, count)
                        val ringMin = minOf(rx, ry)
                        val cell = w / count
                        val cy = h * 0.40f
                        val baseline = h * 0.95f
                        val glyph = GraphicMetrics.lightGlyphFontSize(base, ringMin)
                        val sec = GraphicMetrics.lightCountdownFontSize(base, cell, 2, cy + ry, baseline)
                        assertTrue("glyph=$glyph ring=$ringMin", glyph <= ringMin * 2f + 0.001f)
                        assertTrue("sec=$sec cell=$cell", sec * 0.6f * 2f <= cell * 0.92f + 0.001f)
                        assertTrue("sec=$sec ringBottom=${cy + ry} baseline=$baseline", baseline - sec * 0.72f >= cy + ry - 0.5f - 0.001f)
                    }
                }
            }
        }
        // 单灯事件图标：默认 19 不变，大字号受内椭圆短半轴封顶
        assertEquals(19f, GraphicMetrics.badgeIconFontSize(57f, 30f, 1f, 19f), 0.001f)
        assertTrue(GraphicMetrics.badgeIconFontSize(57f, 30f, 1f, 60f) < 60f)
        for (w in listOf(30f, 57f, 75f, 120f)) {
            for (h in listOf(20f, 30f, 52f, 90f)) {
                val k = (minOf(w, h) / 30f).coerceIn(0.35f, 2.5f)
                val fs = GraphicMetrics.badgeIconFontSize(w, h, k, 80f)
                assertTrue("fs=$fs w=$w h=$h", fs <= (minOf(w, h) / 2f - 3.6f * k) * 2f * 0.85f + 0.001f)
            }
        }
    }
}
