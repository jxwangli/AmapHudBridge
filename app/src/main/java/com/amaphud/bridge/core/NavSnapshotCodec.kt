package com.amaphud.bridge.core

import org.json.JSONArray
import org.json.JSONObject
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavMode

/** ClusterNavSnapshot ↔ 行分隔 JSON（UTF-8，单行 ≤ 8 KB）的纯 Kotlin 编解码。 */
object NavSnapshotCodec {

    const val MAX_LINE_LENGTH = 8 * 1024

    fun toHudFrame(snapshot: ClusterNavSnapshot, nowElapsedMs: Long = 0L): HudFrame {
        val guide = snapshot.guide
        val light = snapshot.trafficLight
        val camera = snapshot.camera
        val safety = snapshot.safetyAlert
        val lanes = snapshot.lanes
        return HudFrame(
            type = HudFrame.TYPE_NAV,
            mode = snapshot.mode,
            road = guide?.curRoadName.orEmpty(),
            nextRoad = guide?.nextRoadName.orEmpty(),
            turnIcon = if ((guide?.newTurnIcon ?: 0) > 0) guide!!.newTurnIcon else guide?.turnIcon ?: 0,
            roundAboutNum = guide?.roundAboutNum ?: 0,
            segRemainDis = guide?.segRemainDis ?: 0,
            routeRemainDis = guide?.routeRemainDis ?: 0,
            etaText = guide?.etaText.orEmpty(),
            limitedSpeed = guide?.limitedSpeed ?: 0,
            lightStatus = light?.status ?: 0,
            lightCountdownSec = if (light != null && nowElapsedMs > 0L) {
                light.effectiveLightRemainingSec(nowElapsedMs)
            } else {
                light?.redCountDownSec ?: 0
            },
            cameraType = camera?.cameraType ?: 0,
            cameraDistanceMeters = camera?.distanceMeters ?: 0,
            safetyType = safety?.facilityType ?: 0,
            safetyDistanceMeters = safety?.distanceMeters ?: 0,
            laneIcons = lanes?.items?.map { it.icon } ?: emptyList(),
            laneAdvised = lanes?.items?.map { it.advised } ?: emptyList(),
            speedKmh = (snapshot.location?.speedKmh ?: 0f).toInt().coerceAtLeast(0),
            connectionState = snapshot.diagnostics.connectionState.name,
            lastError = snapshot.diagnostics.lastError,
            ts = System.currentTimeMillis(),
        )
    }

    fun encode(frame: HudFrame): String {
        val o = JSONObject()
        o.put("type", frame.type)
        o.put("mode", frame.mode.name)
        o.put("road", frame.road)
        o.put("nextRoad", frame.nextRoad)
        o.put("turnIcon", frame.turnIcon)
        o.put("roundAboutNum", frame.roundAboutNum)
        o.put("segRemainDis", frame.segRemainDis)
        o.put("routeRemainDis", frame.routeRemainDis)
        o.put("etaText", frame.etaText)
        o.put("limitedSpeed", frame.limitedSpeed)
        o.put("lightStatus", frame.lightStatus)
        o.put("lightCountdownSec", frame.lightCountdownSec)
        o.put("cameraType", frame.cameraType)
        o.put("cameraDistanceMeters", frame.cameraDistanceMeters)
        o.put("safetyType", frame.safetyType)
        o.put("safetyDistanceMeters", frame.safetyDistanceMeters)
        o.put("laneIcons", JSONArray(frame.laneIcons))
        o.put("laneAdvised", JSONArray(frame.laneAdvised))
        o.put("speedKmh", frame.speedKmh)
        o.put("connectionState", frame.connectionState)
        o.put("lastError", frame.lastError)
        o.put("ts", frame.ts)
        return o.toString()
    }

    fun decode(line: String): HudFrame? {
        if (line.isBlank() || line.length > MAX_LINE_LENGTH) return null
        val o = runCatching { JSONObject(line) }.getOrNull() ?: return null
        val type = o.optString("type", HudFrame.TYPE_NAV)
        val mode = runCatching { NavMode.valueOf(o.optString("mode", "STANDBY")) }
            .getOrDefault(NavMode.STANDBY)
        return HudFrame(
            type = type,
            mode = mode,
            road = o.optString("road"),
            nextRoad = o.optString("nextRoad"),
            turnIcon = o.optInt("turnIcon"),
            roundAboutNum = o.optInt("roundAboutNum"),
            segRemainDis = o.optInt("segRemainDis"),
            routeRemainDis = o.optInt("routeRemainDis"),
            etaText = o.optString("etaText"),
            limitedSpeed = o.optInt("limitedSpeed"),
            lightStatus = o.optInt("lightStatus"),
            lightCountdownSec = o.optInt("lightCountdownSec"),
            cameraType = o.optInt("cameraType"),
            cameraDistanceMeters = o.optInt("cameraDistanceMeters"),
            safetyType = o.optInt("safetyType"),
            safetyDistanceMeters = o.optInt("safetyDistanceMeters"),
            laneIcons = readIntArray(o.optJSONArray("laneIcons")),
            laneAdvised = readBoolArray(o.optJSONArray("laneAdvised")),
            speedKmh = o.optInt("speedKmh"),
            connectionState = o.optString("connectionState"),
            lastError = o.optString("lastError"),
            ts = o.optLong("ts"),
        )
    }

    private fun readIntArray(array: JSONArray?): List<Int> {
        if (array == null) return emptyList()
        val out = ArrayList<Int>(array.length().coerceAtMost(16))
        for (i in 0 until array.length().coerceAtMost(16)) out.add(array.optInt(i))
        return out
    }

    private fun readBoolArray(array: JSONArray?): List<Boolean> {
        if (array == null) return emptyList()
        val out = ArrayList<Boolean>(array.length().coerceAtMost(16))
        for (i in 0 until array.length().coerceAtMost(16)) out.add(array.optBoolean(i))
        return out
    }
}
