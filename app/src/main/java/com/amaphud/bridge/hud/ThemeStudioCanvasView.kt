package com.amaphud.bridge.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.theme.ThemeNodeTree
import com.amaphud.bridge.theme.ThemeSpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 工作室画布 ↔ 真实预览之间的坐标变换（240×120 设计空间）。
 * 与 HudCanvasView.onDraw 的变换顺序严格一致：先 scale 并居中，再水平镜像，再旋转 180°。
 * 正向 toStage 用于把节点框画到叠加层；逆向 toContent 用于把触摸点还原成节点坐标。
 */
object ThemeStudioTransform {
    fun toStage(x: Float, y: Float, scale: Float, mirror: Boolean, rotation180: Boolean): Pair<Float, Float> {
        val sc = scale.coerceIn(0.5f, 2.0f)
        var px = x * sc + 120f * (1f - sc)
        var py = y * sc + 60f * (1f - sc)
        if (mirror) px = 240f - px
        if (rotation180) {
            px = 240f - px
            py = 120f - py
        }
        return px to py
    }

    fun toContent(x: Float, y: Float, scale: Float, mirror: Boolean, rotation180: Boolean): Pair<Float, Float> {
        val sc = scale.coerceIn(0.5f, 2.0f)
        var px = x
        var py = y
        if (rotation180) {
            px = 240f - px
            py = 120f - py
        }
        if (mirror) px = 240f - px
        return ((px - 120f * (1f - sc)) / sc) to ((py - 60f * (1f - sc)) / sc)
    }
}

/**
 * ThemeStudio 画布：上方为真实 HudCanvasView 渲染的草稿预览，下方叠加节点选框、角点缩放手柄
 * 与点选命中测试。支持单指移动、角点缩放、缩放视口与平移，坐标与 240×120 设计空间一致。
 */
class ThemeStudioCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    var onSelect: (String) -> Unit = {}
    var onGestureStart: () -> Unit = {}
    var onMove: (String, Float, Float) -> Unit = { _, _, _ -> }
    var onResize: (String, Int, Float, Float) -> Unit = { _, _, _, _ -> }
    var onGestureEnd: () -> Unit = {}

    private val hud = HudCanvasView(context)
    private val overlay = Overlay(context)
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
        color = Color.parseColor("#FF4CE8A8")
    }
    private val groupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.argb(150, 220, 230, 240)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFFFFFFF")
    }
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.parseColor("#FF4CE8A8")
    }

    private var spec = ThemeSpec()
    private var selectedId: String = ""
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var fit = 1f
    private var canvasLeft = 0f
    private var canvasTop = 0f
    private var dragId = ""
    private var dragCorner = -1
    private var lastDesignX = 0f
    private var lastDesignY = 0f

    // ---- 对齐吸附：拖动时贴齐画布中心/边缘与其它节点的边/中心，并显示参考线 ----
    private var snapLineX: Float? = null
    private var snapLineY: Float? = null
    private val snapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.parseColor("#FFFF4C9E")
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f, 4f), 0f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 12f
        color = Color.parseColor("#FF3D6EFF")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#FF3D6EFF")
    }
    private val workbenchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 11f
        color = Color.parseColor("#FF565D68")
    }

    init {
        setWillNotDraw(false)
        addView(hud)
        addView(overlay)
    }

    fun preview(spec: ThemeSpec, frame: HudFrame, selectedId: String) {
        this.spec = spec
        this.selectedId = selectedId
        // 镜像/旋转与投屏完全一致地预览；选框与拖拽通过 ThemeStudioTransform 做逆向坐标映射
        hud.update(frame, null, spec)
        relayout()
        overlay.invalidate()
    }

    fun setViewport(zoom: Float, panX: Float, panY: Float) {
        this.zoom = zoom.coerceIn(0.5f, 3f)
        this.panX = panX
        this.panY = panY
        relayout()
        overlay.invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        relayout()
    }

    private fun relayout() {
        if (width <= 0 || height <= 0) return
        fit = min(width / 240f, height / 120f)
        // 画布物理尺寸严格 2:1（真实投屏区）；spec.scale 只由 HudCanvasView 内部放大内容并裁切，
        // 与投屏完全一致，避免此处再乘一次导致画布边界跟着膨胀、上下留白难以分辨。
        val s = fit * zoom
        val cw = (240f * s).toInt().coerceAtLeast(1)
        val ch = (120f * s).toInt().coerceAtLeast(1)
        canvasLeft = (width - cw) / 2f + panX
        canvasTop = (height - ch) / 2f + panY
        val lp = FrameLayout.LayoutParams(cw, ch).apply {
            leftMargin = canvasLeft.toInt()
            topMargin = canvasTop.toInt()
        }
        hud.layoutParams = lp
        overlay.layoutParams = lp
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val label = "240 × 120 投屏区（外侧灰边不投屏）"
        val y = if (canvasTop >= 16f) canvasTop - 5f else (canvasTop + overlay.height + 14f).coerceAtMost(height - 4f)
        canvas.drawText(label, canvasLeft.coerceAtLeast(4f), y, workbenchPaint)
    }

    /** 屏幕物理坐标 → 画布设计坐标（240×120，未扣 scale / 镜像 / 旋转）。 */
    private fun toDesign(ev: MotionEvent): Pair<Float, Float> {
        val s = fit * zoom
        return ((ev.x - canvasLeft) / s) to ((ev.y - canvasTop) / s)
    }

    /** 画布设计坐标 → 节点内容坐标（逆 scale / 镜像 / 旋转）。 */
    private fun toContent(x: Float, y: Float): Pair<Float, Float> =
        ThemeStudioTransform.toContent(x, y, spec.scale, spec.mirror, spec.rotation180)

    private fun hitHandle(dx: Float, dy: Float): Int {
        val n = spec.nodes.firstOrNull { it.id == selectedId } ?: return -1
        val r = ThemeNodeTree.worldRect(n.id, spec.nodes) ?: return -1
        val tol = 10f / (fit * zoom * spec.scale.coerceIn(0.5f, 2f)).coerceAtLeast(0.01f) * 0.6f
        val pts = listOf(r.x to r.y, r.x + r.width to r.y, r.x + r.width to r.y + r.height, r.x to r.y + r.height)
        for ((i, p) in pts.withIndex()) {
            if (abs(dx - p.first) <= tol && abs(dy - p.second) <= tol) return i
        }
        return -1
    }

    private fun hitNode(dx: Float, dy: Float): String {
        val ordered = spec.nodes.sortedByDescending { it.zIndex }
        for (n in ordered) {
            if (!n.visible) continue
            val r = ThemeNodeTree.worldRect(n.id, spec.nodes) ?: continue
            if (r.contains(dx, dy)) return n.id
        }
        return ""
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val (sx, sy) = toDesign(ev)
            val (dx, dy) = toContent(sx, sy)
            val handle = hitHandle(dx, dy)
            val id = if (handle >= 0) selectedId else hitNode(dx, dy)
            if (id.isEmpty()) return false
            dragId = id
            dragCorner = handle
            lastDesignX = dx
            lastDesignY = dy
            onGestureStart()
            if (handle < 0 && id != selectedId) onSelect(id)
            return true
        }
        if (dragId.isEmpty()) return false
        val (sx, sy) = toDesign(ev)
        val (dx, dy) = toContent(sx, sy)
        val deltaX = dx - lastDesignX
        val deltaY = dy - lastDesignY
        lastDesignX = dx
        lastDesignY = dy
        when (ev.action) {
            MotionEvent.ACTION_MOVE -> {
                if (abs(deltaX) > 0.01f || abs(deltaY) > 0.01f) {
                    if (dragCorner >= 0) {
                        snapLineX = null; snapLineY = null
                        onResize(dragId, dragCorner, deltaX, deltaY)
                    } else {
                        val (sx, sy) = snappedDelta(dragId, deltaX, deltaY)
                        onMove(dragId, sx, sy)
                    }
                    overlay.invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragId = ""
                dragCorner = -1
                snapLineX = null
                snapLineY = null
                overlay.invalidate()
                onGestureEnd()
                return true
            }
        }
        return false
    }

    /** 吸附：节点左/中/右、上/中/下边接近参考线（画布中心/边缘、其它节点边/中心）3px 内时贴齐。 */
    private fun snappedDelta(id: String, deltaX: Float, deltaY: Float): Pair<Float, Float> {
        val r = ThemeNodeTree.worldRect(id, spec.nodes) ?: return deltaX to deltaY
        val refsX = mutableListOf(0f, 120f, 240f)
        val refsY = mutableListOf(0f, 60f, 120f)
        for (n in spec.nodes) {
            if (n.id == id || !n.visible) continue
            val o = ThemeNodeTree.worldRect(n.id, spec.nodes) ?: continue
            refsX += listOf(o.x, o.x + o.width, o.x + o.width / 2f)
            refsY += listOf(o.y, o.y + o.height, o.y + o.height / 2f)
        }
        val tol = 3f
        fun best(edge: Float, refs: List<Float>): Float? =
            refs.minByOrNull { abs(it - edge) }?.takeIf { abs(it - edge) <= tol }
        var sx = 0f
        var refX: Float? = null
        val lx = best(r.x + deltaX, refsX)
        val cx = best(r.x + r.width / 2f + deltaX, refsX)
        val rx = best(r.x + r.width + deltaX, refsX)
        when {
            lx != null -> { sx = lx - r.x; refX = lx }
            cx != null -> { sx = cx - r.width / 2f; refX = cx }
            rx != null -> { sx = rx - r.width; refX = rx }
        }
        var sy = 0f
        var refY: Float? = null
        val ty = best(r.y + deltaY, refsY)
        val cy = best(r.y + r.height / 2f + deltaY, refsY)
        val by = best(r.y + r.height + deltaY, refsY)
        when {
            ty != null -> { sy = ty - r.y; refY = ty }
            cy != null -> { sy = cy - r.height / 2f; refY = cy }
            by != null -> { sy = by - r.height; refY = by }
        }
        snapLineX = refX
        snapLineY = refY
        return (deltaX + sx) to (deltaY + sy)
    }

    private inner class Overlay(c: Context) : View(c) {
        override fun onDraw(canvas: Canvas) {
            val s = width / 240f
            if (s <= 0f) return
            fun stageRect(r: ThemeNodeTree.WorldRect): FloatArray {
                val a = ThemeStudioTransform.toStage(r.x, r.y, spec.scale, spec.mirror, spec.rotation180)
                val b = ThemeStudioTransform.toStage(r.x + r.width, r.y + r.height, spec.scale, spec.mirror, spec.rotation180)
                return floatArrayOf(
                    min(a.first, b.first) * s, min(a.second, b.second) * s,
                    max(a.first, b.first) * s, max(a.second, b.second) * s,
                )
            }
            for (n in spec.nodes) {
                if (!n.visible) continue
                val r = ThemeNodeTree.worldRect(n.id, spec.nodes) ?: continue
                val q = stageRect(r)
                val paint = if (n.component == "GROUP") groupPaint else outlinePaint
                canvas.drawRect(q[0], q[1], q[2], q[3], paint)
            }
            // 真实 240×120 投屏区边界，与外侧工作台灰底形成清晰分界
            canvas.drawRect(1f, 1f, width - 1f, height - 1f, borderPaint)
            val sel = spec.nodes.firstOrNull { it.id == selectedId }
            val content = sel?.let { ThemeNodeTree.worldRect(it.id, spec.nodes) } ?: return
            val q = stageRect(content)
            val (l, t, r, b) = listOf(q[0], q[1], q[2], q[3])
            val hs = 5f
            for ((hx, hy) in listOf(l to t, r to t, r to b, l to b)) {
                canvas.drawRect(hx - hs, hy - hs, hx + hs, hy + hs, handlePaint)
                canvas.drawRect(hx - hs, hy - hs, hx + hs, hy + hs, handleStroke)
            }
            // 对齐参考线（内容坐标经同一变换映射到屏幕）
            snapLineX?.let {
                val x = ThemeStudioTransform.toStage(it, 0f, spec.scale, spec.mirror, spec.rotation180).first * s
                canvas.drawLine(x, 0f, x, height.toFloat(), snapPaint)
            }
            snapLineY?.let {
                val y = ThemeStudioTransform.toStage(0f, it, spec.scale, spec.mirror, spec.rotation180).second * s
                canvas.drawLine(0f, y, width.toFloat(), y, snapPaint)
            }
            // 选中节点的坐标/尺寸标注（图像编辑器式 HUD 信息）
            canvas.drawText(
                "${content.x.toInt()},${content.y.toInt()} · ${content.width.toInt()}×${content.height.toInt()}",
                l, t - 4f, labelPaint,
            )
        }
    }
}
