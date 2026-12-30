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
import org.wulingcluster.sdk.NavMode
import kotlin.math.cos
import kotlin.math.sin

/**
 * 依据 2025–2026 年真车 HUD 实拍（方程豹钛7、领克、极氪7X、小鹏 G7、极狐阿尔法 S5、
 * 腾势 N9、车萝卜后装实拍）抽象的共同图形语言，不是对某一台车或车机导航界面的照抄：
 *
 * 真车 HUD 的共同结构 —— 「中央对称水平三层带」：
 * 1) 上层引导：左上白色转向实心箭头 + 距离 + 路名；右上细线车道箭头排（推荐车道青蓝高亮）；
 * 2) 中层核心仪表：红圈限速在左、超大车速居中、三灯圆标与倒计时在右；
 * 3) 下层贴地 AR 光毯：青绿半透明透视路面 + 车道分隔 + 白色大箭头 + 本车三角。
 *
 * 巡航模式只撤掉转向箭头与车道排，车速、限速、灯态、光毯保持，
 * 上层左侧改为当前道路名。统一按 240×120（2:1）基准等比居中缩放，适配任意画布尺寸。
 */
class HudCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private data class AlertItem(val key: String, val label: String, val tone: Int, val icon: Int = ICON_CAMERA)

    private var frame: HudFrame = HudFrame.EMPTY
    private var pinnedAlert: AlertItem? = null
    private var pinnedUntilMs = 0L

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

    fun update(frame: HudFrame, statusLine: String? = null) {
        val now = SystemClock.uptimeMillis()
        val incoming = alertOf(frame)
        if (incoming != null) {
            pinnedAlert = incoming
            pinnedUntilMs = now + ALERT_MIN_HOLD_MS
        } else if (pinnedAlert != null && now >= pinnedUntilMs) {
            pinnedAlert = null
        }
        this.frame = frame
        removeCallbacks(alertRelease)
        if (pinnedAlert != null) postDelayed(alertRelease, ALERT_MIN_HOLD_MS)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        val scale = minOf(width / 240f, height / 120f)
        if (scale <= 0f) return
        canvas.save()
        canvas.translate((width - 240f * scale) / 2f, (height - 120f * scale) / 2f)
        canvas.scale(scale, scale)
        drawHudBand(canvas, 1f)
        canvas.restore()
    }

    // ---------- 真车 HUD 中央对称三层带（240×120 基准，宽屏等比放大） ----------

    /** s 为 240×120 基准到当前逻辑画布的缩放比例。 */
    private fun drawHudBand(c: Canvas, s: Float) {
        if (frame.mode == NavMode.STANDBY) {
            paint.color = COLOR_SECONDARY
            paint.textSize = 15f * s
            paint.textAlign = Paint.Align.CENTER
            c.drawText("等待高德导航数据", 120f * s, 62f * s, paint)
            paint.textAlign = Paint.Align.LEFT
            return
        }
        val navigating = frame.mode == NavMode.NAVIGATING
        val overspeed = frame.limitedSpeed > 0 && frame.speedKmh > frame.limitedSpeed

        // 1) 上层引导
        drawUpperGuidance(c, s, navigating)

        // 2) 中层核心仪表：限速 | 车速 | 灯态/事件
        drawCompactSpeedLimit(c, 26f * s, 66f * s, 15f * s, frame.limitedSpeed)
        drawCompactSpeed(c, 120f * s, 78f * s, 38f * s, overspeed)
        drawCompactLightOrEvent(c, s)

        // 3) 下层贴地 AR 光毯
        drawGroundRibbon(c, s, navigating)
    }

    /** 上层：左转向箭头+距离+路名，右细线车道箭头排；巡航时左侧换为道路名。 */
    private fun drawUpperGuidance(c: Canvas, s: Float, navigating: Boolean) {
        if (navigating) {
            val glyph = HudTurnGlyph.fromIcon(frame.turnIcon, frame.roundAboutNum)
            drawSolidNavArrow(c, glyph, 22f * s, 19f * s, 30f * s, COLOR_PRIMARY, 5.4f * s)
            paint.color = COLOR_PRIMARY
            paint.textSize = 20f * s
            paint.textAlign = Paint.Align.LEFT
            c.drawText(formatDistance(frame.segRemainDis), 42f * s, 26f * s, paint)
            paint.color = COLOR_SECONDARY
            paint.textSize = 11f * s
            c.drawText(fit(frame.nextRoad.ifEmpty { frame.road }, 9), 42f * s, 38f * s, paint)
        } else {
            paint.color = COLOR_PRIMARY
            paint.textSize = 16f * s
            paint.textAlign = Paint.Align.LEFT
            c.drawText(fit(frame.road.ifEmpty { "当前道路" }, 11), 8f * s, 25f * s, paint)
            paint.color = COLOR_GUIDE
            paint.textSize = 11f * s
            c.drawText("道路巡航", 8f * s, 38f * s, paint)
        }
        if (navigating) drawCompactLaneArrows(c, s)
    }

    /**
     * 细线车道箭头排（方程豹钛7 / 理想 / 高德车道级共性）：
     * 白色细线箭头 + 推荐车道青蓝高亮与下方短横，取代色块车道条。
     */
    private fun drawCompactLaneArrows(c: Canvas, s: Float) {
        val count = frame.laneIcons.size.coerceAtMost(5)
        if (count == 0) return
        val cell = 18f * s
        val x0 = 234f * s - count * cell
        val y = 8f * s
        val advised = frame.laneAdvised.indexOf(true)
        for (i in 0 until count) {
            val cx = x0 + (i + 0.5f) * cell
            val active = i == advised
            val color = if (active) COLOR_GUIDE else COLOR_SECONDARY
            drawLaneArrow(c, HudTurnGlyph.fromIcon(frame.laneIcons[i]), cx, y + 8f * s, 12f * s, color, 2.1f * s)
            if (active) {
                strokePaint.color = COLOR_GUIDE
                strokePaint.strokeWidth = 2.4f * s
                path.reset()
                path.moveTo(cx - 5f * s, y + 18f * s)
                path.lineTo(cx + 5f * s, y + 18f * s)
                c.drawPath(path, strokePaint)
            }
        }
    }

    /** 红圈限速牌：白底红圈黑字，与真车 HUD 交通标识一致。 */
    private fun drawCompactSpeedLimit(c: Canvas, cx: Float, cy: Float, r: Float, limit: Int) {
        if (limit <= 0) return
        fillPaint.color = COLOR_PRIMARY
        c.drawCircle(cx, cy, r, fillPaint)
        strokePaint.color = COLOR_DANGER
        strokePaint.strokeWidth = 3.2f * (r / 15f)
        c.drawCircle(cx, cy, r - 1.5f * (r / 15f), strokePaint)
        paint.color = Color.BLACK
        paint.textSize = 15f * (r / 15f)
        paint.textAlign = Paint.Align.CENTER
        c.drawText(limit.toString(), cx, cy + 5.5f * (r / 15f), paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /** 超大车速居中，超速转红。 */
    private fun drawCompactSpeed(c: Canvas, cx: Float, baseline: Float, size: Float, overspeed: Boolean) {
        if (frame.speedKmh <= 0) return
        paint.color = if (overspeed) COLOR_DANGER else COLOR_PRIMARY
        paint.textSize = size
        paint.textAlign = Paint.Align.CENTER
        c.drawText(frame.speedKmh.toString(), cx, baseline, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /**
     * 右侧灯态/事件：真车 HUD 的「圆标 + 大倒计时数字」形态。
     * 圆标内上红/中黄/下绿固定三灯位置，亮灯为实心大圆并带同色外圈，暗灯为细圈小点。
     */
    private fun drawCompactLightOrEvent(c: Canvas, s: Float) {
        val alert = pinnedAlert ?: return
        val cx = 186f * s
        val cy = 66f * s
        val r = 15f * s
        val tone = toneColor(alert.tone)
        fillPaint.color = 0xFF101820.toInt()
        c.drawCircle(cx, cy, r, fillPaint)
        strokePaint.color = tone
        strokePaint.strokeWidth = 2.6f * s
        c.drawCircle(cx, cy, r - 1.3f * s, strokePaint)

        if (alert.icon == ICON_LIGHT) {
            val lit = when (alert.tone) {
                TONE_DANGER -> 0
                TONE_CAUTION -> 1
                else -> 2
            }
            val ys = floatArrayOf(cy - 8.5f * s, cy, cy + 8.5f * s)
            val lampColors = intArrayOf(COLOR_DANGER, COLOR_CAMERA, COLOR_GUIDE)
            for (i in 0..2) {
                val on = i == lit
                fillPaint.color = if (on) lampColors[i] else 0xFF3C4754.toInt()
                c.drawCircle(cx, ys[i], if (on) 4.4f * s else 2.2f * s, fillPaint)
            }
        } else {
            fillPaint.color = tone
            c.drawCircle(cx, cy, r - 3.6f * s, fillPaint)
            paint.color = if (alert.icon == ICON_WARN) Color.BLACK else COLOR_PRIMARY
            paint.textSize = 19f * s
            paint.textAlign = Paint.Align.CENTER
            c.drawText(if (alert.icon == ICON_WARN) "!" else "●", cx, cy + 7f * s, paint)
            paint.textAlign = Paint.Align.LEFT
        }

        paint.color = tone
        paint.textSize = 21f * s
        paint.textAlign = Paint.Align.LEFT
        c.drawText(fit(alert.label, 4), 205f * s, 74f * s, paint)
    }

    /**
     * 贴地 AR 光毯：青绿半透明透视路面 + 车道虚线 + 白色大箭头 + 本车三角。
     * 对应极氪 7X / 小鹏 G7 / 汽车之家实拍的路面引导，不叠加行程条等小字。
     */
    private fun drawGroundRibbon(c: Canvas, s: Float, navigating: Boolean) {
        val glyph = HudTurnGlyph.fromIcon(frame.turnIcon, frame.roundAboutNum)
        val bend = when (glyph) {
            HudTurnGlyph.LEFT, HudTurnGlyph.SHARP_LEFT, HudTurnGlyph.SLIGHT_LEFT -> -10f * s
            HudTurnGlyph.RIGHT, HudTurnGlyph.SHARP_RIGHT, HudTurnGlyph.SLIGHT_RIGHT -> 10f * s
            else -> 0f
        }
        val topY = 92f * s
        val botY = 120f * s
        val lanes = frame.laneIcons.size.coerceIn(1, 5)
        val topHalf = 18f * s
        val botHalf = 44f * s
        val cx = 120f * s

        // 半透明青绿路面色块
        fillPaint.color = COLOR_RIBBON
        path.reset()
        path.moveTo(cx + bend - topHalf, topY)
        path.lineTo(cx + bend + topHalf, topY)
        path.lineTo(cx + botHalf, botY)
        path.lineTo(cx - botHalf, botY)
        path.close()
        c.drawPath(path, fillPaint)

        // 推荐车道更亮的一条透视带
        val advised = frame.laneAdvised.indexOf(true)
        if (advised >= 0) {
            val f0 = advised.toFloat() / lanes
            val f1 = (advised + 1).toFloat() / lanes
            fillPaint.color = COLOR_RIBBON_ACTIVE
            path.reset()
            path.moveTo(cx + bend - topHalf + 2f * topHalf * f0, topY)
            path.lineTo(cx + bend - topHalf + 2f * topHalf * f1, topY)
            path.lineTo(cx - botHalf + 2f * botHalf * f1, botY)
            path.lineTo(cx - botHalf + 2f * botHalf * f0, botY)
            path.close()
            c.drawPath(path, fillPaint)
        }

        // 两侧青绿边线
        strokePaint.color = COLOR_GUIDE
        strokePaint.strokeWidth = 1.8f * s
        path.reset()
        path.moveTo(cx + bend - topHalf, topY)
        path.lineTo(cx - botHalf, botY)
        c.drawPath(path, strokePaint)
        path.reset()
        path.moveTo(cx + bend + topHalf, topY)
        path.lineTo(cx + botHalf, botY)
        c.drawPath(path, strokePaint)

        // 车道分隔白色虚线
        dashPaint.color = COLOR_SECONDARY
        dashPaint.strokeWidth = 1.2f * s
        dashPaint.pathEffect = DashPathEffect(floatArrayOf(3f * s, 3f * s), 0f)
        for (i in 1 until lanes) {
            val f = i.toFloat() / lanes
            path.reset()
            path.moveTo(cx + bend - topHalf + 2f * topHalf * f, topY + 1f * s)
            path.lineTo(cx - botHalf + 2f * botHalf * f, botY - 1f * s)
            c.drawPath(path, dashPaint)
        }
        dashPaint.pathEffect = null

        // 贴地白色大箭头（导航时）/ 本车定位三角（巡航时）
        if (navigating) {
            fillPaint.color = COLOR_PRIMARY
            head.reset()
            head.moveTo(cx + bend * 0.35f, 95f * s)
            head.lineTo(cx - 8f * s, 105f * s)
            head.lineTo(cx - 3f * s, 105f * s)
            head.lineTo(cx - 3f * s, 113f * s)
            head.lineTo(cx + 3f * s, 113f * s)
            head.lineTo(cx + 3f * s, 105f * s)
            head.lineTo(cx + 8f * s, 105f * s)
            head.close()
            c.drawPath(head, fillPaint)
        } else {
            fillPaint.color = COLOR_PRIMARY
            head.reset()
            head.moveTo(cx, 103f * s)
            head.lineTo(cx - 6f * s, 114f * s)
            head.lineTo(cx + 6f * s, 114f * s)
            head.close()
            c.drawPath(head, fillPaint)
        }
    }

    // ---------- 实心圆角折线导航箭头（主引导） ----------

    private fun drawSolidNavArrow(
        c: Canvas, glyph: HudTurnGlyph, cx: Float, cy: Float, size: Float, color: Int, stroke: Float,
    ) {
        val u = size / 100f
        strokePaint.color = color
        strokePaint.strokeWidth = stroke
        paint.color = color
        paint.style = Paint.Style.FILL
        path.reset()
        when (glyph) {
            HudTurnGlyph.STRAIGHT, HudTurnGlyph.UNKNOWN -> {
                val top = cy - 32 * u
                path.moveTo(cx, cy + 48 * u)
                path.lineTo(cx, top + 18 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx, top - 16 * u, -Math.PI / 2, stroke)
            }
            HudTurnGlyph.LEFT, HudTurnGlyph.SHARP_LEFT -> {
                val stemX = cx + 14 * u
                val bendY = if (glyph == HudTurnGlyph.SHARP_LEFT) cy + 16 * u else cy - 12 * u
                val r = 20 * u
                path.moveTo(stemX, cy + 48 * u)
                path.lineTo(stemX, bendY + r)
                path.quadTo(stemX, bendY, stemX - r, bendY)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 44 * u, bendY, Math.PI, stroke)
            }
            HudTurnGlyph.RIGHT, HudTurnGlyph.SHARP_RIGHT -> {
                val stemX = cx - 14 * u
                val bendY = if (glyph == HudTurnGlyph.SHARP_RIGHT) cy + 16 * u else cy - 12 * u
                val r = 20 * u
                path.moveTo(stemX, cy + 48 * u)
                path.lineTo(stemX, bendY + r)
                path.quadTo(stemX, bendY, stemX + r, bendY)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 44 * u, bendY, 0.0, stroke)
            }
            HudTurnGlyph.SLIGHT_LEFT, HudTurnGlyph.KEEP_LEFT -> {
                path.moveTo(cx + 18 * u, cy + 48 * u)
                path.lineTo(cx - 14 * u, cy - 16 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 26 * u, cy - 34 * u, -Math.PI * 0.68, stroke)
            }
            HudTurnGlyph.SLIGHT_RIGHT, HudTurnGlyph.KEEP_RIGHT -> {
                path.moveTo(cx - 18 * u, cy + 48 * u)
                path.lineTo(cx + 14 * u, cy - 16 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 26 * u, cy - 34 * u, -Math.PI * 0.32, stroke)
            }
            HudTurnGlyph.U_TURN_LEFT, HudTurnGlyph.U_TURN_RIGHT -> {
                val dir = if (glyph == HudTurnGlyph.U_TURN_LEFT) -1f else 1f
                path.moveTo(cx - 18 * dir * u, cy + 48 * u)
                path.lineTo(cx - 18 * dir * u, cy - 10 * u)
                path.cubicTo(
                    cx - 18 * dir * u, cy - 56 * u,
                    cx + 26 * dir * u, cy - 56 * u,
                    cx + 26 * dir * u, cy - 8 * u,
                )
                path.lineTo(cx + 26 * dir * u, cy + 28 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 26 * dir * u, cy + 48 * u, Math.PI / 2, stroke)
            }
            HudTurnGlyph.ROUNDABOUT -> {
                strokePaint.strokeWidth = stroke * 0.75f
                c.drawCircle(cx, cy + 4 * u, 24 * u, strokePaint)
                drawSolidHead(c, cx + 38 * u, cy - 22 * u, -Math.PI * 0.28, stroke * 0.75f)
            }
            HudTurnGlyph.DESTINATION -> {
                path.moveTo(cx - 12 * u, cy + 48 * u)
                path.lineTo(cx - 12 * u, cy - 44 * u)
                c.drawPath(path, strokePaint)
                head.reset()
                head.moveTo(cx - 10 * u, cy - 44 * u)
                head.lineTo(cx + 40 * u, cy - 28 * u)
                head.lineTo(cx - 10 * u, cy - 12 * u)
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

    /** 细线车道箭头（车道排使用，与真车细线条一致）。 */
    private fun drawLaneArrow(
        c: Canvas, glyph: HudTurnGlyph, cx: Float, cy: Float, size: Float, color: Int, stroke: Float,
    ) {
        val u = size / 100f
        strokePaint.color = color
        strokePaint.strokeWidth = stroke
        paint.color = color
        path.reset()
        when (glyph) {
            HudTurnGlyph.LEFT, HudTurnGlyph.SHARP_LEFT -> {
                path.moveTo(cx + 18 * u, cy + 46 * u)
                path.lineTo(cx + 18 * u, cy - 10 * u)
                path.quadTo(cx + 18 * u, cy - 34 * u, cx - 8 * u, cy - 34 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 36 * u, cy - 34 * u, Math.PI, stroke * 0.9f)
            }
            HudTurnGlyph.RIGHT, HudTurnGlyph.SHARP_RIGHT -> {
                path.moveTo(cx - 18 * u, cy + 46 * u)
                path.lineTo(cx - 18 * u, cy - 10 * u)
                path.quadTo(cx - 18 * u, cy - 34 * u, cx + 8 * u, cy - 34 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 36 * u, cy - 34 * u, 0.0, stroke * 0.9f)
            }
            HudTurnGlyph.SLIGHT_LEFT, HudTurnGlyph.KEEP_LEFT -> {
                path.moveTo(cx + 16 * u, cy + 46 * u)
                path.lineTo(cx - 16 * u, cy - 28 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx - 28 * u, cy - 40 * u, -Math.PI * 0.68, stroke * 0.9f)
            }
            HudTurnGlyph.SLIGHT_RIGHT, HudTurnGlyph.KEEP_RIGHT -> {
                path.moveTo(cx - 16 * u, cy + 46 * u)
                path.lineTo(cx + 16 * u, cy - 28 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 28 * u, cy - 40 * u, -Math.PI * 0.32, stroke * 0.9f)
            }
            HudTurnGlyph.U_TURN_LEFT, HudTurnGlyph.U_TURN_RIGHT -> {
                val dir = if (glyph == HudTurnGlyph.U_TURN_LEFT) -1f else 1f
                path.moveTo(cx - 16 * dir * u, cy + 46 * u)
                path.lineTo(cx - 16 * dir * u, cy - 8 * u)
                path.quadTo(cx - 16 * dir * u, cy - 38 * u, cx + 20 * dir * u, cy - 34 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx + 30 * dir * u, cy - 20 * u, dir * 0.9, stroke * 0.9f)
            }
            else -> {
                path.moveTo(cx, cy + 46 * u)
                path.lineTo(cx, cy - 30 * u)
                c.drawPath(path, strokePaint)
                drawSolidHead(c, cx, cy - 42 * u, -Math.PI / 2, stroke * 0.9f)
            }
        }
    }

    private fun toneColor(tone: Int): Int = when (tone) {
        TONE_DANGER -> COLOR_DANGER
        TONE_CAUTION -> COLOR_CAMERA
        else -> COLOR_GUIDE
    }

    private fun formatDistance(meters: Int): String = when {
        meters <= 0 -> "--"
        meters < 1000 -> "$meters m"
        else -> String.format("%.1f km", meters / 1000f)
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

    companion object {
        private const val ALERT_MIN_HOLD_MS = 1_200L
        private const val TONE_INFO = 0
        private const val TONE_CAUTION = 1
        private const val TONE_DANGER = 2
        private const val ICON_CAMERA = 0
        private const val ICON_LIGHT = 1
        private const val ICON_WARN = 2

        private const val COLOR_PRIMARY = 0xFFFFFFFF.toInt()
        private const val COLOR_SECONDARY = 0xFFDCE6F2.toInt()
        private const val COLOR_DANGER = 0xFFFF4D4F.toInt()
        /** 推荐车道 / 光毯边线青绿（真车 AR 引导色）。 */
        private const val COLOR_GUIDE = 0xFF4CE8A8.toInt()
        /** 电子眼/黄灯警示黄 */
        private const val COLOR_CAMERA = 0xFFFFB020.toInt()
        /** 贴地光毯半透明青绿底 */
        private const val COLOR_RIBBON = 0x444CE8A8.toInt()
        /** 推荐车道更亮的青绿带 */
        private const val COLOR_RIBBON_ACTIVE = 0x664CE8A8.toInt()
    }
}
