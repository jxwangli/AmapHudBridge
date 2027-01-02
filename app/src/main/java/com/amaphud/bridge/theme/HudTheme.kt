package com.amaphud.bridge.theme

import org.json.JSONArray
import org.json.JSONObject

/** 日夜模式：AUTO 跟随高德昼夜广播（10019）或本地时段，DAY/NIGHT 手动锁定。 */
enum class DayNightMode { AUTO, DAY, NIGHT }

/** 画布布局：BAND 三层带、FULL 全数据、MINIMAL 精简、PILL 灵动岛胶囊。 */
enum class HudLayout { BAND, FULL, MINIMAL, PILL }

/** 颜色统一使用 #RRGGBB 或 #AARRGGBB 字符串，便于主题包 JSON 直接描述。 */
data class HudPalette(
    val primary: String = "#FFFFFFFF",
    val secondary: String = "#FFDCE6F2",
    val guide: String = "#FF4CE8A8",
    val danger: String = "#FFFF4D4F",
    val camera: String = "#FFFFB020",
    val ribbon: String = "#444CE8A8",
    val ribbonActive: String = "#664CE8A8",
    val background: String = "#FF000000",
    val surface: String = "#FF101820",
    val muted: String = "#FF3C4754",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("primary", primary).put("secondary", secondary).put("guide", guide)
        .put("danger", danger).put("camera", camera).put("ribbon", ribbon)
        .put("ribbonActive", ribbonActive).put("background", background)
        .put("surface", surface).put("muted", muted)

    companion object {
        fun fromJson(o: JSONObject?, fallback: HudPalette = HudPalette()): HudPalette {
            if (o == null) return fallback
            fun s(key: String, def: String) = colorOr(o.optString(key, def), def)
            return HudPalette(
                primary = s("primary", fallback.primary),
                secondary = s("secondary", fallback.secondary),
                guide = s("guide", fallback.guide),
                danger = s("danger", fallback.danger),
                camera = s("camera", fallback.camera),
                ribbon = s("ribbon", fallback.ribbon),
                ribbonActive = s("ribbonActive", fallback.ribbonActive),
                background = s("background", fallback.background),
                surface = s("surface", fallback.surface),
                muted = s("muted", fallback.muted),
            )
        }
    }
}

/** 主题包 layout.json 中的单个绘制节点（V2 transform + components 的子集）。 */
data class ThemeNodeSpec(
    val id: String,
    val component: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val anchor: Int = 0,
    val zIndex: Int = 0,
    val visible: Boolean = true,
    val condition: String = "",
    val colorDay: String = "",
    val colorNight: String = "",
    val textSize: Float = 0f,
    /** V2 节点树父节点 ID；空表示根节点。局部坐标相对父节点。 */
    val parentId: String = "",
    /** 锁定节点仅限制工作室编辑，不影响实际渲染。 */
    val locked: Boolean = false,
    /** 红绿灯专用「只缩圈不改字」：节点尺寸只缩放圆环，方向符/倒计时字号保持基准。 */
    val ringOnly: Boolean = false,
) {
    fun colorFor(night: Boolean): String = if (night) colorNight.ifEmpty { colorDay } else colorDay

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("component", component)
        .put("transform", JSONObject().put("x", x.toInt()).put("y", y.toInt())
            .put("width", width.toInt().coerceAtLeast(1)).put("height", height.toInt().coerceAtLeast(1))
            .put("anchor", anchor))
        .put("zIndex", zIndex).put("visible", visible).put("condition", condition)
        .put("colorDay", colorDay).put("colorNight", colorNight).put("textSize", textSize)
        .apply {
            if (parentId.isNotEmpty()) put("parentId", parentId)
            if (locked) put("locked", true)
            if (ringOnly) put("ringOnly", true)
        }

    companion object {
        /** HudCanvasView 支持覆盖的绘制组件；GROUP 为不直接绘制的分组容器。 */
        val COMPONENTS = listOf(
            "GROUP", "GUIDE_ARROW", "GUIDE_DISTANCE", "GUIDE_ROAD", "LANE_ARROWS",
            "SPEED_LIMIT", "SPEED_VALUE", "TMC_BAR",
            "TRAFFIC_LIGHT", "EXIT_SIGN", "TURN_PROGRESS", "ROUTE_INFO", "GROUND_RIBBON",
        )
        /** 含文字、支持 textSize 字号覆盖的组件；其余为纯图形组件，字号设置不生效。 */
        val TEXT_COMPONENTS = setOf(
            "GUIDE_DISTANCE", "GUIDE_ROAD", "SPEED_LIMIT", "SPEED_VALUE",
            "TRAFFIC_LIGHT", "EXIT_SIGN", "ROUTE_INFO",
        )
        const val MAX_NODES = 24
        const val MAX_DEPTH = 32
    }
}

