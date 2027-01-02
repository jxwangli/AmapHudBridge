package com.amaphud.bridge

import com.amaphud.bridge.hud.ThemeStudioTransform
import com.amaphud.bridge.theme.BuiltinThemes
import com.amaphud.bridge.theme.ThemeNodeSpec
import com.amaphud.bridge.theme.ThemeNodeTree
import com.amaphud.bridge.theme.ThemePackCodec
import com.amaphud.bridge.theme.ThemeSpec
import com.amaphud.bridge.theme.ThemeStudioState
import com.amaphud.bridge.theme.themeFromEditableJson
import com.amaphud.bridge.theme.toEditableJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeStudioStateTest {

    private fun base(): ThemeSpec = BuiltinThemes.default().copy(
        nodes = listOf(
            ThemeNodeSpec("grp", "GROUP", 10f, 20f, 80f, 40f, parentId = ""),
            ThemeNodeSpec("child", "GUIDE_ARROW", 5f, 7f, 20f, 20f, parentId = "grp"),
        ),
    )

    @Test
    fun 对齐到画布居中与父级居中() {
        val s = ThemeStudioState(base())
        s.select("grp")
        assertTrue(s.alignSelected(0, false))
        // grp 80 宽 -> 水平居中画布 240：x = (240-80)/2 = 80
        assertEquals(80f, s.selectedNode!!.x, 0.01f)
        assertTrue(s.alignSelected(1, false))
        // grp 40 高 -> 垂直居中画布 120：y = (120-40)/2 = 40
        assertEquals(40f, s.selectedNode!!.y, 0.01f)
        // child 对父级居中：父级世界矩形 (80,40,80,40)，child 20x20 -> 相对父级 (30,10)
        s.select("child")
        assertTrue(s.alignSelected(2, true))
        val c = s.selectedNode!!
        assertEquals(30f, c.x, 0.01f)
        assertEquals(10f, c.y, 0.01f)
    }

    @Test
    fun 父子节点世界坐标与显隐继承正确() {
        val nodes = base().nodes
        val rect = ThemeNodeTree.worldRect("child", nodes)
        assertNotNull(rect)
        assertEquals(15f, rect!!.x, 0.01f)
        assertEquals(27f, rect.y, 0.01f)
        assertEquals(1, ThemeNodeTree.depth("child", nodes))
        assertEquals(listOf("grp"), ThemeNodeTree.ancestors("child", nodes))
        assertNull(ThemeNodeTree.validate(nodes))
    }

    @Test
    fun 撤销重做与拖拽手势合并为单条历史() {
        val s = ThemeStudioState(base())
        s.beginGesture()
        assertTrue(s.moveByWorldDelta("child", 3f, 4f))
        assertTrue(s.moveByWorldDelta("child", 2f, 1f))
        s.commitGesture()
        assertEquals(20f, ThemeNodeTree.worldRect("child", s.draft.nodes)!!.x, 0.01f)
        assertEquals(32f, ThemeNodeTree.worldRect("child", s.draft.nodes)!!.y, 0.01f)
        assertTrue(s.canUndo)
        assertFalse(s.canRedo)
        assertTrue(s.undo())
        assertEquals(15f, ThemeNodeTree.worldRect("child", s.draft.nodes)!!.x, 0.01f)
        assertTrue(s.canRedo)
        assertTrue(s.redo())
        assertEquals(20f, ThemeNodeTree.worldRect("child", s.draft.nodes)!!.x, 0.01f)
    }

    @Test
    fun 草稿与已应用主题隔离且显式应用后才同步() {
        val start = base()
        val s = ThemeStudioState(start)
        assertTrue(s.editNode("grp") { it.copy(x = 99f) })
        assertTrue(s.dirty)
        assertEquals(10f, s.applied.nodes.first { it.id == "grp" }.x, 0.01f)
        val applied = s.apply()
        assertEquals(99f, applied.nodes.first { it.id == "grp" }.x, 0.01f)
        assertFalse(s.dirty)
    }

    @Test
    fun 删除节点会级联子节点且锁定节点不可删() {
        val s = ThemeStudioState(base())
        s.select("grp")
        assertTrue(s.deleteSelected())
        assertEquals(0, s.draft.nodes.size)
        assertTrue(s.undo())
        assertEquals(2, s.draft.nodes.size)

        s.editNode("grp") { it.copy(locked = true) }
        s.select("grp")
        assertFalse(s.deleteSelected())
        assertEquals(2, s.draft.nodes.size)
    }

    @Test
    fun 拒绝父子循环与悬空父节点() {
        val s = ThemeStudioState(base())
        assertFalse(s.editNode("grp") { it.copy(parentId = "child") })
        assertFalse(s.editNode("child") { it.copy(parentId = "missing") })
        assertNull(ThemeNodeTree.validate(s.draft.nodes))
    }

    @Test
    fun 节点树与父子层级可经编辑JSON与V2包往返() {
        val s = ThemeStudioState(base())
        s.editNode("grp") { it.copy(locked = true) }
        val json = s.draft.toEditableJson()
        val parsed = themeFromEditableJson(json)
        assertNotNull(parsed)
        assertEquals("grp", parsed!!.nodes.first { it.id == "child" }.parentId)
        assertTrue(parsed.nodes.first { it.id == "grp" }.locked)

        val zip = ThemePackCodec.exportZip(parsed)
        val pack = ThemePackCodec.parse(zip)
        assertEquals("grp", pack.spec.nodes.first { it.id == "child" }.parentId)
        assertTrue(pack.spec.nodes.first { it.id == "grp" }.locked)
    }

    @Test
    fun 另存为新主题后草稿跟随新主题且不再标记为未应用() {
        val s = ThemeStudioState(base())
        assertTrue(s.editNode("grp") { it.copy(x = 99f) })
        val applied = s.apply()
        // 模拟 saveCustom(asNew = true) 返回新 id、且 JSON 往返后 nightPalette 被归一化的主题
        val saved = applied.copy(id = "custom_default_aurora_12345")
        s.markSaved(saved)
        assertEquals("custom_default_aurora_12345", s.draft.id)
        assertEquals(saved, s.draft)
        assertEquals(saved, s.applied)
        assertFalse(s.dirty)
    }

    @Test
    fun 打开内置主题补齐基准节点不算未应用修改() {
        val current = BuiltinThemes.default()
        val seeded = current.copy(nodes = BuiltinThemes.BASELINE_NODES)
        val s = ThemeStudioState(seeded)
        s.markApplied(current, baselineSeeded = true)
        assertFalse(s.dirty)
        assertTrue(s.editNode("guide_arrow") { it.copy(x = 20f) })
        assertTrue(s.dirty)
    }

    @Test
    fun 工作室草稿JSON不含已删除的路网字段() {
        val json = base().toEditableJson().toString()
        assertFalse(json.contains("showRoadMap"))
        assertFalse(JSONObject(json).has("roads"))
    }

    @Test
    fun 工作室坐标变换在缩放镜像旋转下往返一致() {
        val pts = listOf(0f to 0f, 120f to 60f, 240f to 120f, 13f to 97f, 32f to 92f)
        for (scale in listOf(0.5f, 1f, 1.4f, 2f)) {
            for (mirror in listOf(false, true)) {
                for (rot in listOf(false, true)) {
                    for ((x, y) in pts) {
                        val (sx, sy) = ThemeStudioTransform.toStage(x, y, scale, mirror, rot)
                        val (bx, by) = ThemeStudioTransform.toContent(sx, sy, scale, mirror, rot)
                        assertEquals(x, bx, 0.001f)
                        assertEquals(y, by, 0.001f)
                    }
                }
            }
        }
        val (sx, sy) = ThemeStudioTransform.toStage(10f, 20f, 1f, false, false)
        assertEquals(10f, sx, 0.001f)
        assertEquals(20f, sy, 0.001f)
    }
}
