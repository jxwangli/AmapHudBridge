package com.amaphud.bridge.core

import java.util.concurrent.CopyOnWriteArrayList

/** 前台服务 → Activity 的进程内事件总线（仅传递导航帧与中文状态文本）。 */
object BridgeBus {
    private val listeners = CopyOnWriteArrayList<(HudFrame, String) -> Unit>()

    fun subscribe(listener: (HudFrame, String) -> Unit) {
        listeners.add(listener)
    }

    fun unsubscribe(listener: (HudFrame, String) -> Unit) {
        listeners.remove(listener)
    }

    fun emit(frame: HudFrame, status: String) {
        for (l in listeners) runCatching { l(frame, status) }
    }
}
