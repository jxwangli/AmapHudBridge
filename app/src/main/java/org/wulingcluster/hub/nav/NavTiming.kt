package org.wulingcluster.hub.nav

/** Aggregate only. No coordinates, names, message bodies or growing event list. */
internal class NavTiming {
    data class Window(
        val waitMs: Long, val overdueMs: Long, val merged: Int,
        val peakQueued: Int = 0, val oldestMs: Long = 0L,
    )
    private var queued = 0
    private var peak = 0
    private var oldest: Long? = null

    @Synchronized fun queue(size: Int, firstAt: Long?) {
        queued = size
        peak = maxOf(peak, size)
        oldest = firstAt
    }

    private var wait = 0L
    private var late = 0L
    private var merged = 0

    @Synchronized fun received(at: Long, now: Long) { wait = maxOf(wait, now - at) }
    @Synchronized fun deadline(now: Long, due: Long) {
        if (due != Long.MAX_VALUE) late = maxOf(late, now - due)
    }
    @Synchronized fun coalesced() { merged++ }
    @Synchronized fun sample(now: Long = 0L): Window {
        val oldestMs = oldest?.let { (now - it).coerceAtLeast(0L) } ?: 0L
        val data = Window(wait, late, merged, peak, oldestMs)
        peak = queued
        wait = 0
        late = 0
        merged = 0
        return data
    }
}