/** 主题节点树：父子累积变换、层级校验与选区操作（对应 ThemeStudio 的节点树规则）。 */
object ThemeNodeTree {
    data class WorldRect(val x: Float, val y: Float, val width: Float, val height: Float) {
        fun contains(px: Float, py: Float): Boolean =
            px >= x && px <= x + width && py >= y && py <= y + height
    }

    fun byId(nodes: List<ThemeNodeSpec>): Map<String, ThemeNodeSpec> = nodes.associateBy { it.id }

    fun children(parentId: String, nodes: List<ThemeNodeSpec>): List<ThemeNodeSpec> =
        nodes.filter { it.parentId == parentId }

    fun depth(id: String, nodes: List<ThemeNodeSpec>): Int {
        val map = byId(nodes)
        var cur = map[id]?.parentId.orEmpty()
        var d = 0
        val seen = HashSet<String>()
        while (cur.isNotEmpty() && seen.add(cur) && d <= ThemeNodeSpec.MAX_DEPTH) {
            d++
            cur = map[cur]?.parentId.orEmpty()
        }
        return d
    }

    fun worldRect(id: String, nodes: List<ThemeNodeSpec>): WorldRect? {
        val map = byId(nodes)
        val node = map[id] ?: return null
        var x = node.x
        var y = node.y
        var cur = node.parentId
        var steps = 0
        val seen = HashSet<String>(listOf(id))
        while (cur.isNotEmpty() && seen.add(cur) && steps < ThemeNodeSpec.MAX_DEPTH) {
            val p = map[cur] ?: return null
            x += p.x
            y += p.y
            cur = p.parentId
            steps++
        }
        if (cur.isNotEmpty()) return null
        return WorldRect(x, y, node.width, node.height)
    }

    fun ancestors(id: String, nodes: List<ThemeNodeSpec>): List<String> {
        val map = byId(nodes)
        val out = ArrayList<String>()
        var cur = map[id]?.parentId.orEmpty()
        while (cur.isNotEmpty() && out.size <= ThemeNodeSpec.MAX_DEPTH && cur !in out) {
            out.add(cur)
            cur = map[cur]?.parentId.orEmpty()
        }
        return out
    }

    fun descendants(id: String, nodes: List<ThemeNodeSpec>): Set<String> {
        val direct = children(id, nodes).map { it.id }
        val out = HashSet<String>(direct)
        val queue = ArrayDeque(direct)
        while (queue.isNotEmpty()) {
            val child = queue.removeFirst()
            for (g in children(child, nodes)) {
                if (out.add(g.id)) queue.addLast(g.id)
            }
        }
        return out
    }

    /** 返回非法原因；null 表示节点树合法（无环、父节点存在、层级不超限、ID 唯一）。 */
    fun validate(nodes: List<ThemeNodeSpec>): String? {
        val map = byId(nodes)
        if (map.size != nodes.size || nodes.any { it.id.isEmpty() }) return "节点 ID 为空或重复"
        for (n in nodes) {
            var cur = n.parentId
            var depth = 0
            val seen = HashSet<String>(listOf(n.id))
            while (cur.isNotEmpty()) {
                val parent = map[cur] ?: return "节点 ${n.id} 的 parentId 不存在：$cur"
                if (!seen.add(cur)) return "节点树存在循环引用：${n.id}"
                depth++
                if (depth > ThemeNodeSpec.MAX_DEPTH) return "节点层级超过 ${ThemeNodeSpec.MAX_DEPTH}：${n.id}"
                cur = parent.parentId
            }
        }
        return null
    }
}

