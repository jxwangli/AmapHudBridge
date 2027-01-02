package com.amaphud.bridge

import com.amaphud.bridge.core.DemoFrameGenerator
import com.amaphud.bridge.core.HudFrame
import com.amaphud.bridge.core.NavSnapshotCodec
import com.amaphud.bridge.theme.BuiltinThemes
import com.amaphud.bridge.theme.DayNightMode
import com.amaphud.bridge.theme.HudLayout
import com.amaphud.bridge.theme.HudPalette
import com.amaphud.bridge.theme.ThemeNodeSpec
import com.amaphud.bridge.theme.ThemePackCodec
import com.amaphud.bridge.theme.ThemeSpec
import com.amaphud.bridge.theme.themeFromEditableJson
import com.amaphud.bridge.theme.toEditableJson
import com.amaphud.bridge.theme.withBaselineNodes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import java.io.File

class ThemeSystemTest {

    @Test
    fun 主题规格紧凑序列化可无损往返且默认跟随主题配色() {
        val spec = ThemeSpec(
            id = "custom_ring",
            name = "夜航环带",
            palette = HudPalette(guide = "#FFFFB020"),
            layout = HudLayout.PILL,
            scale = 1.35f,
            brightness = 64,
            mirror = true,
            rotation180 = true,
            dayNight = DayNightMode.NIGHT,
            accentIndex = -1,
            nodes = listOf(
                ThemeNodeSpec("speed_value", "SPEED_VALUE", 90f, 50f, 60f, 36f, anchor = 1, textSize = 34f),
            ),
        )
        val json = spec.compactJson()
        assertTrue(json.length < 6_000)
        val decoded = ThemeSpec.fromCompactJson(json)!!
        assertEquals(spec, decoded)
        assertFalse(json.contains("\"cmp\""))
        // 旧帧/旧主题里的 cmp（精简画面）字段读取时忽略，布局完全由 lay 决定
        assertEquals(spec, ThemeSpec.fromCompactJson(JSONObject(json).put("cmp", true).toString()))
        assertEquals("#FFFFB020", decoded.resolvedPalette(true).guide)
        assertNull(ThemeSpec.fromCompactJson("not-json"))
        assertNull(ThemeSpec.fromCompactJson(null))
    }

    @Test
    fun 显式强调色覆盖主题引导色而跟随模式保留内置配色() {
        assertEquals("#FFFFB020", BuiltinThemes.byId("amber_classic")!!.resolvedPalette(false).guide)
        assertEquals("#FF4CA8E8", BuiltinThemes.default().copy(accentIndex = 1).resolvedPalette(false).guide)
        assertEquals("#444CA8E8", BuiltinThemes.default().copy(accentIndex = 1).resolvedPalette(false).ribbon)
    }

    @Test
    fun V2主题包导出再解析保持布局日夜变体与强调色() {
        val spec = ThemeSpec(
            id = "export_roundtrip",
            name = "导出回环",
            palette = HudPalette(guide = "#FF2FD68A"),
            nightPalette = HudPalette(guide = "#FF55E8A0", background = "#FF000000"),
            layout = HudLayout.FULL,
            nodes = listOf(ThemeNodeSpec("guide_arrow", "GUIDE_ARROW", 8f, 8f, 30f, 30f)),
            accentIndex = -1,
        )
        val bytes = ThemePackCodec.exportZip(spec)
        val parsed = ThemePackCodec.parse(bytes)
        assertEquals("export_roundtrip", parsed.spec.id)
        assertEquals("导出回环", parsed.spec.name)
        assertEquals(HudLayout.FULL, parsed.spec.layout)
        assertEquals(-1, parsed.spec.accentIndex)
        assertEquals("#FF2FD68A", parsed.spec.resolvedPalette(false).guide)
        assertEquals("#FF55E8A0", parsed.spec.resolvedPalette(true).guide)
        assertEquals(1, parsed.spec.nodes.size)
        assertEquals("GUIDE_ARROW", parsed.spec.nodes[0].component)
        assertTrue(parsed.warnings.isEmpty())
    }

