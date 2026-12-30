package com.amaphud.bridge.core

import org.wulingcluster.sdk.NavMode

/**
 * 车机采集端 → 车萝卜 HUD 显示端之间的精简导航帧。
 * 只携带 HUD 抬头显示真正需要的字段，降低局域网传输开销。
 */
data class HudFrame(
    val type: String = TYPE_NAV,
    val mode: NavMode = NavMode.STANDBY,
    val road: String = "",
    val nextRoad: String = "",
    val turnIcon: Int = 0,
    val roundAboutNum: Int = 0,
    val segRemainDis: Int = 0,
    val routeRemainDis: Int = 0,
    val etaText: String = "",
    val limitedSpeed: Int = 0,
    val lightStatus: Int = 0,
    val lightCountdownSec: Int = 0,
    val cameraType: Int = 0,
    val cameraDistanceMeters: Int = 0,
    val safetyType: Int = 0,
    val safetyDistanceMeters: Int = 0,
    val laneIcons: List<Int> = emptyList(),
    val laneAdvised: List<Boolean> = emptyList(),
    val speedKmh: Int = 0,
    val connectionState: String = "",
    val lastError: String = "",
    val ts: Long = 0L,
) {
    companion object {
        const val TYPE_NAV = "nav"
        const val TYPE_PING = "ping"
        const val TYPE_STATUS = "status"
        const val TYPE_HELLO = "hello"

        val EMPTY = HudFrame()
    }

    /** 去掉时间戳后用于去重，避免心跳/时间变化触发无意义重绘。 */
    fun visualKey(): String = listOf(
        type, mode, road, nextRoad, turnIcon, roundAboutNum, segRemainDis,
        routeRemainDis, etaText, limitedSpeed, lightStatus, lightCountdownSec,
        cameraType, cameraDistanceMeters, safetyType, safetyDistanceMeters,
        laneIcons.joinToString(","), laneAdvised.joinToString(","), speedKmh,
        connectionState, lastError,
    ).joinToString("|")
}
