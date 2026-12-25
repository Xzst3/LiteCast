/*
 * Copyright (C) 2026 小狗便利店投屏 contributors
 * Copyright (C) 2026 LiteCast contributors
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Shared UPnP controls for the modern and Jelly Bean network backends.
 */
package io.github.litecast.dlna

import android.media.AudioManager
import android.os.Build
import java.util.Locale

internal class RendererActions(
    private val audio: AudioManager,
    private val transport: AvTransport,
    private val log: (String) -> Unit,
) : Dlna.Controller {
    override fun action(service: String, action: String, args: Map<String, String>): Map<String, String> = when (service) {
        Dlna.CM -> connectionManager(action, args)
        Dlna.RC -> renderingControl(action, args)
        else -> transport.action(action, args)
    }

    override fun event(service: String): Map<String, String> = when (service) {
        Dlna.AV -> transport.eventValues()
        Dlna.RC -> Dlna.values("Volume", volume().toString(), "Mute", if (isMuted()) "1" else "0")
        else -> Dlna.values("SourceProtocolInfo", "", "SinkProtocolInfo", Dlna.PROTOCOLS, "CurrentConnectionIDs", "0")
    }

    private fun connectionManager(action: String, args: Map<String, String>): Map<String, String> = when (action) {
        "GetProtocolInfo" -> Dlna.values("Source", "", "Sink", Dlna.PROTOCOLS)
        "GetCurrentConnectionIDs" -> Dlna.values("ConnectionIDs", "0")
        "GetCurrentConnectionInfo" -> {
            if (args["ConnectionID"]?.trim() != "0") throw Dlna.Fault(706, "No such connection")
            Dlna.values("RcsID", "0", "AVTransportID", "0", "ProtocolInfo", "http-get:*:*:*", "PeerConnectionManager", "",
                "PeerConnectionID", "-1", "Direction", "Input", "Status", "OK")
        }
        else -> throw Dlna.Fault(401, "Invalid Action")
    }

    private fun renderingControl(action: String, args: Map<String, String>): Map<String, String> {
        when (action) {
            "GetVolume" -> return Dlna.values("CurrentVolume", volume().toString())
            "SetVolume" -> {
                val v = args["DesiredVolume"]?.trim()?.toIntOrNull()?.coerceIn(0, 100) ?: throw Dlna.Fault(402, "Invalid volume")
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max / 100f), 0)
            }
            "GetMute" -> return Dlna.values("CurrentMute", if (isMuted()) "1" else "0")
            "SetMute" -> {
                val mute = args["DesiredMute"]?.trim()?.lowercase(Locale.ROOT)
                if (mute !in setOf("0", "1", "true", "false", "yes", "no")) throw Dlna.Fault(402, "Invalid mute value")
                val on = mute == "1" || mute == "true" || mute == "yes"
                if (Build.VERSION.SDK_INT >= 23) {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
                } else {
                    muteByVolume(on)
                }
            }
            "ListPresets" -> return Dlna.values("CurrentPresetNameList", "FactoryDefaults")
            "SelectPreset" -> Unit
            else -> throw Dlna.Fault(401, "Invalid Action")
        }
        return emptyMap()
    }

    private fun volume(): Int {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return if (max == 0) 0 else Math.round(100f * audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max)
    }

    // Android 5.x has no ADJUST_MUTE, and setStreamMute stacks every call (two mutes need two
    // unmutes), so mute by turning the volume to 0 and back
    @Volatile private var volumeBeforeMute = -1

    private fun muteByVolume(on: Boolean) {
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (on && current > 0) {
            volumeBeforeMute = current
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        } else if (!on && current == 0) {
            val restore = volumeBeforeMute.takeIf { it > 0 } ?: (audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, restore, 0)
            volumeBeforeMute = -1
        }
    }

    private fun isMuted() = runCatching {
        if (Build.VERSION.SDK_INT >= 23) audio.isStreamMute(AudioManager.STREAM_MUSIC)
        else audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }.onFailure { log("DLNA GetMute failed: $it") }.getOrDefault(false)
}