    @Test
    fun 示例V2主题包可导入校验通过() {
        val file = File("../examples/sample_theme.wctheme.zip")
        assertTrue("示例主题包不存在：${file.absolutePath}", file.exists())
        val parsed = ThemePackCodec.parse(file.readBytes())
        assertEquals("sample_sunset", parsed.spec.id)
        assertEquals(2, parsed.manifest.getInt("schemaVersion"))
        assertEquals(4, parsed.spec.nodes.size)
        assertEquals("#FFFFB020", parsed.spec.resolvedPalette(false).guide)
        assertEquals(0, parsed.warnings.size)
    }

    @Test
    fun V2日夜变体节点差异合并为带night条件的覆盖节点() {
        val spec = ThemeSpec(id = "variant_merge", name = "变体合并", nightPalette = HudPalette())
        val entries = readZip(ThemePackCodec.exportZip(spec))
        val night = JSONObject(String(entries.getValue("variants/night.json")))
        night.put("nodes", JSONArray().put(JSONObject()
            .put("id", "speed_value").put("component", "SPEED_VALUE")
            .put("transform", JSONObject().put("x", 100).put("y", 50).put("width", 40).put("height", 30))
            .put("colorDay", "#FFFFFFFF").put("colorNight", "#FF000000")))
        entries["variants/night.json"] = night.toString().toByteArray()
        val parsed = ThemePackCodec.parse(writeZip(entries))
        assertEquals(1, parsed.spec.nodes.size)
        assertEquals("night", parsed.spec.nodes[0].condition)
        assertEquals("#FF000000", parsed.spec.nodes[0].colorFor(true))
    }

    @Test
    fun V2主题包拒绝路径穿越错误摘要循环父子与错误版本() {
        val baseZip = ThemePackCodec.exportZip(ThemeSpec(id = "defense_test"))
        val entries = readZip(baseZip)
        fun pack(mutate: MutableMap<String, ByteArray>): ByteArray = writeZip(mutate)

        val traversal = entries.toMutableMap().apply { put("../evil.txt", "x".toByteArray()) }
        assertReject(pack(traversal), "非法路径")

        val badVersion = entries.toMutableMap().apply {
            put("manifest.json", String(getValue("manifest.json")).replace("\"schemaVersion\":2", "\"schemaVersion\":1").toByteArray())
        }
        assertReject(pack(badVersion), "schemaVersion")

        val badHash = entries.toMutableMap().apply {
            val res = JSONObject(String(getValue("resources.json")))
            val preview = "preview-bytes".toByteArray()
            put("preview.png", preview)
            res.put("resources", JSONArray().put(JSONObject()
                .put("path", "preview.png").put("type", "image/png")
                .put("size", preview.size).put("sha256", "0".repeat(64))))
            put("resources.json", res.toString().toByteArray())
        }
        assertReject(pack(badHash), "校验失败")

        val cyclic = entries.toMutableMap().apply {
            val layout = JSONObject(String(getValue("layout.json")))
            layout.put("nodes", JSONArray()
                .put(JSONObject().put("id", "a").put("parentId", "b").put("transform", JSONObject().put("x", 0).put("y", 0)))
                .put(JSONObject().put("id", "b").put("parentId", "a").put("transform", JSONObject().put("x", 0).put("y", 0))))
            put("layout.json", layout.toString().toByteArray())
        }
        assertReject(pack(cyclic), "循环父子")

        assertReject(ByteArray(0), "为空")
    }

