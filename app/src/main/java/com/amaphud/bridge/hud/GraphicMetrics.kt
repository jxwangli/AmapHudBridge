package com.amaphud.bridge.hud

import kotlin.math.max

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
}
