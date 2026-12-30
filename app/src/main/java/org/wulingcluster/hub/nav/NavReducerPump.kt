package org.wulingcluster.hub.nav

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavChannelSource
import java.util.ArrayDeque

/** One per bridge start. Only the inbox is shared with Binder/broadcast producers. */
internal class NavReducerPump(
    private val timings: NavTiming,
    private val clock: () -> Long,
    private val post: (Runnable) -> Unit,
    private val schedule: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val publish: (ClusterNavSnapshot, Boolean) -> Unit,
) {
    private val reducer = AmapNavStateReducer()
    private data class Job(val at: Long, val run: (Long) -> Unit)
    private val inbox = ArrayDeque<Job>()
    private var draining = false
    private var closed = false
    private var scheduledAt = Long.MAX_VALUE
    private var pendingLocation: NavChannelSource? = null
    private var lastLocationAt = 0L
    private var notify = false
    private val drain = Runnable { drainBatch() }
    private val tick = Runnable {
        scheduledAt = Long.MAX_VALUE
        emit()
        armDeadline()
    }

    fun event(parse: () -> ParsedNavEvent?) = enqueue { at ->
        val event = try {
            parse()
        } catch (_: Exception) {
            // One malformed input must not take down the reducer thread or stall the inbox.
            null
        } ?: return@enqueue
        val source = (event as? ParsedNavEvent.LocationUpdate)?.source
        val due = at >= reducer.nextDeadlineElapsedMs()
        if (pendingLocation != null && (source != pendingLocation || due)) emit(at)
        if (event is ParsedNavEvent.LocationUpdate && !due && at < reducer.nextDeadlineElapsedMs()) {
            if (pendingLocation != null) timings.coalesced()
            reducer.accumulateLocation(event, at)
            pendingLocation = source
            lastLocationAt = at
        } else {
            // A position packet on a deadline can also expire a traffic light or route.
            reducer.applyEvent(event, at)
            notify = notify || reducer.lastEventChangedVisible
            emit()
        }
    }

    fun connection(update: (AmapNavStateReducer) -> Boolean) = enqueue { at ->
        if (pendingLocation != null) emit(at)
        notify = update(reducer) || notify
        emit()
    }

    fun close() {
        synchronized(inbox) {
            closed = true
            inbox.clear()
            timings.queue(0, null)
        }
    }

    private fun enqueue(block: (Long) -> Unit) {
        synchronized(inbox) {
            if (closed) return
            inbox.addLast(Job(clock(), block))
            timings.queue(inbox.size, inbox.peekFirst()?.at)
            if (draining) return
            draining = true
        }
        post(drain)
    }

    private fun drainBatch() {
        val end = clock() + 4L
        for (i in 0 until 8) {
            val job = synchronized(inbox) {
                // A closed pump must not overwrite the next session's queue counters.
                val next = inbox.pollFirst()
                if (next != null) timings.queue(inbox.size, inbox.peekFirst()?.at)
                next
            } ?: break
            timings.received(job.at, clock())
            job.run(job.at)
            if (clock() >= end) break
        }
        if (pendingLocation != null) emit()
        val more = synchronized(inbox) {
            draining = inbox.isNotEmpty()
            draining
        }
        if (more) post(drain)
        armDeadline()
    }

    private fun emit(before: Long = Long.MAX_VALUE) {
        if (pendingLocation != null) {
            notify = (reducer.onTick(lastLocationAt) != null) || notify
            pendingLocation = null
        }
        val now = clock()
        val due = reducer.nextDeadlineElapsedMs()
        if (due <= now) {
            // A queued guide can renew the route. Do not advance past it or show expired data.
            val limit = minOf(now, before, synchronized(inbox) { inbox.peekFirst()?.at ?: now })
            if (due > limit) return
            timings.deadline(now, due)
            notify = (reducer.onTick(limit) != null) || notify
            if (reducer.nextDeadlineElapsedMs() <= now) return
        }
        publish(reducer.currentSnapshot(), notify)
        notify = false
    }

    private fun armDeadline() {
        if (synchronized(inbox) { closed }) return
        val due = reducer.nextDeadlineElapsedMs()
        if (due == scheduledAt) return
        if (scheduledAt != Long.MAX_VALUE) cancel(tick)
        scheduledAt = due
        if (due != Long.MAX_VALUE) schedule(tick, (due - clock()).coerceAtLeast(0L))
    }
}
