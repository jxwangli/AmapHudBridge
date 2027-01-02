package org.wulingcluster.hub.nav

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavDiagnostics
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavRouteOverviewData
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import org.wulingcluster.sdk.NavTrailPoint
import org.wulingcluster.sdk.NavTurnStatus
import java.util.ArrayDeque
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 单写者高德导航归并状态机（纯 JVM 可测，无 Android/Binder 依赖）。
 * - 正交三态：connectionState/sourceEpoch、routeEpoch、NavMode（巡航与导航分离维护）；
 * - 结束屏障：state=9/11/12/35 后 2.5s 内拦截迟到引导/车道包防旧导航复活；
 * - 双通道无缝切主：每子域并存 AIDL 与 BROADCAST 两路候选，AIDL 1.5s 内新鲜优先，超时立即切未过期 BROADCAST；
 * - 主动 TTL 过期、轨迹环形缓冲重锚定与 visibleVersion 可见变更去重。
 */
class AmapNavStateReducer {

    private class DualChannelSlot<T> {
        var aidl: T? = null
        var broadcast: T? = null

        fun put(source: NavChannelSource, value: T) {
            when (source) {
                NavChannelSource.AIDL -> aidl = value
                NavChannelSource.BROADCAST -> broadcast = value
                else -> aidl = value
            }
        }

        fun clear() {
            aidl = null
            broadcast = null
        }
    }

    private var sourceEpoch = 0L
    private var routeEpoch = 0L
    private var visibleVersion = 0L

    private var isNavigating = false
    private var isCruising = false
    private var isSimulation = false
    private var endBarrierUntilElapsedMs = 0L
    private var autoEndBarrierUntilMs = 0L
    private var navigationExpiresAtMs = Long.MAX_VALUE
    private var routeDestination = ""
    private var routeEnded = false
    private var aidlGuidePreferredUntilMs = -1L

    // 实车 30200 的组合提示，不把任何一个 autoStatus 当成确定的导航启停命令。
    private data class ExitHint(val primary: Boolean, val atMs: Long)
    private var lastExitHint: ExitHint? = null
    private var pendingAutoExitAtMs = Long.MAX_VALUE

    private var connectionState = NavConnectionState.STOPPED
    private var aidlBound = false
    private var aidlPackets = 0L
    private var broadcastPackets = 0L
    private var lastProtocolId = 0
    private val seenProtocolIds = LinkedHashSet<Int>()
    private var lastPacketElapsedMs = 0L
    private var lastError = ""

    private data class LightVisibleItem(
        val dir: Int,
        val status: Int,
        val remainingSec: Int,
        val waitRound: Int,
    )

    private val guides = NavGuideArbitrator()
    private val lanesSlot = DualChannelSlot<NavLaneData>()
    private val maneuverSlot = DualChannelSlot<NavManeuverVectorData>()
    private val lightSlot = DualChannelSlot<NavTrafficLightData>()
    private val intervalCameraSlot = DualChannelSlot<NavCameraAlertData>()
    private val regularCameraSlot = DualChannelSlot<NavCameraAlertData>()
    private val safetySlot = DualChannelSlot<NavSafetyAlertData>()
    private val tmcSlot = DualChannelSlot<NavTmcData>()
    private val overviewSlot = DualChannelSlot<NavRouteOverviewData>()
    private val locationSlot = DualChannelSlot<NavLocationData>()

    private var curRoadFallback = ""
    private var curRoadSource = NavChannelSource.NONE
    private var curRoadUpdatedAtMs = 0L
    private var curRoadExpiresAtMs = 0L
    private var tmcFromOverviewFallback = false
    private var pendingManeuver: NavManeuverVectorData? = null
    private var laneRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var aidlLaneRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var lightRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var aidlLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
    private var broadcastLightRevokeWatermarkElapsedMs = Long.MIN_VALUE

    private val trailBuffer = ArrayDeque<NavTrailPoint>()
    private var cachedTrail: List<NavTrailPoint>? = null
    private var roadDeadline = Long.MAX_VALUE
    private var lastCommittedLightSignature: List<LightVisibleItem> = emptyList()
    private var cachedSnapshot = ClusterNavSnapshot.EMPTY
    private var lastNextDeadlineElapsedMs = Long.MAX_VALUE

    /** 最近一次 applyEvent 是否引起了仪表可见字段变更。 */
    var lastEventChangedVisible: Boolean = false
        private set

    fun currentSnapshot(): ClusterNavSnapshot = cachedSnapshot

    fun nextDeadlineElapsedMs(): Long = lastNextDeadlineElapsedMs

    fun updateConnectionState(
        state: NavConnectionState,
        aidlBound: Boolean,
        lastError: String = this.lastError,
        bumpSourceEpoch: Boolean = false,
    ): ClusterNavSnapshot {
        val prevState = this.connectionState
        this.connectionState = state
        this.aidlBound = aidlBound
        this.lastError = lastError.take(MAX_ERROR_LEN)
        if (bumpSourceEpoch) {
            this.sourceEpoch++
            pendingManeuver = null
            clearExitHints()
            autoEndBarrierUntilMs = 0L
            aidlGuidePreferredUntilMs = -1L
        }
        val diagnostics = buildDiagnostics()
        val isStandby = !isNavigating && !isCruising
        // A new source resets the road animation even when the vehicle is stationary.
        val connectionVisible = (isStandby && prevState != state) || bumpSourceEpoch
        if (connectionVisible) {
            visibleVersion++
        }
        cachedSnapshot = cachedSnapshot.copy(
            sourceEpoch = sourceEpoch,
            visibleVersion = visibleVersion,
            roadVisibleVersion = if (connectionVisible) visibleVersion else cachedSnapshot.roadVisibleVersion ?: 0L,
            diagnostics = diagnostics,
        )
        lastEventChangedVisible = connectionVisible
        return cachedSnapshot
    }

    fun reset(): ClusterNavSnapshot {
        isNavigating = false
        isCruising = false
        isSimulation = false
        endBarrierUntilElapsedMs = 0L
        autoEndBarrierUntilMs = 0L
        routeEnded = false
        routeEpoch++
        connectionState = NavConnectionState.STOPPED
        aidlBound = false
        aidlPackets = 0L
        broadcastPackets = 0L
        lastProtocolId = 0
        seenProtocolIds.clear()
        lastPacketElapsedMs = 0L
        lastError = ""
        clearNavSubdomains()
        locationSlot.clear()
        trailBuffer.clear()
        cachedTrail = null
        lastCommittedLightSignature = emptyList()
        lastNextDeadlineElapsedMs = Long.MAX_VALUE
        val next = ClusterNavSnapshot(
            sourceEpoch = sourceEpoch,
            routeEpoch = routeEpoch,
            visibleVersion = visibleVersion + 1L,
            roadVisibleVersion = visibleVersion + 1L,
            roadDeadlineElapsedMs = Long.MAX_VALUE,
            mode = NavMode.STANDBY,
            diagnostics = buildDiagnostics(),
        )
        visibleVersion = next.visibleVersion
        cachedSnapshot = next
        lastEventChangedVisible = true
        return next
    }

