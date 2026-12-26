/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.os.SystemClock
import android.view.Choreographer

/**
 * Schedule on the codec Looper, never the UI thread. The callback is just a hint
 * to poll OMX. No output index survives a callback or waits for the next pulse.
 */
internal class AvcDisplayPulse(private val poll: () -> Unit) : Choreographer.FrameCallback {
    private var clock: Choreographer? = null
    private var posted = false
    private var lastTick = 0L
    private var activeUntil = 0L
    private var ticks = 0
    private var missed = 0

    fun start() {
        ticks = 0
        missed = 0
        lastTick = 0
        clock = try {
            Choreographer.getInstance()
        } catch (e: RuntimeException) {
            ReceiverLog.event("codec.vsync-unavailable error=${e.javaClass.simpleName}")
            null
        } catch (e: LinkageError) {
            ReceiverLog.event("codec.vsync-unavailable error=${e.javaClass.simpleName}")
            null
        }
    }

    fun onInput() {
        if (clock == null) return
        val now = SystemClock.uptimeMillis()
        if (now > activeUntil) lastTick = 0
        activeUntil = now + 120
        request()
    }

    fun recent(now: Long) = clock != null && lastTick != 0L && now - lastTick <= 22L

    private fun request() {
        val source = clock ?: return
        if (posted) return
        try {
            source.postFrameCallback(this)
            posted = true
        } catch (e: RuntimeException) {
            clock = null
            ReceiverLog.event("codec.vsync-disabled error=${e.javaClass.simpleName}")
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        posted = false
        if (clock == null) return
        val now = SystemClock.uptimeMillis()
        if (lastTick != 0L && now - lastTick > 25L) missed++
        lastTick = now
        ticks++
        poll()
        if (now < activeUntil) request()
    }

    fun summary() = "vsyncTicks=$ticks vsyncLong=$missed"

    fun stop() {
        val source = clock
        clock = null
        if (posted) runCatching { source?.removeFrameCallback(this) }
        posted = false
        lastTick = 0
        activeUntil = 0
        ticks = 0
        missed = 0
    }
}
