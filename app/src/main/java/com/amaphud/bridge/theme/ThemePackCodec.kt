package com.amaphud.bridge.theme

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Wuling Cluster Theme V2 主题包（`.wctheme.zip`）解析与导出，按 240×120 HUD 画布适配。
 *
 * 包结构沿用 V2 约定：根部 `manifest.json`、`layout.json`、`resources.json`，
 * 图片放 `assets/`，日夜变体放 `variants/`，可选 `preview.png`。
 * 路径一律正斜杠且禁止穿越；resources 中的 SHA-256 逐项校验；节点 ID 唯一无环。
 */
object ThemePackCodec {
    const val SCHEMA_VERSION = 2
    const val MIN_RUNTIME = 2
    const val MAX_ZIP_BYTES = 4 * 1024 * 1024
    const val MAX_UNCOMPRESSED = 8 * 1024 * 1024
    const val MAX_ENTRIES = 128
    const val MAX_ENTRY_BYTES = 2 * 1024 * 1024
    const val MAX_NODES = 1000

    private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,128}$")
    private val SHA_PATTERN = Regex("^[a-fA-F0-9]{64}$")
    private val SAFE_PATH = Regex("^[A-Za-z0-9_./-]+$")

    data class ParsedPack(
        val spec: ThemeSpec,
        val manifest: JSONObject,
        val layout: JSONObject,
        val resources: JSONObject,
        val entries: Map<String, ByteArray>,
        val warnings: List<String> = emptyList(),
    )

    class InvalidPackException(message: String) : IllegalArgumentException(message)

    fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
    }

    /** 解析并校验主题包字节。失败抛 InvalidPackException，调用方据此拒绝导入。 */
    fun parse(bytes: ByteArray): ParsedPack {
        if (bytes.isEmpty() || bytes.size > MAX_ZIP_BYTES) {
            throw InvalidPackException("主题包为空或超过 ${MAX_ZIP_BYTES / 1024 / 1024} MB")
        }
        val entries = HashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (!isValidEntryPath(name)) throw InvalidPackException("主题包含非法路径：$name")
                if (entries.size >= MAX_ENTRIES) throw InvalidPackException("主题包条目过多")
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var n: Int
                while (zis.read(chunk).also { n = it } != -1) {
                    total += n
                    if (total > MAX_UNCOMPRESSED || buf.size() > MAX_ENTRY_BYTES) {
                        throw InvalidPackException("主题包解压体积超限")
                    }
                    buf.write(chunk, 0, n)
                }
                zis.closeEntry()
                if (!entry.isDirectory) entries[name] = buf.toByteArray()
                entry = zis.nextEntry
            }
        }
        val manifestBytes = entries["manifest.json"] ?: throw InvalidPackException("缺少 manifest.json")
        val layoutBytes = entries["layout.json"] ?: throw InvalidPackException("缺少 layout.json")
        val resourceBytes = entries["resources.json"] ?: throw InvalidPackException("缺少 resources.json")
        val manifest = parseJsonObject(manifestBytes, "manifest.json")
        val layout = parseJsonObject(layoutBytes, "layout.json")
        val resources = parseJsonObject(resourceBytes, "resources.json")

        val id = manifest.optString("id", "")
        if (!id.matches(ID_PATTERN)) throw InvalidPackException("manifest.id 非法：$id")
        val schema = manifest.optInt("schemaVersion", -1)
        if (schema != SCHEMA_VERSION) throw InvalidPackException("仅支持 schemaVersion=$SCHEMA_VERSION 主题包")
        val width = manifest.optInt("width", -1)
        val height = manifest.optInt("height", -1)
        if (width !in 32..4096 || height !in 32..2160) throw InvalidPackException("目标尺寸非法")
        val warnings = ArrayList<String>()
        if (width != 240 || height != 120) warnings.add("画布 ${width}×${height} 与 HUD 240×120 不一致，将等比映射")

        validateResources(resources, entries)
        validateNodes(layout, warnings)
        val variants = manifest.optJSONObject("variants")
        val nightVariant = variants?.optString("night", "")?.takeIf { it.startsWith("variants/") && it.endsWith(".json") }
            ?.let { entries[it] }?.let { parseJsonObject(it, "夜间变体") }
        val dayVariant = variants?.optString("day", "")?.takeIf { it.startsWith("variants/") && it.endsWith(".json") }
            ?.let { entries[it] }?.let { parseJsonObject(it, "日间变体") }

        val baseSpec = specFromPackage(manifest, layout)
        val dayNodes = decodeNodes(layout, dayVariant)
        val nightNodes = decodeNodes(layout, nightVariant)
        for ((label, nodes) in listOf("日间变体" to dayNodes, "夜间变体" to nightNodes)) {
            val err = ThemeNodeTree.validate(nodes)
            if (err != null) throw InvalidPackException("$label 节点树非法：$err")
        }
        val spec = baseSpec.copy(
            id = id,
            name = manifest.optString("name", baseSpec.name).ifEmpty { baseSpec.name },
            version = manifest.optString("version", "1.0.0"),
            palette = paletteFromVariant(dayVariant, "palette", baseSpec.palette),
            nightPalette = paletteFromVariant(nightVariant, "palette", baseSpec.nightPalette ?: baseSpec.palette.nightVariant()),
            nodes = if (nightNodes != dayNodes) {
                // 同时保留日/夜节点差异：以白昼节点为基准，用 condition 标注差异项
                mergeVariantNodes(dayNodes, nightNodes)
            } else dayNodes,
        )
        return ParsedPack(spec, manifest, layout, resources, entries, warnings)
    }

    /** 生成符合 V2 布局的 `.wctheme.zip` 字节，可再次被 parse 校验通过。 */
    fun exportZip(spec: ThemeSpec, previewPng: ByteArray? = null): ByteArray {
        val manifest = JSONObject()
            .put("id", spec.id).put("name", spec.name).put("schemaVersion", SCHEMA_VERSION)
            .put("minRuntime", MIN_RUNTIME).put("version", spec.version)
            .put("width", 240).put("height", 120).put("author", "AmapHudBridge")
            .put("description", "高德导航 HUD 240×120 主题包（V2 兼容）")
        val settings = JSONObject()
            .put("layout", spec.layout.name).put("scale", spec.scale)
            .put("mirror", spec.mirror).put("rotation180", spec.rotation180)
            .put("brightness", spec.brightness)
            .put("showTmc", spec.showTmc).put("showExit", spec.showExit)
            .put("dayNight", spec.dayNight.name)
            .put("accentIndex", spec.accentIndex)
            .put("palette", spec.palette.toJson())
        manifest.put("hud", settings)
        if (spec.nightPalette != null) {
            manifest.put("variants", JSONObject().put("night", "variants/night.json"))
        }

        val nodes = JSONArray()
        for (n in spec.nodes) nodes.put(n.toJson())
        val layout = JSONObject()
            .put("nodes", nodes)
            .put("hud", settings)

        val resourcesArr = JSONArray()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("layout.json"))
            zos.write(layout.toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            if (spec.nightPalette != null) {
                val night = JSONObject()
                    .put("palette", spec.nightPalette!!.toJson())
                    .put("nodes", nodes)
                zos.putNextEntry(ZipEntry("variants/night.json"))
                zos.write(night.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            if (previewPng != null && previewPng.size <= MAX_ENTRY_BYTES) {
                zos.putNextEntry(ZipEntry("preview.png"))
                zos.write(previewPng)
                zos.closeEntry()
                resourcesArr.put(
                    JSONObject().put("id", "preview.png").put("path", "preview.png")
                        .put("type", "image/png").put("size", previewPng.size)
                        .put("sha256", sha256(previewPng))
                )
            }
            zos.putNextEntry(ZipEntry("resources.json"))
            zos.write(JSONObject().put("resources", resourcesArr).toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    fun decodeNodes(layout: JSONObject, variant: JSONObject? = null): List<ThemeNodeSpec> {
        val arr = variant?.optJSONArray("nodes") ?: layout.optJSONArray("nodes") ?: return emptyList()
        val out = ArrayList<ThemeNodeSpec>(arr.length().coerceAtMost(MAX_NODES))
        for (i in 0 until arr.length().coerceAtMost(MAX_NODES)) {
            val obj = arr.optJSONObject(i) ?: continue
            val t = obj.optJSONObject("transform") ?: continue
            val comps = obj.optJSONArray("components") ?: JSONArray()
            var component = obj.optString("component", "")
            var condition = obj.optString("condition", "")
            var binding = ""
            for (j in 0 until comps.length()) {
                val c = comps.optJSONObject(j) ?: continue
                when {
                    c.has("component") || c.has("type") -> {
                        if (component.isEmpty()) {
                            component = c.optString("component", c.optString("type", ""))
                        }
                    }
                    c.has("condition") -> condition = c.optString("condition", condition)
                    c.has("source") -> binding = c.optString("source", binding)
                }
            }
            if (component.isEmpty() && binding.isNotEmpty()) component = binding
            if (component.isEmpty() && comps.length() == 0) component = "GROUP"
            if (component.isEmpty()) continue
            out.add(
                ThemeNodeSpec(
                    id = obj.optString("id", "n$i"),
                    component = component.uppercase(),
                    x = t.optDouble("x", 0.0).toFloat().coerceIn(-64f, 304f),
                    y = t.optDouble("y", 0.0).toFloat().coerceIn(-64f, 184f),
                    width = t.optDouble("width", 240.0).toFloat().coerceIn(1f, 240f),
                    height = t.optDouble("height", 120.0).toFloat().coerceIn(1f, 120f),
                    anchor = t.optInt("anchor", 0).coerceIn(0, 8),
                    zIndex = obj.optInt("zIndex", 0),
                    visible = obj.optBoolean("visible", true),
                    condition = condition,
                    colorDay = colorOr(obj.optString("colorDay", obj.optString("color", "")), ""),
                    colorNight = colorOr(obj.optString("colorNight", ""), ""),
                    textSize = obj.optDouble("textSize", 0.0).toFloat().coerceIn(0f, 96f),
                    parentId = obj.optString("parentId", "").trim().take(40),
                    locked = obj.optBoolean("locked", false),
                    ringOnly = obj.optBoolean("ringOnly", false),
                )
            )
        }
        return out
    }

    private fun specFromPackage(manifest: JSONObject, layout: JSONObject): ThemeSpec {
        val hud = manifest.optJSONObject("hud") ?: layout.optJSONObject("hud")
        if (hud == null) return BuiltinThemes.default().copy(id = manifest.optString("id"), name = manifest.optString("name"))
        val lay = runCatching { HudLayout.valueOf(hud.optString("layout", "BAND")) }.getOrDefault(HudLayout.BAND)
        val dn = runCatching { DayNightMode.valueOf(hud.optString("dayNight", "AUTO")) }.getOrDefault(DayNightMode.AUTO)
        return ThemeSpec(
            id = manifest.optString("id"),
            name = manifest.optString("name", "导入主题"),
            version = manifest.optString("version", "1.0.0"),
            palette = HudPalette.fromJson(hud.optJSONObject("palette")),
            layout = lay,
            scale = hud.optDouble("scale", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            mirror = hud.optBoolean("mirror", false),
            rotation180 = hud.optBoolean("rotation180", false),
            brightness = hud.optInt("brightness", 100).coerceIn(20, 100),
            showTmc = hud.optBoolean("showTmc", true),
            showExit = hud.optBoolean("showExit", true),
            dayNight = dn,
            accentIndex = hud.optInt("accentIndex", -1).coerceIn(-1, BuiltinThemes.ACCENTS.lastIndex),
        )
    }

    private fun paletteFromVariant(variant: JSONObject?, key: String, fallback: HudPalette): HudPalette =
        HudPalette.fromJson(variant?.optJSONObject(key), fallback)

    private fun mergeVariantNodes(day: List<ThemeNodeSpec>, night: List<ThemeNodeSpec>): List<ThemeNodeSpec> {
        val byId = day.associateBy { it.id }
        val merged = ArrayList<ThemeNodeSpec>(day.size + night.size)
        merged.addAll(day)
        for (n in night) {
            if (byId[n.id] != n) merged.add(n.copy(condition = listOf(n.condition, "night").filter { it.isNotEmpty() }.joinToString("+")))
        }
        return merged
    }

    private fun validateResources(resources: JSONObject, entries: Map<String, ByteArray>) {
        val arr = resources.optJSONArray("resources") ?: return
        for (i in 0 until arr.length().coerceAtMost(MAX_ENTRIES)) {
            val obj = arr.optJSONObject(i) ?: continue
            val path = obj.optString("path", "")
            if (!isValidEntryPath(path)) throw InvalidPackException("resources 路径非法：$path")
            val expected = obj.optString("sha256", "")
            if (!expected.matches(SHA_PATTERN)) throw InvalidPackException("resources.sha256 格式非法：$path")
            val bytes = entries[path] ?: throw InvalidPackException("resources 引用的文件缺失：$path")
            if (!sha256(bytes).equals(expected, ignoreCase = true)) {
                throw InvalidPackException("resources 校验失败：$path")
            }
            if (obj.has("size") && obj.optInt("size") != bytes.size) {
                throw InvalidPackException("resources 大小不符：$path")
            }
        }
    }

    private fun validateNodes(layout: JSONObject, warnings: MutableList<String>) {
        val arr = layout.optJSONArray("nodes") ?: throw InvalidPackException("layout.json 缺少 nodes")
        if (arr.length() > MAX_NODES) throw InvalidPackException("节点数超过 $MAX_NODES")
        val ids = HashSet<String>()
        val parents = HashMap<String, String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "")
            if (id.isEmpty() || !ids.add(id)) throw InvalidPackException("节点 ID 为空或重复：$id")
            val parent = obj.optString("parentId", "")
            if (parent.isNotEmpty()) parents[id] = parent
        }
        for ((id, parent) in parents) {
            if (parent !in ids) throw InvalidPackException("节点 $id 的 parentId 不存在：$parent")
            var cur = parent
            var depth = 0
            val seen = HashSet<String>()
            while (cur.isNotEmpty() && seen.add(cur)) {
                depth++
                if (depth > 32) throw InvalidPackException("节点层级超过 32：$id")
                cur = parents[cur].orEmpty()
            }
            if (cur.isNotEmpty()) throw InvalidPackException("节点存在循环父子关系：$id")
        }
        if (arr.length() == 0) warnings.add("layout.json 无可见节点，将使用默认布局")
    }

    private fun isValidEntryPath(path: String): Boolean {
        if (path.isEmpty() || path.length > 160 || !SAFE_PATH.matches(path)) return false
        if (path.startsWith("/") || path.contains("//") || path.split('/').any { it == ".." || it == "." }) return false
        return true
    }

    private fun parseJsonObject(bytes: ByteArray, label: String): JSONObject =
        runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }
            .getOrElse { throw InvalidPackException("$label JSON 无效：${it.message}") }
}
