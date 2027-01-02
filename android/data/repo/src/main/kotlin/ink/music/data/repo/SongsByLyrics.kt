package ink.music.data.repo

import androidx.room.*
import ink.music.core.model.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The lyrics of a song on the device as [LyricWords] compares them (empty: it has none). [stamp] changes with its files. */
@Entity(tableName = "songs")
data class DeviceLyrics(@PrimaryKey val song: Long, val stamp: String, val plain: String)
data class LyricStamp(val song: Long, val stamp: String)
data class LyricFound(val song: Long, val whole: Boolean)

@Dao
interface DeviceLyricsDao {
    @Query("SELECT song, stamp FROM songs")
    suspend fun stamps(): List<LyricStamp>

    @Upsert suspend fun put(song: DeviceLyrics)

    @Query("DELETE FROM songs WHERE song IN (:songs)")
    suspend fun delete(songs: List<Long>)

    /** Those with [whole] as it stands, and those with all three of the others somewhere. */
    @Query("""
        SELECT song, instr(plain, :whole) > 0 AS whole FROM songs
        WHERE instr(plain, :whole) > 0 OR (instr(plain, :a) > 0 AND instr(plain, :b) > 0 AND instr(plain, :c) > 0)
    """)
    suspend fun find(whole: String, a: String, b: String, c: String): List<LyricFound>
}

/** Made from the files on the device and made again when it is lost: its own file, without migrations. */
@Database(entities = [DeviceLyrics::class], version = 1, exportSchema = false)
abstract class DeviceLyricsDatabase : RoomDatabase() {
    abstract fun dao(): DeviceLyricsDao
}

/**
 * Songs by the words of their lyrics: what this account has in the cache, what was chosen by hand, and the songs on the
 * device. Everything is on the device; only the name of a song cached before names were kept with the lyrics may be asked for.
 */
