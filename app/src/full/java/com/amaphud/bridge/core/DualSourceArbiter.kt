package com.amaphud.bridge.core

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavMode

/**
 * 双高德来源仲裁（纯 Kotlin，无 Android 依赖）：
 * - 主源（高德1）导航中（mode == NAVIGATING）→ 整帧输出主源；
 * - 主源未导航 → 整帧切换到兜底源（高德2），导航与巡航数据全部来自兜底；
 * - 整帧切换而非字段级混流，避免两源数据在快照内部互相覆盖；
 * - 主源恢复导航立即夺回；单源（巡航来源未配置或与导航来源相同）保持原单客户端行为。
 */
class DualSourceArbiter {

    data class Decision(
        /** 是否需要发布新帧；false 表示保持上一帧（内容去重链路也不会被扰动）。 */
        val publish: Boolean,
        val snapshot: ClusterNavSnapshot?,
        /** 源切换提示，null = 本次无切换。 */
        val switchMessage: String? = null,
    )

    /** 当前发布源：true = 主源，false = 兜底源。 */
    var usingPrimary: Boolean = true
        private set

    private var lastFallback: ClusterNavSnapshot? = null

    /** 复位到初始态（发布源 = 主源，清空兜底缓存）；服务每次重启时调用。 */
    fun reset() {
        usingPrimary = true
        lastFallback = null
    }

    fun onPrimary(
        snapshot: ClusterNavSnapshot,
        fallbackEnabled: Boolean,
        primaryLabel: String,
        fallbackLabel: String,
    ): Decision {
        if (!fallbackEnabled) {
            usingPrimary = true
            return Decision(publish = true, snapshot = snapshot)
        }
        if (snapshot.mode == NavMode.NAVIGATING) {
            if (usingPrimary) return Decision(publish = true, snapshot = snapshot)
            usingPrimary = true
            return Decision(
                publish = true,
                snapshot = snapshot,
                switchMessage = "主源恢复导航，切回 $primaryLabel",
            )
        }
        // 主源未导航（含启动首帧待机）：切兜底。兜底尚无数据时先发布主源帧，保持画面连续不黑屏。
        if (usingPrimary) {
            usingPrimary = false
            val message = "主源 $primaryLabel 未导航，兜底来源 $fallbackLabel 接管导航与巡航"
            val fb = lastFallback
            return if (fb != null) {
                Decision(publish = true, snapshot = fb, switchMessage = message)
            } else {
                Decision(publish = true, snapshot = snapshot, switchMessage = message)
            }
        }
        // 已在兜底源：主源的非导航更新不发布，避免覆盖兜底画面。
        return Decision(publish = false, snapshot = null)
    }

    /** 兜底快照：始终缓存供切源时使用；仅当当前发布源为兜底时对外发布。 */
    fun onFallback(snapshot: ClusterNavSnapshot): Decision {
        lastFallback = snapshot
        return if (!usingPrimary) {
            Decision(publish = true, snapshot = snapshot)
        } else {
            Decision(publish = false, snapshot = null)
        }
    }
}
