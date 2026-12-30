package com.amaphud.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BootStartConfigTest {

    private fun projectFile(relative: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(4) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return@repeat
        }
        error("未找到 $relative")
    }

    @Test
    fun manifestDeclaresBootReceiverAndPermission() {
        val text = projectFile("src/main/AndroidManifest.xml").readText()
        assertTrue(text.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertTrue(text.contains("android.intent.action.BOOT_COMPLETED"))
        assertTrue(text.contains(".BootStartReceiver"))
        assertFalse(text.contains("android.intent.action.USER_INITIALIZE"))
        // 系统广播不需要 exported，收紧到 false
        val receiverBlock = text.substringAfter("<receiver").substringBefore("</receiver>")
        assertTrue(receiverBlock.contains("android:exported=\"false\""))
    }

    @Test
    fun bootReceiverUsesComponentEnabledSwitch() {
        val src = projectFile("src/main/java/com/amaphud/bridge/BootStartReceiver.kt").readText()
        assertTrue(src.contains("setComponentEnabledSetting"))
        assertTrue(src.contains("COMPONENT_ENABLED_STATE_DISABLED"))
        assertTrue(src.contains("Intent.ACTION_BOOT_COMPLETED"))
        // 关闭后不再由开机广播唤醒整个 Application
        assertFalse(src.contains("KEY_AUTO_START"))
    }
}
