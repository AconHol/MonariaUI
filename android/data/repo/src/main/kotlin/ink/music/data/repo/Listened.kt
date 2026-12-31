package ink.music.data.repo

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.*
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.ListeningRecord
import ink.music.core.model.*
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One play of a song. [id]: when it began, in world time. The list it was played from, and how it ended (null: not
 * yet, or the app was killed). What can only be told later is kept as it was, nothing is added up beforehand.
 */
@Entity(tableName = "plays", indices = [Index("trackId")])
data class ListenedPlay(
    @PrimaryKey val id: Long, val trackId: Long,
    val listType: String?, val listId: Long?, val listTitle: String?, val ended: String?,
)

/**
 * A stretch of a play within one hour. [at]: when it began, in world time; [local]: the same on the phone's clock of
 * that moment (see ListenedHour). [counts]: 1 where the play came to count as a listen. [start], [stop]: in the song.
 */
@Entity(tableName = "stretches", indices = [Index("play"), Index("local")])
data class ListenedPart(
    @PrimaryKey val at: Long, val local: Long, val play: Long, val ms: Long, val counts: Int, val start: Long, val stop: Long,
    val quality: String?, val origin: String?, val output: String?, val repeat: String?, val speed: Float,
)

@Entity(tableName = "songs")
data class ListenedTrack(@PrimaryKey val trackId: Long, val track: String)

/** The heart of a song set or taken away, here in the app. */
@Entity(tableName = "hearts", indices = [Index("trackId")])
data class ListenedHeart(@PrimaryKey val at: Long, val local: Long, val trackId: Long, val liked: Boolean)

data class ListenedSum(val track: String, val ms: Long, val plays: Int)

@Dao
abstract class ListenedDao {
    @Upsert abstract suspend fun putSongs(songs: List<ListenedTrack>)
    @Upsert abstract suspend fun putPlays(plays: List<ListenedPlay>)
    @Upsert abstract suspend fun putParts(parts: List<ListenedPart>)
    @Upsert abstract suspend fun putHearts(hearts: List<ListenedHeart>)

    /** [moved]: what had the id of [song] before, under another. */
    @Transaction
    open suspend fun put(song: ListenedTrack, play: ListenedPlay, parts: List<ListenedPart>, moved: ListenedTrack? = null) {
        if (moved != null) { putSongs(listOf(moved)); movePlays(song.trackId, moved.trackId); moveHearts(song.trackId, moved.trackId) }
        putSongs(listOf(song)); putPlays(listOf(play)); putParts(parts)
    }
    @Query("UPDATE plays SET trackId = :to WHERE trackId = :from") protected abstract suspend fun movePlays(from: Long, to: Long)
    @Query("UPDATE hearts SET trackId = :to WHERE trackId = :from") protected abstract suspend fun moveHearts(from: Long, to: Long)
    @Query("SELECT * FROM songs WHERE trackId = :id") abstract suspend fun song(id: Long): ListenedTrack?

    @Query("SELECT local / $HOUR_MS AS hour, SUM(ms) AS ms FROM stretches WHERE local >= :from AND local < :end GROUP BY hour ORDER BY hour")
    abstract fun hours(from: Long, end: Long): Flow<List<ListenedHour>>

    @Query("""
        SELECT s.track AS track, SUM(l.ms) AS ms, SUM(l.counts) AS plays
        FROM stretches l JOIN plays p ON p.id = l.play JOIN songs s ON s.trackId = p.trackId
        WHERE l.local >= :from AND l.local < :end
        GROUP BY p.trackId ORDER BY ms DESC, p.trackId
    """)
    abstract fun songs(from: Long, end: Long): Flow<List<ListenedSum>>

    @Query("""
        SELECT l.local AS at, l.ms AS ms, p.trackId AS trackId, l.counts AS counts
        FROM stretches l JOIN plays p ON p.id = l.play WHERE l.local >= :from AND l.local < :end ORDER BY l.local
    """)
    abstract fun moments(from: Long, end: Long): Flow<List<ListenedMoment>>

    @Query("SELECT * FROM songs") abstract suspend fun allSongs(): List<ListenedTrack>
    @Query("SELECT * FROM plays ORDER BY id") abstract suspend fun allPlays(): List<ListenedPlay>
    @Query("SELECT * FROM stretches ORDER BY at") abstract suspend fun allParts(): List<ListenedPart>
    @Query("SELECT * FROM hearts ORDER BY at") abstract suspend fun allHearts(): List<ListenedHeart>

