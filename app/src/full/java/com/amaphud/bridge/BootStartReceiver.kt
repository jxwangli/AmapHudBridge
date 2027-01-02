package com.amaphud.bridge

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.amaphud.bridge.core.BridgeConfig

/**
 * 开机通电后按已保存的角色与参数自动拉起投屏服务。
 * 开关采用系统组件启用状态：关闭后开机广播不再唤醒整个 Application。
 * 与 wuling_cluster 的 ClusterBootReceiver 保持同一机制。
 */
class BootStartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED || !isEnabled(context)) return
        try {
            val prefs = context.getSharedPreferences(BridgeConfig.PREFS, Context.MODE_PRIVATE)
            val role = prefs.getString(BridgeConfig.KEY_ROLE, BridgeConfig.ROLE_COLLECTOR)
                ?: BridgeConfig.ROLE_COLLECTOR
            val host = prefs.getString(BridgeConfig.KEY_HOST, BridgeConfig.DEFAULT_HOST).orEmpty()
            val port = (prefs.getString(BridgeConfig.KEY_PORT, BridgeConfig.DEFAULT_PORT.toString())
                ?.toIntOrNull() ?: BridgeConfig.DEFAULT_PORT).coerceIn(1, 65535)
            val navPackage = prefs.getString(BridgeConfig.KEY_AMAP_NAV_PACKAGE, "")
                ?.trim()?.ifEmpty { null }
                ?: prefs.getString(BridgeConfig.KEY_AMAP_PACKAGE, "")?.trim()?.ifEmpty { null }
            val cruisePackage = prefs.getString(BridgeConfig.KEY_AMAP_CRUISE_PACKAGE, "")
                ?.trim()?.ifEmpty { null }
            val serviceIntent = HudBridgeService.intent(
                context, role, host, port,
                demo = prefs.getBoolean(BridgeConfig.KEY_DEMO, false),
                amapPackage = navPackage,
                cruisePackage = cruisePackage,
                autoDiscover = prefs.getBoolean(
                    BridgeConfig.KEY_AUTO_DISCOVER, BridgeConfig.DEFAULT_AUTO_DISCOVER
                ),
            )
            ContextCompat.startForegroundService(context, serviceIntent)
            Log.i(TAG, "已在开机后请求启动投屏服务")
        } catch (e: IllegalStateException) {
            Log.w(TAG, "系统限制了开机启动投屏服务", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "系统拒绝开机启动投屏服务", e)
        }
    }

    companion object {
        private const val TAG = "AmapHudBoot"

        fun isEnabled(context: Context): Boolean {
            val state = context.packageManager.getComponentEnabledSetting(
                ComponentName(context, BootStartReceiver::class.java),
            )
            return state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
                state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }

        fun setEnabled(context: Context, enabled: Boolean) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, BootStartReceiver::class.java),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
