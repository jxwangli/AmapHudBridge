package org.wulingcluster.sdk

/** 高德导航协议仪表共享状态模型与数据源契约（纯 Kotlin，零 Android UI/Binder 依赖）。 */
enum class NavMode { STANDBY, CRUISE, NAVIGATING }

enum class NavChannelSource { NONE, AIDL, BROADCAST, DEMO }

enum class NavConnectionState { STOPPED, BINDING, REGISTERING, READY, BACKOFF }

enum class NavSubdomainHealth { ABSENT, FRESH, STALE }

/** 当前路口的方向字段来源，供脱敏诊断使用。 */
enum class NavTurnStatus { MISSING, DIRECT, CLEARED, RETAINED, OTHER_CHANNEL, EXPIRED }

data class NavGuideData(
    val curRoadName: String = "",
    val nextRoadName: String = "",
    val nextNextRoadName: String = "",
    val turnIcon: Int = 0,
    val newTurnIcon: Int = 0,
    val nextNextTurnIcon: Int = 0,
    val roundAboutNum: Int = 0,
    val roundAllNum: Int = 0,
    val roundaboutOutAngle: Int = 0,
    val segRemainDis: Int = 0,
    val segRemainTime: Int = 0,
    val nextSegRemainDis: Int = 0,
    val nextRoadProgressPercent: Int = 0,
    val routeRemainDis: Int = 0,
    val routeRemainTime: Int = 0,
    val routeAllDis: Int = 0,
    val etaText: String = "",
    val routeRemainTrafficLightNum: Int = 0,
    val exitNameInfo: String = "",
    val exitDirectionInfo: String = "",
    val sapaName: String = "",
    val sapaDist: Int = 0,
    val sapaType: Int = 0,
    val endPoiName: String = "",
    val limitedSpeed: Int = 0,
    val roadType: Int = 0,
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
) {
    /** 30426 可能使用任一代图标编码。没有 ID 时只能检查拓扑，不能拿矢量反推引导。 */
    fun acceptsManeuverIcon(id: Int): Boolean =
        id <= 0 || (turnIcon <= 0 && newTurnIcon <= 0) || id == turnIcon || id == newTurnIcon
}

data class NavLaneItem(
    val laneNo: Int = 0,
    val icon: Int = 0,
    val advised: Boolean = false,
    val laneType: Int = 0,
    val extended: Int = 0,
)

data class NavLaneData(
    val enabled: Boolean = false,
    val items: List<NavLaneItem> = emptyList(),
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
)

data class NavManeuverRoad(
    val roadType: Int = 0,
    val roadUsage: Int = 0,
    val vectorPoints: IntArray = IntArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NavManeuverRoad) return false
        return roadType == other.roadType &&
            roadUsage == other.roadUsage &&
            vectorPoints.contentEquals(other.vectorPoints)
    }

    override fun hashCode(): Int {
        var result = roadType
        result = 31 * result + roadUsage
        result = 31 * result + vectorPoints.contentHashCode()
        return result
    }
}

data class NavManeuverVectorData(
    val iconId: Int = 0,
    val aroundNum: Int = 0,
    val roads: List<NavManeuverRoad> = emptyList(),
    val contentHash: Int = 0,
    val routeEpoch: Long = 0L,
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
)

data class NavTrafficLightItem(
    val dir: Int = 0,
    val status: Int = 0,
    val redCountDownSec: Int = 0,
    val greenLastSec: Int = 0,
    val waitRound: Int = 0,
)

data class NavTrafficLightData(
    val dir: Int = 0,
    val status: Int = 0,
    val redCountDownSec: Int = 0,
    val greenLastSec: Int = 0,
    val waitRound: Int = 0,
    val anchorElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
    val items: List<NavTrafficLightItem> = emptyList(),
) {
    /** 统一过期边界：未设置有效过期时间或 now >= expiresAt 即视作过期。 */
    fun isExpiredAt(nowElapsedMs: Long): Boolean =
        expiresAtElapsedMs <= 0L || nowElapsedMs >= expiresAtElapsedMs

    /**
     * 按高德 80189 状态枚举计算单个灯组项的剩余倒计时（基于 anchorElapsedMs 扣减，归零返回 0，不猜下一灯色）：
     * - 0=无/灭、3=黄灯 -> 恒返回 0
     * - 1/4=红灯 -> 取 redCountDownSec
     * - 2=绿灯 -> 取 greenLastSec
     * - 未知 status -> 仅单侧唯一正倒计时时取之，双侧冲突返回 0
     */
    fun itemRemainingSec(item: NavTrafficLightItem, nowElapsedMs: Long): Int {
        if (isExpiredAt(nowElapsedMs)) return 0
        val baseSec = when (item.status) {
            0, 3 -> 0
            1, 4 -> item.redCountDownSec
            2 -> item.greenLastSec
            else -> when {
                item.redCountDownSec > 0 && item.greenLastSec <= 0 -> item.redCountDownSec
                item.greenLastSec > 0 && item.redCountDownSec <= 0 -> item.greenLastSec
                else -> 0
            }
        }
        if (baseSec <= 0) return 0
        val elapsedSec = (nowElapsedMs - anchorElapsedMs).coerceAtLeast(0L) / 1000L
        return (baseSec.toLong() - elapsedSec).coerceAtLeast(0L).toInt()
    }

    /**
     * 计算主信号灯字段的有效剩余秒数（统一 now >= expiresAt 过期，黄灯返回 0）：
     * - 1/4=红灯取 redCountDownSec，2=绿灯取 greenLastSec
     * - 其余 status（含未显式设 status 的兼容调用）回退优先 redCountDownSec 其次 greenLastSec
     */
    fun effectiveLightRemainingSec(nowElapsedMs: Long): Int {
        if (isExpiredAt(nowElapsedMs) || status == 3) return 0
        val baseSec = when (status) {
            1, 4 -> redCountDownSec
            2 -> greenLastSec
            else -> if (redCountDownSec > 0) redCountDownSec else greenLastSec
        }
        if (baseSec <= 0) return 0
        val elapsedSec = (nowElapsedMs - anchorElapsedMs).coerceAtLeast(0L) / 1000L
        return (baseSec.toLong() - elapsedSec).coerceAtLeast(0L).toInt()
    }

    /** 是否存在任一有效活跃信号灯（含无倒计时的黄灯 status==3）。 */
    fun hasAnyActiveItem(nowElapsedMs: Long): Boolean {
        if (isExpiredAt(nowElapsedMs)) return false
        if (items.isNotEmpty()) {
            for (i in 0 until items.size) {
                val item = items[i]
                if (item.status == 3 || itemRemainingSec(item, nowElapsedMs) > 0) return true
            }
            return false
        }
        return status == 3 || effectiveLightRemainingSec(nowElapsedMs) > 0
    }
}