/**
 * HUD 主题规格。既可由内置主题/手机网页设置生成，也可由 V2 `.wctheme.zip` 主题包解析得到。
 * 序列化后的 compactJson 随每帧下发，保证车机 HUD、TCP 显示端与手机网页完全同源。
 */
data class ThemeSpec(
    val id: String = "default_aurora",
    val name: String = "流光青绿",
    val version: String = "2.0.0",
    val palette: HudPalette = HudPalette(),
    val nightPalette: HudPalette? = null,
    val layout: HudLayout = HudLayout.BAND,
    val nodes: List<ThemeNodeSpec> = emptyList(),
    val scale: Float = 1f,
    val mirror: Boolean = false,
    val rotation180: Boolean = false,
    val brightness: Int = 100,
    val showTmc: Boolean = true,
    val showExit: Boolean = true,
    val dayNight: DayNightMode = DayNightMode.AUTO,
    /** -1 表示跟随主题自带配色；0..12 对应 BuiltinThemes.ACCENTS 的显式强调色覆盖。 */
    val accentIndex: Int = -1,
) {
    fun isNight(amapDayNight: Int = 0): Boolean = when (dayNight) {
        DayNightMode.DAY -> false
        DayNightMode.NIGHT -> true
        DayNightMode.AUTO -> when (amapDayNight) {
            1 -> false
            2 -> true
            else -> java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) !in 7..18
        }
    }

    fun resolvedPalette(night: Boolean): HudPalette {
        val base = if (night) nightPalette ?: palette.nightVariant() else palette
        if (accentIndex in BuiltinThemes.ACCENTS.indices) {
            val accent = BuiltinThemes.ACCENTS[accentIndex].second
            return base.copy(guide = accent, ribbon = tintRibbon(accent, 0x44), ribbonActive = tintRibbon(accent, 0x66))
        }
        return base
    }

    fun withSettings(
        layout: HudLayout = this.layout,
        scale: Float = this.scale,
        mirror: Boolean = this.mirror,
        rotation180: Boolean = this.rotation180,
        brightness: Int = this.brightness,
        showTmc: Boolean = this.showTmc,
        showExit: Boolean = this.showExit,
        dayNight: DayNightMode = this.dayNight,
        accentIndex: Int = this.accentIndex,
    ): ThemeSpec = copy(
        layout = layout, scale = scale.coerceIn(0.5f, 2.0f), mirror = mirror,
        rotation180 = rotation180, brightness = brightness.coerceIn(20, 100),
        showTmc = showTmc, showExit = showExit,
        dayNight = dayNight, accentIndex = accentIndex,
    )

    /** 随帧同步的紧凑 JSON，控制在 3 KB 内（TCP 单行上限 8 KB）。 */
    fun compactJson(): String {
        val o = JSONObject()
            .put("id", id).put("name", name).put("v", version)
            .put("lay", layout.name).put("s", scale)
            .put("m", mirror).put("rot", rotation180).put("bri", brightness)
            .put("tmc", showTmc).put("ext", showExit)
            .put("dn", dayNight.name).put("ac", accentIndex)
            .put("p", palette.toJson())
        nightPalette?.let { o.put("np", it.toJson()) }
        if (nodes.isNotEmpty()) {
            val arr = JSONArray()
            for (n in nodes.take(24)) arr.put(n.toJson())
            o.put("nodes", arr)
        }
        return o.toString()
    }

    companion object {
        fun fromCompactJson(raw: String?): ThemeSpec? {
            if (raw.isNullOrBlank() || raw.length > 6_000) return null
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val layout = runCatching { HudLayout.valueOf(o.optString("lay", "BAND")) }
                .getOrDefault(HudLayout.BAND)
            val dn = runCatching { DayNightMode.valueOf(o.optString("dn", "AUTO")) }
                .getOrDefault(DayNightMode.AUTO)
            val nodes = ArrayList<ThemeNodeSpec>()
            o.optJSONArray("nodes")?.let { arr ->
                for (i in 0 until arr.length().coerceAtMost(24)) {
                    val n = arr.optJSONObject(i) ?: continue
                    val t = n.optJSONObject("transform") ?: continue
                    nodes.add(
                        ThemeNodeSpec(
                            id = n.optString("id", "n$i"),
                            component = n.optString("component", ""),
                            x = t.optDouble("x", 0.0).toFloat().coerceIn(-40f, 280f),
                            y = t.optDouble("y", 0.0).toFloat().coerceIn(-40f, 160f),
                            width = t.optDouble("width", 240.0).toFloat().coerceIn(1f, 240f),
                            height = t.optDouble("height", 120.0).toFloat().coerceIn(1f, 120f),
                            anchor = t.optInt("anchor", 0).coerceIn(0, 8),
                            zIndex = n.optInt("zIndex", 0).coerceIn(-10, 10),
                            visible = n.optBoolean("visible", true),
                            condition = n.optString("condition", "").trim().take(40),
                            colorDay = colorOrEmpty(n.optString("colorDay", "")),
                            colorNight = colorOrEmpty(n.optString("colorNight", "")),
                            textSize = n.optDouble("textSize", 0.0).toFloat().coerceIn(0f, 60f),
                            parentId = n.optString("parentId", "").trim().take(40),
                            locked = n.optBoolean("locked", false),
                            ringOnly = n.optBoolean("ringOnly", false),
                        )
                    )
                }
            }
            return ThemeSpec(
                id = o.optString("id", "default_aurora"),
                name = o.optString("name", "自定义主题"),
                version = o.optString("v", "2.0.0"),
                palette = HudPalette.fromJson(o.optJSONObject("p")),
                nightPalette = o.optJSONObject("np")?.let { HudPalette.fromJson(it) },
                layout = layout,
                nodes = nodes,
                scale = o.optDouble("s", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                mirror = o.optBoolean("m", false),
                rotation180 = o.optBoolean("rot", false),
                brightness = o.optInt("bri", 100).coerceIn(20, 100),
                showTmc = o.optBoolean("tmc", true),
                showExit = o.optBoolean("ext", true),
                dayNight = dn,
                accentIndex = o.optInt("ac", -1).coerceIn(-1, BuiltinThemes.ACCENTS.lastIndex),
            )
        }
    }
}