    @Test
    fun 主题编辑完整JSON可往返且能导出V2主题包() {
        val base = BuiltinThemes.default().copy(
            palette = HudPalette(guide = "#FF12E8A8"),
            nightPalette = HudPalette(guide = "#FF0C9A6C", background = "#FF000000"),
            nodes = listOf(
                ThemeNodeSpec(
                    id = "speed_node", component = "SPEED_VALUE", x = 90f, y = 50f,
                    width = 60f, height = 36f, anchor = 1, colorDay = "#FFFFFFFF", textSize = 38f,
                )
            ),
        )
        val editable = base.toEditableJson().put("name", "我的夜航主题")
        assertFalse(editable.has("compact"))
        assertEquals("我的夜航主题", editable.getString("name"))
        val parsed = themeFromEditableJson(editable)!!
        assertEquals("我的夜航主题", parsed.name)
        assertEquals("#FF12E8A8", parsed.palette.guide)
        assertEquals("#FF0C9A6C", parsed.nightPalette!!.guide)
        assertEquals(1, parsed.nodes.size)
        assertEquals("SPEED_VALUE", parsed.nodes[0].component)
        assertEquals(38f, parsed.nodes[0].textSize, 0.01f)
        val exported = ThemePackCodec.exportZip(parsed)
        assertEquals(1, ThemePackCodec.parse(exported).spec.nodes.size)
        val layoutJson = java.util.zip.ZipInputStream(exported.inputStream()).use { zis ->
            var entry = zis.nextEntry
            var text = ""
            while (entry != null) {
                val bytes = zis.readBytes()
                if (entry.name == "layout.json") text = String(bytes, Charsets.UTF_8)
                entry = zis.nextEntry
            }
            text
        }
        assertFalse(JSONObject(layoutJson).optJSONObject("hud")!!.has("compact"))

        assertNull(themeFromEditableJson(JSONObject("""{"id":"bad;path"}""")))
        assertNull(themeFromEditableJson(JSONObject("""{"id":""}""")))
        val clamped = themeFromEditableJson(
            base.toEditableJson().put("scale", 99.0).put("brightness", -5)
                .put("nodes", JSONArray().put(JSONObject("""{"id":"x","component":"UNKNOWN","transform":{"x":0,"y":0,"width":10,"height":10}}""")))
        )!!
        assertEquals(2.0f, clamped.scale, 0.01f)
        assertEquals(20, clamped.brightness)
        assertTrue(clamped.nodes.isEmpty())
    }

