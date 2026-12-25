/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import io.github.jqssun.airplay.renderer.MirrorFrameGate.Frame

/**
 * One continuous AVC group of pictures. Each JNI callback supplies a fresh immutable
 * byte array. Keep references only in RAM and invalidate the chain on loss or resize.
 */
internal class AvcHistory(private val budget: Int) {
    private val frames = ArrayList<Frame>()
    private var bytes = 0
    private var parameters: ByteArray? = null
    val ready get() = frames.isNotEmpty()
    val size get() = frames.size

    fun clear() { parameters = null; gap() }
    fun gap() { frames.clear(); bytes = 0 }
    fun take(): List<Frame> = frames.toList().also { clear() }

    /** Return true for IDR. Reattach cached parameters for a bare IDR on the rescue path. */
    fun keep(data: ByteArray, ptsNs: Long): Boolean {
        val headers = AvcHeaders.read(data)
        if (headers != null) {
            parameters = data.copyOfRange(0, headers.skip)
            gap()
        }
        val idr = isIdr(data)
        if (idr) gap()
        if (!idr && frames.isEmpty()) return false
        val config = parameters ?: return idr
        val prefix = if (idr && headers == null) config.size else 0
        if (bytes + data.size + prefix > budget || frames.size >= 240) {
            gap()
            return idr
        }
        val packet = if (prefix > 0) config + data else data
        frames.add(Frame(packet, ptsNs, false))
        bytes += packet.size
        return idr
    }

    companion object {
        /** Annex B. Stop at the first video slice instead of scanning the whole payload. */
        fun isIdr(b: ByteArray): Boolean {
            var i = 0
            while (i + 3 < b.size) {
                if (b[i].toInt() == 0 && b[i+1].toInt() == 0 && b[i+2].toInt() == 1) {
                    when (b[i+3].toInt() and 31) {
                        5 -> return true
                        in 1..4 -> return false
                    }
                    i += 4
                } else i++
            }
            return false
        }
    }
}