internal fun HudPalette.nightVariant(): HudPalette = copy(
    primary = "#FFEAF4FF",
    secondary = "#FF9DB2C8",
    background = "#FF000000",
    surface = "#FF0A1018",
    ribbon = tintRibbon(guide, 0x30),
    ribbonActive = tintRibbon(guide, 0x4A),
)

/** 将 #AARRGGBB 的 guide 色转为带指定 alpha 的光毯底色。 */
fun tintRibbon(color: String, alpha: Int): String {
    val hex = color.removePrefix("#")
    val rgb = if (hex.length == 8) hex.substring(2) else hex.takeIf { it.length == 6 } ?: "4CE8A8"
    return "#" + alpha.toString(16).padStart(2, '0').uppercase() + rgb.uppercase()
}

private val HEX6 = Regex("[0-9A-F]{6}")
private val HEX8 = Regex("[0-9A-F]{8}")
private val THEME_ID_REGEX = Regex("[a-zA-Z0-9_-]{2,48}")

/** 校验并规范化颜色格式；非法值回退默认色。 */
fun colorOr(raw: String?, fallback: String): String {
    if (raw.isNullOrBlank()) return fallback
    val hex = raw.trim().uppercase().removePrefix("#")
    return when {
        hex.matches(HEX6) -> "#FF$hex"
        hex.matches(HEX8) -> "#$hex"
        else -> fallback
    }
}

