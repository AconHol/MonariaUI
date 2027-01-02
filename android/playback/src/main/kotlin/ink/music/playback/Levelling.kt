package ink.music.playback

import ink.music.core.model.GainMode
import ink.music.core.model.LocalInfo
import ink.music.core.model.ReplayGain
import ink.music.core.model.Track
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.log10
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** As loud as streaming services play: loud enough on a phone, and most songs only get softer. */
internal const val LEVEL_LUFS = -14f
/** What the gains in tags lead to (ReplayGain 2; R128 tags are converted to it as they are read). */
private const val TAGS_LUFS = -18f
/** What songs of today have, for one that nothing is known of yet. */
private const val USUAL_LUFS = -9.5f

/** [db], but never so loud that [peak] would go over full scale: louder only up to 1 dB below it, and not at all if it is not known. */
internal fun safeGain(db: Float, peak: Float?): Float {
    val room = if (peak != null && peak > 0) -20 * log10(peak) else 0f
    return minOf(db, if (room >= 1) room - 1 else minOf(room, 0f)).coerceIn(-24f, 12f)
}

/** The level for a song that was measured. What only parts of it said may make it softer, not louder: its peaks are not known. */
internal val Loudness.gain get() = safeGain(LEVEL_LUFS - lufs, peak.takeIf { whole })

/** The level that the tags of a file ask for, null if they ask for none. Without the one of the album the song's own counts, and the other way round. */
internal fun ReplayGain.gain(mode: GainMode): Float? {
    val album = mode == GainMode.ALBUM && albumDb != null || trackDb == null
    val db = (if (album) albumDb else trackDb) ?: return null
    return safeGain(db + LEVEL_LUFS - TAGS_LUFS, if (album) albumPeak else trackPeak)
}

/**
 * 音量均衡: knows how loud every song is. First come the tags of a local file, then what was measured when the song was
 * last played ([file]), then what [scout] finds out from a few places in it before it is heard, or soon after.
 */
internal class Levelling(private val file: File, private val scope: CoroutineScope, private val scout: (String, ResolvedAudio, Long) -> Unit) : SongLevels {
    private class Song(val id: Long, val key: String, val durationMs: Long, val audio: ResolvedAudio)
    /** The last few, by media id. */
    private val songs = object : LinkedHashMap<String, Song>() { override fun removeEldestEntry(eldest: Map.Entry<String, Song>) = size > 12 }
    private val known = ConcurrentHashMap<String, Loudness>()
    private val writing = Mutex()
    private var lines = 0

    /** The tags of the local songs. */
    @Volatile var tags: Map<Long, LocalInfo> = emptyMap()
    @Volatile override var pace = QUICK
        private set
    @Volatile var mode = GainMode.OFF
        set(value) {
            if (field == value) return
            pace = QUICK
            field = value
            synchronized(songs) { songs.keys.toList() }.forEach(::ask)
        }

    init { scope.launch(Dispatchers.IO) { writing.withLock { read() } } }

    private fun song(id: String?) = synchronized(songs) { songs[id] }

    /** A song is about to be loaded from there. */
    fun about(id: String, track: Track, audio: ResolvedAudio) {
        val song = audio.version?.song ?: track
        // (the ids of files and of plugins' songs go to other ones at times)
        val key = "${song.id}:${song.durationMs / 1000}:${song.name.hashCode()}${if (audio.trial == null) "" else "t"}"
        synchronized(songs) { songs.remove(id); songs[id] = Song(song.id, key, song.durationMs, audio) }
        ask(id)
    }

    private fun ask(id: String) { if (wants(id, false)) song(id)?.let { scout(id, it.audio, it.durationMs) } }

    /** Nothing is known of the song yet, or not of the [whole] of it. */
    fun wants(id: String, whole: Boolean): Boolean {
        val song = song(id) ?: return false
        return mode != GainMode.OFF && tagged(song) == null && known[song.key].let { it == null || whole && !it.whole }
    }

    private fun tagged(song: Song) = tags[song.id]?.gain?.gain(mode)

    override fun gain(id: String?): Float {
        if (mode == GainMode.OFF) return 0f
        val song = song(id)
        return song?.let(::tagged) ?: song?.let { known[it.key]?.gain } ?: (LEVEL_LUFS - USUAL_LUFS)
    }

    override fun meter(id: String, rate: Int, channels: Int): LoudnessMeter? {
        val song = song(id) ?: return null
        return if (mode == GainMode.OFF || tagged(song) != null || known[song.key]?.whole == true) null else LoudnessMeter(rate, channels)
    }

    override fun heard(id: String, meter: LoudnessMeter, lengthUs: Long) {
        val song = song(id) ?: return
        // (half of it says less than a look at all of it; the level stays as it is until the song comes again)
        val found = meter.result(if (lengthUs > 0) lengthUs else song.durationMs * 1000) ?: return
        if (found.whole) learn(song.key, found)
    }

    /** What the scout found. */
    fun found(id: String, loudness: Loudness) { song(id)?.let { learn(it.key, loudness) } }

    private fun learn(key: String, loudness: Loudness) {
        if (known[key]?.whole == true) return
        pace = SLOW
        known[key] = loudness
        scope.launch(Dispatchers.IO) { writing.withLock { runCatching {
            file.appendText("$key ${loudness.lufs} ${loudness.peak} ${if (loudness.whole) 1 else 0}\n")
            if (++lines > MOST * 2) { file.writeText(""); lines = 0; known.entries.toList().takeLast(MOST).forEach { (k, v) -> file.appendText("$k ${v.lufs} ${v.peak} ${if (v.whole) 1 else 0}\n"); lines++ } }
        } } }
    }

    private fun read() {
        if (!file.exists()) return
        runCatching { file.forEachLine { line ->
            lines++
            val parts = line.split(' ')
            val lufs = parts.getOrNull(1)?.toFloatOrNull(); val peak = parts.getOrNull(2)?.toFloatOrNull()
            if (parts.size == 4 && lufs != null && peak != null) known.merge(parts[0], Loudness(lufs, peak, parts[3] == "1")) { old, new -> if (old.whole && !new.whole) old else new }
        } }
    }

    private companion object {
        /** In dB per second: after a switch of the setting, and when more becomes known of a song that is playing. */
        const val QUICK = 20f
        const val SLOW = 1f
        const val MOST = 20_000
    }
}
