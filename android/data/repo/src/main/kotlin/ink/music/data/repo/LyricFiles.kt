package ink.music.data.repo

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.model.*
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
internal data class StoredTuning(val offset: Long = 0, val choice: String? = null, val source: String = "", val name: String = "") {
    constructor(value: LyricTuning) : this(value.offsetMs, value.choice?.id, value.choice?.source.orEmpty(), value.choice?.name.orEmpty())
    fun model() = LyricTuning(offset, choice?.let { LyricChoice(it, source, name) })
}

/**
 * What the user changed about the lyrics of songs: songs.json has the offsets and what was chosen, <id>.json the chosen
 * lyrics of a song. Apart from the cache, which may be cleared at any time.
 */
@Singleton
internal class LyricFiles(private val folder: File) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "lyrics"))

    private val lock = Mutex()
    private val list = File(folder, "songs.json")
    private val shown by lazy { MutableStateFlow(read()) }
    val all: StateFlow<Map<Long, LyricTuning>> get() = shown
    private var written: Map<Long, LyricTuning>? = null

    private fun read(): Map<Long, LyricTuning> =
        runCatching { storageJson.decodeFromString<Map<Long, StoredTuning>>(list.readText()) }.getOrNull().orEmpty().mapValues { it.value.model() }

    private fun body(id: Long) = File(folder, "$id.json")

    /** Whole or not at all. */
    private fun File.replace(text: String) {
        folder.mkdirs()
        val part = File(folder, "$name.part")
        part.writeText(text)
        if (!part.renameTo(this)) { part.delete(); throw IOException() }
    }

    // (not cut short by the page closing)
    private suspend fun change(id: Long, transform: (LyricTuning) -> LyricTuning) = withContext(NonCancellable + Dispatchers.IO) {
        shown.update { all -> transform(all[id] ?: LyricTuning()).let { if (it == LyricTuning()) all - id else all + (id to it) } }
        lock.withLock {
            val rows = shown.value
            if (rows[id]?.choice == null) body(id).delete()
            // (a held key changes the offset many times a second: one write has all that came while the last was running)
            if (rows != written) try {
                list.replace(storageJson.encodeToString(rows.mapValues { StoredTuning(it.value) }))
                written = rows
            } catch (_: IOException) { /* it holds until the app is closed */ }
        }
    }

    suspend fun offset(id: Long, ms: Long) = change(id) { it.copy(offsetMs = ms.coerceIn(-MAX_LYRIC_OFFSET, MAX_LYRIC_OFFSET)) }

    /** The offset was for the lyrics before. */
    suspend fun choose(id: Long, choice: LyricChoice?, lyrics: Lyrics?, song: Track? = null): Boolean {
        if (choice != null && lyrics != null) withContext(NonCancellable + Dispatchers.IO) {
            lock.withLock { try { body(id).replace(storageJson.encodeToString(StoredLyrics(lyrics).copy(song = song?.let(::StoredTrack)))); true } catch (_: IOException) { false } }
        }.let { if (!it) return false }
        change(id) { if (it.choice == choice) it else LyricTuning(choice = choice) }
        return true
    }

    /** The lyrics chosen for a song; null if none were, or they are lost. */
    suspend fun chosen(id: Long): Pair<LyricChoice, Lyrics>? {
        val choice = all.value[id]?.choice ?: return null
        return stored(id)?.let { choice to it.model() }
    }

    suspend fun stored(id: Long): StoredLyrics? = withContext(Dispatchers.IO) {
        runCatching { storageJson.decodeFromString<StoredLyrics>(body(id).readText()) }.getOrNull()
    }
}