/** 允许节点颜色留空（表示跟随主题配色），否则校验为 #RRGGBB / #AARRGGBB。 */
private fun colorOrEmpty(raw: String?): String {
    val s = raw?.trim().orEmpty()
    if (s.isEmpty()) return ""
    val hex = s.uppercase().removePrefix("#")
    return when {
        hex.matches(HEX6) -> "#FF$hex"
        hex.matches(HEX8) -> "#$hex"
        else -> ""
    }
}

/** 主题编辑：完整可编辑 JSON（日夜两套配色 + 节点覆盖），用于自定义主题持久化与网页编辑器。 */
fun ThemeSpec.toEditableJson(): JSONObject {
    val arr = JSONArray()
    for (n in nodes.take(ThemeNodeSpec.MAX_NODES)) arr.put(n.toJson())
    return JSONObject()
        .put("id", id).put("name", name).put("version", version)
        .put("layout", layout.name).put("dayNight", dayNight.name).put("accentIndex", accentIndex)
        .put("scale", scale).put("mirror", mirror).put("rotation180", rotation180)
        .put("brightness", brightness)
        .put("showTmc", showTmc).put("showExit", showExit)
        .put("palette", palette.toJson())
        .put("nightPalette", (nightPalette ?: palette.nightVariant()).toJson())
        .put("nodes", arr)
}

/** 解析主题编辑器提交的 JSON，严格钳制字段；返回 null 表示内容不合法。 */
fun themeFromEditableJson(obj: JSONObject?, fallback: ThemeSpec = BuiltinThemes.default()): ThemeSpec? {
    if (obj == null) return null
    val id = obj.optString("id", "").trim()
    if (id.isEmpty() || !id.matches(THEME_ID_REGEX)) return null
    val name = obj.optString("name", "").trim().take(48).ifEmpty { fallback.name }
    val layout = runCatching { HudLayout.valueOf(obj.optString("layout", fallback.layout.name).uppercase()) }
        .getOrDefault(fallback.layout)
    val dayNight = runCatching { DayNightMode.valueOf(obj.optString("dayNight", fallback.dayNight.name).uppercase()) }
        .getOrDefault(fallback.dayNight)
    val palette = HudPalette.fromJson(obj.optJSONObject("palette"), fallback.palette)
    val nightPalette = obj.optJSONObject("nightPalette")?.let { HudPalette.fromJson(it, fallback.nightPalette ?: fallback.palette.nightVariant()) }
        ?: fallback.nightPalette
    val scale = obj.optDouble("scale", fallback.scale.toDouble()).toFloat().coerceIn(0.5f, 2.0f)
    val brightness = obj.optInt("brightness", fallback.brightness).coerceIn(20, 100)
    val accentIndex = obj.optInt("accentIndex", fallback.accentIndex).coerceIn(-1, BuiltinThemes.ACCENTS.lastIndex)
    return ThemeSpec(
        id = id, name = name, version = obj.optString("version", fallback.version).take(24),
        palette = palette, nightPalette = nightPalette, layout = layout,
        nodes = parseEditableNodes(obj.optJSONArray("nodes")),
        scale = scale, mirror = obj.optBoolean("mirror", fallback.mirror),
        rotation180 = obj.optBoolean("rotation180", fallback.rotation180),
        brightness = brightness,
        showTmc = obj.optBoolean("showTmc", fallback.showTmc),
        showExit = obj.optBoolean("showExit", fallback.showExit),
        dayNight = dayNight, accentIndex = accentIndex,
    )
}