    @Query("DELETE FROM stretches WHERE local >= :from AND local < :end") protected abstract suspend fun dropParts(from: Long, end: Long)
    @Query("DELETE FROM hearts WHERE local >= :from AND local < :end") protected abstract suspend fun dropHearts(from: Long, end: Long)
    @Query("DELETE FROM stretches WHERE play IN (SELECT id FROM plays WHERE trackId = :id)") protected abstract suspend fun dropPartsOf(id: Long)
    @Query("DELETE FROM hearts WHERE trackId = :id") protected abstract suspend fun dropHeartsOf(id: Long)
    @Query("DELETE FROM plays WHERE id NOT IN (SELECT play FROM stretches)") protected abstract suspend fun dropEmptyPlays()
    @Query("DELETE FROM songs WHERE trackId NOT IN (SELECT trackId FROM plays) AND trackId NOT IN (SELECT trackId FROM hearts)")
    protected abstract suspend fun dropUnheardSongs()

    /** Everything that began in this time. */
    @Transaction open suspend fun drop(from: Long, end: Long) { dropParts(from, end); dropHearts(from, end); dropEmptyPlays(); dropUnheardSongs() }
    @Transaction open suspend fun drop(trackId: Long) { dropPartsOf(trackId); dropHeartsOf(trackId); dropEmptyPlays(); dropUnheardSongs() }
}

/** Its own file: nothing that clears caches or an account's data touches it. */
@Database(entities = [ListenedPlay::class, ListenedPart::class, ListenedTrack::class, ListenedHeart::class], version = 1, exportSchema = false)
abstract class ListenedDatabase : RoomDatabase() {
    abstract fun dao(): ListenedDao
}

private const val DAY_MS = 24 * HOUR_MS

/**
 * The system numbers the songs on the phone, and this app those of plugins (and the few of Kugou that have no number): after
 * a new phone, a new install or a library built anew the same id may be another song's. A platform's own ids stay.
 */
internal fun StoredTrack.loose() = when (platformOf(id)) {
    Platform.LOCAL, Platform.MUSICFREE -> true
    Platform.KUGOU -> id - KUGOU_ID_BASE > QQ_ID_BASE / 2
    else -> false
}

/** Still the song it was: its name is, or, where its tags were changed since, its length and artist or album are. */
internal fun StoredTrack.stillIs(other: StoredTrack): Boolean {
    fun StoredTrack.names() = artists.map { normalized(it.name) }.toSet()
    if (normalized(name) == normalized(other.name)) return true
    return duration > 0 && kotlin.math.abs(duration - other.duration) <= 1_000 && (names().any { it in other.names() } || normalized(album.name) == normalized(other.album.name))
}

/** The id of a song (an artist, an album) that is only known by what it is called. The same on every phone. */
internal fun importedId(raw: String): Long =
    IMPORTED_ID_BASE + (ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())).long and ((1L shl 60) - 1))

/** The song by its name alone, when its id is no longer its own: it can be looked for like one of an imported playlist. */
internal fun StoredTrack.byName(): StoredTrack {
    val who = artists.joinToString("/") { normalized(it.name) }
    return copy(id = importedId("heard:${normalized(name)}:$who:${duration / 1_000}"), artists = artists.map { it.copy(id = importedId("heard:artist:${normalized(it.name)}")) },
        album = album.copy(id = importedId("heard:album:${normalized(album.name)}:$who"), cover = album.cover?.takeIf { it.startsWith("http") }), ref = null)
}

