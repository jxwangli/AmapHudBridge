package com.amaphud.bridge.core

import org.wulingcluster.sdk.NavMode

/** 无车联调用：生成巡航/城市导航/高速导航循环演示帧，不进入真实仪表通道。 */
object DemoFrameGenerator {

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
                cameraDistanceMeters = 900,
                cameraType = 5,
                safetyType = 15,
                safetyDistanceMeters = 620,
                speedKmh = 108,
                connectionState = "DEMO",
                ts = System.currentTimeMillis(),
            )
        }
    }
}
