package com.amaphud.bridge.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavMode

/** ClusterNavSnapshot ↔ 行分隔 JSON（UTF-8，单行 ≤ 8 KB）的纯 Kotlin 编解码。 */
object NavSnapshotCodec {

    const val MAX_LINE_LENGTH = 8 * 1024

    fun toHudFrame(
        snapshot: ClusterNavSnapshot,
        nowElapsedMs: Long = 0L,
        dayNight: Int = 0,
        themeSpec: String = "",
    ): HudFrame {
        val guide = snapshot.guide
        val light = snapshot.trafficLight
        val camera = snapshot.camera
        val safety = snapshot.safetyAlert
        val lanes = snapshot.lanes
        val tmc = snapshot.tmc
        val location = snapshot.location
        val tmcTraveled = if (tmc != null && tmc.totalDistance > 0) {
            (tmc.finishDistance.toFloat() * 100f / tmc.totalDistance.toFloat()).toInt().coerceIn(0, 100)
        } else 0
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
            speedKmh = (location?.speedKmh ?: 0f).toInt().coerceAtLeast(0),
            connectionState = snapshot.diagnostics.connectionState.name,
            lastError = snapshot.diagnostics.lastError,
            ts = System.currentTimeMillis(),
            themeSpec = themeSpec,
            dayNight = dayNight,
            tmcSegments = tmc?.items?.map { it.status.coerceIn(0, 7) }?.take(64) ?: emptyList(),
            tmcTraveledPercent = tmcTraveled,
            lightDirs = light?.items?.map { it.dir.coerceIn(0, 4) }?.take(8) ?: emptyList(),
            lightItems = light?.items?.take(8)?.map { item ->
                val sec = if (nowElapsedMs > 0L) light.itemRemainingSec(item, nowElapsedMs)
                else maxOf(item.redCountDownSec, item.greenLastSec)
                item.status.coerceIn(0, 3) * 1000 + sec.coerceIn(0, 999)
            } ?: emptyList(),
            exitName = guide?.exitNameInfo.orEmpty().take(32),
            exitDirection = guide?.exitDirectionInfo.orEmpty().take(24),
            exitDistanceMeters = if (guide?.exitNameInfo.orEmpty().isNotEmpty()) guide?.segRemainDis ?: 0 else 0,
            lat = if (location?.valid == true) location.lat else 0.0,
            lon = if (location?.valid == true) location.lon else 0.0,
            bearingDeg = if (location?.valid == true) location.bearingDeg else 0f,
            turnProgressPercent = guide?.nextRoadProgressPercent?.coerceIn(0, 100) ?: 0,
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
        if (frame.themeSpec.isNotEmpty()) o.put("themeSpec", frame.themeSpec)
        if (frame.dayNight != 0) o.put("dayNight", frame.dayNight)
        if (frame.tmcSegments.isNotEmpty()) o.put("tmcSegments", JSONArray(frame.tmcSegments))
        if (frame.tmcTraveledPercent != 0) o.put("tmcTraveledPercent", frame.tmcTraveledPercent)
        if (frame.lightDirs.isNotEmpty()) o.put("lightDirs", JSONArray(frame.lightDirs))
        if (frame.lightItems.isNotEmpty()) o.put("lightItems", JSONArray(frame.lightItems))
        if (frame.exitName.isNotEmpty()) o.put("exitName", frame.exitName)
        if (frame.exitDirection.isNotEmpty()) o.put("exitDirection", frame.exitDirection)
        if (frame.exitDistanceMeters != 0) o.put("exitDistanceMeters", frame.exitDistanceMeters)
        if (frame.lat != 0.0) o.put("lat", frame.lat)
        if (frame.lon != 0.0) o.put("lon", frame.lon)
        if (frame.bearingDeg != 0f) o.put("bearingDeg", frame.bearingDeg)
        if (frame.turnProgressPercent != 0) o.put("turnProgressPercent", frame.turnProgressPercent)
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
            laneIcons = readIntArray(o.optJSONArray("laneIcons"), 16),
            laneAdvised = readBoolArray(o.optJSONArray("laneAdvised"), 16),
            speedKmh = o.optInt("speedKmh"),
            connectionState = o.optString("connectionState"),
            lastError = o.optString("lastError"),
            ts = o.optLong("ts"),
            themeSpec = o.optString("themeSpec").take(6_000),
            dayNight = o.optInt("dayNight").coerceIn(0, 2),
            tmcSegments = readIntArray(o.optJSONArray("tmcSegments"), 64).map { it.coerceIn(0, 7) },
            tmcTraveledPercent = o.optInt("tmcTraveledPercent").coerceIn(0, 100),
            lightDirs = readIntArray(o.optJSONArray("lightDirs"), 8).map { it.coerceIn(0, 4) },
            lightItems = readIntArray(o.optJSONArray("lightItems"), 8).map { it.coerceIn(0, 3999) },
            exitName = o.optString("exitName").take(32),
            exitDirection = o.optString("exitDirection").take(24),
            exitDistanceMeters = o.optInt("exitDistanceMeters").coerceIn(0, 999_999),
            lat = o.optDouble("lat", 0.0).takeIf { it.isFinite() && it in -90.0..90.0 } ?: 0.0,
            lon = o.optDouble("lon", 0.0).takeIf { it.isFinite() && it in -180.0..180.0 } ?: 0.0,
            bearingDeg = o.optDouble("bearingDeg", 0.0).toFloat().coerceIn(0f, 360f),
            turnProgressPercent = o.optInt("turnProgressPercent").coerceIn(0, 100),
        )
    }

    /**
     * 有界读取一行文本：null 表示 EOF，"" 表示超过 maxChars 的非法行（已丢弃至行尾）。
     * 避免异常对端发送无换行的超长行造成接收端内存无限增长。
     */
    fun readBoundedLine(reader: BufferedReader, maxChars: Int = MAX_LINE_LENGTH): String? {
        val sb = StringBuilder()
        var tooLong = false
        var ch: Int
        while (reader.read().also { ch = it } != -1) {
            if (ch == '\n'.code) break
            if (ch == '\r'.code) continue
            if (!tooLong && sb.length < maxChars) sb.append(ch.toChar()) else tooLong = true
        }
        if (ch == -1 && !tooLong && sb.isEmpty()) return null
        return if (tooLong) "" else sb.toString()
    }

    private fun readIntArray(array: JSONArray?, limit: Int): List<Int> {
        if (array == null) return emptyList()
        val out = ArrayList<Int>(array.length().coerceAtMost(limit))
        for (i in 0 until array.length().coerceAtMost(limit)) out.add(array.optInt(i))
        return out
    }

    private fun readBoolArray(array: JSONArray?, limit: Int): List<Boolean> {
        if (array == null) return emptyList()
        val out = ArrayList<Boolean>(array.length().coerceAtMost(limit))
        for (i in 0 until array.length().coerceAtMost(limit)) out.add(array.optBoolean(i))
        return out
    }
}
