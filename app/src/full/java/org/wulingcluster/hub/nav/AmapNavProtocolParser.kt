package org.wulingcluster.hub.nav

import org.json.JSONArray
import org.json.JSONObject
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavManeuverRoad
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavRouteOverviewData
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import java.util.Collections
import kotlin.math.abs

/** 键-值抽象，隔离 Android Bundle，便于纯 JVM 单测。 */
interface NavExtraReader {
    fun getString(key: String): String?
    fun getInt(key: String): Int?
    fun getLong(key: String): Long?
    fun getDouble(key: String): Double?
    fun getBoolean(key: String): Boolean?
    fun contains(key: String): Boolean
}

/** 基于 Map 的纯 Kotlin 键值读取器，兼用于单测与低可信广播安全拷贝。 */
class MapNavExtraReader(private val values: Map<String, Any?>) : NavExtraReader {
    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun getString(key: String): String? = when (val v = values[key]) {
        is String -> v
        is Number -> v.toString()
        is Boolean -> v.toString()
        else -> null
    }

    override fun getInt(key: String): Int? = when (val v = values[key]) {
        is Int -> v
        is Long -> v.toInt()
        is Short -> v.toInt()
        is Byte -> v.toInt()
        is Float -> if (v.isFinite()) v.toInt() else null
        is Double -> if (v.isFinite()) v.toInt() else null
        is Boolean -> if (v) 1 else 0
        is String -> v.trim().let { s ->
            s.toIntOrNull() ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
        }
        else -> null
    }

    override fun getLong(key: String): Long? = when (val v = values[key]) {
        is Long -> v
        is Int -> v.toLong()
        is Short -> v.toLong()
        is Byte -> v.toLong()
        is Float -> if (v.isFinite()) v.toLong() else null
        is Double -> if (v.isFinite()) v.toLong() else null
        is Boolean -> if (v) 1L else 0L
        is String -> v.trim().let { s ->
            s.toLongOrNull() ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
        }
        else -> null
    }

    override fun getDouble(key: String): Double? = when (val v = values[key]) {
        is Double -> if (v.isFinite()) v else null
        is Float -> if (v.isFinite()) v.toDouble() else null
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    override fun getBoolean(key: String): Boolean? = when (val v = values[key]) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> when (v.trim().lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
        else -> null
    }
}

enum class NavStateKind {
    NAV_START,
    NAV_STOP,
    CRUISE_START,
    CRUISE_STOP,
    AUTO_STATUS, // 9.5 AIDL 独立码表，不套用 EXTRA_STATE 的启停枚举
    OTHER,
}

sealed interface ParsedNavEvent {
    val source: NavChannelSource
    val protocolId: Int

    data class GuideUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val guide: NavGuideData,
        val location: NavLocationData? = null,
        val camera: NavCameraAlertData? = null,
        val isNavigationPacket: Boolean = true,
        val guideType: Int = -1,
        // icon/newIcon 是同一条指令的两种编码。只允许整组缺失时短暂补全，绝不跨包拼接。
        val hasTurnFields: Boolean = guide.turnIcon > 0 || guide.newTurnIcon > 0 || guide.roundAboutNum > 0,
        val hasRoundabout: Boolean = guide.roundAboutNum > 0,
        val hasNextRoad: Boolean = true,
        val hasSegmentDistance: Boolean = true,
    ) : ParsedNavEvent

    data class StateUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val rawState: Int,
        val kind: NavStateKind,
        val isSimulation: Boolean = false,
    ) : ParsedNavEvent

    data class LanesUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val lanes: NavLaneData,
        val singleDirAdvisedMask: Int = 0,
        val hasNaviLaneSignature: Boolean = false,
    ) : ParsedNavEvent

    data class ManeuverVectorUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val maneuver: NavManeuverVectorData,
    ) : ParsedNavEvent

    data class TmcUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val tmc: NavTmcData,
    ) : ParsedNavEvent

    data class RouteOverviewUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val overview: NavRouteOverviewData,
        val initialTmc: NavTmcData? = null,
    ) : ParsedNavEvent

    data class TrafficLightUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val light: NavTrafficLightData,
    ) : ParsedNavEvent

    data class CameraUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val camera: NavCameraAlertData,
    ) : ParsedNavEvent

    data class SafetyFacilityUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val safety: NavSafetyAlertData,
    ) : ParsedNavEvent

    data class LocationUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val location: NavLocationData,
    ) : ParsedNavEvent

    data class RoadNameUpdate(
        override val source: NavChannelSource,
        override val protocolId: Int,
        val curRoadName: String,
    ) : ParsedNavEvent

    data class UnhandledPacket(
        override val source: NavChannelSource,
        override val protocolId: Int,
    ) : ParsedNavEvent
}

/**
 * 高德车机版 9.5 官方协议双通道（AIDL JSON + 标准广播）纯解析器。
 * 不依赖 Android Binder/Context，仅依赖 org.json.JSONObject 与 NavExtraReader。
 */
object AmapNavProtocolParser {

    const val MAX_JSON_LENGTH = 256 * 1024
    const val MAX_VECTOR_POINTS = 64
    const val UNKNOWN_LANE_ICON = -1
    private const val MAX_MANEUVER_ROADS = 32
    private const val MAX_LANES = 16
    private const val MAX_TRAFFIC_LIGHTS = 8
    private const val MAX_RAW_TRAFFIC_LIGHTS = 64

    /** 高德 80189 及广播红绿灯扩展的已知原始灯态集合：-1=黄灯/过渡、0=无（显式灭灯）、1=红、2/3/5/6=黄、4=绿。 */
    private val KNOWN_RAW_LIGHT_STATUSES = -1..6

    /** 高德 80189 实测黄灯/过渡态原始 status：黄灯期间出现，dir=0，redLightCountDownSeconds 为黄灯余秒。 */
    private const val RAW_STATUS_TRANSITION = -1
    private const val MAX_TMC_ITEMS = 64
    private const val MAX_STREET_NAMES = 32
    private const val MAX_STRING_LEN = 128
    private const val MAX_STREET_LEN = 64

    // AIDL 协议号
    const val PROTO_ROUTE_OVERVIEW = 30005
    const val PROTO_STATE = 30200
    const val PROTO_LOC_ALT = 30201
    const val PROTO_GUIDE = 30407
    const val PROTO_LANES = 30424
    const val PROTO_SAFETY_FACILITY = 30425
    const val PROTO_MANEUVER_VECTOR = 30426
    const val PROTO_TMC = 30435
    const val PROTO_OPEN_TMC = 30436
    const val PROTO_CUR_ROAD = 80057
    const val PROTO_LOCATION = 80063
    const val PROTO_CAMERA = 80105
    const val PROTO_TRAFFIC_LIGHT = 80189

    // 标准广播 KEY_TYPE
    const val BC_GUIDE = 10001
    const val BC_STATE = 10019
    const val BC_CUR_ROAD = 10056
    const val BC_CRUISE_INFO = 10065
    const val BC_LOCATION = 12110
    const val BC_LANES = 13011
    const val BC_TRAFFIC_LIGHT = 13012
    const val BC_CAMERA = 13019
    const val BC_EXT_CONFIG = 60021
    const val BC_ROUTE_OR_TMC = 60073

    const val ACTION_AMAP_BROADCAST = "AUTONAVI_STANDARD_BROADCAST_SEND"
    const val KEY_TYPE = "KEY_TYPE"

    fun parseAidlJson(
        rawJson: String,
        source: NavChannelSource = NavChannelSource.AIDL,
        depth: Int = 0,
    ): ParsedNavEvent? {
        if (depth > 1 || rawJson.isBlank() || rawJson.length > MAX_JSON_LENGTH) return null
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val protocolId = optIntFlex(root, "protocolId", "protocol_id", "requestProtocolId")
        if (protocolId <= 0) return null

        val dataObj = extractDataObject(root) ?: root
        return when (protocolId) {
            PROTO_GUIDE -> parseAidlGuide(dataObj, source, protocolId)
            PROTO_STATE -> parseAidlState(root, dataObj, source, protocolId)
            PROTO_LANES -> parseAidlLanes(dataObj, source, protocolId)
            PROTO_MANEUVER_VECTOR -> parseAidlManeuverVector(dataObj, source, protocolId)
            PROTO_TMC -> parseAidlTmc(dataObj, source, protocolId)
            PROTO_ROUTE_OVERVIEW -> parseAidlRouteOverview(dataObj, source, protocolId)
            PROTO_TRAFFIC_LIGHT -> parseAidlTrafficLight(dataObj, source, protocolId)
            PROTO_CAMERA -> parseAidlCamera(dataObj, source, protocolId)
            PROTO_SAFETY_FACILITY -> parseAidlSafetyFacility(dataObj, source, protocolId)
            PROTO_LOCATION, PROTO_LOC_ALT -> parseAidlLocation(dataObj, source, protocolId)
            PROTO_CUR_ROAD -> parseAidlCurRoad(dataObj, source, protocolId)
            else -> ParsedNavEvent.UnhandledPacket(source = source, protocolId = protocolId)
        }
    }

