package com.amaphud.bridge.core

import org.wulingcluster.hub.nav.AmapNavProtocolParser

/**
 * 广播来源隔离：车机存在多个高德时，把「导航来源」和「巡航来源」分开，
 * 防止未标注发送方的广播或另一高德的导航引导串入当前选定来源。
 *
 * - 两个来源都未指定：保持原「全收」行为；
 * - 广播显式标注了发送包名：
 *   - 导航类广播（10001 引导 / 13011 车道 / 60073 路线与 TMC）只接受导航来源；
 *   - 其余广播（含 10065 巡航信息、10056 当前道路、12110 定位、红绿灯、电子眼、日夜状态）
 *     接受巡航来源或导航来源；
 * - 广播未标注发送包名且 AIDL 主通道活跃：丢弃，避免另一高德的广播覆盖主通道；
 * - 广播未标注发送包名且 AIDL 未连接：放行，用于断连兜底。
 */
object AmapSourceFilter {

    /** 仅属于导航态的广播类型，必须来自导航来源。 */
    private val NAV_ONLY_TYPES = setOf(
        AmapNavProtocolParser.BC_GUIDE,
        AmapNavProtocolParser.BC_LANES,
        AmapNavProtocolParser.BC_ROUTE_OR_TMC,
    )

    fun shouldAcceptBroadcast(
        senderPackage: String?,
        navPackage: String?,
        cruisePackage: String?,
        aidlActive: Boolean,
        broadcastType: Int = -1,
    ): Boolean {
        val nav = navPackage?.trim()?.takeIf { it.isNotEmpty() }
        val cruise = cruisePackage?.trim()?.takeIf { it.isNotEmpty() }
        if (nav == null && cruise == null) return true
        val sender = senderPackage?.trim().orEmpty()
        if (sender.isEmpty()) return !aidlActive
        if (broadcastType in NAV_ONLY_TYPES) return sender == (nav ?: cruise)
        return sender == nav || sender == cruise
    }

    /** 兼容旧的单来源调用。 */
    fun shouldAcceptBroadcast(
        senderPackage: String?,
        selectedPackage: String?,
        aidlActive: Boolean,
    ): Boolean = shouldAcceptBroadcast(senderPackage, selectedPackage, selectedPackage, aidlActive, -1)
}
