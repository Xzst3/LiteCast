package io.github.litecast.lyrics

import java.io.File
import java.security.MessageDigest

/** Called only on IO workers. An empty file is an intentional, expiring negative result. */
internal class LyricsCache(private val directory: File, private val now: () -> Long = System::currentTimeMillis) {
    private data class Entry(val document: LyricsDocument, val saved: Long)
    private val memory = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 50
    }

    private fun fresh(entry: Entry) = entry.document !== LyricsDocument.Empty || now() - entry.saved in 0 until MISS_TTL_MS

    @Synchronized
    fun read(key: String): LyricsDocument? {
        memory[key]?.let { if (fresh(it)) return it.document else memory.remove(key) }
        return runCatching {
            val file = fileFor(key)
            if (!file.isFile || file.length() > MAX_RESPONSE_BYTES) return null
            val raw = file.readText()
            val document = if (raw.isEmpty()) LyricsDocument.Empty else LyricsDocument.parse(raw) ?: return null
            val entry = Entry(document, file.lastModified())
            if (!fresh(entry)) { file.delete(); return null }
            memory[key] = entry
            document
        }.getOrNull()
    }

    @Synchronized
    fun write(key: String, document: LyricsDocument) {
        val saved = now()
        memory[key] = Entry(document, saved)
        runCatching {
            directory.mkdirs()
            val target = fileFor(key)
            val tmp = File.createTempFile("lyrics-", ".tmp", directory)
            try {
                tmp.writeText(document.lrc)
                tmp.setLastModified(saved)
                if (!tmp.renameTo(target)) return
            } finally {
                tmp.delete()
            }
            directory.listFiles { f -> f.extension == "lrc" }?.sortedByDescending { it.lastModified() }
                ?.drop(150)?.forEach { it.delete() }
        }
    }

    /** Clear the same on-disk and in-memory entries used by read() and write(). */
    @Synchronized
    fun clear(): Boolean {
        memory.clear()
        if (!directory.exists()) return true
        val entries = directory.listFiles() ?: return false
        var ok = true
        for (entry in entries) {
            if (entry.isFile && (entry.extension == "lrc" ||
                    (entry.name.startsWith("lyrics-") && entry.extension == "tmp"))) {
                if (!entry.delete() && entry.exists()) ok = false
            }
        }
        return ok
    }

    private fun fileFor(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(directory, hash.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } + ".lrc")
    }

    companion object {
        private const val MISS_TTL_MS = 24 * 60 * 60 * 1000L
    }
}
