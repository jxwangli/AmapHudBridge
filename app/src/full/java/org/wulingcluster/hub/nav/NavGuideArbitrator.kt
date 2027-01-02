package org.wulingcluster.hub.nav

import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavTurnStatus

/** 30407 和 10001 按实际选中的引导切换路口，包括没有新报文的定时切主。 */
internal class NavGuideArbitrator {
    private class Frame(
        val guide: NavGuideData,
        val distance: Int?,
        val status: NavTurnStatus,
        val turnUntil: Long = guide.updatedAtElapsedMs + AmapNavStateReducer.AIDL_PREFERENCE_WINDOW_MS + 1L,
    ) {
        fun sameRoads(other: NavGuideData): Boolean =
            guide.nextRoadName.isNotEmpty() && guide.nextRoadName == other.nextRoadName &&
                (guide.curRoadName.isEmpty() || other.curRoadName.isEmpty() || guide.curRoadName == other.curRoadName)

        fun distanceReset(next: Frame): Boolean =
            distance != null && next.distance != null && next.distance > distance

        fun matchesOtherChannel(other: Frame): Boolean {
            if (!sameRoads(other.guide)) return false
            val older = if (guide.updatedAtElapsedMs < other.guide.updatedAtElapsedMs) this else other
            val newer = if (older === this) other else this
            return !older.distanceReset(newer)
        }

        fun withTurnFrom(donor: Frame, origin: NavTurnStatus) = Frame(
            guide.copy(
                turnIcon = donor.guide.turnIcon,
                newTurnIcon = donor.guide.newTurnIcon,
                roundAboutNum = donor.guide.roundAboutNum,
            ),
            distance ?: donor.distance, origin, donor.turnUntil,
        )
    }

    private var aidl: Frame? = null
    private var broadcast: Frame? = null
    private var selected: Frame? = null
    private var previousJunction: Frame? = null
    private var dirty = false

    val current: NavGuideData? get() = selected?.guide
    val status: NavTurnStatus get() = selected?.status ?: NavTurnStatus.MISSING
    var deadline: Long = Long.MAX_VALUE
        private set

    fun clear() {
        aidl = null
        broadcast = null
        selected = null
        previousJunction = null
        dirty = false
        deadline = Long.MAX_VALUE
    }

    /** AIDL 刚切换路口时，迟到的同路线旧广播不得在优先窗结束后切回去。 */
    fun isPreviousJunction(guide: NavGuideData): Boolean {
        val previous = previousJunction ?: return false
        return selected?.guide?.source == NavChannelSource.AIDL &&
            previous.guide.nextRoadName != current?.nextRoadName && previous.sameRoads(guide)
    }

    fun put(event: ParsedNavEvent.GuideUpdate, guide: NavGuideData) {
        val previous = selected?.takeIf {
            it.guide.source == guide.source && guide.updatedAtElapsedMs < it.turnUntil
        }
        // 缺下条路名时，只有同通道的本段距离仍在递减才能短暂保留路名。显式空串必须清除。
        val data = if (!event.hasNextRoad && previous?.distance != null &&
            event.hasSegmentDistance && guide.segRemainDis in 1..previous.distance &&
            (guide.curRoadName.isEmpty() || guide.curRoadName == previous.guide.curRoadName)
        ) guide.copy(nextRoadName = previous.guide.nextRoadName) else guide
        val state = when {
            data.newTurnIcon > 0 || data.turnIcon > 0 || data.roundAboutNum > 0 -> NavTurnStatus.DIRECT
            event.hasTurnFields || (event.hasRoundabout && (previous?.guide?.roundAboutNum ?: 0) > 0) ->
                NavTurnStatus.CLEARED
            else -> NavTurnStatus.MISSING
        }
        var frame = Frame(data, data.segRemainDis.takeIf { event.hasSegmentDistance }, state)
        // 仅补整组缺失的图标，沿用原始指令的截止时间，距离心跳不能给旧方向续期。
        if (state == NavTurnStatus.MISSING && previous != null &&
            (previous.status == NavTurnStatus.DIRECT || previous.status == NavTurnStatus.RETAINED) &&
            previous.sameRoads(data) && !previous.distanceReset(frame)
        ) frame = frame.withTurnFrom(previous, NavTurnStatus.RETAINED)
        if (guide.source == NavChannelSource.BROADCAST) {
            broadcast = frame
        } else {
            aidl = frame
            // AIDL 已明确给出或清除指令，不能再从早先的广播恢复它。
            if (state != NavTurnStatus.MISSING) broadcast = null
        }
        dirty = true
    }

    /** 返回是否切换了路口。正常位置、倒计时更新不复制引导。 */
    fun select(now: Long): Boolean {
        if (!dirty && now < deadline) return false
        dirty = false
        if (now >= (aidl?.guide?.expiresAtElapsedMs ?: Long.MAX_VALUE)) aidl = null
        if (now >= (broadcast?.guide?.expiresAtElapsedMs ?: Long.MAX_VALUE)) broadcast = null
        val a = aidl
        val b = broadcast
        deadline = minOf(a?.guide?.expiresAtElapsedMs ?: Long.MAX_VALUE, b?.guide?.expiresAtElapsedMs ?: Long.MAX_VALUE)
        val switchAt = a?.let { it.guide.updatedAtElapsedMs + AmapNavStateReducer.AIDL_PREFERENCE_WINDOW_MS + 1L }
            ?: Long.MAX_VALUE
        val raw = when {
            a == null -> b
            b == null || b.guide.updatedAtElapsedMs <= a.guide.updatedAtElapsedMs -> a
            now < switchAt -> {
                deadline = minOf(deadline, switchAt)
                a
            }
            else -> b
        }
        val prev = selected
        val other = if (raw === a) b else a
        val expired = raw?.status == NavTurnStatus.RETAINED && now >= raw.turnUntil
        val next = when {
            raw == null -> null
            (raw.status == NavTurnStatus.MISSING || expired) && other?.status == NavTurnStatus.DIRECT &&
                now < other.turnUntil && raw.matchesOtherChannel(other) ->
                raw.withTurnFrom(other, NavTurnStatus.OTHER_CHANNEL)
            expired -> Frame(
                raw.guide.copy(turnIcon = 0, newTurnIcon = 0, roundAboutNum = 0),
                raw.distance, NavTurnStatus.EXPIRED,
            )
            else -> raw
        }
        selected = next
        if (next == null) return false
        if (next.status == NavTurnStatus.RETAINED || next.status == NavTurnStatus.OTHER_CHANNEL) {
            deadline = minOf(deadline, next.turnUntil)
        }
        if (prev == null) return false
        val old = prev.guide
        val new = next.guide
        if (old.nextRoadName != new.nextRoadName) previousJunction = prev
        return old.nextRoadName != new.nextRoadName ||
            (old.curRoadName.isNotEmpty() && new.curRoadName.isNotEmpty() && old.curRoadName != new.curRoadName) ||
            prev.distanceReset(next) ||
            (old.newTurnIcon.takeIf { it > 0 } ?: old.turnIcon) != (new.newTurnIcon.takeIf { it > 0 } ?: new.turnIcon) ||
            (old.turnIcon > 0 && new.turnIcon > 0 && old.turnIcon != new.turnIcon) ||
            old.roundAboutNum != new.roundAboutNum
    }
}
