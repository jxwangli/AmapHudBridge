package com.amaphud.bridge.theme

import android.content.Context
import com.amaphud.bridge.core.BridgeConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * HUD 主题管理：内置主题 + 自定义编辑主题 + V2 `.wctheme.zip` 导入导出 + 设置持久化。
 * 主题变更即时生效（不需重启采集链路），并通过 HudFrame.themeSpec 同步到所有显示端。
 */
class ThemeManager(private val context: Context) {

    @Volatile private var current: ThemeSpec = BuiltinThemes.default()
    @Volatile private var cachedThemesSignature: String = ""
    @Volatile private var cachedThemes: List<JSONObject> = emptyList()
    private val packsDir: File get() = File(context.filesDir, "themes").apply { mkdirs() }
    private val customDir: File get() = File(packsDir, "custom").apply { mkdirs() }
    private val prefs get() = context.getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)

    init {
        val raw = prefs.getString(BridgeConfig.KEY_THEME_SPEC, "")
        current = ThemeSpec.fromCompactJson(raw) ?: BuiltinThemes.default()
    }

    fun current(): ThemeSpec = current

    /** 其它组件（工作室/设置页/服务）保存主题后重新读取持久化值，避免各实例缓存不一致。 */
    fun reload() {
        val raw = prefs.getString(BridgeConfig.KEY_THEME_SPEC, "")
        current = ThemeSpec.fromCompactJson(raw) ?: BuiltinThemes.default()
    }

    fun save(spec: ThemeSpec): ThemeSpec {
        current = spec
        prefs.edit()
            .putString(BridgeConfig.KEY_THEME_SPEC, spec.compactJson())
            .putString(BridgeConfig.KEY_THEME_ID, spec.id)
            .apply()
        return spec
    }

    /** 处理手机网页 /api/theme 下发的主题设置，返回实际生效的主题。 */
    fun applySettings(json: JSONObject): ThemeSpec {
        val targetId = if (json.has("themeId")) json.optString("themeId") else current.id
        var base = byId(targetId) ?: current
        if (json.has("name")) base = base.copy(name = json.optString("name").take(48))
        val layout = if (json.has("layout")) {
            runCatching { HudLayout.valueOf(json.optString("layout").uppercase()) }.getOrDefault(base.layout)
        } else base.layout
        val dayNight = if (json.has("dayNight")) {
            runCatching { DayNightMode.valueOf(json.optString("dayNight").uppercase()) }.getOrDefault(base.dayNight)
        } else base.dayNight
        return save(
            base.withSettings(
                layout = layout,
                scale = if (json.has("scale")) json.optDouble("scale", base.scale.toDouble()).toFloat() else base.scale,
                mirror = if (json.has("mirror")) json.optBoolean("mirror") else base.mirror,
                rotation180 = if (json.has("rotation180")) json.optBoolean("rotation180") else base.rotation180,
                brightness = if (json.has("brightness")) json.optInt("brightness", base.brightness) else base.brightness,
                showTmc = if (json.has("showTmc")) json.optBoolean("showTmc") else base.showTmc,
                showExit = if (json.has("showExit")) json.optBoolean("showExit") else base.showExit,
                dayNight = dayNight,
                accentIndex = if (json.has("accentIndex")) json.optInt("accentIndex", base.accentIndex) else base.accentIndex,
            )
        )
    }

    /** 保存主题编辑器提交的内容为自定义主题并立即激活；asNew=true 时总是另存为新主题。 */
    fun saveCustom(json: JSONObject, asNew: Boolean = false): ThemeSpec {
        val parsed = themeFromEditableJson(json)
            ?: throw IllegalArgumentException("主题内容无效（缺少合法 id）")
        val existingCustom = customFile(parsed.id).exists()
        val id = when {
            !asNew && existingCustom -> parsed.id
            else -> uniqueCustomId(parsed.id)
        }
        val spec = parsed.copy(id = id)
        customFile(id).writeText(spec.toEditableJson().toString(2), Charsets.UTF_8)
        return save(spec)
    }

    /** 工作室草稿持久化：保存草稿不改变线上生效主题，需显式调用 saveCustom/apply 才生效。 */
    fun saveDraft(spec: ThemeSpec) {
        if (ThemeNodeTree.validate(spec.nodes) != null) return
        draftFile.writeText(spec.toEditableJson().toString(2), Charsets.UTF_8)
    }

    fun loadDraft(): ThemeSpec? {
        if (!draftFile.exists()) return null
        return runCatching {
            themeFromEditableJson(JSONObject(draftFile.readText(Charsets.UTF_8)))
        }.getOrNull()
    }

    fun clearDraft() {
        draftFile.delete()
    }

    fun hasDraft(): Boolean = draftFile.exists()

    /** 删除自定义主题；若删除的是当前主题则回退到默认主题。 */
    fun deleteCustom(id: String): Boolean {
        val cleanId = runCatching { JSONObject().put("id", id).getString("id") }.getOrDefault("")
        if (!cleanId.matches(Regex("[a-zA-Z0-9_-]{2,48}"))) return false
        val file = customFile(cleanId)
        if (!file.exists()) return false
        file.delete()
        if (current.id == cleanId) save(BuiltinThemes.default())
        return true
    }

    /** 当前或指定主题的完整可编辑 JSON。 */
    fun editableJson(id: String? = null): JSONObject {
        val spec = if (id.isNullOrBlank()) current else byId(id) ?: current
        return spec.toEditableJson().put("kind", kindOf(spec.id))
    }

    /** 内置 + 已导入 V2 主题包 + 自定义编辑主题列表（精简描述，用于下拉）。按目录快照缓存，避免每次请求重复解压主题包。 */
    fun listThemes(): List<JSONObject> {
        val signature = themesSignature()
        if (signature == cachedThemesSignature) return cachedThemes
        val out = ArrayList<JSONObject>()
        for (t in BuiltinThemes.ALL) out.add(describe(t, "builtin"))
        for (f in packsDir.listFiles().orEmpty().sortedBy { it.name }) {
            if (!f.name.endsWith(".zip")) continue
            runCatching {
                val parsed = ThemePackCodec.parse(f.readBytes())
                describe(parsed.spec, "pack")
            }.onSuccess { out.add(it) }
        }
        for (f in customDir.listFiles().orEmpty().sortedBy { it.name }) {
            if (!f.name.endsWith(".json")) continue
            runCatching {
                val spec = themeFromEditableJson(JSONObject(f.readText(Charsets.UTF_8))) ?: return@runCatching null
                describe(spec.copy(id = f.name.removeSuffix(".json")), "custom")
            }.getOrNull()?.let { out.add(it) }
        }
        cachedThemesSignature = signature
        cachedThemes = out
        return out
    }

    private fun themesSignature(): String = buildString {
        append(packsDir.lastModified()).append('|').append(customDir.lastModified()).append('|')
        for (dir in listOf(packsDir, customDir)) {
            for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
                append(f.name).append(':').append(f.length()).append(':').append(f.lastModified()).append(',')
            }
        }
    }

    fun byId(id: String): ThemeSpec? {
        if (!SAFE_ID.matches(id)) return null
        BuiltinThemes.byId(id)?.let { return it }
        val customFile = customFile(id)
        if (customFile.exists()) {
            runCatching {
                themeFromEditableJson(JSONObject(customFile.readText(Charsets.UTF_8)))?.copy(id = id)
            }.getOrNull()?.let { return it }
        }
        for (f in packsDir.listFiles().orEmpty()) {
            if (!f.name.endsWith(".zip")) continue
            val found = runCatching {
                val parsed = ThemePackCodec.parse(f.readBytes())
                if (parsed.spec.id == id) parsed.spec else null
            }.getOrNull() ?: continue
            return found
        }
        return null
    }

    /** 校验并导入 V2 主题包，成功后立即激活。 */
    fun importPack(bytes: ByteArray): ThemeSpec {
        val parsed = ThemePackCodec.parse(bytes)
        val file = File(packsDir, "${parsed.spec.id}.zip")
        file.writeBytes(bytes)
        return save(parsed.spec)
    }

    /** 导出当前主题（若包未被修改且来自导入包则原样导出，否则生成标准 V2 包）。 */
    fun exportPack(id: String? = null): ByteArray {
        val spec = if (id.isNullOrBlank()) current else byId(id) ?: current
        val rawFile = File(packsDir, "${spec.id}.zip")
        if (rawFile.exists() && spec.id == current.id) {
            val original = runCatching { ThemePackCodec.parse(rawFile.readBytes()).spec.compactJson() }.getOrNull()
            if (original == current.compactJson()) return rawFile.readBytes()
        }
        return ThemePackCodec.exportZip(spec)
    }

    fun stateJson(): JSONObject {
        val themes = JSONArray()
        for (t in listThemes()) themes.put(t)
        return JSONObject()
            .put("theme", current.compactJson())
            .put("themes", themes)
            .put("accents", JSONArray(BuiltinThemes.ACCENTS.map { it.first }))
    }

    private val draftFile: File get() = File(packsDir, "draft.json")
    private fun customFile(id: String): File = File(customDir, "$id.json")

    companion object {
        private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,128}$")
    }

    private fun kindOf(id: String): String = when {
        BuiltinThemes.byId(id) != null -> "builtin"
        customFile(id).exists() -> "custom"
        else -> "pack"
    }

    private fun uniqueCustomId(base: String): String {
        val stem = base.removePrefix("custom_").take(24).ifEmpty { "theme" }
        var candidate = "custom_${stem}_${System.currentTimeMillis() % 100_000}"
        while (customFile(candidate).exists() || BuiltinThemes.byId(candidate) != null) {
            candidate = "custom_${stem}_${(System.currentTimeMillis() + (Math.random() * 1000).toLong()) % 100_000}"
        }
        return candidate
    }

    private fun describe(spec: ThemeSpec, kind: String): JSONObject = JSONObject()
        .put("id", spec.id).put("name", spec.name).put("kind", kind)
        .put("layout", spec.layout.name).put("dayNight", spec.dayNight.name)
        .put("version", spec.version)

}
