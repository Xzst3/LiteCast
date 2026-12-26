/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.os.Handler
import android.os.SystemClock
import java.util.ArrayDeque

/**
 * Pace compressed frames on the decoder Looper, before acquiring any OMX buffers.
 * The existing pending byte/packet limits include this queue. Only timestamp deltas
 * are transferred from AirPlay's clock to Handler's uptime clock.
 */
internal class AvcPacer(
    private val handler: Handler,
    private val fps: Int,
    private val deliver: (ByteArray, Long) -> Unit,
    private val done: (Int) -> Unit,
    private val gap: () -> Unit
) : Runnable {
    private class Packet(val data: ByteArray, val pts: Long, val due: Long, var gapAfter: Boolean = false)
    private val queue = ArrayDeque<Packet>()
    val depth get() = queue.size

    private var lastPts = 0L

    // mediaNs follows sender time. plannedNs is the separate, bounded submission
    // clock. Never feed a single packet's delay limit back into the sender clock.
    private var mediaNs = 0L
    private var plannedNs = 0L
    private var lastArrival = 0L
    private var lastSent = 0L
    private var intervalNs = 1_000_000_000L / fps
    private var spread = 0
    private var peakRxGap = 0L
    private var reserveMs = BASE_MS
    private var decayAt = 0L
    private var delayed = 0
    private var late = 0
    private var jumps = 0
    private var badPts = 0
    private var bypasses = 0
    private var clipped = 0
    private var peakDelay = 0L
    private var maxWakeLate = 0L

    /**
     * One long PTS interval often occurs in the middle of a burst, on a
     * different packet than the long receive interval. Follow the average
     * cadence and slew toward the media clock instead of reproducing both gaps.
     */
    private fun deadline(pts: Long, arrived: Long, enabled: Boolean, busy: Boolean): Long {
        val nowNs = arrived * MS
        val elapsed = arrived - lastArrival
        val delta = if (pts > 0L && lastPts > 0L) pts - lastPts else 0L
        val first = lastArrival == 0L
        if (!first) peakRxGap = maxOf(peakRxGap, elapsed)
        lastArrival = arrived
        lastPts = pts

        // Real pauses, seeks or heavy ingress backpressure should resume immediately.
        if (!enabled || first || elapsed > 650L || delta > 800 * MS || delta < -250 * MS) {
            if (!enabled) bypasses++ else if (!first) jumps++
            mediaNs = nowNs
            plannedNs = nowNs
            intervalNs = 1_000_000_000L / fps
            reserveMs = BASE_MS
            decayAt = 0
            return arrived
        }
        if (delta <= 0L) badPts++
        val step = if (delta > 0L) delta else intervalNs
        mediaNs += step
        val skew = nowNs - mediaNs
        if (skew !in -750 * MS..750 * MS) {
            // Re-anchor an unreliable sender without emptying the compressed queue.
            mediaNs = nowNs
            jumps++
        } else {
            mediaNs += skew.coerceIn(-MS, MS)
        }

        // A gap in a video burst contributes to the following frames' average
        // interval. Isolated missing/duplicate timestamps use the previous rate.
        val irregular = elapsed >= 65 || step >= 65 * MS
        if (irregular && !busy) {
            reserveMs = minOf(MAX_RESERVE_MS, reserveMs + 24)
            decayAt = arrived + 1600
        } else if (reserveMs > BASE_MS && arrived >= decayAt) {
            reserveMs -= minOf(4L, reserveMs - BASE_MS)
            decayAt = arrived + 120
        }
        val observation = step.coerceIn(8 * MS, 300 * MS)
        intervalNs += (observation - intervalNs) / 20
        intervalNs = intervalNs.coerceIn(16 * MS, 50 * MS)

        val target = if (busy) BASE_MS else reserveMs
        val projected = plannedNs + intervalNs
        val correction = (mediaNs + target * MS - projected) / 16
        val limit = intervalNs / 6
        var next = projected + correction.coerceIn(-limit, limit)
        if (busy) next = minOf(next, projected - intervalNs / 10)
        if (next < nowNs) {
            late++
            next = nowNs
        }
        if (next > nowNs + MAX_WAIT_MS * MS) {
            clipped++
            next = nowNs + MAX_WAIT_MS * MS
        }
        plannedNs = next
        return (next + MS / 2) / MS
    }

    /** True transfers ownership to the queue. Bypassed packets cannot overtake it. */
    fun defer(data: ByteArray, pts: Long, arrived: Long, enabled: Boolean, busy: Boolean): Boolean {
        val due = maxOf(deadline(pts, arrived, enabled, busy), queue.peekLast()?.due ?: 0L)
        val now = SystemClock.uptimeMillis()
        if (queue.isEmpty() && due <= now && (!enabled || now - lastSent >= 10 || now - due >= 100)) {
            lastSent = now
            return false
        }
        if (queue.isEmpty() && !handler.postAtTime(this, due)) return false
        queue.addLast(Packet(data, pts, due))
        if (due > now) {
            delayed++
            peakDelay = maxOf(peakDelay, due - arrived)
        }
        return true
    }

    fun lostPacket() {
        val tail = queue.peekLast()
        if (tail == null) gap() else tail.gapAfter = true
    }

    override fun run() {
        while (queue.isNotEmpty()) {
            val due = queue.first.due
            val now = SystemClock.uptimeMillis()
            // After an OMX stall do not feed all overdue packets in one Looper
            // turn. Bound recovery time so large backlogs can still drain.
            val earliest = if (depth < 16 && now - due < 100) lastSent + 10 else due
            val wake = maxOf(due, earliest)
            if (wake > now && handler.postAtTime(this, wake)) {
                if (wake > due) spread++
                return
            }
            maxWakeLate = maxOf(maxWakeLate, now - due)
            lastSent = now
            val packet = queue.removeFirst()
            try {
                deliver(packet.data, packet.pts)
                if (packet.gapAfter) gap()
            } finally {
                done(packet.data.size)
            }
        }
    }

    fun summary() = "paced=$delayed reserveMs=$reserveMs maxDelayMs=$peakDelay wakeLateMs=$maxWakeLate " +
        "late=$late ptsJump=$jumps ptsInvalid=$badPts bypass=$bypasses capped=$clipped waiting=$depth " +
        "intervalUs=${intervalNs / 1000} spread=$spread peakRxGapMs=$peakRxGap"

    fun clear() {
        handler.removeCallbacks(this)
        while (queue.isNotEmpty()) done(queue.removeFirst().data.size)
        lastPts = 0
        mediaNs = 0
        plannedNs = 0
        lastArrival = 0
        lastSent = 0
        spread = 0
        peakRxGap = 0
        intervalNs = 1_000_000_000L / fps
        reserveMs = BASE_MS
        decayAt = 0
        delayed = 0
        late = 0
        jumps = 0
        badPts = 0
        bypasses = 0
        clipped = 0
        peakDelay = 0
        maxWakeLate = 0
    }

    private companion object {
        const val MS = 1_000_000L
        const val BASE_MS = 42L
        const val MAX_RESERVE_MS = 120L
        const val MAX_WAIT_MS = 216L
    }
}