data class NavCameraAlertData(
    val active: Boolean = false,
    val cameraType: Int = 0,
    val distanceMeters: Int = 0,
    val limitSpeed: Int = 0,
    val averageSpeed: Int = 0,
    val intervalDistance: Int = 0,
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
) {
    fun isIntervalSpeedCamera(): Boolean =
        cameraType == 5 || intervalDistance > 0 || averageSpeed > 0

    fun isValidAt(nowElapsedMs: Long): Boolean =
        active && expiresAtElapsedMs > 0L && nowElapsedMs < expiresAtElapsedMs
}

data class NavSafetyAlertData(
    val active: Boolean = false,
    val facilityType: Int = -1,
    val distanceMeters: Int = 0,
    val limitSpeed: Int = 0,
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
) {
    fun isValidAt(nowElapsedMs: Long): Boolean =
        active && expiresAtElapsedMs > 0L && nowElapsedMs < expiresAtElapsedMs
}

data class NavTmcItem(
    val status: Int = 0,
    val distance: Int = 0,
    val percent: Float = 0f,
)

data class NavTmcData(
    val enabled: Boolean = false,
    val totalDistance: Int = 0,
    val remainDistance: Int = 0,
    val finishDistance: Int = 0,
    val items: List<NavTmcItem> = emptyList(),
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
)

data class NavRouteOverviewData(
    val streetNames: List<String> = emptyList(),
    val totalDistance: Int = 0,
    val totalTime: Int = 0,
    val trafficLights: Int = 0,
    val tolls: Int = 0,
    val endPoiName: String = "",
    val routeEpoch: Long = 0L,
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
)

data class NavTrailPoint(
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val bearingDeg: Float = 0f,
    val speedKmh: Float = 0f,
    val timestampElapsedMs: Long = 0L,
)

data class NavLocationData(
    val valid: Boolean = false,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val bearingDeg: Float = 0f,
    val speedKmh: Float = 0f,
    val trail: List<NavTrailPoint> = emptyList(),
    val updatedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val source: NavChannelSource = NavChannelSource.NONE,
)

data class NavDiagnostics(
    val connectionState: NavConnectionState = NavConnectionState.STOPPED,
    val aidlBound: Boolean = false,
    val aidlPackets: Long = 0L,
    val broadcastPackets: Long = 0L,
    val lastProtocolId: Int = 0,
    val seenProtocolIds: List<Int> = emptyList(),
    val lastPacketElapsedMs: Long = 0L,
    val lastError: String = "",
    val turnStatus: NavTurnStatus = NavTurnStatus.MISSING,
    val pendingVectorIcon: Int? = null,
)

data class ClusterNavSnapshot(
    val sourceEpoch: Long = 0L,
    val routeEpoch: Long = 0L,
    val visibleVersion: Long = 0L,
    val mode: NavMode = NavMode.STANDBY,
    val isSimulation: Boolean = false,
    val isDemo: Boolean = false,
    val guide: NavGuideData? = null,
    val lanes: NavLaneData? = null,
    val maneuverVector: NavManeuverVectorData? = null,
    val trafficLight: NavTrafficLightData? = null,
    val camera: NavCameraAlertData? = null,
    val tmc: NavTmcData? = null,
    val routeOverview: NavRouteOverviewData? = null,
    val location: NavLocationData? = null,
    val nextVisualDeadlineElapsedMs: Long = Long.MAX_VALUE,
    val diagnostics: NavDiagnostics = NavDiagnostics(),
    val safetyAlert: NavSafetyAlertData? = null,
    /** 仅供不绘制定位 / 轨迹的道路视图选用。其他数据源缺省时使用完整版本与期限。 */
    val roadVisibleVersion: Long? = null,
    val roadDeadlineElapsedMs: Long? = null,
) {
    /**
     * 委托 NavTrafficLightData.effectiveLightRemainingSec 统一过期与倒计时边界（now >= expiresAt 过期，黄灯返回 0）。
     */
    fun effectiveLightRemainingSec(nowElapsedMs: Long): Int =
        trafficLight?.effectiveLightRemainingSec(nowElapsedMs) ?: 0

    companion object {
        val EMPTY = ClusterNavSnapshot()
    }
}

interface ClusterNavDataSource {
    fun snapshot(): ClusterNavSnapshot
}
