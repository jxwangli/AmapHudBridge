package com.amaphud.bridge.theme

import kotlin.math.roundToInt

/**
 * 主题工作室状态（移植自 wuling_cluster 的 StudioState 核心工作流）：
 * 草稿与线上已应用主题隔离，支持节点树编辑、撤销/重做、手势合并为单条历史、
 * 日夜与场景模拟预览。只有显式「应用」才会改变正在运行的主题。
 */
class ThemeStudioState(initial: ThemeSpec) {
    private data class Step(val spec: ThemeSpec, val selection: String)

    private val undo = ArrayDeque<Step>()
    private val redo = ArrayDeque<Step>()
    private var gestureBase: Step? = null

    var applied: ThemeSpec = initial
        private set
    var draft: ThemeSpec = initial
        private set
    var selectedId: String = initial.nodes.firstOrNull { !it.locked }?.id.orEmpty()
        private set
    var dirty: Boolean = false
        private set
    /** 0 巡航 / 1 城市 / 2 高速，仅驱动工作室样例预览，不写真实输出。 */
    var scenario: Int = 0
    var previewDayNight: DayNightMode = initial.dayNight
    var zoom: Float = 1f
    var panX: Float = 0f
    var panY: Float = 0f

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()
    val selectedNode: ThemeNodeSpec? get() = draft.nodes.firstOrNull { it.id == selectedId }

    fun select(id: String) {
        selectedId = id
    }

    /** 拖拽开始时记录基线，拖拽结束只形成一条撤销记录。 */
    fun beginGesture() {
        if (gestureBase == null) gestureBase = Step(draft, selectedId)
    }

    fun commitGesture() {
        val base = gestureBase ?: return
        gestureBase = null
        if (base.spec != draft) {
            pushUndo(base)
            redo.clear()
            dirty = true
        }
    }

    fun mutate(block: (ThemeSpec) -> ThemeSpec): Boolean {
        val next = block(draft)
        if (next == draft) return false
        if (ThemeNodeTree.validate(next.nodes) != null) return false
        if (gestureBase == null) {
            pushUndo(Step(draft, selectedId))
            redo.clear()
        }
        draft = next
        dirty = true
        if (selectedId.isEmpty() || draft.nodes.none { it.id == selectedId }) {
            selectedId = draft.nodes.firstOrNull { !it.locked }?.id.orEmpty()
        }
        return true
    }

    fun editNode(id: String, block: (ThemeNodeSpec) -> ThemeNodeSpec): Boolean =
        mutate { spec -> spec.copy(nodes = spec.nodes.map { if (it.id == id) block(it) else it }) }

    fun replaceSpec(spec: ThemeSpec, keepHistory: Boolean = false) {
        if (ThemeNodeTree.validate(spec.nodes) != null) return
        if (!keepHistory) {
            undo.clear()
            redo.clear()
            gestureBase = null
        } else {
            pushUndo(Step(draft, selectedId))
            redo.clear()
        }
        draft = spec
        dirty = spec != applied
        if (draft.nodes.none { it.id == selectedId }) {
            selectedId = draft.nodes.firstOrNull { !it.locked }?.id.orEmpty()
        }
    }

    fun undo(): Boolean = history(back = true)
    fun redo(): Boolean = history(back = false)

    private fun history(back: Boolean): Boolean {
        commitGesture()
        val from = if (back) undo else redo
        val to = if (back) redo else undo
        val step = from.removeLastOrNull() ?: return false
        to.addLast(Step(draft, selectedId))
        draft = step.spec
        selectedId = step.selection
        dirty = draft != applied
        return true
    }

    private fun pushUndo(step: Step) {
        if (undo.size >= MAX_HISTORY) undo.removeFirst()
        undo.addLast(step)
    }

    fun addNode(component: String, parentId: String = ""): String? {
        val comp = component.uppercase()
        if (comp !in ThemeNodeSpec.COMPONENTS || draft.nodes.size >= ThemeNodeSpec.MAX_NODES) return null
        val cleanParent = parentId.takeIf { it.isNotEmpty() && draft.nodes.any { n -> n.id == it } }.orEmpty()
        if (cleanParent.isNotEmpty() && ThemeNodeTree.depth(cleanParent, draft.nodes) >= ThemeNodeSpec.MAX_DEPTH) return null
        val id = uniqueId("node")
        // 对齐 wuling 工作室规范：新子项从父级局部原点开始；各组件给合理默认尺寸
        val (w, h) = when (comp) {
            "GUIDE_ARROW", "TRAFFIC_LIGHT" -> 40f to 40f
            "SPEED_LIMIT" -> 26f to 26f
            "SPEED_VALUE" -> 60f to 28f
            "GUIDE_DISTANCE", "EXIT_SIGN" -> 60f to 16f
            "GUIDE_ROAD" -> 80f to 14f
            "LANE_ARROWS" -> 60f to 12f
            "TMC_BAR" -> 100f to 8f
            "TURN_PROGRESS" -> 80f to 10f
            "ROUTE_INFO" -> 80f to 24f
            "GROUND_RIBBON" -> 176f to 28f
            else -> 40f to 20f
        }
        val (lx, ly) = if (cleanParent.isNotEmpty()) 0f to 0f else 12f to 12f
        val node = ThemeNodeSpec(
            id = id, component = comp,
            x = lx, y = ly, width = w, height = h,
            parentId = cleanParent,
        )
        return if (mutate { it.copy(nodes = it.nodes + node) }) {
            select(id)
            id
        } else null
    }

