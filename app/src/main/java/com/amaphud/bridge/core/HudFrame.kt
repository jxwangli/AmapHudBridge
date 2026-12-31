package com.amaphud.bridge.core

import org.wulingcluster.sdk.NavMode

/**
 * 车机采集端 → 车萝卜 HUD 显示端之间的精简导航帧。
 * 只携带 HUD 抬头显示真正需要的字段，降低局域网传输开销；新增扩展字段均有默认值，向后兼容。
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
    // ---- 主题与扩展导航信息（第 1/2/3 大节） ----
    /** 主题规格紧凑 JSON（ThemeSpec.compactJson），随帧同源同步到 TCP 显示端与手机网页。 */
    val themeSpec: String = "",
    /** 高德昼夜广播：0=未知，1=白天(37)，2=夜间(38)。 */
    val dayNight: Int = 0,
    /** TMC 路况分段状态列表（0..7）。 */
    val tmcSegments: List<Int> = emptyList(),
    /** 已行驶占全程百分比 0..100，用于路况条本车三角位置。 */
    val tmcTraveledPercent: Int = 0,
    /** 多方向信号灯方向列表（1左/2直/3右/4掉头/0未知），与 lightItems 一一对应。 */
    val lightDirs: List<Int> = emptyList(),
    /** 多方向信号灯状态与倒计时编码：status * 1000 + remainingSec。 */
    val lightItems: List<Int> = emptyList(),
    /** 高速出口名称与方向。 */
    val exitName: String = "",
    val exitDirection: String = "",
    val exitDistanceMeters: Int = 0,
    /** 高德车辆定位与朝向。 */
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val bearingDeg: Float = 0f,
    /** 高德 30407 nextRoadProgressPrecent，0..100。 */
    val turnProgressPercent: Int = 0,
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
        connectionState, lastError, themeSpec, dayNight,
        tmcSegments.joinToString(","), tmcTraveledPercent,
        lightDirs.joinToString(","), lightItems.joinToString(","),
        exitName, exitDirection, exitDistanceMeters,
        lat, lon, bearingDeg, turnProgressPercent,
    ).joinToString("|")
}
