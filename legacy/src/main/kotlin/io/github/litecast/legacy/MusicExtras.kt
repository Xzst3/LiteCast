/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.content.Context
import android.graphics.Bitmap
import io.github.litecast.lyrics.*
import io.github.litecast.tv.DlnaArtwork
import kotlinx.coroutines.*

/** One cancellable lookup and one artwork request per track. Online lyrics are opt-in. */
internal class MusicExtras(private val context: Context, private val publish: (Bitmap?) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val artwork = DlnaArtwork(log = {})
    private var coverJob: Job? = null
    private var key: Pair<String, String>? = null
    private var embedded: ByteArray? = null
    private val enabled = { context.getSharedPreferences("receiver", 0).getBoolean(ONLINE_LYRICS_PREF, false) }
    private val controller = LyricsController(scope, enabled) { query ->
        LyricsRepository.get(context).lookup(query, true, enabled)
    }
    fun select(title: String, artist: String, album: String, ms: Long) {
        controller.select(TrackQuery.from(title, artist, album, ms))
    }
    val lines: List<LyricLine> get() = controller.result.value?.lines.orEmpty()

    fun cover(uri: String, art: String, bytes: ByteArray?) {
        val next = uri to art
        if (key == next && bytes === embedded) return
        val hadArt = key != null
        key = next
        embedded = bytes
        coverJob?.cancel()
        if (art.isBlank() && bytes == null) {
            if (hadArt) publish(null)
            return
        }
        coverJob = scope.launch {
            val result = runCatching { artwork.load(art, uri, bytes, preferEmbedded = true) }.getOrNull()
            if (isActive && key == next) publish(result)
        }
    }
    fun clear() {
        controller.select(null)
        coverJob?.cancel()
        key = null
        embedded = null
    }
    fun release() { scope.cancel() }
}