    fun parseBroadcast(
        reader: NavExtraReader,
        source: NavChannelSource = NavChannelSource.BROADCAST,
    ): ParsedNavEvent? {
        val keyType = reader.getInt(KEY_TYPE) ?: return null
        if (keyType <= 0) return null
        return when (keyType) {
            BC_GUIDE -> parseBroadcastGuide(reader, source, keyType)
            BC_STATE -> parseBroadcastState(reader, source, keyType)
            BC_TRAFFIC_LIGHT -> if (isBroadcastLanePayload(reader)) {
                parseBroadcastLanes(reader, source, keyType)
            } else {
                parseBroadcastTrafficLight(reader, source, keyType)
            }
            BC_LANES -> parseBroadcastLanes(reader, source, keyType)
            BC_CUR_ROAD -> {
                val road = cleanString(reader.getString("CUR_ROAD_NAME") ?: reader.getString("ROAD_NAME"))
                if (road.isNotEmpty()) ParsedNavEvent.RoadNameUpdate(source, keyType, road)
                else ParsedNavEvent.UnhandledPacket(source, keyType)
            }
            BC_ROUTE_OR_TMC -> parseBroadcastRouteOrTmc(reader, source, keyType)
            BC_LOCATION -> parseBroadcastLocation(reader, source, keyType)
            BC_CAMERA -> parseBroadcastCamera(reader, source, keyType)
            BC_CRUISE_INFO -> parseBroadcastCruiseInfo(reader, source, keyType)
            BC_EXT_CONFIG -> parseBroadcastExt(reader, source, keyType)
            else -> ParsedNavEvent.UnhandledPacket(source, keyType)
        }
    }

    private fun extractDataObject(root: JSONObject): JSONObject? {
        val raw = root.opt("data") ?: return null
        return when (raw) {
            is JSONObject -> raw
            is String -> raw.takeIf { it.isNotBlank() && it.length <= MAX_JSON_LENGTH }
                ?.let { str -> runCatching { JSONObject(str) }.getOrNull() }
            else -> null
        }
    }

    private fun parseAidlGuide(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent.GuideUpdate {
        val curRoad = optCleanString(d, "curRoadName")
        val nextRoad = optCleanString(d, "nextRoadName")
        val nextNextRoad = optCleanString(d, "nextNextRoadName")
        val icon = optIntFlex(d, "icon").coerceAtLeast(0)
        val newIcon = optIntFlex(d, "newIcon").coerceAtLeast(0)
        val nextNextIcon = optIntFlex(d, "nextNextTurnIcon").coerceAtLeast(0)
        val segRemainDis = optIntFlex(d, "segRemainDis").coerceAtLeast(0)
        val segRemainTime = optIntFlex(d, "segRemainTime").coerceAtLeast(0)
        val nextSegRemainDis = optIntFlex(d, "nextSegRemainDis").coerceAtLeast(0)
        val routeRemainDis = optIntFlex(d, "routeRemainDis").coerceAtLeast(0)
        val routeRemainTime = optIntFlex(d, "routeRemainTime").coerceAtLeast(0)
        val routeAllDis = optIntFlex(d, "routeAllDis").coerceAtLeast(0)
        // 高德 9.5 官方字段拼写为 nextRoadProgressPrecent，同时兼容正确拼写
        val progress = optIntFlex(d, "nextRoadProgressPrecent", "nextRoadProgressPercent").coerceIn(0, 100)

        val guide = NavGuideData(
            curRoadName = curRoad,
            nextRoadName = nextRoad,
            nextNextRoadName = nextNextRoad,
            turnIcon = icon,
            newTurnIcon = newIcon,
            nextNextTurnIcon = nextNextIcon,
            roundAboutNum = optIntFlex(d, "roundAboutNum").coerceAtLeast(0),
            roundAllNum = optIntFlex(d, "roundAllNum").coerceAtLeast(0),
            roundaboutOutAngle = optIntFlex(d, "roundaboutOutAngle").coerceAtLeast(0),
            segRemainDis = segRemainDis,
            segRemainTime = segRemainTime,
            nextSegRemainDis = nextSegRemainDis,
            nextRoadProgressPercent = progress,
            routeRemainDis = routeRemainDis,
            routeRemainTime = routeRemainTime,
            routeAllDis = routeAllDis,
            etaText = optCleanString(d, "etaText"),
            routeRemainTrafficLightNum = optIntFlex(d, "routeRemainTrafficLightNum").coerceAtLeast(0),
            exitNameInfo = optCleanString(d, "exitNameInfo"),
            exitDirectionInfo = optCleanString(d, "exitDirectionInfo"),
            sapaName = optCleanString(d, "sapaName"),
            sapaDist = optIntFlex(d, "sapaDist").coerceAtLeast(0),
            sapaType = optIntFlex(d, "sapaType").coerceAtLeast(0),
            endPoiName = optCleanString(d, "endPOIName", "endPoiName"),
            limitedSpeed = optIntFlex(d, "limitedSpeed").coerceAtLeast(0),
            roadType = optIntFlex(d, "roadType").coerceAtLeast(0),
            source = source,
        )

        val lat = optDoubleFlex(d, "carLatitude")
        val lon = optDoubleFlex(d, "carLongitude")
        val bearing = normalizeBearing(optDoubleFlex(d, "carDirection") ?: 0.0)
        val speed = (optDoubleFlex(d, "curSpeed") ?: 0.0).coerceAtLeast(0.0).toFloat()
        val location = if (isValidLatLon(lat, lon)) {
            NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = bearing,
                speedKmh = speed,
                source = source,
            )
        } else {
            null
        }

        // 仅在 30407 携带有效电子眼时生成警报，避免缺省 -1 误杀 80105 区间测速
        val camDist = optIntFlex(d, "cameraDist", defaultValue = -1)
        val camType = optIntFlex(d, "cameraType", defaultValue = -1)
        val camSpeed = optIntFlex(d, "cameraSpeed").coerceAtLeast(0)
        val camera = if (camDist > 0 || camType > 0) {
            NavCameraAlertData(
                active = true,
                cameraType = camType.coerceAtLeast(0),
                distanceMeters = camDist.coerceAtLeast(0),
                limitSpeed = camSpeed,
                source = source,
            )
        } else {
            null
        }

        val guideType = optIntFlex(d, "type", defaultValue = -1)
        val isNavPacket = guideType != 2 &&
            (segRemainDis > 0 || routeRemainDis > 0 || nextRoad.isNotEmpty())
        return ParsedNavEvent.GuideUpdate(
            source = source,
            protocolId = protocolId,
            guide = guide,
            location = location,
            camera = camera,
            isNavigationPacket = isNavPacket,
            guideType = guideType,
            hasTurnFields = d.has("icon") || d.has("newIcon"),
            hasRoundabout = d.has("roundAboutNum"),
            hasNextRoad = d.has("nextRoadName"),
            hasSegmentDistance = d.has("segRemainDis"),
        )
    }

    private fun parseAidlState(
        root: JSONObject,
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val rawState = optIntFlex(d, "EXTRA_STATE", "state", "extraState", defaultValue = Int.MIN_VALUE)
        if (rawState != Int.MIN_VALUE) return mapStateEvent(source, protocolId, rawState)

        // 9.5 正常导航也周期发送 autoStatus=12，不能按旧版 state=12 结束导航。
        // 仅接受 AIDL 的成功状态通知；整数文本可兼容，但不截断小数为启停提示。
        val autoStatus = d.strictInt("autoStatus")
        if (source != NavChannelSource.AIDL || autoStatus == null ||
            (root.has("messageType") && root.optString("messageType") != "dispatch") ||
            (root.has("statusCode") && root.strictInt("statusCode") != 200) ||
            (d.has("resultCode") && d.strictInt("resultCode") != 10000)
        ) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        return ParsedNavEvent.StateUpdate(source, protocolId, autoStatus, NavStateKind.AUTO_STATUS)
    }

    private fun JSONObject.strictInt(key: String): Int? = when (val value = opt(key)) {
        is Int -> value
        is Long, is String -> value.toString().trim().toIntOrNull()
        else -> null
    }

