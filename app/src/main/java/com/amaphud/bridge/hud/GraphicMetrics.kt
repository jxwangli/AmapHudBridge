package com.amaphud.bridge.hud

import kotlin.math.max
import kotlin.math.sqrt

/**
 * 图形组件尺寸几何：节点宽高直接决定图形实际大小；
 * 默认基线尺寸下保持历史视觉完全一致。
 */
object GraphicMetrics {
    const val LANE_DEFAULT_WIDTH = 94f
    const val LANE_DEFAULT_HEIGHT = 24f
    const val LANE_DEFAULT_CELL = 18f
    const val EXIT_DEFAULT_WIDTH = 118f

    /** 车道格宽随节点宽度线性变化，且不超过均分格宽。 */
    fun laneCell(width: Float, count: Int): Float {
        val n = count.coerceAtLeast(1)
        return (width * (LANE_DEFAULT_CELL / LANE_DEFAULT_WIDTH)).coerceAtMost(width / n)
    }

    /** 车道箭头缩放系数由宽、高共同决定，放大任一维度都会放大箭头。 */
    fun laneScale(width: Float, height: Float): Float =
        max(height / LANE_DEFAULT_HEIGHT, width / LANE_DEFAULT_WIDTH).coerceIn(0.35f, 2.5f)

    /** 出口牌宽度：超过默认基线时直接取节点宽度，缩小或默认时按文字自适应并受节点宽度约束。 */
    fun exitWidth(rectWidth: Float, textWidth: Float): Float =
        if (rectWidth > EXIT_DEFAULT_WIDTH) rectWidth else textWidth.coerceAtMost(rectWidth)

    /** 出口牌内可容纳的最大字符数，防止缩小节点后文字溢出边框。 */
    fun exitMaxChars(rectWidth: Float, fontSize: Float): Int =
        ((rectWidth - 6f) / (fontSize.coerceAtLeast(1f) * 0.6f)).toInt().coerceAtLeast(1)

    /** 等比图形基准尺寸：宽或高任一增大都会放大图形，默认方形下等于基线边长。 */
    fun uniformSize(width: Float, height: Float): Float =
        sqrt((width * height).coerceAtLeast(0f))

    /** 红绿灯缩放系数：宽或高任一增大都会放大灯圈与文字。 */
    fun lightScale(width: Float, height: Float): Float =
        max(height / 30f, width / 57f).coerceIn(0.35f, 2.5f)

    /** 多灯圆环半径：严格受格宽与节点高度约束，绝不重叠或溢出节点框。 */
    fun lightRingRadius(width: Float, height: Float, count: Int): Float {
        val cell = width / count.coerceAtLeast(1)
        return minOf(height * 0.30f, cell * 0.42f)
    }

    /** 多灯描边与文字缩放系数：随节点尺寸放大，但按圆环半径封顶，防止符号溢出圆外。 */
    fun lightStrokeScale(width: Float, height: Float, count: Int): Float =
        minOf(lightScale(width, height), lightRingRadius(width, height, count) / 7f)
            .coerceAtLeast(0.35f)
}
