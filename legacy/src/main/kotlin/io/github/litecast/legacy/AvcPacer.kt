/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.os.Handler
import android.os.SystemClock
import java.util.ArrayDeque

/**
 * Smooth short TCP bursts before OMX. The decoder Looper owns this queue. Entries still
 * count towards MirrorDecoder's frame and byte limits, and no codec buffers are held here.
 * Only deltas of the AirPlay clock are meaningful on Android's uptime clock.
 */
internal class AvcPacer(
    private val handler: Handler,
    private val deliver: (ByteArray, Long) -> Unit,
    private val done: (Int) -> Unit,
    private val gap: () -> Unit
) : Runnable {
    private class Packet(val data: ByteArray, val pts: Long, val due: Long, var gapAfter: Boolean = false)
    private val queue = ArrayDeque<Packet>()
    private var anchorNs = 0L
    private var anchorMs = 0L
    private var lastNs = 0L
    var delayed = 0
        private set
    var resyncs = 0
        private set
    val depth get() = queue.size

    // Never wait on a timestamp jump, a bad clock, or an overloaded decoder.
    private fun deadline(pts: Long, arrived: Long, enabled: Boolean): Long {
        if (!enabled || pts <= 0L || pts <= lastNs || (lastNs != 0L && pts - lastNs > 250_000_000L)) {
            if (lastNs != 0L) resyncs++
            lastNs = 0L
            return arrived
        }
        if (lastNs == 0L) {
            anchorNs = pts
            anchorMs = arrived + 36
        }
        lastNs = pts
        val due = anchorMs + (pts - anchorNs) / 1_000_000L
        if (due < arrived - 80 || due > arrived + 120) {
            lastNs = 0L
            resyncs++
            return arrived
        }
        // Keep a small reserve after a late packet without moving the whole stream
        // back on every jitter spike. Rebase gradually to accommodate clock drift.
        if (due < arrived + 12) anchorMs++
        if (due > arrived + 56) anchorMs--
        return due.coerceIn(arrived, arrived + 64)
    }

    /** True transfers ownership to the queue. Even unpaced frames must stay in order. */
    fun defer(data: ByteArray, pts: Long, arrived: Long, enabled: Boolean): Boolean {
        val due = deadline(pts, arrived, enabled)
        val now = SystemClock.uptimeMillis()
        if (queue.isEmpty() && due <= now) return false
        if (queue.isEmpty() && !handler.postAtTime(this, due)) return false
        queue.addLast(Packet(data, pts, due))
        if (due > now) delayed++
        return true
    }

    fun lostPacket() {
        val tail = queue.peekLast()
        if (tail == null) gap() else tail.gapAfter = true
    }

    override fun run() {
        while (queue.isNotEmpty()) {
            val due = queue.first.due
            if (due > SystemClock.uptimeMillis() && handler.postAtTime(this, due)) return
            val packet = queue.removeFirst()
            try {
                deliver(packet.data, packet.pts)
                if (packet.gapAfter) gap()
            } finally {
                done(packet.data.size)
            }
        }
    }

    fun clear() {
        handler.removeCallbacks(this)
        while (queue.isNotEmpty()) done(queue.removeFirst().data.size)
        lastNs = 0L
        delayed = 0
        resyncs = 0
    }
}