    private fun mapStateEvent(source: NavChannelSource, protocolId: Int, rawState: Int): ParsedNavEvent.StateUpdate =
        when (rawState) {
            8 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.NAV_START, isSimulation = false)
            10, 34 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.NAV_START, isSimulation = true)
            9, 11, 12, 35 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.NAV_STOP, isSimulation = false)
            24 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.CRUISE_START, isSimulation = false)
            25 -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.CRUISE_STOP, isSimulation = false)
            else -> ParsedNavEvent.StateUpdate(source, protocolId, rawState, NavStateKind.OTHER, isSimulation = false)
        }

    private data class ParsedLaneArray(
        val items: List<NavLaneItem>,
        val singleDirAdvisedMask: Int,
        val hasNaviLaneSignature: Boolean,
    )

    private fun parseAidlLanes(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent.LanesUpdate {
        val array = d.optJSONArray("trafficLaneInfos")
            ?: d.optJSONArray("laneInfos")
            ?: d.optJSONArray("lanes")
            ?: d.optJSONArray("drive_way_info")
        val parsed = parseLaneArray(array)
        val hasEnabled = d.has("trafficLaneEnabled") || d.has("enabled") || d.has("drive_way_enabled")
        val enabled = if (hasEnabled) {
            optBoolFlex(d, "trafficLaneEnabled", "enabled", "drive_way_enabled")
        } else {
            parsed.items.isNotEmpty()
        }
        val effectiveEnabled = enabled && parsed.items.isNotEmpty()
        return ParsedNavEvent.LanesUpdate(
            source = source,
            protocolId = protocolId,
            lanes = NavLaneData(
                enabled = effectiveEnabled,
                items = if (enabled) parsed.items else emptyList(),
                source = source,
            ),
            singleDirAdvisedMask = if (effectiveEnabled) parsed.singleDirAdvisedMask else 0,
            hasNaviLaneSignature = if (effectiveEnabled) parsed.hasNaviLaneSignature else false,
        )
    }

    private fun parseLaneArray(array: JSONArray?): ParsedLaneArray {
        if (array == null || array.length() == 0) {
            return ParsedLaneArray(emptyList(), singleDirAdvisedMask = 0, hasNaviLaneSignature = false)
        }
        val count = array.length().coerceAtMost(MAX_LANES)
        val items = ArrayList<NavLaneItem>(count)
        var singleDirAdvisedMask = 0
        var hasNaviLaneSignature = false
        for (i in 0 until count) {
            val obj = array.optJSONObject(i) ?: continue
            val laneNo = optIntFlex(obj, "trafficLaneNo", "laneNo", "drive_way_number", defaultValue = i)
            // 保留未知图标标识 -1，严禁 coerceAtLeast(0) 误转成直行(0)；0..89 合成码按真值表规范化，>89 原样透传交由渲染层降级
            val rawIcon = optLaneIcon(
                obj,
                "trafficLaneIcon",
                "icon",
                "laneIcon",
                "trafficLaneBackIcon",
                "drive_way_lane_Back_icon",
            )
            val explicitAdvised = optBoolFlex(obj, "trafficLaneAdvised", "advised", "isAdvised", "recommend")
            val rawLaneType = optIntFlex(obj, "trafficLaneType", "laneType").coerceAtLeast(0)
            val extended = optIntFlex(obj, "trafficLaneExtended", "extended", "trafficLaneExt").coerceAtLeast(0)
            val itemIndex = items.size
            if (rawIcon in 15..29 || rawIcon in 56..62) {
                singleDirAdvisedMask = singleDirAdvisedMask or (1 shl itemIndex)
            }
            if (rawIcon in 0..14 || rawIcon in 30..55 || rawIcon in 63..83) {
                hasNaviLaneSignature = true
            }
            items.add(normalizeLaneItem(laneNo, rawIcon, explicitAdvised, rawLaneType, extended))
        }
        return ParsedLaneArray(
            items = items,
            singleDirAdvisedMask = singleDirAdvisedMask,
            hasNaviLaneSignature = hasNaviLaneSignature,
        )
    }

    /**
     * 将高德 9.5 `30424` / `EXTRA_DRIVE_WAY` 下发的 `0..89` 合成图标码规范化为内部标准 `landBack` 枚举、
     * 推荐态与特殊车道类型（依据官方 `libhsl.so::InitLandList()` 真值表）。
     */
    internal fun normalizeLaneItem(
        laneNo: Int,
        rawIcon: Int,
        explicitAdvised: Boolean,
        rawLaneType: Int,
        extended: Int = 0,
    ): NavLaneItem {
        val safeLaneType = rawLaneType.coerceAtLeast(0)
        val safeExtended = extended.coerceAtLeast(0)
        val icon: Int
        val advised: Boolean
        val defaultLaneType: Int
        when {
            rawIcon < 0 -> {
                icon = UNKNOWN_LANE_ICON
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon in 0..14 -> {
                icon = rawIcon
                advised = explicitAdvised
                defaultLaneType = 0
            }
            // 15..29 既对应巡航态 front=-1 也对应导航单向推荐 front=back，必须信任显式 advised
            rawIcon in 15..29 -> {
                icon = rawIcon - 15
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon in 30..48 -> {
                icon = when (rawIcon) {
                    30, 31 -> 2
                    32, 33 -> 4
                    34, 35 -> 6
                    36, 37, 38 -> 7
                    39, 40 -> 9
                    41, 42 -> 10
                    43, 44 -> 11
                    45, 46 -> 12
                    else -> 14 // 47, 48
                }
                advised = true
                defaultLaneType = 0
            }
            rawIcon in 49..53 -> {
                icon = rawIcon - 33
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon == 54 || rawIcon == 61 -> {
                icon = 21
                advised = explicitAdvised
                defaultLaneType = 1
            }
            rawIcon == 55 || rawIcon == 62 -> {
                icon = 23
                advised = explicitAdvised
                defaultLaneType = 3
            }
            rawIcon in 56..60 -> {
                icon = rawIcon - 40
                advised = explicitAdvised
                defaultLaneType = 0
            }
            rawIcon in 63..70 -> {
                advised = true
                when (rawIcon) {
                    63 -> {
                        icon = 0
                        defaultLaneType = 0
                    }
                    64 -> {
                        icon = 1
                        defaultLaneType = 0
                    }
                    65 -> {
                        icon = 3
                        defaultLaneType = 0
                    }
                    66 -> {
                        icon = 5
                        defaultLaneType = 0
                    }
                    67 -> {
                        icon = 8
                        defaultLaneType = 0
                    }
                    68 -> {
                        icon = 13
                        defaultLaneType = 0
                    }
                    69 -> {
                        icon = 21
                        defaultLaneType = 1
                    }
                    else -> { // 70
                        icon = 23
                        defaultLaneType = 3
                    }
                }
            }
            rawIcon in 71..83 -> {
                icon = when (rawIcon) {
                    71, 72, 73 -> 16
                    74, 75 -> 17
                    76, 77, 78 -> 18
                    79, 80, 81 -> 19
                    else -> 20 // 82, 83
                }
                advised = true
                defaultLaneType = 0
            }
            rawIcon == 85 -> {
                icon = 25
                advised = explicitAdvised
                defaultLaneType = 2
            }
            rawIcon == 88 -> {
                icon = 24
                advised = explicitAdvised
                defaultLaneType = 5
            }
            rawIcon == 89 -> {
                icon = 22
                advised = explicitAdvised
                defaultLaneType = 6
            }
            rawIcon == 84 || rawIcon == 86 || rawIcon == 87 -> {
                icon = UNKNOWN_LANE_ICON
                advised = explicitAdvised
                defaultLaneType = 0
            }
            // > 89（如 255）保持原值透传，由下游渲染层判定未知并降级跳过
            else -> {
                icon = rawIcon
                advised = explicitAdvised
                defaultLaneType = 0
            }
        }
        val laneType = if (safeLaneType == 0 && defaultLaneType != 0) defaultLaneType else safeLaneType
        return NavLaneItem(
            laneNo = laneNo,
            icon = icon,
            advised = advised,
            laneType = laneType,
            extended = safeExtended,
        )
    }

    private fun optLaneIcon(obj: JSONObject, vararg keys: String): Int {
        for (k in keys) {
            val parsed = optIntFlex(obj, k, defaultValue = Int.MIN_VALUE)
            if (parsed >= 0) return parsed
        }
        return UNKNOWN_LANE_ICON
    }

    private fun parseAidlManeuverVector(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent.ManeuverVectorUpdate {
        val iconId = optIntFlex(d, "iconId", "iconID", "turnIcon").coerceAtLeast(0)
        val aroundNum = optIntFlex(d, "aroundNum", "roundAboutNum").coerceAtLeast(0)
        val roadArray = d.optJSONArray("iconRoadInfoList")
        val roads = ArrayList<NavManeuverRoad>()
        if (roadArray != null) {
            val roadCount = roadArray.length().coerceAtMost(MAX_MANEUVER_ROADS)
            for (i in 0 until roadCount) {
                val obj = roadArray.optJSONObject(i) ?: continue
                val roadType = optIntFlex(obj, "roadType")
                val roadUsage = optIntFlex(obj, "roadUsage")
                val points = parseVectorPoints(obj.opt("vectorPoints"))
                if (points.size >= 2) {
                    roads.add(
                        NavManeuverRoad(
                            roadType = roadType,
                            roadUsage = roadUsage,
                            vectorPoints = points,
                        ),
                    )
                }
            }
        }
        val hash = computeManeuverHash(iconId, aroundNum, roads)
        return ParsedNavEvent.ManeuverVectorUpdate(
            source = source,
            protocolId = protocolId,
            maneuver = NavManeuverVectorData(
                iconId = iconId,
                aroundNum = aroundNum,
                roads = roads,
                contentHash = hash,
                source = source,
            ),
        )
    }

    /** 将坐标序列裁至最多 64 点（128 个 Int，严格保证 x/y 成对偶数长度）。 */
    private fun parseVectorPoints(raw: Any?): IntArray {
        val maxCoords = MAX_VECTOR_POINTS * 2
        val coords = ArrayList<Int>()
        when (raw) {
            is JSONArray -> {
                for (i in 0 until raw.length()) {
                    if (coords.size >= maxCoords) break
                    when (val elem = raw.opt(i)) {
                        is Number -> coords.add(elem.toInt())
                        is String -> elem.trim().toIntOrNull()?.let { coords.add(it) }
                        is JSONObject -> {
                            val x = optIntFlex(elem, "x", "X", defaultValue = Int.MIN_VALUE)
                            val y = optIntFlex(elem, "y", "Y", defaultValue = Int.MIN_VALUE)
                            if (x != Int.MIN_VALUE && y != Int.MIN_VALUE && coords.size + 1 < maxCoords) {
                                coords.add(x)
                                coords.add(y)
                            }
                        }
                    }
                }
            }
            is String -> {
                val tokens = raw.split(',', ';', ' ')
                for (tok in tokens) {
                    if (coords.size >= maxCoords) break
                    val n = tok.trim().toIntOrNull() ?: continue
                    coords.add(n)
                }
            }
            else -> return IntArray(0)
        }
        val evenLen = (coords.size.coerceAtMost(maxCoords)) and 1.inv()
        if (evenLen <= 0) return IntArray(0)
        return IntArray(evenLen) { coords[it] }
    }

    internal fun computeManeuverHash(
        iconId: Int,
        aroundNum: Int,
        roads: List<NavManeuverRoad>,
    ): Int {
        var h = 17
        h = 31 * h + iconId
        h = 31 * h + aroundNum
        for (r in roads) {
            h = 31 * h + r.roadType
            h = 31 * h + r.roadUsage
            h = 31 * h + r.vectorPoints.contentHashCode()
        }
        return h
    }

    private fun parseAidlTmc(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent.TmcUpdate {
        val totalDistance = optIntFlex(d, "totalDistance", "totalDis").coerceAtLeast(0)
        val remainDistance = optIntFlex(d, "remainDistance", "remainDis").coerceAtLeast(0)
        val finishDistance = optIntFlex(d, "finishDistance", "finishDis").coerceAtLeast(0)
        val array = d.optJSONArray("tmcInfoList") ?: d.optJSONArray("tmcList")
        val items = parseTmcArray(array, totalDistance)
        val hasEnabled = d.has("tmcEnabled") || d.has("enabled")
        val enabled = if (hasEnabled) optBoolFlex(d, "tmcEnabled", "enabled") else items.isNotEmpty()
        return ParsedNavEvent.TmcUpdate(
            source = source,
            protocolId = protocolId,
            tmc = NavTmcData(
                enabled = enabled,
                totalDistance = totalDistance,
                remainDistance = remainDistance,
                finishDistance = finishDistance,
                items = if (enabled) items else emptyList(),
                source = source,
            ),
        )
    }

    private fun parseTmcArray(array: JSONArray?, totalDistance: Int): List<NavTmcItem> {
        if (array == null || array.length() == 0) return emptyList()
        val count = array.length().coerceAtMost(MAX_TMC_ITEMS)
        val items = ArrayList<NavTmcItem>(count)
        for (i in 0 until count) {
            val obj = array.optJSONObject(i) ?: continue
            val status = optIntFlex(obj, "status", "tmcStatus", "tmc_status").coerceAtLeast(0)
            val dist = optIntFlex(obj, "distance", "tmcDis", "tmcDistance", "tmc_distance", "length").coerceAtLeast(0)
            val rawPct = optDoubleFlex(obj, "percent", "tmcPercent", "tmc_percent", "ratio")
            val pct = when {
                rawPct != null && rawPct > 1.0 -> (rawPct / 100.0).coerceIn(0.0, 1.0).toFloat()
                rawPct != null && rawPct > 0.0 -> rawPct.coerceIn(0.0, 1.0).toFloat()
                totalDistance > 0 && dist > 0 -> (dist.toFloat() / totalDistance.toFloat()).coerceIn(0f, 1f)
                else -> 0f
            }
            items.add(NavTmcItem(status = status, distance = dist, percent = pct))
        }
        return items
    }

    private fun parseAidlRouteOverview(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val routeInfos = d.optJSONArray("protocolRouteInfos")
        val target = if (routeInfos != null && routeInfos.length() > 0) {
            routeInfos.optJSONObject(0) ?: d
        } else {
            d
        }
        val streetArr = target.optJSONArray("streetNames")
        val streets = parseStreetNames(streetArr)
        val totalDistance = optIntFlex(target, "distance", "totalDistance").coerceAtLeast(0)
        val totalTime = optIntFlex(target, "time", "totalTime").coerceAtLeast(0)
        val trafficLights = optIntFlex(target, "trafficLights", "trafficLightNum").coerceAtLeast(0)
        val tolls = optIntFlex(target, "tolls", "tollCost").coerceAtLeast(0)
        val endPoiName = optCleanString(target, "endPOIName", "endPoiName")
            .ifEmpty { optCleanString(d, "endPOIName", "endPoiName") }
        val initialTmc = parseTmcSegments(target.opt("tmcSegments") ?: d.opt("tmcSegments"), totalDistance, source)
        if (streets.isEmpty() && totalDistance <= 0 && totalTime <= 0 && endPoiName.isEmpty() && initialTmc == null) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        return ParsedNavEvent.RouteOverviewUpdate(
            source = source,
            protocolId = protocolId,
            overview = NavRouteOverviewData(
                streetNames = streets,
                totalDistance = totalDistance,
                totalTime = totalTime,
                trafficLights = trafficLights,
                tolls = tolls,
                endPoiName = endPoiName,
                source = source,
            ),
            initialTmc = initialTmc,
        )
    }

    /** 解析 30005 ProtocolRouteInfo.tmcSegments（JSON 字符串/对象/数组），供无 30435 时瞬时兜底光柱。 */
    private fun parseTmcSegments(
        raw: Any?,
        fallbackTotalDistance: Int,
        source: NavChannelSource,
    ): NavTmcData? {
        if (raw == null || raw === JSONObject.NULL) return null
        val parsed: Any? = when (raw) {
            is JSONObject, is JSONArray -> raw
            is String -> {
                val s = raw.trim()
                if (s.isEmpty() || s.length > MAX_JSON_LENGTH) return null
                when {
                    s.startsWith("{") -> runCatching { JSONObject(s) }.getOrNull()
                    s.startsWith("[") -> runCatching { JSONArray(s) }.getOrNull()
                    else -> null
                }
            }
            else -> null
        } ?: return null

        var totalDistance = fallbackTotalDistance.coerceAtLeast(0)
        var remainDistance = totalDistance
        var finishDistance = 0
        val arr: JSONArray? = when (parsed) {
            is JSONArray -> parsed
            is JSONObject -> {
                val objTotal = optIntFlex(parsed, "totalDistance", "total_distance", "totalDis", defaultValue = 0)
                if (objTotal > 0) totalDistance = objTotal
                val objRemain = optIntFlex(parsed, "remainDistance", "remain_distance", "remainDis", defaultValue = -1)
                if (objRemain >= 0) remainDistance = objRemain
                val objFinish = optIntFlex(parsed, "finishDistance", "finish_distance", "finishDis", defaultValue = -1)
                if (objFinish >= 0) finishDistance = objFinish
                parsed.optJSONArray("tmc_info")
                    ?: parsed.optJSONArray("tmcInfoList")
                    ?: parsed.optJSONArray("tmcSegments")
                    ?: parsed.optJSONArray("segments")
            }
            else -> null
        }
        val items = parseTmcArray(arr, totalDistance)
        if (items.isEmpty()) return null
        val resolvedTotal = if (totalDistance > 0) totalDistance else items.sumOf { it.distance }
        val normalizedItems = if (totalDistance <= 0 && resolvedTotal > 0 && items.all { it.percent <= 0f }) {
            items.map { it.copy(percent = (it.distance.toFloat() / resolvedTotal.toFloat()).coerceIn(0f, 1f)) }
        } else {
            items
        }
        return NavTmcData(
            enabled = true,
            totalDistance = resolvedTotal,
            remainDistance = remainDistance.coerceAtLeast(0),
            finishDistance = finishDistance.coerceAtLeast(0),
            items = normalizedItems,
            source = source,
        )
    }

    private fun parseStreetNames(array: JSONArray?): List<String> {
        if (array == null || array.length() == 0) return emptyList()
        val count = array.length().coerceAtMost(MAX_STREET_NAMES)
        val result = ArrayList<String>(count)
        for (i in 0 until count) {
            val s = cleanString(array.optString(i, ""), maxLen = MAX_STREET_LEN)
            if (s.isNotEmpty()) result.add(s)
        }
        return result
    }

    private fun parseAidlTrafficLight(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val list = d.optJSONArray("trafficLightInfos") ?: d.optJSONArray("lights")
        if (list != null) {
            if (list.length() == 0) return ParsedNavEvent.UnhandledPacket(source, protocolId)
            val validItems = parseTrafficLightItems(list)
            if (validItems.isNotEmpty()) {
                val primary = validItems.firstOrNull { it.dir == 2 } ?: validItems.first()
                return ParsedNavEvent.TrafficLightUpdate(
                    source = source,
                    protocolId = protocolId,
                    light = NavTrafficLightData(
                        dir = primary.dir,
                        status = primary.status,
                        redCountDownSec = primary.redCountDownSec,
                        greenLastSec = primary.greenLastSec,
                        waitRound = primary.waitRound,
                        source = source,
                        items = validItems,
                    ),
                )
            }
            // items 过滤后无有效项：仅当数组显式包含灭灯项（status==0）时输出显式灭灯事件，绝不复活被拒的脏项
            val explicitOff = pickPrimaryExplicitOffLightObject(list)
                ?: return ParsedNavEvent.UnhandledPacket(source, protocolId)
            val offDir = canonicalLightDir(optIntFlex(explicitOff, "dir", "direction"))
            return ParsedNavEvent.TrafficLightUpdate(
                source = source,
                protocolId = protocolId,
                light = NavTrafficLightData(
                    dir = offDir,
                    status = 0,
                    redCountDownSec = 0,
                    greenLastSec = 0,
                    waitRound = 0,
                    source = source,
                ),
            )
        }
        val dir = optIntFlex(d, "dir", "direction")
        val status = optIntFlex(d, "trafficLightStatus", "status")
        val rawRed = optIntFlex(d, "redLightCountDownSeconds", "redCountDownSec", "redLightCountDown")
        val rawGreen = optIntFlex(d, "greenLightLastSecond", "greenLastSec", "greenLightCountDown")
        val waitRound = optIntFlex(d, "waitRound").coerceAtLeast(0)
        val normalized = normalizeTrafficLight(dir, status, rawRed, rawGreen, waitRound, source)
        // 原始 status=0 属于显式灭灯事件必须下发；不在已知灯态枚举内且无任何可信单侧倒计时的脏包才忽略
        if (status !in KNOWN_RAW_LIGHT_STATUSES && normalized.redCountDownSec <= 0 && normalized.greenLastSec <= 0) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        return ParsedNavEvent.TrafficLightUpdate(
            source = source,
            protocolId = protocolId,
            light = normalized,
        )
    }

    /**
     * 解析 80189 全部有效信号灯项（上限 8，返回不可变副本）：
     * - 未知 status(!in 0..4) 严格只接受单侧唯一正倒计时，双正或双零一律丢弃；
     * - 按稳定规范键排序（已知方向 1..4 优先、dir 升序、实际灯色组升序、倒计时降序、waitRound 升序），防数组重排抖动；
     * - 同 (dir, 实际灯色组) 去重保留规范首项；同 dir 异色冲突（含未知 status 推导出的红/绿冲突）予以保留，交由渲染层拒放行。
     */
    private fun parseTrafficLightItems(list: JSONArray): List<NavTrafficLightItem> {
        val rawCount = list.length().coerceAtMost(MAX_RAW_TRAFFIC_LIGHTS)
        val parsed = ArrayList<NavTrafficLightItem>(rawCount)
        for (i in 0 until rawCount) {
            val obj = list.optJSONObject(i) ?: continue
            val dir = optIntFlex(obj, "dir", "direction")
            val status = optIntFlex(obj, "trafficLightStatus", "status")
            val rawRed = optIntFlex(obj, "redLightCountDownSeconds", "redCountDownSec", "redLightCountDown")
            val rawGreen = optIntFlex(obj, "greenLightLastSecond", "greenLastSec", "greenLightCountDown")
            val waitRound = optIntFlex(obj, "waitRound").coerceAtLeast(0)
            val item = normalizeTrafficLightItem(dir, status, rawRed, rawGreen, waitRound)
            if (item.status == 3 || item.redCountDownSec > 0 || item.greenLastSec > 0) {
                parsed.add(item)
            }
        }
        if (parsed.isEmpty()) return emptyList()
        parsed.sortWith(TRAFFIC_LIGHT_ITEM_COMPARATOR)
        val deduped = ArrayList<NavTrafficLightItem>(parsed.size.coerceAtMost(MAX_TRAFFIC_LIGHTS))
        for (item in parsed) {
            val colorGroup = trafficLightColorGroup(item)
            val duplicateSameColor = deduped.any {
                it.dir == item.dir && trafficLightColorGroup(it) == colorGroup
            }
            if (!duplicateSameColor) {
                deduped.add(item)
                if (deduped.size >= MAX_TRAFFIC_LIGHTS) break
            }
        }
        return Collections.unmodifiableList(ArrayList(deduped))
    }

    private fun normalizeTrafficLightItem(
        dir: Int,
        status: Int,
        rawRed: Int,
        rawGreen: Int,
        waitRound: Int,
    ): NavTrafficLightItem {
        val f = decodeTrafficLightFields(status, rawRed, rawGreen, waitRound)
        return NavTrafficLightItem(
            dir = if (status == RAW_STATUS_TRANSITION) 0 else canonicalLightDir(dir),
            status = f.status,
            redCountDownSec = f.redSec,
            greenLastSec = f.greenSec,
            waitRound = f.waitRound,
        )
    }

    /** 解析层内部使用的规范灯态字段（1=红、2=绿、3=黄、0=无/灭）。 */
    private class CanonicalLightFields(
        val status: Int,
        val redSec: Int,
        val greenSec: Int,
        val waitRound: Int,
    )

    /**
     * 高德车机版 9.5 标准导航红绿灯原始枚举（80189 AIDL JSON，实车抓包校准）：
     * - 1 = 红灯，倒计时在 redLightCountDownSeconds；
     * - 4 = 绿灯，倒计时仍写在 redLightCountDownSeconds（greenLightLastSecond 恒为绿灯尾秒常量，不参与读秒）；
     * - 4 且 red=0 且 green=1..3 = 绿灯归零瞬间，按黄灯过渡展示；
     * - -1 = 黄灯/过渡态（实测出现在绿灯与红灯之间，dir=0、redLightCountDownSeconds 为黄灯余秒），一律按黄灯处理且不带方向；
     * - 2/3/5/6 = 黄灯族（兼容保留）；0 且全零 = 灭灯；0 带正秒数按黄灯族处理；
     * - 其它未知值沿用历史兼容规则：仅接受单侧唯一正倒计时。
     * 解析层统一归一为规范灯态：1=红、2=绿、3=黄、0=无/灭，下游 reducer 与渲染层只处理规范灯态。
     */
    private fun decodeTrafficLightFields(
        rawStatus: Int,
        rawRed: Int,
        rawGreen: Int,
        rawWaitRound: Int,
    ): CanonicalLightFields {
        val r = rawRed.coerceAtLeast(0)
        val g = rawGreen.coerceAtLeast(0)
        val w = rawWaitRound.coerceAtLeast(0)
        return when (rawStatus) {
            // 红灯
            1 -> CanonicalLightFields(1, r, 0, w)
            // 绿灯：倒计时归零瞬间（red=0 且 green=1..3）归为黄灯过渡，其余按绿灯处理
            4 -> when {
                r <= 0 && g in 1..3 -> CanonicalLightFields(3, 0, 0, 0)
                else -> CanonicalLightFields(2, 0, if (r > 0) r else g, 0)
            }
            // 黄灯/过渡态（实车绿灯与红灯之间出现）：按黄灯处理，不借用余秒制造红色倒计时
            RAW_STATUS_TRANSITION -> CanonicalLightFields(3, 0, 0, 0)
            // 原始 0：无秒数视为灭灯；带正秒数按黄灯族处理
            0 -> if (r > 0 || g > 0) CanonicalLightFields(3, 0, 0, 0) else CanonicalLightFields(0, 0, 0, 0)
            // 黄灯族（黄灯常亮、黄闪等）
            2, 3, 5, 6 -> CanonicalLightFields(3, 0, 0, 0)
            else -> when {
                r > 0 && g <= 0 -> CanonicalLightFields(1, r, 0, w)
                g > 0 && r <= 0 -> CanonicalLightFields(2, 0, g, 0)
                else -> CanonicalLightFields(0, 0, 0, 0)
            }
        }
    }

    /**
     * 高德原始方向枚举 → 规范方向（1=左、2=直行、3=右、4=掉头、0=未知）：
     * 原始 0=掉头、1=左、2/3=右（含右侧备选）、4=直行、5/6=左斜、7/8=右斜、其它（如 999）=未知。
     */
    internal fun canonicalLightDir(rawDir: Int): Int = when (rawDir) {
        0 -> 4
        1 -> 1
        2, 3 -> 3
        4 -> 2
        5, 6 -> 1
        7, 8 -> 3
        else -> 0
    }

    /** 规范灯态颜色分组：1=红、2=绿、3=黄、0=无效。 */
    private fun trafficLightColorGroup(item: NavTrafficLightItem): Int = when (item.status) {
        1 -> 1
        2 -> 2
        3 -> 3
        else -> 0
    }

    private val TRAFFIC_LIGHT_ITEM_COMPARATOR = Comparator<NavTrafficLightItem> { a, b ->
        val aKnown = if (a.dir in 1..4) 0 else 1
        val bKnown = if (b.dir in 1..4) 0 else 1
        if (aKnown != bKnown) return@Comparator aKnown.compareTo(bKnown)
        if (a.dir != b.dir) return@Comparator a.dir.compareTo(b.dir)
        val aGroup = trafficLightColorGroup(a)
        val bGroup = trafficLightColorGroup(b)
        if (aGroup != bGroup) return@Comparator aGroup.compareTo(bGroup)
        if (a.status != b.status) return@Comparator a.status.compareTo(b.status)
        val aSec = maxOf(a.redCountDownSec, a.greenLastSec)
        val bSec = maxOf(b.redCountDownSec, b.greenLastSec)
        if (aSec != bSec) return@Comparator bSec.compareTo(aSec)
        a.waitRound.compareTo(b.waitRound)
    }

    private fun pickPrimaryExplicitOffLightObject(list: JSONArray): JSONObject? {
        var fallback: JSONObject? = null
        val count = list.length().coerceAtMost(MAX_RAW_TRAFFIC_LIGHTS)
        for (i in 0 until count) {
            val obj = list.optJSONObject(i) ?: continue
            val hasStatus = (obj.has("trafficLightStatus") && !obj.isNull("trafficLightStatus")) ||
                (obj.has("status") && !obj.isNull("status"))
            if (!hasStatus) continue
            val status = optIntFlex(obj, "trafficLightStatus", "status", defaultValue = Int.MIN_VALUE)
            if (status != 0) continue
            // 原始 status=0 只有红/绿倒计时都为 0 才是灭灯；带正秒数属于黄灯族，不得当作灭灯撤销
            val rawRed = optIntFlex(obj, "redLightCountDownSeconds", "redCountDownSec", "redLightCountDown")
            val rawGreen = optIntFlex(obj, "greenLightLastSecond", "greenLastSec", "greenLightCountDown")
            if (rawRed.coerceAtLeast(0) > 0 || rawGreen.coerceAtLeast(0) > 0) continue
            if (fallback == null) fallback = obj
            if (canonicalLightDir(optIntFlex(obj, "dir", "direction")) == 2) return obj
        }
        return fallback
    }

    /**
     * 把高德原始灯态/方向归一为规范值（见 [decodeTrafficLightFields] 与 [canonicalLightDir]）：
     * 规范灯态 1=红、2=绿、3=黄、0=无/灭；规范方向 1=左、2=直、3=右、4=掉头。
     * 互斥倒计时字段在归一后只保留当前灯色一份（红/绿各最多一侧为正，黄灯与灭灯全部清零）。
     */
    internal fun normalizeTrafficLight(
        dir: Int,
        status: Int,
        rawRed: Int,
        rawGreen: Int,
        waitRound: Int,
        source: NavChannelSource,
    ): NavTrafficLightData {
        val item = normalizeTrafficLightItem(dir, status, rawRed, rawGreen, waitRound)
        return NavTrafficLightData(
            dir = item.dir,
            status = item.status,
            redCountDownSec = item.redCountDownSec,
            greenLastSec = item.greenLastSec,
            waitRound = item.waitRound,
            source = source,
        )
    }

    private fun parseAidlCamera(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent.CameraUpdate {
        val dist = optIntFlex(d, "cameraDist", "distance", "dist", defaultValue = -1)
        val type = optIntFlex(d, "cameraType", "type", defaultValue = -1)
        val limit = optIntFlex(d, "cameraSpeed", "limitSpeed", "speed").coerceAtLeast(0)
        val avg = optIntFlex(d, "averageSpeed", "avgSpeed").coerceAtLeast(0)
        val intervalDist = optIntFlex(d, "intervalDistance", "intervalDis", "intervalCameraDis").coerceAtLeast(0)
        val explicitShow = optExplicitBoolOrNull(d, "active", "isShow", "show")
        val inferredActive = dist > 0 || type > 0 || intervalDist > 0 || avg > 0
        val active = explicitShow ?: inferredActive
        return ParsedNavEvent.CameraUpdate(
            source = source,
            protocolId = protocolId,
            camera = NavCameraAlertData(
                active = active,
                cameraType = type.coerceAtLeast(0),
                distanceMeters = dist.coerceAtLeast(0),
                limitSpeed = limit,
                averageSpeed = avg,
                intervalDistance = intervalDist,
                source = source,
            ),
        )
    }

    private fun parseAidlSafetyFacility(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        // 严格三态解析：仅当 active/isShow/show 显式存在且值为 false/0/"false"/"0" 时才视为撤销
        val explicitShow = optExplicitBoolOrNull(d, "active", "isShow", "show")
        if (explicitShow == false) {
            return ParsedNavEvent.SafetyFacilityUpdate(
                source = source,
                protocolId = protocolId,
                safety = NavSafetyAlertData(active = false, source = source),
            )
        }
        val list = d.optJSONArray("safetyInfos") ?: d.optJSONArray("facilityInfos")
        val target = if (list != null) {
            if (list.length() == 0) return ParsedNavEvent.UnhandledPacket(source, protocolId)
            var nearest: JSONObject? = null
            var nearestDist = Int.MAX_VALUE
            for (i in 0 until list.length()) {
                val obj = list.optJSONObject(i) ?: continue
                val dist = optIntFlex(obj, "distance", "dist", "cameraDist", defaultValue = -1)
                if (dist in 1 until nearestDist) {
                    nearestDist = dist
                    nearest = obj
                }
            }
            nearest ?: return ParsedNavEvent.UnhandledPacket(source, protocolId)
        } else {
            d
        }
        val dist = optIntFlex(target, "distance", "dist", "cameraDist", defaultValue = -1)
        if (dist <= 0) {
            // 空数组或缺有效正距离维持 UnhandledPacket，绝不误清电子眼或已有设施槽
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        val facilityType = optIntFlex(target, "facilityType", "safetyType", "type", "cameraType", defaultValue = -1)
        val limit = optIntFlex(target, "limitSpeed", "speed", "cameraSpeed").coerceAtLeast(0)
        return ParsedNavEvent.SafetyFacilityUpdate(
            source = source,
            protocolId = protocolId,
            safety = NavSafetyAlertData(
                active = true,
                facilityType = facilityType,
                distanceMeters = dist,
                limitSpeed = limit,
                source = source,
            ),
        )
    }

    private fun parseAidlLocation(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val lat = optDoubleFlex(d, "lat", "latitude", "carLatitude")
        val lon = optDoubleFlex(d, "lon", "lng", "longitude", "carLongitude")
        if (!isValidLatLon(lat, lon)) {
            return ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
        val bearing = normalizeBearing(optDoubleFlex(d, "bearing", "course", "direction", "carDirection", "angle") ?: 0.0)
        val speed = (optDoubleFlex(d, "speed", "curSpeed", "gpsSpeed") ?: 0.0).coerceAtLeast(0.0).toFloat()
        return ParsedNavEvent.LocationUpdate(
            source = source,
            protocolId = protocolId,
            location = NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = bearing,
                speedKmh = speed,
                source = source,
            ),
        )
    }

    private fun parseAidlCurRoad(
        d: JSONObject,
        source: NavChannelSource,
        protocolId: Int,
    ): ParsedNavEvent {
        val road = optCleanString(d, "curRoadName", "roadName", "currentRoadName")
        return if (road.isNotEmpty()) {
            ParsedNavEvent.RoadNameUpdate(source, protocolId, road)
        } else {
            ParsedNavEvent.UnhandledPacket(source, protocolId)
        }
    }

    private fun parseBroadcastGuide(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent.GuideUpdate {
        val curRoad = cleanString(r.getString("CUR_ROAD_NAME"))
        val nextRoad = cleanString(r.getString("NEXT_ROAD_NAME"))
        val icon = (r.getInt("ICON") ?: 0).coerceAtLeast(0)
        val newIcon = (r.getInt("NEW_ICON") ?: 0).coerceAtLeast(0)
        val segRemainDis = (r.getInt("SEG_REMAIN_DIS") ?: 0).coerceAtLeast(0)
        val segRemainTime = (r.getInt("SEG_REMAIN_TIME") ?: 0).coerceAtLeast(0)
        val nextSegRemainDis = (r.getInt("NEXT_SEG_REMAIN_DIS") ?: 0).coerceAtLeast(0)
        val routeRemainDis = (r.getInt("ROUTE_REMAIN_DIS") ?: 0).coerceAtLeast(0)
        val routeRemainTime = (r.getInt("ROUTE_REMAIN_TIME") ?: 0).coerceAtLeast(0)
        val routeAllDis = (r.getInt("ROUTE_ALL_DIS") ?: 0).coerceAtLeast(0)

        val guide = NavGuideData(
            curRoadName = curRoad,
            nextRoadName = nextRoad,
            turnIcon = icon,
            newTurnIcon = newIcon,
            roundAboutNum = (r.getInt("ROUND_ABOUT_NUM") ?: 0).coerceAtLeast(0),
            // 高德标准广播历史拼写为 ROUNG_ALL_NUM
            roundAllNum = (r.getInt("ROUNG_ALL_NUM") ?: r.getInt("ROUND_ALL_NUM") ?: 0).coerceAtLeast(0),
            segRemainDis = segRemainDis,
            segRemainTime = segRemainTime,
            nextSegRemainDis = nextSegRemainDis,
            routeRemainDis = routeRemainDis,
            routeRemainTime = routeRemainTime,
            routeAllDis = routeAllDis,
            etaText = cleanString(r.getString("ETA_TEXT")),
            routeRemainTrafficLightNum = (r.getInt("ROUTE_REMAIN_TRAFFIC_LIGHT_NUM") ?: r.getInt("TRAFFIC_LIGHT_NUM") ?: 0).coerceAtLeast(0),
            exitNameInfo = cleanString(r.getString("EXIT_NAME_INFO")),
            exitDirectionInfo = cleanString(r.getString("EXIT_DIRECTION_INFO")),
            sapaName = cleanString(r.getString("SAPA_NAME")),
            sapaDist = (r.getInt("SAPA_DIST") ?: 0).coerceAtLeast(0),
            sapaType = (r.getInt("SAPA_TYPE") ?: 0).coerceAtLeast(0),
            endPoiName = cleanString(r.getString("END_POI_NAME")),
            limitedSpeed = (r.getInt("LIMITED_SPEED") ?: 0).coerceAtLeast(0),
            roadType = (r.getInt("ROAD_TYPE") ?: 0).coerceAtLeast(0),
            source = source,
        )

        val lat = r.getDouble("CAR_LATITUDE") ?: r.getDouble("LAT")
        val lon = r.getDouble("CAR_LONGITUDE") ?: r.getDouble("LON")
        val location = if (isValidLatLon(lat, lon)) {
            NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = normalizeBearing(r.getDouble("CAR_DIRECTION") ?: r.getDouble("BEARING") ?: 0.0),
                speedKmh = (r.getDouble("CUR_SPEED") ?: r.getDouble("SPEED") ?: 0.0).coerceAtLeast(0.0).toFloat(),
                source = source,
            )
        } else {
            null
        }

        val camDist = r.getInt("CAMERA_DIST") ?: -1
        val camType = r.getInt("CAMERA_TYPE") ?: -1
        val camSpeed = (r.getInt("CAMERA_SPEED") ?: 0).coerceAtLeast(0)
        val camera = if (camDist > 0 || camType > 0) {
            NavCameraAlertData(
                active = true,
                cameraType = camType.coerceAtLeast(0),
                distanceMeters = camDist.coerceAtLeast(0),
                limitSpeed = camSpeed,
                source = source,
            )
        } else {
            null
        }

        val guideType = r.getInt("TYPE") ?: -1
        val isNavPacket = guideType != 2 &&
            (segRemainDis > 0 || routeRemainDis > 0 || nextRoad.isNotEmpty())
        return ParsedNavEvent.GuideUpdate(
            source = source,
            protocolId = keyType,
            guide = guide,
            location = location,
            camera = camera,
            isNavigationPacket = isNavPacket,
            guideType = guideType,
            hasTurnFields = r.contains("ICON") || r.contains("NEW_ICON"),
            hasRoundabout = r.contains("ROUND_ABOUT_NUM"),
            hasNextRoad = r.contains("NEXT_ROAD_NAME"),
            hasSegmentDistance = r.contains("SEG_REMAIN_DIS"),
        )
    }

    private fun parseBroadcastState(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val rawState = r.getInt("EXTRA_STATE") ?: r.getInt("STATE")
            ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
        return mapStateEvent(source, keyType, rawState)
    }

    private fun parseBroadcastTrafficLight(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val dir = r.getInt("DIR") ?: 0
        val status = r.getInt("TRAFFIC_LIGHT_STATUS") ?: r.getInt("STATUS") ?: 0
        val rawRed = r.getInt("RED_LIGHT_COUNT_DOWN_SECONDS") ?: r.getInt("RED_COUNT_DOWN") ?: 0
        val rawGreen = r.getInt("GREEN_LIGHT_LAST_SECOND") ?: r.getInt("GREEN_LAST_SECOND") ?: 0
        val waitRound = r.getInt("WAIT_ROUND") ?: 0
        val normalized = normalizeTrafficLight(dir, status, rawRed, rawGreen, waitRound, source)
        if (status !in KNOWN_RAW_LIGHT_STATUSES && normalized.redCountDownSec <= 0 && normalized.greenLastSec <= 0) {
            return ParsedNavEvent.UnhandledPacket(source, keyType)
        }
        return ParsedNavEvent.TrafficLightUpdate(
            source = source,
            protocolId = keyType,
            light = normalized,
        )
    }

    private fun isBroadcastLanePayload(r: NavExtraReader): Boolean {
        val hasLaneKey = r.contains("EXTRA_DRIVE_WAY") ||
            r.contains("TRAFFIC_LANE_INFOS") ||
            r.contains("LANE_INFO") ||
            r.contains("TRAFFIC_LANE_ENABLED") ||
            r.contains("drive_way_enabled")
        if (!hasLaneKey) return false
        val hasTrafficLightKey = r.contains("TRAFFIC_LIGHT_STATUS") ||
            r.contains("STATUS") ||
            r.contains("RED_LIGHT_COUNT_DOWN_SECONDS") ||
            r.contains("RED_COUNT_DOWN") ||
            r.contains("GREEN_LIGHT_LAST_SECOND") ||
            r.contains("GREEN_LAST_SECOND") ||
            r.contains("DIR") ||
            r.contains("WAIT_ROUND")
        return !hasTrafficLightKey
    }

    private fun parseBroadcastLanes(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        // 广播外层显式关闭标志优先级最高，避免被 JSON 对象内部数组存在覆盖复活
        val outerEnabled = r.getBoolean("TRAFFIC_LANE_ENABLED") ?: r.getBoolean("drive_way_enabled")
        if (outerEnabled == false) {
            return ParsedNavEvent.LanesUpdate(
                source = source,
                protocolId = keyType,
                lanes = NavLaneData(enabled = false, items = emptyList(), source = source),
            )
        }
        val rawJson = r.getString("TRAFFIC_LANE_INFOS")
            ?: r.getString("EXTRA_DRIVE_WAY")
            ?: r.getString("LANE_INFO")
        if (rawJson.isNullOrBlank()) {
            return ParsedNavEvent.UnhandledPacket(source, keyType)
        }
        val trimmed = rawJson.trimStart()
        val parsed = if (trimmed.startsWith("[")) {
            val array = runCatching { JSONArray(rawJson) }.getOrNull()
                ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
            parseLaneArray(array)
        } else {
            val obj = runCatching { JSONObject(rawJson) }.getOrNull()
                ?: return ParsedNavEvent.UnhandledPacket(source, keyType)
            return parseAidlLanes(obj, source, keyType)
        }
        val enabled = outerEnabled ?: parsed.items.isNotEmpty()
        val effectiveEnabled = enabled && parsed.items.isNotEmpty()
        return ParsedNavEvent.LanesUpdate(
            source = source,
            protocolId = keyType,
            lanes = NavLaneData(
                enabled = effectiveEnabled,
                items = if (enabled) parsed.items else emptyList(),
                source = source,
            ),
            singleDirAdvisedMask = if (effectiveEnabled) parsed.singleDirAdvisedMask else 0,
            hasNaviLaneSignature = if (effectiveEnabled) parsed.hasNaviLaneSignature else false,
        )
    }

    private fun parseBroadcastRouteOrTmc(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val tmcJson = r.getString("TMC_INFO") ?: r.getString("tmcInfoList")
        if (!tmcJson.isNullOrBlank()) {
            val trimmed = tmcJson.trimStart()
            if (trimmed.startsWith("{")) {
                val obj = runCatching { JSONObject(tmcJson) }.getOrNull()
                if (obj != null) return parseAidlTmc(obj, source, keyType)
            } else if (trimmed.startsWith("[")) {
                val totalDis = (r.getInt("ROUTE_ALL_DIS") ?: r.getInt("totalDistance") ?: 0).coerceAtLeast(0)
                val items = runCatching { parseTmcArray(JSONArray(tmcJson), totalDis) }.getOrDefault(emptyList())
                if (items.isNotEmpty()) {
                    return ParsedNavEvent.TmcUpdate(
                        source = source,
                        protocolId = keyType,
                        tmc = NavTmcData(
                            enabled = true,
                            totalDistance = totalDis,
                            remainDistance = (r.getInt("ROUTE_REMAIN_DIS") ?: 0).coerceAtLeast(0),
                            finishDistance = (r.getInt("FINISH_DISTANCE") ?: 0).coerceAtLeast(0),
                            items = items,
                            source = source,
                        ),
                    )
                }
            }
        }
        val routeJson = r.getString("protocolRouteInfos") ?: r.getString("STREET_NAMES")
        if (!routeJson.isNullOrBlank()) {
            val trimmed = routeJson.trimStart()
            if (trimmed.startsWith("{")) {
                val obj = runCatching { JSONObject(routeJson) }.getOrNull()
                if (obj != null) return parseAidlRouteOverview(obj, source, keyType)
            } else if (trimmed.startsWith("[")) {
                val streets = runCatching { parseStreetNames(JSONArray(routeJson)) }.getOrDefault(emptyList())
                if (streets.isNotEmpty()) {
                    return ParsedNavEvent.RouteOverviewUpdate(
                        source = source,
                        protocolId = keyType,
                        overview = NavRouteOverviewData(
                            streetNames = streets,
                            totalDistance = (r.getInt("ROUTE_ALL_DIS") ?: 0).coerceAtLeast(0),
                            totalTime = (r.getInt("ROUTE_REMAIN_TIME") ?: 0).coerceAtLeast(0),
                            endPoiName = cleanString(r.getString("END_POI_NAME")),
                            source = source,
                        ),
                    )
                }
            }
        }
        if (r.contains("NEXT_ROAD_NAME") || r.contains("SEG_REMAIN_DIS")) {
            return parseBroadcastGuide(r, source, keyType)
        }
        return ParsedNavEvent.UnhandledPacket(source, keyType)
    }

    private fun parseBroadcastLocation(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val lat = r.getDouble("LAT") ?: r.getDouble("CAR_LATITUDE") ?: r.getDouble("LATITUDE")
        val lon = r.getDouble("LON") ?: r.getDouble("CAR_LONGITUDE") ?: r.getDouble("LONGITUDE")
        if (!isValidLatLon(lat, lon)) {
            return ParsedNavEvent.UnhandledPacket(source, keyType)
        }
        return ParsedNavEvent.LocationUpdate(
            source = source,
            protocolId = keyType,
            location = NavLocationData(
                valid = true,
                lat = lat!!,
                lon = lon!!,
                bearingDeg = normalizeBearing(r.getDouble("BEARING") ?: r.getDouble("CAR_DIRECTION") ?: 0.0),
                speedKmh = (r.getDouble("SPEED") ?: r.getDouble("CUR_SPEED") ?: 0.0).coerceAtLeast(0.0).toFloat(),
                source = source,
            ),
        )
    }

    private fun parseBroadcastCamera(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent.CameraUpdate {
        val dist = r.getInt("CAMERA_DIST") ?: r.getInt("DISTANCE") ?: -1
        val type = r.getInt("CAMERA_TYPE") ?: r.getInt("TYPE") ?: -1
        val limit = (r.getInt("CAMERA_SPEED") ?: r.getInt("LIMIT_SPEED") ?: 0).coerceAtLeast(0)
        val avg = (r.getInt("AVERAGE_SPEED") ?: 0).coerceAtLeast(0)
        val intervalDist = (r.getInt("INTERVAL_DISTANCE") ?: 0).coerceAtLeast(0)
        val active = dist > 0 || type > 0 || intervalDist > 0 || avg > 0
        return ParsedNavEvent.CameraUpdate(
            source = source,
            protocolId = keyType,
            camera = NavCameraAlertData(
                active = active,
                cameraType = type.coerceAtLeast(0),
                distanceMeters = dist.coerceAtLeast(0),
                limitSpeed = limit,
                averageSpeed = avg,
                intervalDistance = intervalDist,
                source = source,
            ),
        )
    }

    private fun parseBroadcastCruiseInfo(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        if (r.contains("EXTRA_STATE") || r.contains("STATE")) {
            return parseBroadcastState(r, source, keyType)
        }
        val road = cleanString(r.getString("CUR_ROAD_NAME") ?: r.getString("ROAD_NAME"))
        if (road.isNotEmpty()) {
            return ParsedNavEvent.RoadNameUpdate(source, keyType, road)
        }
        val lat = r.getDouble("LAT") ?: r.getDouble("CAR_LATITUDE")
        val lon = r.getDouble("LON") ?: r.getDouble("CAR_LONGITUDE")
        if (isValidLatLon(lat, lon)) {
            return parseBroadcastLocation(r, source, keyType)
        }
        return ParsedNavEvent.UnhandledPacket(source, keyType)
    }

    private fun parseBroadcastExt(
        r: NavExtraReader,
        source: NavChannelSource,
        keyType: Int,
    ): ParsedNavEvent {
        val extJson = r.getString("EXT_DATA") ?: r.getString("EXTRA_JSON")
        if (!extJson.isNullOrBlank()) {
            parseAidlJson(extJson, source = source, depth = 1)?.let { return it }
        }
        if (r.contains("TRAFFIC_LANE_INFOS") || r.contains("EXTRA_DRIVE_WAY")) {
            return parseBroadcastLanes(r, source, keyType)
        }
        if (r.contains("TMC_INFO") || r.contains("tmcInfoList")) {
            return parseBroadcastRouteOrTmc(r, source, keyType)
        }
        if (r.contains("CAMERA_DIST") || r.contains("CAMERA_TYPE")) {
            return parseBroadcastCamera(r, source, keyType)
        }
        return ParsedNavEvent.UnhandledPacket(source, keyType)
    }

    internal fun isValidLatLon(lat: Double?, lon: Double?): Boolean {
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) return false
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
        if (abs(lat) < 0.001 && abs(lon) < 0.001) return false
        return true
    }

    internal fun normalizeBearing(deg: Double): Float {
        if (!deg.isFinite()) return 0f
        var m = deg % 360.0
        if (m < 0.0) m += 360.0
        return m.toFloat()
    }

    private fun optCleanString(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val s = cleanString(obj.optString(k, ""))
            if (s.isNotEmpty()) return s
        }
        return ""
    }

    private fun cleanString(raw: String?, maxLen: Int = MAX_STRING_LEN): String {
        if (raw == null) return ""
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return ""
        return if (trimmed.length > maxLen) trimmed.substring(0, maxLen) else trimmed
    }

    private fun optIntFlex(obj: JSONObject, vararg keys: String, defaultValue: Int = 0): Int {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Int -> v
                is Number -> v.toDouble().takeIf { it.isFinite() }?.toInt()
                is Boolean -> if (v) 1 else 0
                is String -> v.trim().let { s ->
                    s.toIntOrNull() ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
                }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return defaultValue
    }

    private fun optDoubleFlex(obj: JSONObject, vararg keys: String): Double? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Double -> if (v.isFinite()) v else null
                is Float -> if (v.isFinite()) v.toDouble() else null
                is Number -> v.toDouble().takeIf { it.isFinite() }
                is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return null
    }

    /** 严格三态布尔解析：仅接受布尔值、0/1 数值及 "true"/"false"/"1"/"0" 字符串，缺失/null/非法值返回 null。 */
    private fun optExplicitBoolOrNull(obj: JSONObject, vararg keys: String): Boolean? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Boolean -> v
                is Number -> {
                    val d = v.toDouble()
                    when {
                        !d.isFinite() -> null
                        d == 0.0 -> false
                        d == 1.0 -> true
                        else -> null
                    }
                }
                is String -> when (v.trim().lowercase()) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> null
                }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return null
    }

    private fun optBoolFlex(obj: JSONObject, vararg keys: String): Boolean {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k) ?: continue
            val parsed = when (v) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                is String -> when (v.trim().lowercase()) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> null
                }
                else -> null
            }
            if (parsed != null) return parsed
        }
        return false
    }
}