@Singleton
internal class SongsByLyrics @Inject constructor(
    private val dao: BackendDao, private val session: SessionRuntime, private val device: DeviceMusic? = null,
    private val onDevice: DeviceLyricsDao? = null, private val files: LyricFiles? = null, private val catalog: LiveCatalogRepository? = null,
) {
    /** One search with its pages. */
    private class Look(val words: LyricWords, val account: CacheAccount, private val number: Int) {
        val shown = HashSet<Long>()
        val cursor get() = "$number:${shown.size}"
    }
    private val numbers = AtomicInteger()
    @Volatile private var look: Look? = null

    /** What was read of the cache, so that the next word does not read it all again. */
    private class Kept(val savedAt: Long, val plain: String)
    private val kept = ConcurrentHashMap<String, Kept>()

    suspend fun find(words: String, next: String?): Outcome<Page<SearchHit>> = withContext(Dispatchers.IO) {
        val now = if (next == null) Look(LyricWords(words), session.cacheAccount(), numbers.incrementAndGet()).also { look = it } else look?.takeIf { it.cursor == next }
        if (now == null || now.words.isEmpty) Outcome.Success(Page(emptyList(), null)) else page(now)
    }

    private suspend fun page(now: Look): Outcome<Page<SearchHit>> {
        while (true) {
            // (null: the lyrics of all songs on the device have been read)
            val reading = device?.lyricsRead?.value
            val found = matches(now).filter { it.song !in now.shown }
            val page = found.take(PAGE)
            page.mapTo(now.shown) { it.song }
            val hits = show(now, page)
            if (!now.account.valid()) return Outcome.Failure(AppError.SessionExpired)
            val more = found.size > page.size || reading != null
            if (hits.isNotEmpty() || !more) return Outcome.Success(Page(hits, if (more) now.cursor else null))
            if (found.size <= page.size) device?.lyricsRead?.first { it != reading }
        }
    }

    /** [row]: where its lyrics are in the cache. */
    private class Match(val song: Long, val whole: Boolean, val row: String? = null)

    /** The words as they stand before the words apart; what was heard last before the songs on the device. */
    private suspend fun matches(now: Look): List<Match> {
        val found = LinkedHashMap<Long, Match>()
        fun add(song: Long, plain: String, row: String? = null) = when (now.words.match(plain)) {
            LyricWords.Match.NONE -> Unit
            LyricWords.Match.APART -> found[song] = Match(song, false, row)
            LyricWords.Match.WHOLE -> found[song] = Match(song, true, row)
        }
        val chosen = files?.all?.value.orEmpty().filterValues { it.choice != null }
        for ((song, tuning) in chosen) {
            val key = "chosen:$song:${tuning.choice?.id}"
            val text = kept[key] ?: files?.chosen(song)?.let { Kept(0, LyricWords.plain(it.second)) }?.also { kept[key] = it } ?: continue
            add(song, text.plain)
        }
        val seen = HashSet(chosen.keys)
        val rows = cacheIo { dao.keys("lyrics:${now.account.key}:*") }.orEmpty()
        for (row in rows) {
            // (a song may have several: for each order of the sources its own. The last one used counts)
            val song = row.song ?: continue
            if (!seen.add(song)) continue
            val text = kept[row.key]?.takeIf { it.savedAt == row.savedAt }
                ?: cacheIo { dao.get(row.key) }?.let { decodeStored<StoredLyrics>(it.body) }?.let { Kept(row.savedAt, LyricWords.plain(it.model())) }?.also { kept[row.key] = it } ?: continue
            add(song, text.plain, row.key)
        }
        kept.keys.retainAll(rows.mapTo(HashSet()) { it.key } + chosen.map { (song, tuning) -> "chosen:$song:${tuning.choice?.id}" })
        if (onDevice != null && device != null) {
            val parts = now.words.parts.sortedByDescending { it.length }
            val some = List(3) { parts[it % parts.size] }
            val there = cacheIo { onDevice.find(now.words.asOne, some[0], some[1], some[2]) }.orEmpty().associateBy { it.song }
            if (there.isNotEmpty()) for (track in device.tracks()) there[track.id]?.let { if (track.id !in found && track.id !in chosen) found[track.id] = Match(track.id, it.whole) }
        }
        return found.values.sortedBy { !it.whole }
    }

    private val CacheKey.song get() = key.split(':').drop(2).firstNotNullOfOrNull { it.toLongOrNull() }

    /** The songs themselves, each with the line that has the words. */
    private suspend fun show(now: Look, page: List<Match>): List<SearchHit> {
        val songs = HashMap<Long, Track>()
        val lines = HashMap<Long, List<String>>()
        val own = page.filter { platformOf(it.song) == Platform.LOCAL }.map { it.song }.toSet()
        if (own.isNotEmpty()) device?.tracks()?.forEach { if (it.id in own) songs[it.id] = it }
        for (match in page) {
            val stored = if (match.row != null) cacheIo { dao.get(match.row) }?.let { decodeStored<StoredLyrics>(it.body) } else files?.stored(match.song)
            if (stored == null) continue
            lines[match.song] = LyricWords.linesOf(stored.model())
            if (match.song !in own) (stored.song?.model() ?: known(now, match.song))?.let { songs[match.song] = it }
        }
        device?.lyricLines(page.map { it.song }.filter { it in songs && it !in lines })?.let(lines::putAll)
        val nameless = page.map { it.song }.filter { it !in songs && it !in own && platformOf(it) != Platform.IMPORTED }
        if (nameless.isNotEmpty() && catalog != null) withTimeoutOrNull(6_000) {
            for (group in nameless.groupBy(::platformOf).values)
                (catalog.tracks(group, now.account) as? Outcome.Success)?.value?.forEach { songs[it.id] = it }
        }
        return page.mapNotNull { match -> songs[match.song]?.let { song -> now.words.line(lines[match.song].orEmpty())?.let { SearchHit.T(song, it) } } }
    }

    private suspend fun known(now: Look, song: Long): Track? = cacheIo {
        (dao.get("track:${now.account.key}:$song")?.body ?: dao.recentTrack(now.account.key, song)?.track)?.let { decodeStored<StoredTrack>(it) }?.model()
    }

    private companion object { const val PAGE = 30 }
}
