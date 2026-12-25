/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.media.MediaFormat
import java.nio.ByteBuffer

/** UxPlay normally prepends Annex B SPS and PPS to the first IDR. Supply them to old
 * OMX decoders during configure instead of relying on in-band parameter discovery. */
internal class AvcHeaders(private val sps: ByteArray, private val pps: ByteArray, val skip: Int) {
    fun applyTo(format: MediaFormat) {
        format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
        format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
    }
    companion object {
        // Only split an unambiguous SPS+PPS prefix. Leave all other packets untouched.
        fun read(b: ByteArray): AvcHeaders? {
            fun prefix(i: Int) = i + 4 < b.size && b[i].toInt() == 0 && b[i+1].toInt() == 0 &&
                b[i+2].toInt() == 0 && b[i+3].toInt() == 1
            if (!prefix(0) || (b[4].toInt() and 31) != 7) return null
            val limit = minOf(b.size, 65536)
            var mid = 5
            while (mid < limit && !prefix(mid)) mid++
            if (mid >= limit || (b[mid+4].toInt() and 31) != 8) return null
            var end = mid + 5
            while (end < limit && !prefix(end)) end++
            if (end > limit || end == limit && limit < b.size) return null
            return AvcHeaders(b.copyOfRange(0, mid), b.copyOfRange(mid, end), end)
        }
    }
}
