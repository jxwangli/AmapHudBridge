package com.amaphud.bridge.core

import org.wulingcluster.sdk.NavMode

/** 无车联调用：生成巡航/城市导航/高速导航循环演示帧，覆盖主题与扩展导航信息，不进入真实仪表通道。 */
object DemoFrameGenerator {

    private const val DEMO_LAT = 22.8100
    private const val DEMO_LON = 108.3800

    fun frame(elapsedMs: Long): HudFrame {
        val phase = (elapsedMs / 12_000L) % 3L
        return when (phase) {
            0L -> HudFrame(
                mode = NavMode.CRUISE,
                road = "民族大道",
                limitedSpeed = 60,
                lightStatus = 2,
                lightCountdownSec = (18 - elapsedMs / 1000L % 18).toInt(),
                cameraDistanceMeters = 280,
                cameraType = 1,
                speedKmh = 62,
                connectionState = "DEMO",
                ts = System.currentTimeMillis(),
                dayNight = 1,
                tmcSegments = listOf(1, 1, 2, 1, 1, 0),
                tmcTraveledPercent = 45,
                lightDirs = listOf(1, 2, 3),
                lightItems = listOf(1000 + (18 - elapsedMs / 1000L % 18).toInt(), 2000, 3000 + 9),
                lat = DEMO_LAT,
                lon = DEMO_LON,
                bearingDeg = 90f,
            )
            1L -> HudFrame(
                mode = NavMode.NAVIGATING,
                road = "民族大道",
                nextRoad = "金湖路",
                turnIcon = 3,
                segRemainDis = (180 + 600 - elapsedMs % 600).toInt(),
                routeRemainDis = 4600,
                etaText = "14:28",
                limitedSpeed = 60,
                lightStatus = 1,
                lightCountdownSec = (20 - elapsedMs / 1000L % 20).toInt(),
                cameraDistanceMeters = 320,
                cameraType = 1,
                safetyType = 11,
                safetyDistanceMeters = 450,
                laneIcons = listOf(0, 0, 3),
                laneAdvised = listOf(false, false, true),
                speedKmh = 48,
                connectionState = "DEMO",
                ts = System.currentTimeMillis(),
                dayNight = 1,
                tmcSegments = listOf(0, 1, 1, 3, 3, 2, 1),
                tmcTraveledPercent = 38,
                lightDirs = listOf(1, 2, 3),
                lightItems = listOf(1000 + (20 - elapsedMs / 1000L % 20).toInt(), 1000 + 6, 2000 + 15),
                turnProgressPercent = (elapsedMs % 12_000L * 100 / 12_000L).toInt(),
                lat = DEMO_LAT,
                lon = DEMO_LON,
                bearingDeg = 90f,
            )
            else -> HudFrame(
                mode = NavMode.NAVIGATING,
                road = "G75 兰海高速",
                nextRoad = "服务区出口",
                turnIcon = 5,
                segRemainDis = (1200 + 800 - elapsedMs % 800).toInt(),
                routeRemainDis = 86000,
                etaText = "17:05",
                limitedSpeed = 120,
                lightStatus = 1,
                lightCountdownSec = (15 - elapsedMs / 1000L % 15).toInt(),
                lightDirs = listOf(1, 2, 3),
                lightItems = listOf(1000 + (15 - elapsedMs / 1000L % 15).toInt(), 2000 + 8, 3000 + 12),
                laneIcons = listOf(0, 0, 3),
                laneAdvised = listOf(false, false, true),
                cameraDistanceMeters = 900,
                cameraType = 5,
                safetyType = 15,
                safetyDistanceMeters = 620,
                speedKmh = 108,
                connectionState = "DEMO",
                ts = System.currentTimeMillis(),
                dayNight = 2,
                tmcSegments = listOf(1, 1, 1, 2, 3, 4, 2, 1),
                tmcTraveledPercent = 52,
                exitName = "14B",
                exitDirection = "G75 服务区",
                exitDistanceMeters = (600 + 600 - elapsedMs % 600).toInt(),
                turnProgressPercent = (elapsedMs % 12_000L * 100 / 12_000L).toInt(),
                lat = DEMO_LAT,
                lon = DEMO_LON,
                bearingDeg = 90f,
            )
        }
    }
}