private fun parseEditableNodes(arr: JSONArray?): List<ThemeNodeSpec> {
    if (arr == null) return emptyList()
    val out = ArrayList<ThemeNodeSpec>()
    val ids = HashSet<String>()
    for (i in 0 until arr.length().coerceAtMost(ThemeNodeSpec.MAX_NODES)) {
        val n = arr.optJSONObject(i) ?: continue
        val component = n.optString("component", "").trim().uppercase()
        if (component !in ThemeNodeSpec.COMPONENTS) continue
        val nodeId = n.optString("id", "node_$i").trim().take(40).ifEmpty { "node_$i" }
        if (!ids.add(nodeId)) continue
        val t = n.optJSONObject("transform") ?: continue
        out.add(
            ThemeNodeSpec(
                id = nodeId,
                component = component,
                x = t.optDouble("x", 0.0).toFloat().coerceIn(-40f, 280f),
                y = t.optDouble("y", 0.0).toFloat().coerceIn(-40f, 160f),
                width = t.optDouble("width", 40.0).toFloat().coerceIn(4f, 240f),
                height = t.optDouble("height", 20.0).toFloat().coerceIn(4f, 120f),
                anchor = t.optInt("anchor", 0).coerceIn(0, 8),
                zIndex = n.optInt("zIndex", 0).coerceIn(-10, 10),
                visible = n.optBoolean("visible", true),
                condition = n.optString("condition", "").trim().take(40),
                colorDay = colorOrEmpty(n.optString("colorDay", "")),
                colorNight = colorOrEmpty(n.optString("colorNight", "")),
                textSize = n.optDouble("textSize", 0.0).toFloat().coerceIn(0f, 60f),
                parentId = n.optString("parentId", "").trim().take(40),
                locked = n.optBoolean("locked", false),
                ringOnly = n.optBoolean("ringOnly", false),
            )
        )
    }
    // 清理悬空或成环的父级引用，保证编辑器与渲染器始终处理合法节点树
    if (ThemeNodeTree.validate(out) == null) return out
    val byId = out.associateBy { it.id }
    return out.map { node ->
        var cur = node.parentId
        val seen = HashSet<String>(listOf(node.id))
        var steps = 0
        while (cur.isNotEmpty() && cur in byId && seen.add(cur) && steps <= ThemeNodeSpec.MAX_DEPTH) {
            cur = byId[cur]?.parentId.orEmpty()
            steps++
        }
        val clean = node.parentId.takeIf { cur.isEmpty() && it in ids && steps <= ThemeNodeSpec.MAX_DEPTH }.orEmpty()
        if (clean == node.parentId) node else node.copy(parentId = clean)
    }
}

/** 内置主题与 13 种预设强调色（对齐同类项目的主题色方案，按 HUD 配色校准）。 */
object BuiltinThemes {
    val ACCENTS: List<Pair<String, String>> = listOf(
        "流光青绿" to "#FF4CE8A8",
        "晴空蓝" to "#FF4CA8E8",
        "曜石黑" to "#FFC8D4E0",
        "熔岩橙" to "#FFFF8A3D",
        "樱花粉" to "#FFFF79A8",
        "星云紫" to "#FFB47CFF",
        "落日琥珀" to "#FFFFB020",
        "翡翠绿" to "#FF2FD68A",
        "朱砂红" to "#FFFF5A5A",
        "靛青蓝" to "#FF6C8CFF",
        "冰川青" to "#FF5CE0E8",
        "象牙白" to "#FFF2F6FA",
        "暮光棕" to "#FFD8A878",
    )

    /** 强调色下拉项：首项 -1 表示不覆盖，沿用主题包自身配色。 */
    val ACCENT_LABELS: List<String> = listOf("跟随主题配色") + ACCENTS.map { it.first }

    private val DEFAULT_PALETTE = HudPalette()

    private val DAY_PALETTE = HudPalette(
        primary = "#FF14202C",
        secondary = "#FF3D5266",
        guide = "#FF0E9A6C",
        danger = "#FFE03131",
        camera = "#FFE67700",
        ribbon = "#440E9A6C",
        ribbonActive = "#660E9A6C",
        background = "#FFF4F8FC",
        surface = "#FFE4EDF5",
        muted = "#FFB8C6D4",
    )

    private val NIGHT_PALETTE = HudPalette(
        primary = "#FFD8E8F8",
        secondary = "#FF7E9AB4",
        guide = "#FF36C48A",
        danger = "#FFE04848",
        camera = "#FFD99A18",
        ribbon = "#2C36C48A",
        ribbonActive = "#4836C48A",
        background = "#FF000000",
        surface = "#FF0B121A",
        muted = "#FF263340",
    )