    @Test
    fun 扩展导航字段随帧编解码往返一致() {
        val snap = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            guide = NavGuideData(
                curRoadName = "民族大道", nextRoadName = "金湖路", newTurnIcon = 3,
                segRemainDis = 620, limitedSpeed = 80, nextRoadProgressPercent = 37,
                exitNameInfo = "14B", exitDirectionInfo = "G75 服务区",
            ),
            trafficLight = NavTrafficLightData(
                items = listOf(
                    NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 16),
                    NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 9),
                ),
            ),
            tmc = NavTmcData(
                enabled = true, totalDistance = 1000, finishDistance = 420,
                items = listOf(NavTmcItem(status = 1), NavTmcItem(status = 3), NavTmcItem(status = 2)),
            ),
            location = NavLocationData(valid = true, lat = 22.81, lon = 108.38, bearingDeg = 90f, speedKmh = 76f),
        )
        val theme = ThemeSpec(id = "frame_theme", name = "随帧主题")
        val frame = NavSnapshotCodec.toHudFrame(snap, nowElapsedMs = 0L, dayNight = 2, themeSpec = theme.compactJson())
        val decoded = NavSnapshotCodec.decode(NavSnapshotCodec.encode(frame))!!
        assertEquals(frame.visualKey(), decoded.visualKey())
        assertEquals(2, decoded.dayNight)
        assertEquals("frame_theme", ThemeSpec.fromCompactJson(decoded.themeSpec)!!.id)
        assertEquals(listOf(1, 3, 2), decoded.tmcSegments)
        assertEquals(42, decoded.tmcTraveledPercent)
        assertEquals(listOf(1, 2), decoded.lightDirs)
        assertEquals(listOf(1016, 2009), decoded.lightItems)
        assertEquals("14B", decoded.exitName)
        assertEquals("G75 服务区", decoded.exitDirection)
        assertEquals(620, decoded.exitDistanceMeters)
        assertEquals(22.81, decoded.lat, 0.00001)
        assertEquals(90f, decoded.bearingDeg, 0.01f)
        assertEquals(37, decoded.turnProgressPercent)
    }

    @Test
    fun 演示帧携带主题与扩展导航数据且可编码() {
        val city = DemoFrameGenerator.frame(13_000L)
        assertEquals(1, city.dayNight)
        assertTrue(city.tmcSegments.isNotEmpty())
        assertTrue(city.lightDirs.isNotEmpty())
        assertEquals(22.81, city.lat, 0.00001)
        assertEquals(HudFrame.TYPE_NAV, NavSnapshotCodec.decode(NavSnapshotCodec.encode(city))!!.type)
    }

    @Test
    fun 内置主题进入工作室时补齐基准节点且已有节点不被覆盖() {
        val base = BuiltinThemes.default()
        assertTrue(base.nodes.isEmpty())
        val seeded = base.withBaselineNodes()
        assertEquals(BuiltinThemes.BASELINE_NODES.size, seeded.nodes.size)
        assertEquals(seeded.nodes.size, seeded.nodes.map { it.id }.toSet().size)
        assertEquals(ThemeNodeSpec.COMPONENTS.toSet() - "GROUP", seeded.nodes.map { it.component }.toSet())
        // 默认布局关键位置：箭头中心 (22,19)、车速基线 (120,78)、路况条 (8,86,224)
        val arrow = seeded.nodes.first { it.component == "GUIDE_ARROW" }
        assertEquals(22f, arrow.x + arrow.width / 2f, 0.01f)
        assertEquals(19f, arrow.y + arrow.height / 2f, 0.01f)
        val speed = seeded.nodes.first { it.component == "SPEED_VALUE" }
        assertEquals(120f, speed.x + speed.width * 0.5f, 0.01f)
        assertEquals(78f, speed.y + speed.height * 0.78f, 0.5f)
        val tmc = seeded.nodes.first { it.component == "TMC_BAR" }
        assertEquals(8f, tmc.x, 0.01f)
        assertEquals(86f, tmc.y, 0.01f)
        assertEquals(224f, tmc.width, 0.01f)
        // 已有节点的自定义主题原样返回
        val custom = base.copy(nodes = listOf(ThemeNodeSpec("only", "GUIDE_ARROW", 1f, 2f, 10f, 10f)))
        assertEquals(custom.nodes, custom.withBaselineNodes().nodes)
    }

    @Test
    fun 随帧主题保留节点父子层级与锁定并钳制坐标() {
        val root = ThemeNodeSpec("grp", "GROUP", 10f, 5f, 100f, 50f, locked = true)
        val child = ThemeNodeSpec("child", "GUIDE_ARROW", 4f, 6f, 20f, 20f, parentId = "grp")
        val spec = ThemeSpec(id = "tree_theme", nodes = listOf(root, child))
        val decoded = ThemeSpec.fromCompactJson(spec.compactJson())!!
        assertEquals(2, decoded.nodes.size)
        assertEquals("grp", decoded.nodes[1].parentId)
        assertTrue(decoded.nodes[0].locked)

        val wild = JSONObject(spec.compactJson()).put("nodes", JSONArray().put(JSONObject()
            .put("id", "wild").put("component", "GUIDE_ARROW")
            .put("transform", JSONObject().put("x", 9999).put("y", -9999).put("width", 9999).put("height", 0))))
        val clamped = ThemeSpec.fromCompactJson(wild.toString())!!.nodes.first()
        assertEquals(280f, clamped.x, 0.01f)
        assertEquals(-40f, clamped.y, 0.01f)
        assertEquals(240f, clamped.width, 0.01f)
        assertEquals(1f, clamped.height, 0.01f)
    }

    @Test
    fun 红绿灯只缩圈不改字开关随主题往返且默认不写键() {
        val off = ThemeNodeSpec("light", "TRAFFIC_LIGHT", 153f, 51f, 57f, 30f)
        assertFalse(off.toJson().has("ringOnly"))
        val on = off.copy(width = 114f, height = 60f, ringOnly = true)
        assertTrue(on.toJson().optBoolean("ringOnly"))
        val spec = ThemeSpec(id = "ring_only", nodes = listOf(on))
        val decoded = ThemeSpec.fromCompactJson(spec.compactJson())!!
        assertTrue(decoded.nodes.single().ringOnly)
        assertEquals(114f, decoded.nodes.single().width, 0.01f)
        val editable = ThemeSpec(id = "ring_only", nodes = listOf(on)).toEditableJson()
        assertTrue(themeFromEditableJson(editable)!!.nodes.single().ringOnly)
        val pack = ThemePackCodec.parse(ThemePackCodec.exportZip(spec))
        assertTrue(pack.spec.nodes.single().ringOnly)
    }

    @Test
    fun V2主题包拒绝夜间变体非法节点树() {
        val entries = readZip(ThemePackCodec.exportZip(ThemeSpec(id = "variant_defense", nightPalette = HudPalette())))
        entries["variants/night.json"] = JSONObject()
            .put("nodes", JSONArray()
                .put(JSONObject().put("id", "a").put("parentId", "b").put("transform", JSONObject().put("x", 0).put("y", 0)))
                .put(JSONObject().put("id", "b").put("parentId", "a").put("transform", JSONObject().put("x", 0).put("y", 0))))
            .toString().toByteArray()
        assertReject(writeZip(entries), "夜间变体")
    }

    @Test
    fun 节点树校验拒绝空ID重复ID与父子环() {
        val ok = listOf(ThemeNodeSpec("a", "GROUP", 0f, 0f, 10f, 10f),
            ThemeNodeSpec("b", "GUIDE_ARROW", 0f, 0f, 10f, 10f, parentId = "a"))
        assertNull(com.amaphud.bridge.theme.ThemeNodeTree.validate(ok))
        assertTrue(com.amaphud.bridge.theme.ThemeNodeTree.validate(ok + ok.first()) != null)
        assertTrue(com.amaphud.bridge.theme.ThemeNodeTree.validate(
            listOf(ThemeNodeSpec("", "GROUP", 0f, 0f, 10f, 10f))
        ) != null)
        assertTrue(com.amaphud.bridge.theme.ThemeNodeTree.validate(
            listOf(ThemeNodeSpec("a", "GROUP", 0f, 0f, 10f, 10f, parentId = "a"))
        ) != null)
    }

    private fun assertReject(bytes: ByteArray, expect: String) {
        val err = runCatching { ThemePackCodec.parse(bytes) }.exceptionOrNull()
        assertTrue("期望拒绝包含「$expect」的包，实际=${err?.message}", err != null && expect in err.message.orEmpty())
    }

    @Test
    fun 字号组件集合与组件全集及基线文字节点一致() {
        assertTrue(ThemeNodeSpec.TEXT_COMPONENTS.isNotEmpty())
        assertTrue(ThemeNodeSpec.TEXT_COMPONENTS.all { it in ThemeNodeSpec.COMPONENTS })
        val baseline = ThemeSpec().withBaselineNodes()
        val textBaseline = baseline.nodes
            .filter { it.component in ThemeNodeSpec.TEXT_COMPONENTS }
            .map { it.component }.toSet()
        assertEquals(ThemeNodeSpec.TEXT_COMPONENTS, textBaseline)
    }

    private fun readZip(bytes: ByteArray): MutableMap<String, ByteArray> {
        val map = HashMap<String, ByteArray>()
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                map[e.name] = zis.readBytes()
                e = zis.nextEntry
            }
        }
        return map
    }

    private fun writeZip(entries: Map<String, ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(java.util.zip.ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
