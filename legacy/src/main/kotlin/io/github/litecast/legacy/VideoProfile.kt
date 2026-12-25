/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.content.SharedPreferences

/** The requested AirPlay format and adaptive playback viewport, never a claim about decoded frames. */
internal data class VideoProfile(val height: Int, val fps: Int) {
    val width get() = height * 16 / 9
    val label get() = "${height}p · ${fps} 帧"
    fun save(prefs: SharedPreferences) {
        prefs.edit().putInt("video_height", height).putInt("video_fps", fps).apply()
    }
    companion object {
        val choices = listOf(1080, 720, 1440, 2160).flatMap { h -> listOf(VideoProfile(h, 60), VideoProfile(h, 30)) }
        fun read(prefs: SharedPreferences): VideoProfile {
            val selected = VideoProfile(prefs.getInt("video_height", 1080), prefs.getInt("video_fps", 60))
            return choices.firstOrNull { it == selected } ?: choices.first()
        }
    }
}
