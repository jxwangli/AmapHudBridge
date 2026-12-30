package com.amaphud.bridge.core

/**
 * 广播来源隔离：车机存在多个高德时，防止未标注发送方的广播串入当前选定来源。
 *
 * - 未指定来源：保持原「全收」行为；
 * - 广播显式标注了发送包名：仅接受与选定包名一致者；
 * - 广播未标注发送包名且 AIDL 主通道活跃：丢弃，避免另一高德的广播覆盖主通道；
 * - 广播未标注发送包名且 AIDL 未连接：放行，用于断连兜底。
 */
object AmapSourceFilter {

    fun shouldAcceptBroadcast(
        senderPackage: String?,
        selectedPackage: String?,
        aidlActive: Boolean,
    ): Boolean {
        if (selectedPackage.isNullOrBlank()) return true
        val sender = senderPackage?.trim().orEmpty()
        if (sender.isNotEmpty()) return sender == selectedPackage
        return !aidlActive
    }
}
