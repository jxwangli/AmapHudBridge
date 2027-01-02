package com.amaphud.bridge.hud

import kotlin.math.max
import kotlin.math.min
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

    /** 多灯圆环横向半径：只随节点宽度（灯格）放大，受格宽 0.42 硬约束，永不重叠。默认 2灯9 / 3灯7.98 / 4灯5.985。 */
    fun lightRingRadiusX(width: Float, count: Int): Float {
        val n = count.coerceAtLeast(1)
        val cell = width / n
        return min(cell * 0.42f, 9f * width / 57f)
    }

    /** 多灯圆环纵向半径：只随节点高度放大，默认高度下保持历史正圆半径（2灯9 / 3灯7.98 / 4灯5.985）。 */
    fun lightRingRadiusY(height: Float, count: Int): Float {
        val n = count.coerceAtLeast(1)
        val base = min((57f / n) * 0.42f, 9f)
        return height * (base / 30f)
    }

    /** 圆环文字缩放：勾选「只缩圈不改字」时文字保持基准字号不随节点尺寸放大；几何封顶仍生效。 */
    fun lightTextScale(scale: Float, ringOnly: Boolean): Float = if (ringOnly) 1f else scale

    /** 多灯描边与文字缩放系数：随节点尺寸放大，但按圆环短半径封顶，防止符号溢出圆外。 */
    fun lightStrokeScale(width: Float, height: Float, count: Int): Float =
        minOf(
            lightScale(width, height),
            min(lightRingRadiusX(width, count), lightRingRadiusY(height, count)) / 7f,
        ).coerceAtLeast(0.35f)

    /** 圆内方向符字号：节点字号可整体调大，但受圆半径封顶，绝不溢出圆环。 */
    fun lightGlyphFontSize(base: Float, ringRadius: Float): Float =
        min(base, ringRadius * 1.30f).coerceAtLeast(1f)

    /** 倒计时数字字号：受格宽（不挤入相邻灯格）、圆环下方净空（不压圆环）与节点字号三重约束。 */
    fun lightCountdownFontSize(
        base: Float, cell: Float, maxDigits: Int, ringBottom: Float, baseline: Float,
    ): Float {
        val byWidth = cell * 0.92f / (0.6f * maxDigits.coerceAtLeast(1).toFloat())
        val byHeight = (baseline - ringBottom + 0.5f) / 0.72f
        return minOf(base, byWidth, byHeight).coerceAtLeast(1f)
    }

    /** 转向箭头横纵缩放基准：宽高独立驱动，图形严格落在节点框内。 */
    fun arrowUnitX(width: Float): Float = width / 100f
    fun arrowUnitY(height: Float): Float = height / 100f
    fun arrowStroke(width: Float, height: Float): Float = min(width, height) * 0.18f

    /** 车道箭头宽 / 高独立驱动：调宽只放大箭头横向，调高只放大箭头纵向，默认 94×24/3 车道均为 12。 */
    fun laneArrowWidth(width: Float, count: Int): Float = laneCell(width, count) * (2f / 3f)
    fun laneArrowHeight(height: Float): Float = height * 0.5f

    /** 车道箭头线与下划线宽度，随箭头宽高共同缩放（几何均值），默认 12×12 得 2.1。 */
    fun laneArrowStroke(width: Float, height: Float): Float =
        sqrt((width * height).coerceAtLeast(0f)) * 0.175f
    fun laneUnderlineHalf(arrowSize: Float, cell: Float): Float =
        min(arrowSize * (5f / 12f), cell * 0.42f)

    /** 徽标（限速牌/单灯事件）内切半轴：方形时为正圆，任意宽高均不溢出节点框。 */
    fun badgeRadiusX(width: Float, height: Float): Float = width / 2f
    fun badgeRadiusY(width: Float, height: Float): Float = height / 2f
    fun badgeStroke(width: Float, height: Float): Float = min(width, height) / 2f * (3.2f / 15f)

    /** 出口牌字号：受牌高约束，避免缩小节点后文字溢出上下边界。 */
    fun exitFontSize(rectHeight: Float, textSize: Float): Float =
        min(textSize, rectHeight * 0.85f).coerceAtLeast(1f)

    /** 单灯事件徽标内图标字号：节点字号可调大，但不超过内椭圆短半轴的两倍，绝不溢出圆标。 */
    fun badgeIconFontSize(width: Float, height: Float, scale: Float, base: Float): Float {
        val inner = (min(width, height) / 2f - 3.6f * scale).coerceAtLeast(0.5f)
        return min(base, inner * 2f * 0.85f).coerceAtLeast(1f)
    }
}