    private val AMBER_PALETTE = HudPalette(
        primary = "#FFFFF4DE",
        secondary = "#FFD8BE96",
        guide = "#FFFFB020",
        danger = "#FFFF4D4F",
        camera = "#FFFF8A3D",
        ribbon = "#44FFB020",
        ribbonActive = "#66FFB020",
        background = "#FF0A0804",
        surface = "#FF1A140A",
        muted = "#FF44392A",
    )

    private val MONO_PALETTE = HudPalette(
        primary = "#FFFFFFFF",
        secondary = "#FFC0CAD4",
        guide = "#FFE6EEF6",
        danger = "#FFFF6B6B",
        camera = "#FFFFD166",
        ribbon = "#22FFFFFF",
        ribbonActive = "#3CFFFFFF",
        background = "#FF000000",
        surface = "#FF0E1216",
        muted = "#FF333B44",
    )

    val ALL: List<ThemeSpec> = listOf(
        ThemeSpec(id = "default_aurora", name = "流光青绿 · 默认", palette = DEFAULT_PALETTE),
        ThemeSpec(id = "day_clear", name = "白昼清晰", palette = DAY_PALETTE, dayNight = DayNightMode.DAY),
        ThemeSpec(id = "night_lowglare", name = "暗夜低眩", palette = NIGHT_PALETTE, dayNight = DayNightMode.NIGHT),
        ThemeSpec(id = "amber_classic", name = "琥珀经典", palette = AMBER_PALETTE, layout = HudLayout.PILL),
        ThemeSpec(id = "minimal_mono", name = "极简白线", palette = MONO_PALETTE, layout = HudLayout.MINIMAL),
    )

    fun default(): ThemeSpec = ALL.first()
    fun byId(id: String): ThemeSpec? = ALL.firstOrNull { it.id == id }

    /** 工作室基准节点：与 HudCanvasView 无节点覆盖时的默认布局一致（240×120 坐标系）。 */
    val BASELINE_NODES: List<ThemeNodeSpec> = listOf(
        ThemeNodeSpec("guide_arrow", "GUIDE_ARROW", 7f, 4f, 30f, 30f, anchor = 0),
        ThemeNodeSpec("guide_distance", "GUIDE_DISTANCE", 42f, 8f, 70f, 18f, anchor = 6),
        ThemeNodeSpec("guide_road", "GUIDE_ROAD", 42f, 20f, 90f, 18f, anchor = 6),
        ThemeNodeSpec("lane_arrows", "LANE_ARROWS", 140f, 4f, 94f, 24f, anchor = 0),
        ThemeNodeSpec("speed_limit", "SPEED_LIMIT", 11f, 51f, 30f, 30f, anchor = 4),
        ThemeNodeSpec("speed_value", "SPEED_VALUE", 82f, 44f, 76f, 44f, anchor = 4),
        ThemeNodeSpec("tmc_bar", "TMC_BAR", 8f, 86f, 224f, 4f, anchor = 0),
        ThemeNodeSpec("traffic_light", "TRAFFIC_LIGHT", 153f, 51f, 57f, 30f, anchor = 4),
        ThemeNodeSpec("exit_sign", "EXIT_SIGN", 8f, 41f, 110f, 12f, anchor = 0),
        ThemeNodeSpec("turn_progress", "TURN_PROGRESS", 42f, 42f, 62f, 2.4f, anchor = 0),
        ThemeNodeSpec("route_info", "ROUTE_INFO", 140f, 44f, 90f, 12f, anchor = 0),
        ThemeNodeSpec("ground_ribbon", "GROUND_RIBBON", 32f, 92f, 176f, 28f, anchor = 0),
    )
}

/**
 * 内置主题与未覆盖节点的主题不带任何节点；进入主题工作室时用基准节点补齐草稿，
 * 这样画布可直接点选/拖拽，而不是空画布。仅在草稿层补，不影响已应用主题。
 */
fun ThemeSpec.withBaselineNodes(): ThemeSpec =
    if (nodes.isEmpty()) copy(nodes = BuiltinThemes.BASELINE_NODES.map { it.copy() }) else this