    /** Called only between deadlines, for consecutive points on the same input channel.
     * Preserve arbitration, timestamps and trajectory. The pump calls onTick before any
     * other event or publication to build a single immutable snapshot for this batch. */
    internal fun accumulateLocation(event: ParsedNavEvent.LocationUpdate, atMs: Long) {
        check(atMs < lastNextDeadlineElapsedMs)
        recordDiagnostics(event, atMs)
        putLocationCandidate(event.source, event.location, atMs)
    }

    fun applyEvent(event: ParsedNavEvent, nowElapsedMs: Long): ClusterNavSnapshot {
        // 定时回调可能排在新报文之后，必须先结算上一条路线，不能用新引导给已过期路线续期。
        expireNavigation(nowElapsedMs)
        recordDiagnostics(event, nowElapsedMs)
        val inEndBarrier = nowElapsedMs < endBarrierUntilElapsedMs || nowElapsedMs < autoEndBarrierUntilMs

        when (event) {
            is ParsedNavEvent.StateUpdate -> applyStateUpdate(event, nowElapsedMs)
            is ParsedNavEvent.GuideUpdate -> {
                val effectiveNavPacket = event.isNavigationPacket && event.guideType != 2
                val changedDestination = effectiveNavPacket && conflictsWithDestination(event.guide.endPoiName)
                // 槽位优先级只影响显示；还须避免旧广播先于选槽就撤销 AIDL 巡航或切回旧终点。
                val conflictingBroadcast = event.source == NavChannelSource.BROADCAST &&
                    nowElapsedMs <= aidlGuidePreferredUntilMs && effectiveNavPacket &&
                    (!isNavigating || changedDestination || guides.isPreviousJunction(event.guide))
                if ((!inEndBarrier || event.guideType == 2) && !conflictingBroadcast) {
                    if (event.guideType == 2) {
                        isCruising = true
                        if (isNavigating) leaveNavigation()
                    } else if (effectiveNavPacket) {
                        // 两次明确终点不同，即便退出通知丢失或仍在确认期，也不能续用原路线。
                        if (changedDestination) clearRoadFallback()
                        if (!isNavigating || changedDestination) {
                            enterNavigation(event.guideType == 1, nowElapsedMs)
                        } else {
                            // 即使画面没有变化，有效引导也能续期；定位、状态、空引导均不能续期。
                            clearExitHints()
                            navigationExpiresAtMs = nowElapsedMs + TTL_GUIDE_MS
                        }
                        if (event.guide.endPoiName.isNotEmpty()) routeDestination = event.guide.endPoiName
                    } else if (event.guide.curRoadName.isNotEmpty()) {
                        isCruising = true
                    }
                    if (event.source == NavChannelSource.AIDL && (effectiveNavPacket || event.guideType == 2)) {
                        aidlGuidePreferredUntilMs = nowElapsedMs + AIDL_PREFERENCE_WINDOW_MS
                    }

                    val hasCruiseGuideContent =
                        event.guide.curRoadName.isNotEmpty() || event.guide.limitedSpeed > 0
                    if (effectiveNavPacket || (!isNavigating && isCruising && hasCruiseGuideContent)) {
                        val activeGuide = guides.current?.takeIf { nowElapsedMs < it.expiresAtElapsedMs }
                        // 巡航包可能带有上一条路线的图标、目的地和剩余距离，只接收巡航字段。
                        val g = if (effectiveNavPacket) event.guide.copy(
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = navigationExpiresAtMs,
                            source = event.source,
                        ) else NavGuideData(
                            curRoadName = event.guide.curRoadName.ifEmpty { activeGuide?.curRoadName.orEmpty() },
                            limitedSpeed = event.guide.limitedSpeed,
                            roadType = event.guide.roadType,
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = nowElapsedMs + TTL_GUIDE_MS,
                            source = event.source,
                        )
                        guides.put(event, g)
                    }
                    event.camera?.let { putCameraCandidate(event.source, it, nowElapsedMs) }
                }
                event.location?.let { putLocationCandidate(event.source, it, nowElapsedMs) }
            }
            is ParsedNavEvent.LanesUpdate -> {
                // 保留冷接入的先到车道；结束路线后只接收不带导航特征的巡航车道。
                if (!inEndBarrier && (!routeEnded || (isCruising && !event.hasNaviLaneSignature))) {
                    applyLanesUpdate(event, nowElapsedMs)
                }
            }
            is ParsedNavEvent.ManeuverVectorUpdate -> {
                if (isNavigating && (event.maneuver.routeEpoch == 0L || event.maneuver.routeEpoch == routeEpoch)) {
                    pendingManeuver = event.maneuver.copy(
                        routeEpoch = routeEpoch,
                        updatedAtElapsedMs = nowElapsedMs,
                        expiresAtElapsedMs = nowElapsedMs + TTL_MANEUVER_MS,
                        source = event.source,
                    )
                }
            }
            is ParsedNavEvent.TmcUpdate -> {
                if (isNavigating) {
                    tmcFromOverviewFallback = false
                    tmcSlot.put(
                        event.source,
                        event.tmc.copy(
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = nowElapsedMs + TTL_TMC_MS,
                            source = event.source,
                        ),
                    )
                }
            }
            is ParsedNavEvent.RouteOverviewUpdate -> {
                if (isNavigating && !conflictsWithDestination(event.overview.endPoiName)) {
                    // 部分 30407 不含终点，允许本次会话的 30005 补充，缺字段不抹掉已知终点。
                    if (routeDestination.isEmpty()) routeDestination = event.overview.endPoiName
                    overviewSlot.put(
                        event.source,
                        event.overview.copy(
                            routeEpoch = routeEpoch,
                            updatedAtElapsedMs = nowElapsedMs,
                            expiresAtElapsedMs = nowElapsedMs + TTL_ROUTE_OVERVIEW_MS,
                            source = event.source,
                        ),
                    )
                    val fallbackTmc = event.initialTmc
                    if (fallbackTmc != null && fallbackTmc.enabled && fallbackTmc.items.isNotEmpty()) {
                        val existing = pickActive(tmcSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
                        if (existing == null || tmcFromOverviewFallback || !existing.enabled || existing.items.isEmpty()) {
                            tmcFromOverviewFallback = true
                            tmcSlot.put(
                                event.source,
                                fallbackTmc.copy(
                                    updatedAtElapsedMs = nowElapsedMs,
                                    expiresAtElapsedMs = nowElapsedMs + TTL_TMC_MS,
                                    source = event.source,
                                ),
                            )
                        }
                    }
                }
            }
            is ParsedNavEvent.TrafficLightUpdate -> {
                if (isCruising || !inEndBarrier) {
                    putTrafficLightCandidate(event.source, event.light, nowElapsedMs)
                }
            }
            is ParsedNavEvent.CameraUpdate -> {
                if (isCruising || !inEndBarrier) {
                    putCameraCandidate(event.source, event.camera, nowElapsedMs)
                }
            }
            is ParsedNavEvent.SafetyFacilityUpdate -> {
                // 导航结束仍处于巡航态时，旧路线事件已清且新巡航 30425 不被旧导航 END_BARRIER_MS 误挡
                if (isCruising || !inEndBarrier) {
                    putSafetyCandidate(event.source, event.safety, nowElapsedMs)
                }
            }
            is ParsedNavEvent.LocationUpdate -> {
                putLocationCandidate(event.source, event.location, nowElapsedMs)
            }
            is ParsedNavEvent.RoadNameUpdate -> {
                if (isNavigating || isCruising || !inEndBarrier) {
                    curRoadFallback = event.curRoadName
                    curRoadSource = event.source
                    curRoadUpdatedAtMs = nowElapsedMs
                    curRoadExpiresAtMs = nowElapsedMs + TTL_LOCATION_MS
                }
            }
            is ParsedNavEvent.UnhandledPacket -> Unit
        }

        val result = rebuildSnapshot(nowElapsedMs)
        lastEventChangedVisible = result.second
        return result.first
    }

    /** 主动到期、双通道切换、轨迹时间窗裁剪与红绿灯跨秒推进；无可见变化时返回 null。 */
    fun onTick(nowElapsedMs: Long): ClusterNavSnapshot? {
        expireNavigation(nowElapsedMs)
        val result = rebuildSnapshot(nowElapsedMs)
        return if (result.second) result.first else null
    }

    private fun applyStateUpdate(event: ParsedNavEvent.StateUpdate, nowElapsedMs: Long) {
        when (event.kind) {
            NavStateKind.NAV_START -> {
                endBarrierUntilElapsedMs = 0L
                autoEndBarrierUntilMs = 0L
                if (pendingAutoExitAtMs != Long.MAX_VALUE) leaveNavigation()
                if (!isNavigating) {
                    enterNavigation(event.isSimulation, nowElapsedMs)
                } else {
                    clearExitHints()
                    isSimulation = event.isSimulation
                }
            }
            NavStateKind.NAV_STOP -> {
                leaveNavigation()
                clearPerceptionSubdomains()
                endBarrierUntilElapsedMs = nowElapsedMs + END_BARRIER_MS
                autoEndBarrierUntilMs = 0L
            }
            NavStateKind.CRUISE_START -> isCruising = true
            NavStateKind.CRUISE_STOP -> {
                // 巡航结束不影响正在进行的导航；进入待机则不能留下巡航引导和旧提醒。
                isCruising = false
                if (!isNavigating) clearNavSubdomains()
            }
            NavStateKind.AUTO_STATUS -> applyAutoStatus(event.rawState, nowElapsedMs)
            NavStateKind.OTHER -> Unit
        }
    }

    private fun applyAutoStatus(code: Int, nowElapsedMs: Long) {
        // 16 在实车重进阶段出现。只允许结束已配对的旧路线、解除推断屏障，
        // 不直接启动导航，也不能解除旧版 NAV_STOP 的明确屏障。
        if (code == 16) {
            if (pendingAutoExitAtMs != Long.MAX_VALUE) leaveNavigation()
            clearExitHints()
            autoEndBarrierUntilMs = 0L
            return
        }
        if (!isNavigating || pendingAutoExitAtMs != Long.MAX_VALUE) return
        // 实车退出阶段的相关性规则，非官方枚举。两个不同组的提示须在同一短窗内出现。
        val primary = when (code) {
            17 -> true
            1113, 1316, 1308 -> false
            else -> return
        }
        val prev = lastExitHint
        if (prev != null && prev.primary != primary && nowElapsedMs - prev.atMs in 0L..AUTO_EXIT_PAIR_WINDOW_MS) {
            pendingAutoExitAtMs = nowElapsedMs + AUTO_EXIT_CONFIRM_MS
            lastExitHint = null
        } else {
            lastExitHint = ExitHint(primary, nowElapsedMs)
        }
    }

    private fun clearExitHints() {
        lastExitHint = null
        pendingAutoExitAtMs = Long.MAX_VALUE
    }

    private fun expireNavigation(nowElapsedMs: Long) {
        if (!isNavigating || nowElapsedMs < minOf(navigationExpiresAtMs, pendingAutoExitAtMs)) return
        // 以实际截止点起算，避免迟到的定时回调再多挡 2.5s。纯引导失联不设屏障。
        if (pendingAutoExitAtMs <= navigationExpiresAtMs) {
            autoEndBarrierUntilMs = pendingAutoExitAtMs + END_BARRIER_MS
        }
        leaveNavigation()
    }

    private fun conflictsWithDestination(destination: String): Boolean =
        destination.isNotEmpty() && routeDestination.isNotEmpty() && destination != routeDestination

    private fun leaveNavigation() {
        if (isNavigating) routeEpoch++
        routeEnded = true
        isNavigating = false
        isSimulation = false
        clearRouteSubdomains()
        clearRoadFallback()
    }

    private fun enterNavigation(simulation: Boolean, nowElapsedMs: Long) {
        routeEpoch++
        routeEnded = false
        isNavigating = true
        isSimulation = simulation
        // 进入新导航仅清路线域，保留冷接入或巡航时仍有效的感知提醒。
        clearRouteSubdomains()
        navigationExpiresAtMs = nowElapsedMs + TTL_GUIDE_MS
    }

    private fun selectJunction(nowElapsedMs: Long) {
        val changed = guides.select(nowElapsedMs)
        if (!isNavigating) return
        if (changed) {
            // 已绑定旧路口的矢量即使同图标、刚到达也不可复用。仅允许尚未绑定的抢先包。
            maneuverSlot.clear()
            clearStaleLanesOnTurnSwitch(nowElapsedMs)
        }
        val pending = pendingManeuver ?: return
        if (nowElapsedMs - pending.updatedAtElapsedMs > MANEUVER_PREFETCH_GRACE_MS ||
            guides.status == NavTurnStatus.CLEARED || guides.status == NavTurnStatus.EXPIRED
        ) {
            pendingManeuver = null
            return
        }
        val guide = guides.current ?: return
        if (!guide.acceptsManeuverIcon(pending.iconId) ||
            (changed && (pending.iconId <= 0 || (guide.turnIcon <= 0 && guide.newTurnIcon <= 0)))
        ) {
            if (changed) pendingManeuver = null
            return
        }
        maneuverSlot.put(pending.source, pending)
        pendingManeuver = null
    }

    private fun clearStaleLanesOnTurnSwitch(nowElapsedMs: Long) {
        val aidl = lanesSlot.aidl
        if (aidl != null && (nowElapsedMs - aidl.updatedAtElapsedMs) > LANE_TURN_PREFETCH_GRACE_MS) {
            lanesSlot.aidl = null
        }
        val broadcast = lanesSlot.broadcast
        if (broadcast != null && (nowElapsedMs - broadcast.updatedAtElapsedMs) > LANE_TURN_PREFETCH_GRACE_MS) {
            lanesSlot.broadcast = null
        }
    }

    private fun applyLanesUpdate(event: ParsedNavEvent.LanesUpdate, nowElapsedMs: Long) {
        val effectiveEnabled = event.lanes.enabled && event.lanes.items.isNotEmpty()
        if (!effectiveEnabled) {
            if (nowElapsedMs > laneRevokeWatermarkElapsedMs) {
                laneRevokeWatermarkElapsedMs = nowElapsedMs
            }
            if (event.source == NavChannelSource.AIDL && nowElapsedMs > aidlLaneRevokeWatermarkElapsedMs) {
                aidlLaneRevokeWatermarkElapsedMs = nowElapsedMs
            }
            // 清除另一通道早于等于撤销水位的滞留车道槽，防止优先窗结束后复活旧车道
            if (event.source != NavChannelSource.AIDL) {
                val oldAidl = lanesSlot.aidl
                if (oldAidl != null && oldAidl.updatedAtElapsedMs <= laneRevokeWatermarkElapsedMs) {
                    lanesSlot.aidl = null
                }
            }
            if (event.source != NavChannelSource.BROADCAST) {
                val oldBroadcast = lanesSlot.broadcast
                if (oldBroadcast != null && oldBroadcast.updatedAtElapsedMs <= laneRevokeWatermarkElapsedMs) {
                    lanesSlot.broadcast = null
                }
            }
            lanesSlot.put(
                event.source,
                NavLaneData(
                    enabled = false,
                    items = emptyList(),
                    updatedAtElapsedMs = nowElapsedMs,
                    expiresAtElapsedMs = nowElapsedMs + TTL_LANES_MS,
                    source = event.source,
                ),
            )
            return
        }

        // 防旧广播复活：早于等于撤销水位，或处于 AIDL 显式关闭后优先窗内的广播启用包直接拦截
        if (event.source == NavChannelSource.BROADCAST) {
            if (laneRevokeWatermarkElapsedMs != Long.MIN_VALUE && nowElapsedMs <= laneRevokeWatermarkElapsedMs) {
                return
            }
            if (aidlLaneRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                (nowElapsedMs - aidlLaneRevokeWatermarkElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS
            ) {
                return
            }
        } else if (event.source == NavChannelSource.AIDL) {
            if (aidlLaneRevokeWatermarkElapsedMs != Long.MIN_VALUE && nowElapsedMs >= aidlLaneRevokeWatermarkElapsedMs) {
                aidlLaneRevokeWatermarkElapsedMs = Long.MIN_VALUE
            }
        }

        val resolvedItems = if (
            event.singleDirAdvisedMask != 0 &&
            (isNavigating || event.hasNaviLaneSignature)
        ) {
            event.lanes.items.mapIndexed { index, item ->
                if (index < 32 && ((event.singleDirAdvisedMask ushr index) and 1) != 0 && !item.advised) {
                    item.copy(advised = true)
                } else {
                    item
                }
            }
        } else {
            event.lanes.items
        }

        lanesSlot.put(
            event.source,
            event.lanes.copy(
                enabled = true,
                items = resolvedItems,
                updatedAtElapsedMs = nowElapsedMs,
                expiresAtElapsedMs = nowElapsedMs + TTL_LANES_MS,
                source = event.source,
            ),
        )
    }

    private fun clearRoadFallback() {
        curRoadFallback = ""
        curRoadSource = NavChannelSource.NONE
        curRoadUpdatedAtMs = 0L
        curRoadExpiresAtMs = 0L
    }

    private fun clearNavSubdomains() {
        clearRouteSubdomains()
        clearRoadFallback()
        clearPerceptionSubdomains()
    }

    /** 仅清理导航路线域（guide / lanes / maneuver / tmc / overview 及路口/撤销状态）。 */
    private fun clearRouteSubdomains() {
        navigationExpiresAtMs = Long.MAX_VALUE
        routeDestination = ""
        aidlGuidePreferredUntilMs = -1L
        clearExitHints()
        guides.clear()
        lanesSlot.clear()
        maneuverSlot.clear()
        tmcSlot.clear()
        tmcFromOverviewFallback = false
        overviewSlot.clear()
        pendingManeuver = null
        laneRevokeWatermarkElapsedMs = Long.MIN_VALUE
        aidlLaneRevokeWatermarkElapsedMs = Long.MIN_VALUE
    }

    /** 清理感知事件域（红绿灯 / 区间与普通电子眼 / 30425 安全设施）。 */
    private fun clearPerceptionSubdomains() {
        lightSlot.clear()
        intervalCameraSlot.clear()
        regularCameraSlot.clear()
        safetySlot.clear()
        lightRevokeWatermarkElapsedMs = Long.MIN_VALUE
        aidlLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
        broadcastLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
    }

    private fun putTrafficLightCandidate(
        source: NavChannelSource,
        light: NavTrafficLightData,
        nowElapsedMs: Long,
    ) {
        val expireAt = computeLightGroupExpireAt(light, nowElapsedMs)
        if (expireAt <= nowElapsedMs) {
            clearChannel(lightSlot, source)
            if (nowElapsedMs > lightRevokeWatermarkElapsedMs) {
                lightRevokeWatermarkElapsedMs = nowElapsedMs
            }
            if (source == NavChannelSource.AIDL) {
                if (nowElapsedMs > aidlLightRevokeWatermarkElapsedMs) {
                    aidlLightRevokeWatermarkElapsedMs = nowElapsedMs
                }
                // 清除早于等于灭灯水位的旧广播候选，防止回退或 1500ms 优先窗结束后旧广播绿灯复活
                val oldBroadcast = lightSlot.broadcast
                if (oldBroadcast != null && oldBroadcast.anchorElapsedMs <= lightRevokeWatermarkElapsedMs) {
                    lightSlot.broadcast = null
                }
            } else if (source == NavChannelSource.BROADCAST) {
                if (nowElapsedMs > broadcastLightRevokeWatermarkElapsedMs) {
                    broadcastLightRevokeWatermarkElapsedMs = nowElapsedMs
                }
                // 广播显式灭灯不杀优先窗内新鲜 AIDL（<1500ms），超窗且早于等于灭灯水位的旧 AIDL 立即清除
                val oldAidl = lightSlot.aidl
                if (oldAidl != null &&
                    oldAidl.anchorElapsedMs <= broadcastLightRevokeWatermarkElapsedMs &&
                    (nowElapsedMs - oldAidl.anchorElapsedMs) >= AIDL_PREFERENCE_WINDOW_MS
                ) {
                    lightSlot.aidl = null
                }
            } else {
                lightSlot.clear()
            }
            return
        }

        // 防旧广播复活：早于等于灭灯水位，或处于 AIDL 显式灭灯后 1500ms 优先窗内的广播灯包直接压制
        if (source == NavChannelSource.BROADCAST) {
            if (lightRevokeWatermarkElapsedMs != Long.MIN_VALUE && nowElapsedMs <= lightRevokeWatermarkElapsedMs) {
                return
            }
            if (aidlLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                (nowElapsedMs - aidlLightRevokeWatermarkElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS
            ) {
                return
            }
        } else if (source == NavChannelSource.AIDL) {
            if (aidlLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                nowElapsedMs >= aidlLightRevokeWatermarkElapsedMs
            ) {
                aidlLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
            }
            if (broadcastLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                nowElapsedMs >= broadcastLightRevokeWatermarkElapsedMs
            ) {
                broadcastLightRevokeWatermarkElapsedMs = Long.MIN_VALUE
            }
        }

        lightSlot.put(
            source,
            light.copy(
                anchorElapsedMs = nowElapsedMs,
                expiresAtElapsedMs = expireAt,
                source = source,
            ),
        )
    }

    private fun computeLightGroupExpireAt(light: NavTrafficLightData, nowElapsedMs: Long): Long {
        if (light.items.isNotEmpty()) {
            var hasYellow = false
            var maxSec = 0
            for (i in 0 until light.items.size) {
                val item = light.items[i]
                if (item.status == 3) {
                    hasYellow = true
                } else {
                    val baseSec = itemBaseCountdownSec(item)
                    if (baseSec > maxSec) maxSec = baseSec
                }
            }
            if (hasYellow) return nowElapsedMs + TTL_TRAFFIC_LIGHT_MS
            if (maxSec <= 0) return nowElapsedMs
            return minOf(nowElapsedMs + TTL_TRAFFIC_LIGHT_MS, nowElapsedMs + maxSec.toLong() * 1_000L)
        }
        if (light.status == 3) return nowElapsedMs + TTL_TRAFFIC_LIGHT_MS
        val baseSec = when (light.status) {
            0 -> 0
            1, 4 -> light.redCountDownSec
            2 -> light.greenLastSec
            else -> if (light.redCountDownSec > 0) light.redCountDownSec else light.greenLastSec
        }
        if (baseSec <= 0) return nowElapsedMs
        return minOf(nowElapsedMs + TTL_TRAFFIC_LIGHT_MS, nowElapsedMs + baseSec.toLong() * 1_000L)
    }

    private fun itemBaseCountdownSec(item: NavTrafficLightItem): Int = when (item.status) {
        0, 3 -> 0
        1, 4 -> item.redCountDownSec
        2 -> item.greenLastSec
        else -> when {
            item.redCountDownSec > 0 && item.greenLastSec <= 0 -> item.redCountDownSec
            item.greenLastSec > 0 && item.redCountDownSec <= 0 -> item.greenLastSec
            else -> 0
        }
    }

    private fun putCameraCandidate(
        source: NavChannelSource,
        camera: NavCameraAlertData,
        nowElapsedMs: Long,
    ) {
        if (!camera.active) {
            // 同源显式关闭只清理对应通道：明确区间/普通类别清对应槽，通用撤销（cameraType==0 且无区间字段）同时清本源两槽
            when {
                camera.isIntervalSpeedCamera() -> clearChannel(intervalCameraSlot, source)
                camera.cameraType > 0 -> clearChannel(regularCameraSlot, source)
                else -> {
                    clearChannel(intervalCameraSlot, source)
                    clearChannel(regularCameraSlot, source)
                }
            }
            return
        }
        val stamped = camera.copy(
            updatedAtElapsedMs = nowElapsedMs,
            expiresAtElapsedMs = nowElapsedMs + TTL_CAMERA_MS,
            source = source,
        )
        if (stamped.isIntervalSpeedCamera()) {
            intervalCameraSlot.put(source, stamped)
        } else {
            regularCameraSlot.put(source, stamped)
        }
    }

    private fun putSafetyCandidate(
        source: NavChannelSource,
        safety: NavSafetyAlertData,
        nowElapsedMs: Long,
    ) {
        if (!safety.active) {
            clearChannel(safetySlot, source)
            return
        }
        safetySlot.put(
            source,
            safety.copy(
                updatedAtElapsedMs = nowElapsedMs,
                expiresAtElapsedMs = nowElapsedMs + TTL_SAFETY_MS,
                source = source,
            ),
        )
    }

    private fun <T> clearChannel(slot: DualChannelSlot<T>, source: NavChannelSource) {
        when (source) {
            NavChannelSource.AIDL -> slot.aidl = null
            NavChannelSource.BROADCAST -> slot.broadcast = null
            else -> slot.clear()
        }
    }

    private fun putLocationCandidate(
        source: NavChannelSource,
        location: NavLocationData,
        nowElapsedMs: Long,
    ) {
        if (!location.valid) return
        val stamped = location.copy(
            updatedAtElapsedMs = nowElapsedMs,
            expiresAtElapsedMs = nowElapsedMs + TTL_LOCATION_MS,
            source = source,
        )
        locationSlot.put(source, stamped)

        val active = pickActive(locationSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        if (active === stamped) {
            appendTrailPoint(
                NavTrailPoint(
                    lat = stamped.lat,
                    lon = stamped.lon,
                    bearingDeg = stamped.bearingDeg,
                    speedKmh = stamped.speedKmh,
                    timestampElapsedMs = nowElapsedMs,
                ),
                nowElapsedMs,
            )
        }
    }

    private fun appendTrailPoint(point: NavTrailPoint, nowElapsedMs: Long) {
        pruneTrailByAge(nowElapsedMs)
        val last = trailBuffer.peekLast()
        if (last != null) {
            val dt = point.timestampElapsedMs - last.timestampElapsedMs
            if (dt < 0L) return
            val dist = haversineMeters(last.lat, last.lon, point.lat, point.lon)
            if (dt > TRAIL_REANCHOR_GAP_MS || dist > TRAIL_REANCHOR_JUMP_M) {
                // 断档或大跳变时重新锚定，清空旧尾迹避免永久冻结
                trailBuffer.clear()
                cachedTrail = null
                trailBuffer.addLast(point)
                return
            }
            if (dist < TRAIL_MIN_STEP_M) return
        }
        cachedTrail = null
        trailBuffer.addLast(point)
        trimTrailByDistanceAndCount()
    }

    private fun pruneTrailByAge(nowElapsedMs: Long): Boolean {
        var removed = false
        while (trailBuffer.isNotEmpty()) {
            val head = trailBuffer.peekFirst() ?: break
            if (nowElapsedMs - head.timestampElapsedMs > TRAIL_MAX_AGE_MS) {
                trailBuffer.removeFirst()
                cachedTrail = null
                removed = true
            } else {
                break
            }
        }
        return removed
    }

    private fun trimTrailByDistanceAndCount() {
        while (trailBuffer.size > TRAIL_MAX_POINTS) {
            trailBuffer.removeFirst()
        }
        if (trailBuffer.size <= 1) return
        val points = trailBuffer.descendingIterator()
        var newer = points.next()
        var acc = 0.0
        var keepFrom = trailBuffer.size - 1
        while (points.hasNext()) {
            val older = points.next()
            val seg = haversineMeters(older.lat, older.lon, newer.lat, newer.lon)
            if (acc + seg > TRAIL_MAX_DISTANCE_M) break
            newer = older
            acc += seg
            keepFrom--
        }
        repeat(keepFrom) {
            trailBuffer.removeFirst()
        }
    }

    private fun recordDiagnostics(event: ParsedNavEvent, nowElapsedMs: Long) {
        when (event.source) {
            NavChannelSource.AIDL -> aidlPackets++
            NavChannelSource.BROADCAST -> broadcastPackets++
            else -> Unit
        }
        lastPacketElapsedMs = nowElapsedMs
        if (event.protocolId > 0) {
            lastProtocolId = event.protocolId
            if (!seenProtocolIds.contains(event.protocolId)) {
                if (seenProtocolIds.size >= MAX_SEEN_PROTOCOLS) {
                    val it = seenProtocolIds.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
                seenProtocolIds.add(event.protocolId)
            }
        }
    }

    private fun buildDiagnostics(): NavDiagnostics = NavDiagnostics(
        connectionState = connectionState,
        aidlBound = aidlBound,
        aidlPackets = aidlPackets,
        broadcastPackets = broadcastPackets,
        lastProtocolId = lastProtocolId,
        seenProtocolIds = seenProtocolIds.toList(),
        lastPacketElapsedMs = lastPacketElapsedMs,
        lastError = lastError,
        turnStatus = guides.status,
        pendingVectorIcon = pendingManeuver?.iconId,
    )

    private fun <T> pickActive(
        slot: DualChannelSlot<T>,
        nowElapsedMs: Long,
        updatedAt: (T) -> Long,
        expiresAt: (T) -> Long,
    ): T? {
        val a = slot.aidl?.takeIf { nowElapsedMs < expiresAt(it) }
        val b = slot.broadcast?.takeIf { nowElapsedMs < expiresAt(it) }
        if (a == null) slot.aidl = null
        if (b == null) slot.broadcast = null

        if (a != null && (nowElapsedMs - updatedAt(a)) <= AIDL_PREFERENCE_WINDOW_MS) {
            return a
        }
        if (b != null) return b
        return a
    }

    private fun <T> contributeSwitchAndExpiryDeadline(
        slot: DualChannelSlot<T>,
        nowElapsedMs: Long,
        currentDeadline: Long,
        updatedAt: (T) -> Long,
        expiresAt: (T) -> Long,
        broadcastRevokeWatermarkMs: Long = Long.MIN_VALUE,
    ): Long {
        var d = currentDeadline
        val a = slot.aidl
        val b = slot.broadcast
        if (a != null) {
            val exp = expiresAt(a)
            if (exp > nowElapsedMs) d = minOf(d, exp)
            if (b != null && expiresAt(b) > nowElapsedMs) {
                val switchAt = updatedAt(a) + AIDL_PREFERENCE_WINDOW_MS + 1L
                if (switchAt > nowElapsedMs) d = minOf(d, switchAt)
            }
            if (broadcastRevokeWatermarkMs != Long.MIN_VALUE && broadcastRevokeWatermarkMs >= updatedAt(a)) {
                val revokeAt = updatedAt(a) + AIDL_PREFERENCE_WINDOW_MS
                if (revokeAt > nowElapsedMs) d = minOf(d, revokeAt)
            }
        }
        if (b != null) {
            val exp = expiresAt(b)
            if (exp > nowElapsedMs) d = minOf(d, exp)
        }
        return d
    }

    private fun rebuildSnapshot(nowElapsedMs: Long): Pair<ClusterNavSnapshot, Boolean> {
        pruneTrailByAge(nowElapsedMs)

        val mode = when {
            isNavigating -> NavMode.NAVIGATING
            isCruising -> NavMode.CRUISE
            else -> NavMode.STANDBY
        }

        if (curRoadFallback.isNotEmpty() && nowElapsedMs >= curRoadExpiresAtMs) {
            clearRoadFallback()
        }

        selectJunction(nowElapsedMs)
        val rawGuide = guides.current
        val guide = when {
            rawGuide != null && rawGuide.curRoadName.isEmpty() && curRoadFallback.isNotEmpty() ->
                rawGuide.copy(curRoadName = curRoadFallback)
            rawGuide == null && (isNavigating || isCruising) && curRoadFallback.isNotEmpty() ->
                NavGuideData(
                    curRoadName = curRoadFallback,
                    updatedAtElapsedMs = curRoadUpdatedAtMs,
                    expiresAtElapsedMs = curRoadExpiresAtMs,
                    source = curRoadSource,
                )
            else -> rawGuide
        }
        val lanes = pickActive(lanesSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val maneuver = pickActive(maneuverSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
            ?.takeIf { isNavigating && it.routeEpoch == routeEpoch }
        val light = pickActiveLight(nowElapsedMs)
        val intervalCamera = pickActive(intervalCameraSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val regularCamera = pickActive(regularCameraSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val camera = intervalCamera ?: regularCamera
        val safety = pickActive(safetySlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val tmc = pickActive(tmcSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val overview = pickActive(overviewSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
            ?.takeIf { isNavigating && it.routeEpoch == routeEpoch }
        val rawLoc = pickActive(locationSlot, nowElapsedMs, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        val location = rawLoc?.copy(
            trail = cachedTrail ?: trailBuffer.toList().also { cachedTrail = it },
        )

        val deadline = computeNextDeadline(nowElapsedMs, light)
        lastNextDeadlineElapsedMs = deadline

        val lightSigNow = buildLightVisibleSignature(light, nowElapsedMs)

        val candidate = ClusterNavSnapshot(
            sourceEpoch = sourceEpoch,
            routeEpoch = routeEpoch,
            visibleVersion = visibleVersion,
            mode = mode,
            isSimulation = isSimulation,
            isDemo = false,
            guide = guide,
            lanes = lanes,
            maneuverVector = maneuver,
            trafficLight = light,
            camera = camera,
            tmc = tmc,
            routeOverview = overview,
            location = location,
            nextVisualDeadlineElapsedMs = deadline,
            roadDeadlineElapsedMs = roadDeadline,
            roadVisibleVersion = cachedSnapshot.roadVisibleVersion ?: 0L,
            diagnostics = buildDiagnostics(),
            safetyAlert = safety,
        )

        val roadChanged = hasRoadChange(cachedSnapshot, candidate, lastCommittedLightSignature, lightSigNow)
        val visibleChanged = roadChanged || !sameLocationVisible(cachedSnapshot.location, candidate.location)
        cachedSnapshot = if (visibleChanged) {
            visibleVersion++
            lastCommittedLightSignature = lightSigNow
            candidate.copy(
                visibleVersion = visibleVersion,
                roadVisibleVersion = if (roadChanged) visibleVersion else candidate.roadVisibleVersion,
            )
        } else candidate
        return cachedSnapshot to visibleChanged
    }

    private fun pickActiveLight(nowElapsedMs: Long): NavTrafficLightData? {
        val a = lightSlot.aidl?.takeIf {
            !it.isExpiredAt(nowElapsedMs) &&
                it.hasAnyActiveItem(nowElapsedMs) &&
                !(
                    broadcastLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
                        broadcastLightRevokeWatermarkElapsedMs >= it.anchorElapsedMs &&
                        (nowElapsedMs - it.anchorElapsedMs) >= AIDL_PREFERENCE_WINDOW_MS
                    )
        }
        val b = lightSlot.broadcast?.takeIf {
            !it.isExpiredAt(nowElapsedMs) &&
                it.hasAnyActiveItem(nowElapsedMs) &&
                (lightRevokeWatermarkElapsedMs == Long.MIN_VALUE || it.anchorElapsedMs > lightRevokeWatermarkElapsedMs)
        }
        if (a == null) lightSlot.aidl = null
        if (b == null) lightSlot.broadcast = null

        if (a != null && (nowElapsedMs - a.anchorElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS) {
            return a
        }
        val broadcastSuppressedByAidlOff = aidlLightRevokeWatermarkElapsedMs != Long.MIN_VALUE &&
            (nowElapsedMs - aidlLightRevokeWatermarkElapsedMs) <= AIDL_PREFERENCE_WINDOW_MS
        if (b != null && !broadcastSuppressedByAidlOff) return b
        return a
    }

    private fun buildLightVisibleSignature(
        light: NavTrafficLightData?,
        nowElapsedMs: Long,
    ): List<LightVisibleItem> {
        if (light == null || light.isExpiredAt(nowElapsedMs)) return emptyList()
        if (light.items.isNotEmpty()) {
            val out = ArrayList<LightVisibleItem>(light.items.size)
            for (i in 0 until light.items.size) {
                val item = light.items[i]
                val rem = light.itemRemainingSec(item, nowElapsedMs)
                if (item.status == 3 || rem > 0) {
                    out.add(LightVisibleItem(item.dir, item.status, rem, item.waitRound))
                }
            }
            return out
        }
        val rem = light.effectiveLightRemainingSec(nowElapsedMs)
        return if (light.status == 3 || rem > 0) {
            listOf(LightVisibleItem(light.dir, light.status, rem, light.waitRound))
        } else {
            emptyList()
        }
    }

    private fun computeNextDeadline(nowElapsedMs: Long, activeLight: NavTrafficLightData?): Long {
        var d = minOf(navigationExpiresAtMs, pendingAutoExitAtMs)
        d = minOf(d, guides.deadline)
        d = contributeSwitchAndExpiryDeadline(lanesSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(maneuverSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(
            lightSlot,
            nowElapsedMs,
            d,
            { it.anchorElapsedMs },
            { it.expiresAtElapsedMs },
            broadcastRevokeWatermarkMs = broadcastLightRevokeWatermarkElapsedMs,
        )
        d = contributeSwitchAndExpiryDeadline(intervalCameraSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(regularCameraSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(safetySlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(tmcSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        d = contributeSwitchAndExpiryDeadline(overviewSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })

        if (curRoadFallback.isNotEmpty() && curRoadExpiresAtMs > nowElapsedMs) {
            d = minOf(d, curRoadExpiresAtMs)
        }
        if (activeLight != null && !activeLight.isExpiredAt(nowElapsedMs)) {
            val hasCountdown = if (activeLight.items.isNotEmpty()) {
                activeLight.items.any { activeLight.itemRemainingSec(it, nowElapsedMs) > 0 }
            } else {
                activeLight.effectiveLightRemainingSec(nowElapsedMs) > 0
            }
            if (hasCountdown) {
                val elapsedMs = (nowElapsedMs - activeLight.anchorElapsedMs).coerceAtLeast(0L)
                val nextSecTick = activeLight.anchorElapsedMs + ((elapsedMs / 1_000L) + 1L) * 1_000L
                if (nextSecTick < activeLight.expiresAtElapsedMs) {
                    d = minOf(d, nextSecTick)
                }
            }
            if (activeLight.expiresAtElapsedMs > nowElapsedMs) {
                d = minOf(d, activeLight.expiresAtElapsedMs)
            }
        }
        roadDeadline = d
        d = contributeSwitchAndExpiryDeadline(locationSlot, nowElapsedMs, d, { it.updatedAtElapsedMs }, { it.expiresAtElapsedMs })
        if (trailBuffer.isNotEmpty() && (locationSlot.aidl != null || locationSlot.broadcast != null)) {
            val oldest = trailBuffer.peekFirst()
            if (oldest != null) {
                val trailExpireAt = oldest.timestampElapsedMs + TRAIL_MAX_AGE_MS
                if (trailExpireAt > nowElapsedMs) {
                    d = minOf(d, trailExpireAt)
                }
            }
        }
        return d
    }

    private fun hasRoadChange(
        prev: ClusterNavSnapshot,
        next: ClusterNavSnapshot,
        prevLightSig: List<LightVisibleItem>,
        nextLightSig: List<LightVisibleItem>,
    ): Boolean {
        if (prev.mode != next.mode) return true
        if (next.mode == NavMode.STANDBY && prev.diagnostics.connectionState != next.diagnostics.connectionState) return true
        if (prev.isSimulation != next.isSimulation) return true
        if (prev.isDemo != next.isDemo) return true
        if (prev.routeEpoch != next.routeEpoch) return true
        if (!sameGuideVisible(prev.guide, next.guide)) return true
        if (!sameLanesVisible(prev.lanes, next.lanes)) return true
        if (!sameManeuverVisible(prev.maneuverVector, next.maneuverVector)) return true
        if (!sameLightVisible(prevLightSig, nextLightSig)) return true
        if (!sameCameraVisible(prev.camera, next.camera)) return true
        if (!sameSafetyVisible(prev.safetyAlert, next.safetyAlert)) return true
        if (!sameTmcVisible(prev.tmc, next.tmc)) return true
        if (!sameOverviewVisible(prev.routeOverview, next.routeOverview)) return true
        return false
    }

    private fun sameGuideVisible(a: NavGuideData?, b: NavGuideData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.curRoadName == b.curRoadName &&
            a.nextRoadName == b.nextRoadName &&
            a.nextNextRoadName == b.nextNextRoadName &&
            a.turnIcon == b.turnIcon &&
            a.newTurnIcon == b.newTurnIcon &&
            a.nextNextTurnIcon == b.nextNextTurnIcon &&
            a.roundAboutNum == b.roundAboutNum &&
            a.roundAllNum == b.roundAllNum &&
            a.roundaboutOutAngle == b.roundaboutOutAngle &&
            a.segRemainDis == b.segRemainDis &&
            a.segRemainTime == b.segRemainTime &&
            a.nextSegRemainDis == b.nextSegRemainDis &&
            a.nextRoadProgressPercent == b.nextRoadProgressPercent &&
            a.routeRemainDis == b.routeRemainDis &&
            a.routeRemainTime == b.routeRemainTime &&
            a.routeAllDis == b.routeAllDis &&
            a.etaText == b.etaText &&
            a.routeRemainTrafficLightNum == b.routeRemainTrafficLightNum &&
            a.exitNameInfo == b.exitNameInfo &&
            a.exitDirectionInfo == b.exitDirectionInfo &&
            a.sapaName == b.sapaName &&
            a.sapaDist == b.sapaDist &&
            a.sapaType == b.sapaType &&
            a.endPoiName == b.endPoiName &&
            a.limitedSpeed == b.limitedSpeed &&
            a.roadType == b.roadType
    }

    private fun sameLanesVisible(a: NavLaneData?, b: NavLaneData?): Boolean {
        val aActive = a != null && a.enabled && a.items.isNotEmpty()
        val bActive = b != null && b.enabled && b.items.isNotEmpty()
        if (!aActive && !bActive) return true
        if (aActive != bActive) return false
        return a!!.items == b!!.items
    }

    private fun sameManeuverVisible(a: NavManeuverVectorData?, b: NavManeuverVectorData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.iconId == b.iconId &&
            a.aroundNum == b.aroundNum &&
            a.contentHash == b.contentHash &&
            a.routeEpoch == b.routeEpoch && a.roads == b.roads
    }

    private fun sameLightVisible(
        prevSig: List<LightVisibleItem>,
        nextSig: List<LightVisibleItem>,
    ): Boolean = prevSig == nextSig

    private fun sameCameraVisible(a: NavCameraAlertData?, b: NavCameraAlertData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.active == b.active &&
            a.cameraType == b.cameraType &&
            a.distanceMeters == b.distanceMeters &&
            a.limitSpeed == b.limitSpeed &&
            a.averageSpeed == b.averageSpeed &&
            a.intervalDistance == b.intervalDistance
    }

    private fun sameSafetyVisible(a: NavSafetyAlertData?, b: NavSafetyAlertData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.active == b.active &&
            a.facilityType == b.facilityType &&
            a.distanceMeters == b.distanceMeters &&
            a.limitSpeed == b.limitSpeed
    }

    private fun sameTmcVisible(a: NavTmcData?, b: NavTmcData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.enabled == b.enabled &&
            a.totalDistance == b.totalDistance &&
            a.remainDistance == b.remainDistance &&
            a.finishDistance == b.finishDistance &&
            a.items == b.items
    }

    private fun sameOverviewVisible(a: NavRouteOverviewData?, b: NavRouteOverviewData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.streetNames == b.streetNames &&
            a.totalDistance == b.totalDistance &&
            a.totalTime == b.totalTime &&
            a.trafficLights == b.trafficLights &&
            a.tolls == b.tolls &&
            a.endPoiName == b.endPoiName &&
            a.routeEpoch == b.routeEpoch
    }

    private fun sameLocationVisible(a: NavLocationData?, b: NavLocationData?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        if (a.valid != b.valid || a.lat != b.lat || a.lon != b.lon ||
            a.bearingDeg != b.bearingDeg || a.speedKmh != b.speedKmh
        ) return false
        if (a.trail.size != b.trail.size) return false
        for (i in a.trail.indices) {
            val p1 = a.trail[i]
            val p2 = b.trail[i]
            if (p1.lat != p2.lat || p1.lon != p2.lon) return false
        }
        return true
    }

    companion object {
        const val AIDL_PREFERENCE_WINDOW_MS = 1_500L
        const val END_BARRIER_MS = 2_500L
        private const val AUTO_EXIT_PAIR_WINDOW_MS = 2_500L
        private const val AUTO_EXIT_CONFIRM_MS = 2_500L

        const val TTL_GUIDE_MS = 12_000L
        const val TTL_LANES_MS = 60_000L
        const val TTL_MANEUVER_MS = 10 * 60_000L
        const val TTL_TRAFFIC_LIGHT_MS = 5_000L
        const val TTL_CAMERA_MS = 6_000L
        const val TTL_SAFETY_MS = 6_000L
        const val TTL_TMC_MS = 20_000L
        const val TTL_ROUTE_OVERVIEW_MS = 30 * 60_000L
        const val TTL_LOCATION_MS = 10_000L
        const val LANE_TURN_PREFETCH_GRACE_MS = 1_000L
        private const val MANEUVER_PREFETCH_GRACE_MS = 1_000L

        const val TRAIL_MAX_POINTS = 96
        const val TRAIL_MAX_AGE_MS = 90_000L
        const val TRAIL_MAX_DISTANCE_M = 1_500.0
        const val TRAIL_REANCHOR_GAP_MS = 5_000L
        const val TRAIL_REANCHOR_JUMP_M = 200.0
        const val TRAIL_MIN_STEP_M = 2.5

        private const val MAX_SEEN_PROTOCOLS = 32
        private const val MAX_ERROR_LEN = 128
        private const val EARTH_RADIUS_M = 6_371_000.0

        internal fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2.0).pow(2.0) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2.0).pow(2.0)
            val c = 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
            return EARTH_RADIUS_M * c
        }
    }
}