    fun duplicateSelected(): String? {
        val src = selectedNode ?: return null
        val family = setOf(src.id) + ThemeNodeTree.descendants(src.id, draft.nodes)
        if (draft.nodes.size + family.size > ThemeNodeSpec.MAX_NODES) return null
        val idMap = family.associateWith { uniqueId("node") }
        val copied = draft.nodes.filter { it.id in family }.map { n ->
            n.copy(
                id = idMap.getValue(n.id),
                parentId = if (n.id == src.id) n.parentId else (idMap[n.parentId] ?: n.parentId),
                x = if (n.id == src.id) (n.x + 6f).coerceAtMost(280f) else n.x,
                y = if (n.id == src.id) (n.y + 6f).coerceAtMost(160f) else n.y,
                locked = false,
            )
        }
        val newRootId = idMap.getValue(src.id)
        return if (mutate { it.copy(nodes = it.nodes + copied) }) {
            select(newRootId)
            newRootId
        } else null
    }

    fun deleteSelected(): Boolean {
        val src = selectedNode ?: return false
        if (src.locked || ThemeNodeTree.ancestors(src.id, draft.nodes).any { a ->
                draft.nodes.firstOrNull { it.id == a }?.locked == true
            }
        ) return false
        val doomed = setOf(src.id) + ThemeNodeTree.descendants(src.id, draft.nodes)
        return mutate { spec ->
            spec.copy(nodes = spec.nodes.filterNot { it.id in doomed })
        }
    }

    /** 对齐选中节点：axis 0=水平居中 1=垂直居中 2=双轴居中；toParent 优先对齐父级容器。 */
    fun alignSelected(axis: Int, toParent: Boolean = false): Boolean {
        val node = selectedNode ?: return false
        val r = ThemeNodeTree.worldRect(node.id, draft.nodes) ?: return false
        val parentId = node.parentId
        val bounds = if (toParent && parentId.isNotEmpty()) {
            ThemeNodeTree.worldRect(parentId, draft.nodes) ?: return false
        } else ThemeNodeTree.WorldRect(0f, 0f, 240f, 120f)
        val dx = if (axis == 0 || axis == 2) bounds.x + (bounds.width - r.width) / 2f - r.x else 0f
        val dy = if (axis == 1 || axis == 2) bounds.y + (bounds.height - r.height) / 2f - r.y else 0f
        if (dx == 0f && dy == 0f) return false
        return editNode(node.id) { n -> n.copy(x = (n.x + dx).roundToInt().toFloat(), y = (n.y + dy).roundToInt().toFloat()) }
    }

    /** 按画布世界坐标增量移动节点；父级累积偏移在拖拽期间不变，故世界增量即局部增量。 */
    fun moveByWorldDelta(id: String, dx: Float, dy: Float): Boolean =
        editNode(id) { n ->
            n.copy(
                x = clampField(n.x + dx, -40f, 280f),
                y = clampField(n.y + dy, -40f, 160f),
            )
        }

    /** 角点缩放：corner 0=左上 1=右上 2=右下 3=左下。 */
    fun resizeByWorldDelta(id: String, corner: Int, dx: Float, dy: Float): Boolean {
        val lx = dx
        val ly = dy
        return editNode(id) { n ->
            val minSize = 4f
            val right = n.x + n.width
            val bottom = n.y + n.height
            val left = when (corner) {
                0, 3 -> clampField(n.x + lx, -40f, right - minSize)
                else -> n.x
            }
            val top = when (corner) {
                0, 1 -> clampField(n.y + ly, -40f, bottom - minSize)
                else -> n.y
            }
            val newRight = when (corner) {
                1, 2 -> clampField(right + lx, left + minSize, 280f)
                else -> right
            }
            val newBottom = when (corner) {
                2, 3 -> clampField(bottom + ly, top + minSize, 160f)
                else -> bottom
            }
            n.copy(x = left, y = top, width = newRight - left, height = newBottom - top)
        }
    }

    private fun uniqueId(prefix: String): String {
        val exists = draft.nodes.map { it.id }.toSet()
        var i = 1
        while (true) {
            val candidate = "${prefix}_${(System.currentTimeMillis() % 10000).toInt()}_${i}"
            if (candidate !in exists) return candidate
            i++
        }
    }

    private fun clampField(v: Float, min: Float, max: Float): Float = v.coerceIn(min, max).roundToInt().toFloat()

    fun apply(): ThemeSpec {
        commitGesture()
        applied = draft
        dirty = false
        return applied
    }

    /** 打开工作室时同步线上基线；baselineSeeded 表示草稿只是内置主题自动补的基准节点，不算未应用修改。 */
    fun markApplied(spec: ThemeSpec, baselineSeeded: Boolean = false) {
        applied = spec
        dirty = if (baselineSeeded) false else draft != applied
    }

    /** 应用/另存成功后：草稿即刚保存的线上主题（避免 JSON 往返归一化差异导致误判），清空未应用标记。 */
    fun markSaved(spec: ThemeSpec) {
        applied = spec
        draft = spec
        dirty = false
    }

    companion object {
        const val MAX_HISTORY = 60
    }
}
