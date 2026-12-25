/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Independent of the codec Looper. Read counters once a second, never log the frame payload. */
internal class MirrorHealth(private val depth: AtomicInteger, private val bytes: AtomicInteger) : Runnable {
    private val received = AtomicInteger()
    private val dropped = AtomicInteger()
    private val traffic = AtomicLong()
    @Volatile private var session = 0L
    @Volatile private var stage = "idle"
    @Volatile private var stageAt = 0L
    @Volatile private var rxAt = 0L
    @Volatile private var lastPts = 0L
    @Volatile private var rxGaps = 0
    @Volatile private var ptsGaps = 0
    @Volatile private var rxBursts = 0
    @Volatile private var outputGaps = 0
    @Volatile private var outputBursts = 0
    @Volatile private var pictures = 0
    @Volatile private var skipped = 0
    @Volatile private var sentAt = 0L
    @Volatile private var outAt = 0L
    @Volatile private var submitted = 0
    @Volatile private var rendered = 0
    @Volatile private var busy = 0
    @Volatile private var surface = false
    @Volatile private var codec = false
    @Volatile private var start = 0L
    private var reportAt = 0L
    private var lastCause = ""
    private var lastDump = 0L
    private var lastReceived = 0
    private var lastRendered = 0
    private var noOutputSince = 0L
    private var lastQuietDump = 0L
    private var tracked = 0L

    fun begin(id: Long) {
        start = SystemClock.uptimeMillis()
        rxAt = 0; sentAt = 0; outAt = 0
        submitted = 0; rendered = 0; busy = 0
        lastPts = 0; rxGaps = 0; ptsGaps = 0; rxBursts = 0
        outputGaps = 0; outputBursts = 0; pictures = 0; skipped = 0
        received.set(0); dropped.set(0); traffic.set(0)
        session = id
        step("await-keyframe")
        ReceiverLog.observe(this)
        ReceiverLog.event("mirror.begin id=$id")
    }
    fun end() {
        if (session != 0L) ReceiverLog.event("mirror.end " + summary(SystemClock.uptimeMillis()))
        session = 0L
        ReceiverLog.forget(this)
    }
    fun step(value: String) { stageAt = SystemClock.uptimeMillis(); stage = value }
    fun surface(ready: Boolean) { surface = ready; ReceiverLog.event("mirror.surface ready=$ready") }
    fun codec(ready: Boolean) { codec = ready }
    fun incoming(size: Int, pts: Long): Long {
        val now = SystemClock.uptimeMillis()
        if (rxAt != 0L) {
            if (now - rxAt >= 65) rxGaps++
            if (now - rxAt < 8) rxBursts++
        }
        if (lastPts > 0 && pts > lastPts && pts - lastPts >= 65_000_000L) ptsGaps++
        lastPts = pts
        rxAt = now
        received.incrementAndGet()
        traffic.addAndGet(size.toLong())
        return now
    }
    fun picture(render: Boolean) {
        pictures++
        if (!render) skipped++
    }
    fun drop() { dropped.incrementAndGet() }
    fun starved() { busy++; drop() }
    fun input() { submitted++; sentAt = SystemClock.uptimeMillis() }
    fun output() {
        rendered++
        val now = SystemClock.uptimeMillis()
        if (outAt != 0L) {
            if (now - outAt >= 65) outputGaps++
            if (now - outAt < 8) outputBursts++
        }
        outAt = now
        if (rendered == 1) ReceiverLog.event("mirror.first-output id=$session afterMs=${outAt - start}")
    }
    private fun age(now: Long, at: Long) = if (at == 0L) -1 else (now - at).coerceAtLeast(0)
    private fun summary(now: Long) =
        "id=$session stage=$stage stageMs=${age(now, stageAt)} surface=$surface codec=$codec " +
        "rx=${received.get()} bytes=${traffic.get()} submitted=$submitted surfaceFrames=$rendered " +
        "hwPictures=$pictures hwSkipped=$skipped rxGaps=$rxGaps ptsGaps=$ptsGaps outGaps=$outputGaps " +
        "rxBursts=$rxBursts outBursts=$outputBursts " +
        "dropped=${dropped.get()} inputTimeouts=$busy pending=${depth.get()} pendingBytes=${bytes.get()} " +
        "lastRxMs=${age(now, rxAt)} lastSubmitMs=${age(now, sentAt)} lastOutputMs=${age(now, outAt)}"

    override fun run() {
        val now = SystemClock.uptimeMillis()
        val id = session
        if (id == 0L) return
        if (tracked != start) {
            tracked = start
            lastCause = ""
            noOutputSince = 0; reportAt = 0; lastDump = 0; lastQuietDump = 0
            lastReceived = 0; lastRendered = 0
        }
        val count = received.get()
        val out = rendered
        val continuous = surface && count > lastReceived && out == lastRendered
        if (!continuous) noOutputSince = 0
        else if (noOutputSince == 0L) noOutputSince = now
        val stalled = noOutputSince != 0L && now - noOutputSince >= 2500
        val cause = when {
            stage.startsWith("codec.") && age(now, stageAt) >= 3000 -> "codec-call-blocked"
            stalled && !codec -> "waiting-keyframe"
            stalled -> "input-without-output"
            !surface && now - start > 3000 -> "no-surface"
            now - maxOf(rxAt, start) > 4000 -> "source-quiet"
            else -> "active"
        }
        if (cause != lastCause || now - reportAt >= (if (cause == "source-quiet") 30000 else 5000) ||
            (now - start < 5000 && now > reportAt)) {
            ReceiverLog.event("mirror.sample state=$cause " + summary(now))
            reportAt = now
        }
        if ((cause == "codec-call-blocked" || stalled) && (lastDump == 0L || now - lastDump >= 15000)) {
            lastDump = now
            ReceiverLog.snapshot("mirror.stall reason=$cause " + summary(now))
        }
        if (cause == "source-quiet" && cause != lastCause && count > 0 &&
            (lastQuietDump == 0L || now - lastQuietDump >= 60000)) {
            // A static desktop can also stop sending frames. This is evidence, not an ANR.
            lastQuietDump = now
            ReceiverLog.snapshot("mirror.quiet " + summary(now))
        }
        lastCause = cause
        lastReceived = count
        lastRendered = out
    }
}