@Singleton
class LocalListeningRecord @Inject internal constructor(
    private val database: ListenedDatabase, @ApplicationContext private val context: Context, private val settings: SettingsStorage? = null,
    private val device: DeviceMusic? = null,
) : ListeningRecord {
    private val dao = database.dao()
    private val lock = Mutex()
    internal var clock: () -> Long = System::currentTimeMillis

    /** What was removed, and when. The song that is playing goes on: only what it plays from then on is kept. */
    private class Removal(val at: Long, val hits: (ListenedStretch) -> Boolean)
    private val removals = ArrayList<Removal>()

    private fun kept(part: ListenedStretch): ListenedStretch? {
        var left = part
        for (r in removals) if (r.hits(left)) {
            val gone = r.at - (left.at - left.offset)
            if (gone <= 0) continue
            if (gone > left.ms - SHORT_MS) return null
            left = left.after(gone)
        }
        return left
    }

    /** Saves [stretch]; one with the same beginning takes the place of what was saved of it before. */
    suspend fun save(stretch: ListenedStretch) = lock.withLock {
        val parts = stretch.byHour().mapNotNull(::kept)
        if (parts.isEmpty()) return@withLock
        val t = stretch.track; val list = stretch.list
        val song = StoredTrack(t)
        cacheIo {
            val before = if (song.loose()) dao.song(t.id)?.let { decodeStored<StoredTrack>(it.track) }?.takeIf { !it.stillIs(song) }?.byName() else null
            dao.put(ListenedTrack(t.id, storageJson.encodeToString(song)),
                ListenedPlay(stretch.play, t.id, list?.type?.name, list?.id, list?.title, stretch.end?.name),
                parts.map {
                    val w = it.way
                    ListenedPart(it.at - it.offset, it.at, it.play, it.ms, if (it.counts) 1 else 0, it.from, it.to,
                        w.quality?.name, w.origin?.name, w.output?.name, w.repeat?.name, w.speed)
                }, before?.let { ListenedTrack(it.id, storageJson.encodeToString(it)) })
        }
        Unit
    }

    /** The heart was set ([liked]) or taken away. */
    internal suspend fun heart(trackId: Long, liked: Boolean) {
        if (settings?.current()?.listeningRecord == false) return
        val now = clock()
        lock.withLock { cacheIo { dao.putHearts(listOf(ListenedHeart(now, now + java.util.TimeZone.getDefault().getOffset(now), trackId, liked))) } }
    }

    override fun hours(from: Long, to: Long) = dao.hours(from * DAY_MS, (to + 1) * DAY_MS).quiet()
    override fun songs(from: Long, to: Long) = dao.songs(from * DAY_MS, (to + 1) * DAY_MS).map { rows ->
        rows.mapNotNull { r -> decodeStored<StoredTrack>(r.track)?.model()?.let { ListenedSong(it, r.ms, r.plays) } }
    }.flowOn(Dispatchers.Default).quiet()

    override fun moments(from: Long, to: Long) = dao.moments(from * DAY_MS, (to + 1) * DAY_MS).quiet()

    override suspend fun clear() = remove({ true }) { dao.drop(Long.MIN_VALUE, Long.MAX_VALUE) }
    override suspend fun removeDay(day: Long) = remove({ Math.floorDiv(it.at, DAY_MS) == day }) { dao.drop(day * DAY_MS, (day + 1) * DAY_MS) }
    override suspend fun removeSong(trackId: Long) = remove({ it.track.id == trackId }) { dao.drop(trackId) }

    private suspend fun remove(hits: (ListenedStretch) -> Boolean, delete: suspend () -> Unit) = lock.withLock {
        removals += Removal(clock(), hits)
        cacheIo { delete() }
        Unit
    }

    override suspend fun export(uri: String) = backupWork {
        context.writeBackup(uri, storageJson.encodeToString(ListeningFile(1, archive() ?: ListeningArchive())))
    }

    override suspend fun restore(uri: String) = backupWork {
        add(checkNotNull(storageJson.decodeFromString<ListeningFile>(context.readBackup(uri)).listening))
    }

    /** All of it, null when there is nothing. */
    internal suspend fun archive(): ListeningArchive? = lock.withLock {
        database.withTransaction { archiveOf(dao.allSongs(), dao.allPlays(), dao.allParts(), dao.allHearts()) }
    }.takeIf { it.plays.isNotEmpty() || it.hearts.isNotEmpty() }

    /** Puts in what is not here yet. Of a stretch (or a play) known to both, the one that goes on longer stays. */
    internal suspend fun add(archive: ListeningArchive) {
        val own = archive.songs.filter { it.loose() }
        // the songs on this phone, to find those of another one among them
        val here = if (own.any { it.id < 0 }) device?.tracks().orEmpty() else emptyList()
        val rows = lock.withLock { archive.named(own.associate { it.id to known(it, here) }) }.rows()
        lock.withLock {
            database.withTransaction {
                val songs = dao.allSongs().mapTo(HashSet()) { it.trackId }
                val plays = dao.allPlays().associateBy { it.id }
                val parts = dao.allParts().associate { it.at to it.ms }
                val hearts = dao.allHearts().mapTo(HashSet()) { it.at }
                dao.putSongs(rows.songs.filter { it.trackId !in songs })
                dao.putPlays(rows.plays.filter { new -> plays[new.id].let { it == null || it.ended == null && new.ended != null && it.trackId == new.trackId } })
                dao.putParts(rows.parts.filter { (parts[it.at] ?: 0) < it.ms })
                dao.putHearts(rows.hearts.filter { it.at !in hearts })
            }
        }
    }

    /** [song] as it is called here: by the same id where that is the same song, by that of the same file, or else only by its name. */
    private suspend fun known(song: StoredTrack, here: List<Track>): StoredTrack {
        if (dao.song(song.id)?.let { decodeStored<StoredTrack>(it.track) }?.stillIs(song) == true) return song
        val same = here.filter { StoredTrack(it).stillIs(song) && kotlin.math.abs(it.durationMs - song.duration) <= 3_000 }
        return (same.firstOrNull { it.id == song.id } ?: same.firstOrNull { it.artists.any { a -> song.artists.any { normalized(it.name) == normalized(a.name) } } })?.let(::StoredTrack) ?: song.byName()
    }

    private fun <T> Flow<List<T>>.quiet() = catch { cause ->
        if (cause is SQLiteException || cause is IOException) emit(emptyList()) else throw cause
    }

    private companion object { const val SHORT_MS = 1_000L }
}
