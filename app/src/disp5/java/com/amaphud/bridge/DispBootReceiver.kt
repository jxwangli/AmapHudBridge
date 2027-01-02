package com.amaphud.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/** 纯接收端设备（车萝卜等 HUD 屏）通电即投屏：开机广播固定拉起接收服务。 */
class DispBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            ContextCompat.startForegroundService(context, DispService.intent(context))
            Log.i(TAG, "已在开机后启动 HUD 接收端服务")
        } catch (e: Exception) {
            Log.w(TAG, "系统限制了开机启动接收端服务", e)
        }
    }

    companion object {
        private const val TAG = "AmapHudDispBoot"
    }
}
