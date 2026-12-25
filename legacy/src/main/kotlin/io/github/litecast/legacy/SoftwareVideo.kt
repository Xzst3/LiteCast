/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.view.Surface

/** All calls are confined to the AVC thread, after the AirPlay library was loaded. */
internal object SoftwareVideo {
    external fun open(surface: Surface): Long
    external fun feed(ptr: Long, data: ByteArray, ptsUs: Long, display: Boolean, behind: Boolean): Int
    external fun close(ptr: Long)
}
