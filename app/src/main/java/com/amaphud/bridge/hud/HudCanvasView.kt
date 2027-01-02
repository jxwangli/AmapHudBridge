package com.amaphud.bridge.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.HudTurnGlyph
import com.amaphud.bridge.theme.HudLayout
import com.amaphud.bridge.theme.HudPalette
import com.amaphud.bridge.theme.ThemeNodeSpec
import com.amaphud.bridge.theme.ThemeNodeTree
import com.amaphud.bridge.theme.ThemeSpec
import org.wulingcluster.sdk.NavMode
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 真车 HUD「中央对称水平三层带」渲染器，支持 V2 主题包、日夜自适应、4 种布局、
 * 13 色强调、0.5–2.0× 缩放、镜像/旋转/亮度，以及 TMC 路况条、多方向红绿灯、
 * 高速出口牌。统一按 240×120（2:1）基准等比居中缩放。
 */
class HudCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private data class AlertItem(val key: String, val label: String, val tone: Int, val icon: Int = ICON_CAMERA)

    private var frame: HudFrame = HudFrame.EMPTY
    private var theme: ThemeSpec = ThemeSpec()
    private var lastThemeSpec: String? = null
    private var cachedNodesRef: List<ThemeNodeSpec>? = null
    private var cachedNodeMap: Map<String, ThemeNodeSpec> = emptyMap()
    private val colorCache = HashMap<String, Int>(64)
    private var pinnedAlert: AlertItem? = null
    private var pinnedUntilMs = 0L

    // ---- 帧间插值：距离/进度/车速等连续量缓动过渡，其余字段随新帧直达 ----
    private var animFrom: HudFrame? = null
    private var animTo: HudFrame = HudFrame.EMPTY
    private var animStartMs = 0L
    private var animRunning = false
    private var lastShown: HudFrame = HudFrame.EMPTY

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        isFakeBoldText = true
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val head = Path()
    private val box = RectF()
    private val alertRelease = Runnable { invalidate() }

    fun update(frame: HudFrame, statusLine: String? = null, themeOverride: ThemeSpec? = null) {
        val now = SystemClock.uptimeMillis()
        val incoming = alertOf(frame)
        if (incoming != null) {
            pinnedAlert = incoming
            pinnedUntilMs = now + ALERT_MIN_HOLD_MS
        } else if (pinnedAlert != null && now >= pinnedUntilMs) {
            pinnedAlert = null
        }
        // 高德帧率 1~5Hz，连续量在 220ms 内缓动到新值，避免数字硬跳
        val shownNow = lastShown
        if (canSmooth(shownNow, frame)) {
            animFrom = shownNow
            animStartMs = now
            animRunning = true
            postInvalidateOnAnimation()
        } else {
            animRunning = false
        }
        animTo = frame
        this.frame = frame
        // 随帧主题串通常每帧相同：缓存已解析结果，避免持续导航时每帧重复解析主题 JSON
        val parsed = when {
            themeOverride != null -> themeOverride.also { lastThemeSpec = null }
            frame.themeSpec.isNotEmpty() && frame.themeSpec != lastThemeSpec ->
                ThemeSpec.fromCompactJson(frame.themeSpec)?.also { lastThemeSpec = frame.themeSpec }
            else -> null
        }
        if (parsed != null) theme = parsed
        removeCallbacks(alertRelease)
        if (pinnedAlert != null) postDelayed(alertRelease, ALERT_MIN_HOLD_MS)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (animRunning) {
            val from = animFrom
            if (from == null) {
                animRunning = false
            } else {
                val t = ((SystemClock.uptimeMillis() - animStartMs) / SMOOTH_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                this.frame = blend(from, animTo, smoothstep(t))
                if (t >= 1f) animRunning = false else postInvalidateOnAnimation()
            }
        }
        if (!animRunning) this.frame = animTo
        lastShown = this.frame
        super.onDraw(canvas)
        val night = theme.isNight(frame.dayNight)
        val pal = theme.resolvedPalette(night)
        canvas.drawColor(parse(pal.background))

        val baseScale = minOf(width / 240f, height / 120f)
        if (baseScale <= 0f) return
        canvas.save()
        if (theme.rotation180) canvas.rotate(180f, width / 2f, height / 2f)
        if (theme.mirror) {
            canvas.translate(width.toFloat(), 0f)
            canvas.scale(-1f, 1f)
        }
        val scale = baseScale * theme.scale
        canvas.translate((width - 240f * scale) / 2f, (height - 120f * scale) / 2f)
        canvas.scale(scale, scale)
        drawHudBand(canvas, 1f, night, pal)
        canvas.restore()

        if (theme.brightness < 100) {
            canvas.save()
            canvas.drawColor(Color.argb(((100 - theme.brightness) * 255f / 100f).toInt(), 0, 0, 0))
            canvas.restore()
        }
    }

    // ---------- 中央对称三层带（240×120 基准） ----------

    private fun drawHudBand(c: Canvas, s: Float, night: Boolean, pal: HudPalette) {
        if (frame.mode == NavMode.STANDBY) {
            paint.color = parse(pal.secondary)
            paint.textSize = 15f * s
            paint.textAlign = Paint.Align.CENTER
            c.drawText("等待高德导航数据", 120f * s, 62f * s, paint)
            paint.textAlign = Paint.Align.LEFT
            return
        }
        val navigating = frame.mode == NavMode.NAVIGATING
        val overspeed = frame.limitedSpeed > 0 && frame.speedKmh > frame.limitedSpeed
        val minimal = theme.layout == HudLayout.MINIMAL
        val pill = theme.layout == HudLayout.PILL

        if (pill) drawPillBackdrop(c, s, pal)

        fun zOf(vararg components: String): Int =
            components.maxOfOrNull { nodeFor(it, night, navigating)?.zIndex ?: 0 } ?: 0

        // 层序 Z 真正决定叠放：z 越大越晚绘制（越在上层）；默认全部为 0 时保持原三层带顺序
        val layers = ArrayList<Pair<Int, () -> Unit>>()
        // 1) 上层引导
        layers += zOf("GUIDE_ARROW", "GUIDE_DISTANCE", "GUIDE_ROAD", "LANE_ARROWS") to {
            drawUpperGuidance(c, s, navigating, night, pal, minimal)
        }
        if (!minimal && !pill && theme.showExit && frame.exitName.isNotEmpty()) {
            layers += zOf("EXIT_SIGN") to { drawExitSign(c, s, night, pal) }
        }
        if (navigating && frame.turnProgressPercent > 0 && !minimal) {
            layers += zOf("TURN_PROGRESS") to { drawTurnProgress(c, s, night, navigating, pal) }
        }
        if (navigating && !minimal) {
            layers += zOf("ROUTE_INFO") to { drawRouteInfo(c, s, night, navigating, pal) }
        }

        // 2) 中层核心仪表：限速 | 车速 | 灯态/事件（包围盒统一由节点 rect 推导，框即内容）
        val limitNode = nodeFor("SPEED_LIMIT", night, navigating)
        val limitRect = limitNode?.let { worldRectOf(it) }
        val lcx = ((limitRect?.x ?: 11f) + (limitRect?.width ?: 30f) / 2f) * s
        val lcy = ((limitRect?.y ?: 51f) + (limitRect?.height ?: 30f) / 2f) * s
        val lrx = GraphicMetrics.badgeRadiusX(limitRect?.width ?: 30f, limitRect?.height ?: 30f) * s
        val lry = GraphicMetrics.badgeRadiusY(limitRect?.width ?: 30f, limitRect?.height ?: 30f) * s
        layers += zOf("SPEED_LIMIT") to {
            drawCompactSpeedLimit(
                c, lcx, lcy, lrx, lry, frame.limitedSpeed, pal,
                limitNode?.textSize?.takeIf { it > 0f }?.times(s) ?: 0f,
                nodeFor("SPEED_LIMIT", night, navigating)?.colorFor(night).orEmpty(),
            )
        }
        val speedRect = nodeFor("SPEED_VALUE", night, navigating)?.let { worldRectOf(it) }
        val speedSize = (nodeFor("SPEED_VALUE", night, navigating)?.textSize?.takeIf { it > 0f } ?: 38f) * s
        val scx = ((speedRect?.x ?: 82f) + (speedRect?.width ?: 76f) / 2f) * s
        val sbase = ((speedRect?.y ?: 44f) + (speedRect?.height ?: 44f) * 0.78f) * s
        layers += zOf("SPEED_VALUE") to { drawCompactSpeed(c, scx, sbase, speedSize, overspeed, night, pal) }
        if (!minimal || frame.lightStatus != 0) {
            layers += zOf("TRAFFIC_LIGHT") to { drawCompactLightOrEvent(c, s, night, pal) }
        }

        // 3) 下层贴地 AR 光毯 / TMC 路况条
        if (!minimal) layers += zOf("GROUND_RIBBON") to { drawGroundRibbon(c, s, night, navigating, pal) }
        if (!minimal && theme.showTmc && frame.tmcSegments.isNotEmpty()) {
            layers += zOf("TMC_BAR") to { drawTmcBar(c, s, night, pal) }
        }
        // 「全数据」布局：底部增加一行道路 / 全程剩余 / ETA 状态栏（BAND 保持原三层带画面）
        if (theme.layout == HudLayout.FULL && !minimal) {
            layers += Int.MAX_VALUE to { drawFullFooter(c, s, night, pal, navigating) }
        }
        layers.sortBy { it.first }
        for ((_, draw) in layers) draw()
    }

    /** 全数据布局额外的底部信息行，带半透明底条保证与贴地光毯叠放时可读。 */
    private fun drawFullFooter(c: Canvas, s: Float, night: Boolean, pal: HudPalette, navigating: Boolean) {
        val parts = buildList {
            frame.road.takeIf { it.isNotEmpty() }?.let { add(it) }
            if (frame.routeRemainDis > 0) add(formatDistance(frame.routeRemainDis))
            frame.etaText.takeIf { it.isNotEmpty() }?.let { add(it) }
            if (navigating && frame.exitName.isNotEmpty()) add("出口 ${frame.exitName}")
        }
        if (parts.isEmpty()) return
        fillPaint.color = parse(pal.surface) and 0x00FFFFFF or 0xC0000000.toInt()
        c.drawRect(0f, 111f * s, 240f * s, 120f * s, fillPaint)
        paint.color = nodeColor("ROUTE_INFO", night, parse(pal.secondary))
        paint.textSize = fontSize("ROUTE_INFO", night, navigating, 8.5f, s)
        paint.textAlign = Paint.Align.CENTER
        c.drawText(fit(parts.joinToString(" · "), 34), 120f * s, 117.5f * s, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /** 上层：左转向箭头+距离+路名，右细线车道箭头排；巡航时左侧换为道路名。 */
    private fun drawUpperGuidance(c: Canvas, s: Float, navigating: Boolean, night: Boolean, pal: HudPalette, minimal: Boolean) {
        val primary = nodeColor("GUIDE_ARROW", night, parse(pal.primary))
        val glyph = HudTurnGlyph.fromIcon(frame.turnIcon, frame.roundAboutNum)
        if (navigating) {
            val arrowNode = nodeFor("GUIDE_ARROW", night, navigating)
            val arrowW = arrowNode?.width ?: 30f
            val arrowH = arrowNode?.height ?: 30f
            val arrowRect = arrowNode?.let { worldRectOf(it) }
            val arrowCx = (arrowRect?.let { it.x + it.width / 2f } ?: 22f)
            val arrowCy = (arrowRect?.let { it.y + it.height / 2f } ?: 19f)
            drawSolidNavArrow(
                c, glyph, arrowCx * s, arrowCy * s, arrowW * s, arrowH * s, primary,
                GraphicMetrics.arrowStroke(arrowW, arrowH) * s,
            )
            val distPos = nodePos("GUIDE_DISTANCE", 42f, 26f)
            val distSize = (nodeFor("GUIDE_DISTANCE", night, navigating)?.textSize?.takeIf { it > 0f } ?: 20f) * s
            paint.color = nodeColor("GUIDE_DISTANCE", night, parse(pal.primary))
            paint.textSize = distSize
            paint.textAlign = Paint.Align.LEFT
            c.drawText(formatDistance(frame.segRemainDis), distPos.first * s, distPos.second * s, paint)
            val roadPos = nodePos("GUIDE_ROAD", 42f, 38f)
            paint.color = nodeColor("GUIDE_ROAD", night, parse(pal.secondary))
            paint.textSize = fontSize("GUIDE_ROAD", night, navigating, 11f, s)
            c.drawText(fit(frame.nextRoad.ifEmpty { frame.road }, 9), roadPos.first * s, roadPos.second * s, paint)
        } else {
            val roadPos = nodePos("GUIDE_ROAD", 8f, 25f)
            val roadFs = fontSize("GUIDE_ROAD", night, navigating, 16f, s)
            paint.color = nodeColor("GUIDE_ROAD", night, parse(pal.primary))
            paint.textSize = roadFs
            paint.textAlign = Paint.Align.LEFT
            c.drawText(fit(frame.road.ifEmpty { "当前道路" }, 11), roadPos.first * s, roadPos.second * s, paint)
            paint.color = nodeColor("GUIDE_ROAD", night, parse(pal.guide))
            paint.textSize = (roadFs * 0.69f).coerceAtLeast(8f * s)
            c.drawText("道路巡航", roadPos.first * s, (roadPos.second + roadFs / s * 0.81f) * s, paint)
        }
        if (navigating && !minimal) drawCompactLaneArrows(c, s, night, pal)
    }

    /** 细线车道箭头排：白色细线箭头 + 推荐车道高亮与下方短横。区域由 LANE_ARROWS 节点控制。 */
    private fun drawCompactLaneArrows(c: Canvas, s: Float, night: Boolean, pal: HudPalette) {
        val count = frame.laneIcons.size.coerceAtMost(5)
        if (count == 0) return
        val rect = nodeFor("LANE_ARROWS", night, true)?.let { worldRectOf(it) }
        val rx = rect?.x ?: 140f
        val ry = rect?.y ?: 4f
        val rw = rect?.width ?: 94f
        val rh = rect?.height ?: 24f
        val cellDesign = GraphicMetrics.laneCell(rw, count)
        val cell = cellDesign * s
        val x0 = rx * s + rw * s - count * cell
        val cy = (ry + rh * 0.5f) * s
        val underlineY = (ry + rh * 0.92f) * s
        // 箭头宽高独立驱动：调宽/调高任一维度都放大对应方向，且不重叠、不溢出框
        val arrowW = GraphicMetrics.laneArrowWidth(rw, count) * s
        val arrowH = GraphicMetrics.laneArrowHeight(rh) * s
        val arrowStroke = GraphicMetrics.laneArrowStroke(arrowW / s, arrowH / s) * s
        val underlineHalf = GraphicMetrics.laneUnderlineHalf(arrowW / s, cellDesign) * s
        val advised = frame.laneAdvised.indexOf(true)
        for (i in 0 until count) {
            val cx = x0 + (i + 0.5f) * cell
            val active = i == advised
            val color = if (active) nodeColor("LANE_ARROWS", night, parse(pal.guide)) else parse(pal.secondary)
            drawLaneArrow(c, HudTurnGlyph.fromIcon(frame.laneIcons[i]), cx, cy, arrowW, arrowH, color, arrowStroke)
            if (active) {
                strokePaint.color = color
                strokePaint.strokeWidth = arrowStroke * (2.4f / 2.1f)
                path.reset()
                path.moveTo(cx - underlineHalf, underlineY)
                path.lineTo(cx + underlineHalf, underlineY)
                c.drawPath(path, strokePaint)
            }
        }
    }

    /** 红圈限速牌：白底红圈黑字；内切于节点框，未指定字号时数字随短半轴自动适配。 */
    private fun drawCompactSpeedLimit(
        c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, limit: Int, pal: HudPalette,
        sizeOverride: Float = 0f, colorOverride: String = "",
    ) {
        if (limit <= 0) return
        val shortR = minOf(rx, ry)
        val accent = if (colorOverride.isEmpty()) null else parse(colorOverride)
        fillPaint.color = parse(pal.primary)
        box.set(cx - rx, cy - ry, cx + rx, cy + ry)
        c.drawOval(box, fillPaint)
        val stroke = shortR * (3.2f / 15f)
        val inset = shortR * (1.5f / 15f)
        strokePaint.color = accent ?: parse(pal.danger)
        strokePaint.strokeWidth = stroke
        box.set(cx - rx + inset, cy - ry + inset, cx + rx - inset, cy + ry - inset)
        c.drawOval(box, strokePaint)
        val fs = if (sizeOverride > 0f) sizeOverride.coerceIn(6f, shortR * 1.7f) else shortR
        paint.color = accent ?: parse(pal.background)
        paint.textSize = fs
        paint.textAlign = Paint.Align.CENTER
        c.drawText(limit.toString(), cx, cy + fs * 0.367f, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /** 超大车速居中，超速转红；节点覆盖色优先。 */
    private fun drawCompactSpeed(c: Canvas, cx: Float, baseline: Float, size: Float, overspeed: Boolean, night: Boolean, pal: HudPalette) {
        if (frame.speedKmh <= 0) return
        paint.color = nodeColor("SPEED_VALUE", night, if (overspeed) parse(pal.danger) else parse(pal.primary))
        paint.textSize = size
        paint.textAlign = Paint.Align.CENTER
        c.drawText(frame.speedKmh.toString(), cx, baseline, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /** 右侧灯态/事件：多方向红绿灯（≥2 项）时改为方向胶囊排，否则为单圆标 + 大倒计时。位置/颜色由 TRAFFIC_LIGHT 节点控制。 */
    private fun drawCompactLightOrEvent(c: Canvas, s: Float, night: Boolean, pal: HudPalette) {
        if (frame.lightItems.size >= 2) {
            drawMultiDirectionLights(c, s, night, pal)
            return
        }
        val alert = pinnedAlert ?: return
        val lightNode = nodeFor("TRAFFIC_LIGHT", night, frame.mode == NavMode.NAVIGATING)
        val lrect = lightNode?.let { worldRectOf(it) }
        val lx = lrect?.x ?: 153f
        val ly = lrect?.y ?: 51f
        val lw = lrect?.width ?: 57f
        val lh = lrect?.height ?: 30f
        val rx = GraphicMetrics.badgeRadiusX(lw, lh) * s
        val ry = GraphicMetrics.badgeRadiusY(lw, lh) * s
        val shortR = minOf(rx, ry)
        val cx = (lx + lw / 2f) * s
        val cy = (ly + lh / 2f) * s
        val k = (shortR / s / 15f).coerceIn(0.35f, 2.5f)
        val tone = nodeColor("TRAFFIC_LIGHT", night, toneColor(alert.tone, pal))
        fillPaint.color = parse(pal.surface)
        box.set(cx - rx, cy - ry, cx + rx, cy + ry)
        c.drawOval(box, fillPaint)
        strokePaint.color = tone
        strokePaint.strokeWidth = 2.6f * k * s
        val inset = 1.3f * k * s
        box.set(cx - rx + inset, cy - ry + inset, cx + rx - inset, cy + ry - inset)
        c.drawOval(box, strokePaint)

        if (alert.icon == ICON_LIGHT) {
            val lit = when (alert.tone) {
                TONE_DANGER -> 0
                TONE_CAUTION -> 1
                else -> 2
            }
            val ys = floatArrayOf(cy - 8.5f * k * s, cy, cy + 8.5f * k * s)
            val lampColors = intArrayOf(parse(pal.danger), parse(pal.camera), parse(pal.guide))
            for (i in 0..2) {
                val on = i == lit
                fillPaint.color = if (on) lampColors[i] else parse(pal.muted)
                c.drawCircle(cx, ys[i], if (on) 4.4f * k * s else 2.2f * k * s, fillPaint)
            }
        } else {
            fillPaint.color = tone
            val iconInset = 3.6f * k * s
            box.set(cx - rx + iconInset, cy - ry + iconInset, cx + rx - iconInset, cy + ry - iconInset)
            c.drawOval(box, fillPaint)
            val iconBase = lightNode?.textSize?.takeIf { it > 0f }
                ?: (19f * GraphicMetrics.lightTextScale(k, lightNode?.ringOnly == true))
            val iconFs = GraphicMetrics.badgeIconFontSize(lw, lh, k, iconBase) * s
            paint.color = parse(pal.background)
            paint.textSize = iconFs
            paint.textAlign = Paint.Align.CENTER
            c.drawText(if (alert.icon == ICON_WARN) "!" else "●", cx, cy + iconFs * 0.368f, paint)
            paint.textAlign = Paint.Align.LEFT
        }

        paint.color = tone
        paint.textSize = fontSize("TRAFFIC_LIGHT", night, frame.mode == NavMode.NAVIGATING, 21f, s)
        paint.textAlign = Paint.Align.LEFT
        c.drawText(fit(alert.label, 4), (lx + lw + 2f) * s, (ly + lh * 0.78f) * s, paint)
    }

    /** 巡航多方向红绿灯：按方向（左/直/右/掉头）排列圆标 + 倒计时。区域由 TRAFFIC_LIGHT 节点控制。 */
    private fun drawMultiDirectionLights(c: Canvas, s: Float, night: Boolean, pal: HudPalette) {
        val count = frame.lightItems.size.coerceAtMost(4)
        val node = nodeFor("TRAFFIC_LIGHT", night, frame.mode == NavMode.NAVIGATING)
        val rect = node?.let { worldRectOf(it) }
        val rx = rect?.x ?: 153f
        val ry = rect?.y ?: 51f
        val rw = rect?.width ?: 57f
        val rh = rect?.height ?: 30f
        val ringOnly = node?.ringOnly == true
        val cell = rw / count
        val cy = (ry + rh * 0.40f) * s
        val k = GraphicMetrics.lightStrokeScale(rw, rh, count)
        val textK = GraphicMetrics.lightTextScale(k, ringOnly)
        // 圆环横向/纵向独立驱动：调宽只放大横向、调高只放大纵向，任一维度都可看见变化
        val ringRxDesign = GraphicMetrics.lightRingRadiusX(rw, count)
        val ringRyDesign = GraphicMetrics.lightRingRadiusY(rh, count)
        val ringMinDesign = minOf(ringRxDesign, ringRyDesign)
        val ringRx = ringRxDesign * s
        val ringRy = ringRyDesign * s
        val numY = (ry + rh * 0.95f) * s
        // 字号：默认随 k 放大；勾选「只缩圈不改字」后锁定基准并仍按几何封顶
        val nodeFs = node?.textSize?.takeIf { it > 0f }
        val glyphFs = GraphicMetrics.lightGlyphFontSize(nodeFs ?: (9f * textK), ringMinDesign) * s
        val maxDigits = (0 until count).maxOfOrNull { (frame.lightItems[it] % 1000).toString().length } ?: 1
        val secFs = GraphicMetrics.lightCountdownFontSize(
            nodeFs ?: (11f * textK), cell, maxDigits,
            ringBottom = ry + rh * 0.40f + ringRyDesign,
            baseline = ry + rh * 0.95f,
        ) * s
        val dirLabels = arrayOf("•", "←", "↑", "→", "↩")
        for (i in 0 until count) {
            val encoded = frame.lightItems[i]
            val status = encoded / 1000
            val sec = encoded % 1000
            val dir = frame.lightDirs.getOrNull(i) ?: 0
            val tone = nodeColor("TRAFFIC_LIGHT", night, when (status) {
                1 -> parse(pal.danger)
                3 -> parse(pal.camera)
                else -> parse(pal.guide)
            })
            val cx = (rx + (i + 0.5f) * cell) * s
            fillPaint.color = parse(pal.surface)
            box.set(cx - ringRx, cy - ringRy, cx + ringRx, cy + ringRy)
            c.drawOval(box, fillPaint)
            strokePaint.color = tone
            strokePaint.strokeWidth = 1.8f * k * s
            val inset = 1.1f * k * s
            box.set(
                cx - maxOf(0.5f * s, ringRx - inset), cy - maxOf(0.5f * s, ringRy - inset),
                cx + maxOf(0.5f * s, ringRx - inset), cy + maxOf(0.5f * s, ringRy - inset),
            )
            c.drawOval(box, strokePaint)
            paint.color = tone
            paint.textSize = glyphFs
            paint.textAlign = Paint.Align.CENTER
            c.drawText(dirLabels[dir.coerceIn(0, 4)], cx, cy + glyphFs * 0.33f, paint)
            if (sec > 0) {
                paint.textSize = secFs
                c.drawText(sec.toString(), cx, numY, paint)
            }
        }
        paint.textAlign = Paint.Align.LEFT
    }

    /** 高速出口牌：远景绿色，临近（≤1000 m）转黄提醒。位置/颜色由 EXIT_SIGN 节点控制。 */
    private fun drawExitSign(c: Canvas, s: Float, night: Boolean, pal: HudPalette) {
        val near = frame.exitDistanceMeters in 1..1000
        val baseColor = if (near) parse(pal.camera) else parse(pal.guide)
        val color = nodeColor("EXIT_SIGN", night, baseColor)
        val raw = "出口 ${frame.exitName} ${frame.exitDirection}".trim()
        val rect = nodeFor("EXIT_SIGN", night, frame.mode == NavMode.NAVIGATING)?.let { worldRectOf(it) }
        val fs = GraphicMetrics.exitFontSize(
            rect?.height ?: 12f,
            nodeFor("EXIT_SIGN", night, frame.mode == NavMode.NAVIGATING)?.textSize?.takeIf { it > 0f } ?: 9f,
        ) * s
        val bx = (rect?.x ?: 8f) * s
        val by = (rect?.y ?: 41f) * s
        val bh = (rect?.height ?: 12f) * s
        val textW = 12f + raw.length * (fs / s) * 0.6f
        val bw = GraphicMetrics.exitWidth(rect?.width ?: GraphicMetrics.EXIT_DEFAULT_WIDTH, textW) * s
        val maxChars = GraphicMetrics.exitMaxChars(bw / s, fs / s)
        val text = fit(raw, maxChars)
        fillPaint.color = parse(pal.surface)
        box.set(bx, by, bx + bw, by + bh)
        c.drawRoundRect(box, 3f * s, 3f * s, fillPaint)
        strokePaint.color = color
        strokePaint.strokeWidth = 1f * s
        c.drawRoundRect(box, 3f * s, 3f * s, strokePaint)
        paint.color = color
        paint.textSize = fs
        paint.textAlign = Paint.Align.LEFT
        c.drawText(text, bx + 3f * s, by + bh * 0.75f, paint)
    }

    /** 转弯进度条（高德 nextRoadProgressPrecent）：距离数字下方平滑推进。位置由 TURN_PROGRESS 节点控制。 */
    private fun drawTurnProgress(c: Canvas, s: Float, night: Boolean, navigating: Boolean, pal: HudPalette) {
        val rect = nodeFor("TURN_PROGRESS", night, navigating)?.let { worldRectOf(it) }
        val x = (rect?.x ?: 42f) * s
        val y = (rect?.y ?: 42f) * s
        val w = (rect?.width ?: 62f) * s
        val h = (rect?.height?.takeIf { it > 0.5f } ?: 2.4f) * s
        fillPaint.color = parse(pal.muted)
        c.drawRect(x, y, x + w, y + h, fillPaint)
        fillPaint.color = nodeColor("TURN_PROGRESS", night, parse(pal.guide))
        c.drawRect(x, y, x + w * (frame.turnProgressPercent / 100f), y + h, fillPaint)
    }

    /** 全程剩余距离与预计到达（ROUTE_INFO）：此前已解析但从未绘制，现纳入主题节点。 */
    private fun drawRouteInfo(c: Canvas, s: Float, night: Boolean, navigating: Boolean, pal: HudPalette) {
        if (frame.routeRemainDis <= 0 && frame.etaText.isEmpty()) return
        val parts = buildList {
            if (frame.routeRemainDis > 0) add(formatDistance(frame.routeRemainDis))
            if (frame.etaText.isNotEmpty()) add(frame.etaText)
        }
        val text = fit(parts.joinToString(" · "), 20)
        val pos = nodePos("ROUTE_INFO", 140f, 44f, baselineRatio = 0.9f)
        paint.color = nodeColor("ROUTE_INFO", night, parse(pal.guide))
        paint.textSize = (nodeFor("ROUTE_INFO", night, navigating)?.textSize?.takeIf { it > 0f } ?: 11f) * s
        paint.textAlign = Paint.Align.LEFT
        c.drawText(text, pos.first * s, pos.second * s, paint)
    }

    /** TMC 路况分段进度条：7 种状态色 + 本车三角标记。 */
    private fun drawTmcBar(c: Canvas, s: Float, night: Boolean, pal: HudPalette) {
        val segs = frame.tmcSegments.take(64)
        if (segs.isEmpty()) return
        val tmcNode = nodeFor("TMC_BAR", night, frame.mode == NavMode.NAVIGATING)
        val tmcRect = tmcNode?.let { worldRectOf(it) }
        val x0 = (tmcRect?.x ?: 8f) * s
        val y0 = (tmcRect?.y ?: 86f) * s
        val totalW = (tmcNode?.width ?: 224f) * s
        val barH = (tmcNode?.height?.takeIf { it > 0.5f } ?: 3.4f) * s
        val cell = totalW / segs.size
        // 节点覆盖色驱动畅通/严重/事故色，未设置时保持原有 TMC 语义色表
        val accent = tmcNode?.colorFor(night).orEmpty()
        fun mix(a: Int, b: Int, t: Float): Int {
            val ar = Color.red(a); val ag = Color.green(a); val ab = Color.blue(a)
            val br = Color.red(b); val bg = Color.green(b); val bb = Color.blue(b)
            return Color.rgb(
                (ar + (br - ar) * t).roundToInt(),
                (ag + (bg - ag) * t).roundToInt(),
                (ab + (bb - ab) * t).roundToInt(),
            )
        }
        val freeFlow = if (accent.isEmpty()) parse(if (night) "#FF2FB86F" else "#FF18A058") else parse(accent)
        val severe = if (accent.isEmpty()) parse("#FFA8122B") else mix(parse(accent), parse(pal.danger), 0.7f)
        val incident = if (accent.isEmpty()) parse(if (night) "#FF4CA8E8" else "#FF1C7ED6") else mix(parse(accent), parse(pal.secondary), 0.55f)
        val colors = intArrayOf(
            parse(pal.muted),
            freeFlow,
            parse(pal.camera),
            parse(pal.danger),
            severe,
            incident,
            parse(pal.guide),
            parse(pal.secondary),
        )
        for (i in segs.indices) {
            fillPaint.color = colors[segs[i].coerceIn(0, 7)]
            c.drawRect(x0 + i * cell, y0, x0 + (i + 1) * cell - 0.6f * s, y0 + barH, fillPaint)
        }
        val markerX = x0 + totalW * (frame.tmcTraveledPercent / 100f)
        val markerK = (barH / s / 3.4f).coerceIn(0.5f, 4f)
        fillPaint.color = parse(pal.primary)
        head.reset()
        head.moveTo(markerX, y0 - 2f * markerK * s)
        head.lineTo(markerX - 3.2f * markerK * s, y0 - 6f * markerK * s)
        head.lineTo(markerX + 3.2f * markerK * s, y0 - 6f * markerK * s)
        head.close()
        c.drawPath(head, fillPaint)
    }

    /** 灵动岛胶囊背景。 */
    private fun drawPillBackdrop(c: Canvas, s: Float, pal: HudPalette) {
        fillPaint.color = parse(pal.surface)
        box.set(6f * s, 6f * s, 234f * s, 88f * s)
        c.drawRoundRect(box, 12f * s, 12f * s, fillPaint)
        strokePaint.color = parse(pal.guide)
        strokePaint.strokeWidth = 1.2f * s
        c.drawRoundRect(box, 12f * s, 12f * s, strokePaint)
    }

    /** 贴地 AR 光毯：青绿半透明透视路面 + 车道虚线 + 白色大箭头 / 本车三角。 */
    private fun drawGroundRibbon(c: Canvas, s: Float, night: Boolean, navigating: Boolean, pal: HudPalette) {
        // 节点化：位置/宽窄由 GROUND_RIBBON 节点推导，默认比例与历史硬编码一致
        val gRect = nodeFor("GROUND_RIBBON", night, navigating)?.let { worldRectOf(it) }
        val gy = gRect?.y ?: 92f
        val gw = gRect?.width ?: 176f
        val gh = gRect?.height ?: 28f
        val glyph = HudTurnGlyph.fromIcon(frame.turnIcon, frame.roundAboutNum)
        val bendScale = gw / 176f
        val bend = when (glyph) {
            HudTurnGlyph.LEFT, HudTurnGlyph.SHARP_LEFT, HudTurnGlyph.SLIGHT_LEFT -> -10f * bendScale * s
            HudTurnGlyph.RIGHT, HudTurnGlyph.SHARP_RIGHT, HudTurnGlyph.SLIGHT_RIGHT -> 10f * bendScale * s
            else -> 0f
        }
        val topY = gy * s
        val botY = (gy + gh) * s
        val lanes = frame.laneIcons.size.coerceIn(1, 5)
        val topHalf = gw * 0.1023f * s
        val botHalf = gw * 0.25f * s
        val cx = ((gRect?.x ?: 32f) + gw / 2f) * s

        fillPaint.color = nodeColor("GROUND_RIBBON", night, parse(pal.ribbon))
        path.reset()
        path.moveTo(cx + bend - topHalf, topY)
        path.lineTo(cx + bend + topHalf, topY)
        path.lineTo(cx + botHalf, botY)
        path.lineTo(cx - botHalf, botY)
        path.close()
        c.drawPath(path, fillPaint)

        val advised = frame.laneAdvised.indexOf(true)
        if (advised >= 0) {
            val f0 = advised.toFloat() / lanes
            val f1 = (advised + 1).toFloat() / lanes
            fillPaint.color = parse(pal.ribbonActive)
            path.reset()
            path.moveTo(cx + bend - topHalf + 2f * topHalf * f0, topY)
            path.lineTo(cx + bend - topHalf + 2f * topHalf * f1, topY)
            path.lineTo(cx - botHalf + 2f * botHalf * f1, botY)
            path.lineTo(cx - botHalf + 2f * botHalf * f0, botY)
            path.close()
            c.drawPath(path, fillPaint)
        }

        strokePaint.color = parse(pal.guide)
        strokePaint.strokeWidth = 1.8f * bendScale * s
        path.reset()
        path.moveTo(cx + bend - topHalf, topY)
        path.lineTo(cx - botHalf, botY)
        c.drawPath(path, strokePaint)
        path.reset()
        path.moveTo(cx + bend + topHalf, topY)
        path.lineTo(cx + botHalf, botY)
        c.drawPath(path, strokePaint)

        dashPaint.color = parse(pal.secondary)
        dashPaint.strokeWidth = 1.2f * bendScale * s
        dashPaint.pathEffect = DashPathEffect(floatArrayOf(3f * s, 3f * s), 0f)
        for (i in 1 until lanes) {
            val f = i.toFloat() / lanes
            path.reset()
            path.moveTo(cx + bend - topHalf + 2f * topHalf * f, topY + 1f * s)
            path.lineTo(cx - botHalf + 2f * botHalf * f, botY - 1f * s)
            c.drawPath(path, dashPaint)
        }
        dashPaint.pathEffect = null

        fillPaint.color = parse(pal.primary)
        // 本车箭头跟随 GROUND_RIBBON 节点位置与尺寸，拖动/缩放光毯时不脱离
        if (navigating) {
            val tipY = (gy + gh * 0.11f) * s
            val armY = (gy + gh * 0.46f) * s
            val stemY = (gy + gh * 0.75f) * s
            val outer = gw * 0.045f * s
            val inner = gw * 0.017f * s
            head.reset()
            head.moveTo(cx + bend * 0.35f, tipY)
            head.lineTo(cx - outer, armY)
            head.lineTo(cx - inner, armY)
            head.lineTo(cx - inner, stemY)
            head.lineTo(cx + inner, stemY)
            head.lineTo(cx + inner, armY)
            head.lineTo(cx + outer, armY)
            head.close()
            c.drawPath(head, fillPaint)
        } else {
            head.reset()
            head.moveTo(cx, (gy + gh * 0.39f) * s)
            head.lineTo(cx - gw * 0.034f * s, (gy + gh * 0.79f) * s)
            head.lineTo(cx + gw * 0.034f * s, (gy + gh * 0.79f) * s)
            head.close()
            c.drawPath(head, fillPaint)
        }
    }

    // ---------- V2 主题包节点覆盖 ----------

    private fun conditionMatches(condition: String, night: Boolean, navigating: Boolean): Boolean {
        if (condition.isBlank() || condition == "default") return true
        return condition.split('+').all { term ->
            when (term.trim()) {
                "day" -> !night
                "night" -> night
                "navigating" -> navigating
                "cruise" -> !navigating
                else -> true
            }
        }
    }

    /** 按 theme.nodes 引用缓存节点索引，避免每帧多次重建 HashMap。 */
    private fun nodeMap(): Map<String, ThemeNodeSpec> {
        val ref = theme.nodes
        if (ref !== cachedNodesRef) {
            cachedNodesRef = ref
            cachedNodeMap = ThemeNodeTree.byId(ref)
        }
        return cachedNodeMap
    }

    /** 累计父子局部坐标；使用缓存索引，避免每帧重复分配。 */
    private fun worldRectOf(node: ThemeNodeSpec): ThemeNodeTree.WorldRect? {
        val map = nodeMap()
        var x = node.x
        var y = node.y
        var cur = node.parentId
        var steps = 0
        val seen = HashSet<String>(listOf(node.id))
        while (cur.isNotEmpty() && seen.add(cur) && steps < ThemeNodeSpec.MAX_DEPTH) {
            val p = map[cur] ?: return null
            x += p.x
            y += p.y
            cur = p.parentId
            steps++
        }
        return if (cur.isNotEmpty()) null else ThemeNodeTree.WorldRect(x, y, node.width, node.height)
    }

    private fun nodeVisible(node: ThemeNodeSpec): Boolean {
        if (!node.visible) return false
        val map = nodeMap()
        var cur = node.parentId
        var steps = 0
        while (cur.isNotEmpty() && steps++ <= ThemeNodeSpec.MAX_DEPTH) {
            val parent = map[cur] ?: return false
            if (!parent.visible) return false
            cur = parent.parentId
        }
        return true
    }

    /** 同组件多节点时按层序 Z 取最上层节点，保证层序决定叠放与命中优先级。 */
    private fun nodeFor(component: String, night: Boolean, navigating: Boolean): ThemeNodeSpec? {
        var best: ThemeNodeSpec? = null
        for (n in theme.nodes) {
            if (n.component != component || !nodeVisible(n) || !conditionMatches(n.condition, night, navigating)) continue
            if (best == null || n.zIndex > best.zIndex) best = n
        }
        return best
    }

    private fun nodePos(
        component: String, defaultX: Float, defaultY: Float, baselineRatio: Float = 0f,
    ): Pair<Float, Float> {
        val n = nodeFor(component, theme.isNight(frame.dayNight), frame.mode == NavMode.NAVIGATING)
            ?: return defaultX to defaultY
        val rect = worldRectOf(n) ?: return defaultX to defaultY
        val ax = (n.anchor % 3) * 0.5f
        val ay = (n.anchor / 3) * 0.5f
        return (rect.x + rect.width * ax) to (rect.y + rect.height * (ay + baselineRatio))
    }

    private fun nodeColor(component: String, night: Boolean, fallback: Int): Int {
        val raw = nodeFor(component, night, frame.mode == NavMode.NAVIGATING)?.colorFor(night).orEmpty()
        return if (raw.isEmpty()) fallback else parse(raw)
    }

    /** 节点字号（设计空间 px → 物理 px）；节点未指定字号（0）时回退到默认值，保证既有布局不变。 */
    private fun fontSize(component: String, night: Boolean, navigating: Boolean, default: Float, s: Float): Float =
        (nodeFor(component, night, navigating)?.textSize?.takeIf { it > 0f } ?: default) * s

    // ---------- 实心圆角折线导航箭头（主引导） ----------

    private fun drawSolidNavArrow(
        c: Canvas, glyph: HudTurnGlyph, cx: Float, cy: Float, sizeX: Float, sizeY: Float,
        color: Int, stroke: Float,
    ) {
        val ux = GraphicMetrics.arrowUnitX(sizeX)
        val uy = GraphicMetrics.arrowUnitY(sizeY)
        strokePaint.color = color
        strokePaint.strokeWidth = stroke
        paint.color = color
        paint.style = Paint.Style.FILL
        path.reset()
        when (glyph) {
            HudTurnGlyph.STRAIGHT, HudTurnGlyph.UNKNOWN -> {
                val top = cy - 32 * uy
                path.moveTo(cx, cy + 48 * uy)
                path.lineTo(cx, top + 18 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx, top - 16 * uy, -Math.PI / 2, stroke)
            }
            HudTurnGlyph.LEFT, HudTurnGlyph.SHARP_LEFT -> {
                val stemX = cx + 14 * ux
                val bendY = if (glyph == HudTurnGlyph.SHARP_LEFT) cy + 16 * uy else cy - 12 * uy
                val r = 20 * min(ux, uy)
                path.moveTo(stemX, cy + 48 * uy)
                path.lineTo(stemX, bendY + r)
                path.quadTo(stemX, bendY, stemX - r, bendY)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 44 * ux, bendY, Math.PI, stroke)
            }
            HudTurnGlyph.RIGHT, HudTurnGlyph.SHARP_RIGHT -> {
                val stemX = cx - 14 * ux
                val bendY = if (glyph == HudTurnGlyph.SHARP_RIGHT) cy + 16 * uy else cy - 12 * uy
                val r = 20 * min(ux, uy)
                path.moveTo(stemX, cy + 48 * uy)
                path.lineTo(stemX, bendY + r)
                path.quadTo(stemX, bendY, stemX + r, bendY)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 44 * ux, bendY, 0.0, stroke)
            }
            HudTurnGlyph.SLIGHT_LEFT, HudTurnGlyph.KEEP_LEFT -> {
                path.moveTo(cx + 18 * ux, cy + 48 * uy)
                path.lineTo(cx - 14 * ux, cy - 16 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 26 * ux, cy - 34 * uy, -Math.PI * 0.68, stroke)
            }
            HudTurnGlyph.SLIGHT_RIGHT, HudTurnGlyph.KEEP_RIGHT -> {
                path.moveTo(cx - 18 * ux, cy + 48 * uy)
                path.lineTo(cx + 14 * ux, cy - 16 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 26 * ux, cy - 34 * uy, -Math.PI * 0.32, stroke)
            }
            HudTurnGlyph.U_TURN_LEFT, HudTurnGlyph.U_TURN_RIGHT -> {
                val dir = if (glyph == HudTurnGlyph.U_TURN_LEFT) -1f else 1f
                path.moveTo(cx - 18 * dir * ux, cy + 48 * uy)
                path.lineTo(cx - 18 * dir * ux, cy - 10 * uy)
                path.cubicTo(
                    cx - 18 * dir * ux, cy - 48 * uy,
                    cx + 26 * dir * ux, cy - 48 * uy,
                    cx + 26 * dir * ux, cy - 8 * uy,
                )
                path.lineTo(cx + 26 * dir * ux, cy + 28 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 26 * dir * ux, cy + 48 * uy, Math.PI / 2, stroke)
            }
            HudTurnGlyph.ROUNDABOUT -> {
                strokePaint.strokeWidth = stroke * 0.75f
                c.drawCircle(cx, cy + 4 * uy, 24 * min(ux, uy), strokePaint)
                drawSolidHead(c, cx + 38 * ux, cy - 22 * uy, -Math.PI * 0.28, stroke * 0.75f)
            }
            HudTurnGlyph.DESTINATION -> {
                path.moveTo(cx - 12 * ux, cy + 48 * uy)
                path.lineTo(cx - 12 * ux, cy - 44 * uy)
                c.drawPath(path, strokePaint)
                head.reset()
                head.moveTo(cx - 10 * ux, cy - 44 * uy)
                head.lineTo(cx + 40 * ux, cy - 28 * uy)
                head.lineTo(cx - 10 * ux, cy - 12 * uy)
                head.close()
                c.drawPath(head, paint)
            }
        }
    }

    private fun drawSolidHead(c: Canvas, tipX: Float, tipY: Float, angle: Double, stroke: Float) {
        val dx = cos(angle).toFloat()
        val dy = sin(angle).toFloat()
        val px = -dy
        val py = dx
        val back = stroke * 1.85f
        val half = stroke * 0.95f
        head.reset()
        head.moveTo(tipX, tipY)
        head.lineTo(tipX - dx * back + px * half, tipY - dy * back + py * half)
        head.lineTo(tipX - dx * back - px * half, tipY - dy * back - py * half)
        head.close()
        c.drawPath(head, paint)
    }

    /** 细线车道箭头（车道排使用，与真车细线条一致）；横向/纵向尺寸独立缩放。 */
    private fun drawLaneArrow(
        c: Canvas, glyph: HudTurnGlyph, cx: Float, cy: Float, sizeX: Float, sizeY: Float, color: Int, stroke: Float,
    ) {
        val ux = sizeX / 100f
        val uy = sizeY / 100f
        strokePaint.color = color
        strokePaint.strokeWidth = stroke
        paint.color = color
        path.reset()
        when (glyph) {
            HudTurnGlyph.LEFT, HudTurnGlyph.SHARP_LEFT -> {
                path.moveTo(cx + 18 * ux, cy + 46 * uy)
                path.lineTo(cx + 18 * ux, cy - 10 * uy)
                path.quadTo(cx + 18 * ux, cy - 34 * uy, cx - 8 * ux, cy - 34 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 36 * ux, cy - 34 * uy, Math.PI, stroke * 0.9f)
            }
            HudTurnGlyph.RIGHT, HudTurnGlyph.SHARP_RIGHT -> {
                path.moveTo(cx - 18 * ux, cy + 46 * uy)
                path.lineTo(cx - 18 * ux, cy - 10 * uy)
                path.quadTo(cx - 18 * ux, cy - 34 * uy, cx + 8 * ux, cy - 34 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 36 * ux, cy - 34 * uy, 0.0, stroke * 0.9f)
            }
            HudTurnGlyph.SLIGHT_LEFT, HudTurnGlyph.KEEP_LEFT -> {
                path.moveTo(cx + 16 * ux, cy + 46 * uy)
                path.lineTo(cx - 16 * ux, cy - 28 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 28 * ux, cy - 40 * uy, -Math.PI * 0.68, stroke * 0.9f)
            }
            HudTurnGlyph.SLIGHT_RIGHT, HudTurnGlyph.KEEP_RIGHT -> {
                path.moveTo(cx - 16 * ux, cy + 46 * uy)
                path.lineTo(cx + 16 * ux, cy - 28 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 28 * ux, cy - 40 * uy, -Math.PI * 0.32, stroke * 0.9f)
            }
            HudTurnGlyph.U_TURN_LEFT, HudTurnGlyph.U_TURN_RIGHT -> {
                val dir = if (glyph == HudTurnGlyph.U_TURN_LEFT) -1f else 1f
                path.moveTo(cx - 16 * dir * ux, cy + 46 * uy)
                path.lineTo(cx - 16 * dir * ux, cy - 8 * uy)
                path.quadTo(cx - 16 * dir * ux, cy - 38 * uy, cx + 20 * dir * ux, cy - 34 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 30 * dir * ux, cy - 20 * uy, dir * 0.9, stroke * 0.9f)
            }
            else -> {
                path.moveTo(cx, cy + 46 * uy)
                path.lineTo(cx, cy - 30 * uy)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx, cy - 42 * uy, -Math.PI / 2, stroke * 0.9f)
            }
        }
    }

    private fun toneColor(tone: Int, pal: HudPalette): Int = when (tone) {
        TONE_DANGER -> parse(pal.danger)
        TONE_CAUTION -> parse(pal.camera)
        else -> parse(pal.guide)
    }

    private fun parse(hex: String): Int {
        if (colorCache.size >= 256) colorCache.clear()
        return colorCache.getOrPut(hex) { runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE) }
    }

    private fun formatDistance(meters: Int): String = when {
        meters <= 0 -> "--"
        meters < 1000 -> "$meters m"
        else -> String.format(Locale.US, "%.1f km", meters / 1000f)
    }

    private fun fit(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars - 1) + "…"

    /** 事件性警示优先级：红灯倒计时 > 绿灯/黄灯 > 电子眼 > 安全设施预警。 */
    private fun alertOf(f: HudFrame): AlertItem? = when {
        f.lightStatus == 1 -> AlertItem(
            "red:${f.lightCountdownSec}",
            if (f.lightCountdownSec > 0) f.lightCountdownSec.toString() else "",
            TONE_DANGER, ICON_LIGHT,
        )
        f.lightStatus == 3 -> AlertItem(
            "amber:${f.lightCountdownSec}",
            if (f.lightCountdownSec > 0) f.lightCountdownSec.toString() else "",
            TONE_CAUTION, ICON_LIGHT,
        )
        f.lightStatus == 2 -> AlertItem(
            "green:${f.lightCountdownSec}",
            if (f.lightCountdownSec > 0) f.lightCountdownSec.toString() else "",
            TONE_INFO, ICON_LIGHT,
        )
        f.cameraDistanceMeters > 0 -> AlertItem(
            "camera:${f.cameraDistanceMeters / 10}",
            "${f.cameraDistanceMeters}m",
            TONE_CAUTION, ICON_CAMERA,
        )
        f.safetyType > 0 && f.safetyDistanceMeters > 0 -> AlertItem(
            "safety:${f.safetyType}:${f.safetyDistanceMeters / 10}",
            "${f.safetyDistanceMeters}m",
            TONE_CAUTION, ICON_WARN,
        )
        else -> null
    }

    /** 连续量只在「行进方向合理」时平滑：距离递减、进度递增；换路/重规划/模式切换直接跳变。 */
    private fun canSmooth(from: HudFrame, to: HudFrame): Boolean {
        if (from.type != HudFrame.TYPE_NAV || to.type != HudFrame.TYPE_NAV) return false
        if (from.mode != to.mode) return false
        // 引导图标/路名变化属于关键视觉跳变，立即切换不做过渡
        if (from.turnIcon != to.turnIcon || from.road != to.road || from.nextRoad != to.nextRoad) return false
        if (to.segRemainDis > from.segRemainDis || to.routeRemainDis > from.routeRemainDis) return false
        if (to.turnProgressPercent < from.turnProgressPercent) return false
        if (to.tmcTraveledPercent < from.tmcTraveledPercent) return false
        val changed = from.segRemainDis != to.segRemainDis || from.routeRemainDis != to.routeRemainDis ||
            from.turnProgressPercent != to.turnProgressPercent || from.tmcTraveledPercent != to.tmcTraveledPercent ||
            from.speedKmh != to.speedKmh || from.cameraDistanceMeters != to.cameraDistanceMeters ||
            from.safetyDistanceMeters != to.safetyDistanceMeters
        return changed
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)

    /** 只对连续量插值，其余字段直接取目标帧。 */
    private fun blend(from: HudFrame, to: HudFrame, t: Float): HudFrame {
        fun lerp(a: Int, b: Int): Int = a + ((b - a) * t).roundToInt()
        return to.copy(
            segRemainDis = lerp(from.segRemainDis, to.segRemainDis),
            routeRemainDis = lerp(from.routeRemainDis, to.routeRemainDis),
            turnProgressPercent = lerp(from.turnProgressPercent, to.turnProgressPercent),
            tmcTraveledPercent = lerp(from.tmcTraveledPercent, to.tmcTraveledPercent),
            speedKmh = lerp(from.speedKmh, to.speedKmh),
            cameraDistanceMeters = lerp(from.cameraDistanceMeters, to.cameraDistanceMeters),
            safetyDistanceMeters = lerp(from.safetyDistanceMeters, to.safetyDistanceMeters),
        )
    }

    companion object {
        private const val ALERT_MIN_HOLD_MS = 1_200L
        private const val SMOOTH_DURATION_MS = 220L
        private const val TONE_INFO = 0
        private const val TONE_CAUTION = 1
        private const val TONE_DANGER = 2
        private const val ICON_CAMERA = 0
        private const val ICON_LIGHT = 1
        private const val ICON_WARN = 2
    }
}
