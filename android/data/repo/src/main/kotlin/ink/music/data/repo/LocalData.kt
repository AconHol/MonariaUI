package ink.music.data.repo

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import ink.music.core.model.AppError
import ink.music.core.model.Cached
import ink.music.core.model.Outcome
import ink.music.core.model.Track
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

internal val Context.backendPreferences by preferencesDataStore("ink_backend")

internal fun Context.localPreferences() = backendPreferences.data.catch { cause ->
    if (cause is IOException) emit(emptyPreferences()) else throw cause
}

internal inline fun <reified T> decodeStored(value: String?): T? = try {
    value?.let { storageJson.decodeFromString<T>(it) }
} catch (_: IllegalArgumentException) {
    null
}

@Entity(tableName = "cached_data")
data class CacheEntry(
    @PrimaryKey val key: String,
    val body: String,
    val savedAt: Long,
    @ColumnInfo(defaultValue = "0") val accessOrder: Long = 0,
)

/** With an empty [track], a mark: this song (or with the id [CLEARED] everything) was taken out at [playedAt]. */
@Entity(tableName = "recent_tracks", primaryKeys = ["accountId", "trackId"])
data class RecentEntry(val accountId: Long, val trackId: Long, val playedAt: Long, val track: String)

data class CacheKey(val key: String, val savedAt: Long)

private const val CLEARED = 0L

@Dao
interface BackendDao {
    @Query("SELECT * FROM cached_data WHERE `key` = :key")
    suspend fun get(key: String): CacheEntry?

    /** The last one used first. */
    @Query("SELECT `key`, savedAt FROM cached_data WHERE `key` GLOB :pattern ORDER BY accessOrder DESC, savedAt DESC")
    suspend fun keys(pattern: String): List<CacheKey>

    @Upsert suspend fun put(entry: CacheEntry)

    @Query("DELETE FROM cached_data WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("""
        UPDATE cached_data SET accessOrder = (
            SELECT COALESCE(MAX(accessOrder), 0) + 1 FROM cached_data WHERE `key` GLOB :pattern
        ) WHERE `key` = :key
    """)
    suspend fun touch(key: String, pattern: String)

    @Query(TRIM_CACHE)
    suspend fun trimCache(pattern: String, limit: Int)

    @Transaction
    suspend fun putBounded(entry: CacheEntry, pattern: String, limit: Int) {
        put(entry)
        touch(entry.key, pattern)
        trimCache(pattern, limit)
    }

    @Query("""
        DELETE FROM cached_data WHERE substr(`key`, instr(`key`, ':') + 1) = CAST(:owner AS TEXT)
            OR substr(`key`, instr(`key`, ':') + 1) GLOB (:owner || ':*')
    """)
    suspend fun clearAccountCache(owner: Long)

    @Query("SELECT * FROM recent_tracks WHERE accountId = :account AND track != '' ORDER BY playedAt DESC LIMIT 100")
    fun recent(account: Long): Flow<List<RecentEntry>>

    @Query("SELECT * FROM recent_tracks WHERE accountId = :account AND trackId = :id")
    suspend fun recentTrack(account: Long, id: Long): RecentEntry?

    @Query("DELETE FROM recent_tracks WHERE accountId = :account")
    suspend fun clearRecent(account: Long)

    @Query("DELETE FROM recent_tracks WHERE accountId = :account AND trackId = :id")
    suspend fun removeRecent(account: Long, id: Long)

    @Upsert suspend fun addRecent(entry: RecentEntry)

    /** The last 100 songs, and as many marks. */
    @Query("""
        DELETE FROM recent_tracks WHERE accountId = :account AND trackId != 0
            AND trackId NOT IN (SELECT trackId FROM recent_tracks WHERE accountId = :account AND track != '' ORDER BY playedAt DESC LIMIT 100)
            AND trackId NOT IN (SELECT trackId FROM recent_tracks WHERE accountId = :account AND track = '' ORDER BY playedAt DESC LIMIT 100)
    """)
    suspend fun trimRecent(account: Long)
}

private const val TRIM_CACHE = """
    DELETE FROM cached_data WHERE `key` IN (
        SELECT `key` FROM cached_data WHERE `key` GLOB :pattern
        ORDER BY accessOrder DESC, savedAt DESC, `key` DESC LIMIT -1 OFFSET :limit
    )
"""

private enum class CacheLimit(val prefix: String, val count: Int) {
    PLAYLIST("playlist", 60), LYRICS("lyrics", 300), ALBUM("album", 30), ARTIST("artist", 30), COMMENTS("comments", 60);

    val pattern get() = "$prefix:*"
}

@Database(entities = [CacheEntry::class, RecentEntry::class], version = 2, exportSchema = false)
abstract class BackendDatabase : RoomDatabase() {
    abstract fun backendDao(): BackendDao
}

internal val cacheMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cached_data ADD COLUMN accessOrder INTEGER NOT NULL DEFAULT 0")
        val trim = TRIM_CACHE.replace(":pattern", "?").replace(":limit", "?")
        for (limit in CacheLimit.entries) db.execSQL(trim, arrayOf<Any>(limit.pattern, limit.count))
    }
}

@Singleton
class LocalListeningHistory @Inject constructor(private val database: BackendDatabase, private val dao: BackendDao) {
    /** [time]: when a server says it was played; without one it is playing now. */
    suspend fun record(accountId: Long?, track: Track, time: Long? = null) {
        val account = accountId ?: 0L
        cacheIo {
            database.withTransaction {
                val old = dao.recentTrack(account, track.id)
                val cleared = dao.recentTrack(account, CLEARED)
                // (the server's clock can be ahead of this phone's: what plays now is still the latest)
                val timestamp = time ?: maxOf(System.currentTimeMillis(), old?.playedAt ?: 0L, (cleared?.playedAt ?: 0L) + 1)
                if ((old == null || timestamp >= old.playedAt) && (cleared == null || timestamp > cleared.playedAt)) {
                    dao.addRecent(RecentEntry(account, track.id, timestamp, storageJson.encodeToString(StoredTrack(track))))
                }
                dao.trimRecent(account)
            }
        }
    }

    /** Takes these songs out at once, or all. [marked]: a server lists them too, and what it says of before now does not count. */
    suspend fun remove(accountId: Long?, trackIds: List<Long>?, marked: Boolean = false) {
        val account = accountId ?: 0L
        cacheIo {
            database.withTransaction {
                for (trackId in trackIds ?: listOf(null)) {
                    val last = if (trackId == null) dao.recent(account).first().firstOrNull() else dao.recentTrack(account, trackId)
                    val now = maxOf(System.currentTimeMillis(), (last?.playedAt ?: 0L) + 1)
                    if (trackId == null) dao.clearRecent(account) else dao.removeRecent(account, trackId)
                    if (marked) dao.addRecent(RecentEntry(account, trackId ?: CLEARED, now, ""))
                }
            }
        }
    }

    fun observe(account: Long?): Flow<List<Track>> = dao.recent(account ?: 0).map { rows ->
        rows.distinctBy(RecentEntry::trackId).mapNotNull { decodeStored<StoredTrack>(it.track)?.model() }
    }.catch { cause ->
        if (cause is SQLiteException || cause is IOException) emit(emptyList()) else throw cause
    }
}

@Singleton
internal class LocalCache @Inject constructor(private val dao: BackendDao) {
    private val mutex = Mutex()

    suspend inline fun <reified T> read(
        key: String, minSavedAt: Long = Long.MIN_VALUE, crossinline valid: () -> Boolean = { true },
    ): Cached<T>? = access(valid) {
        val entry = dao.get(key) ?: return@access null
        if (entry.savedAt < minSavedAt) return@access null
        val value = decodeStored<T>(entry.body)
        if (value == null) {
            dao.delete(key)
            return@access null
        }
        touch(key)
        Cached(value, entry.savedAt)
    }

    suspend inline fun <reified T> put(key: String, value: T, crossinline valid: () -> Boolean = { true }) {
        access(valid) { store(CacheEntry(key, storageJson.encodeToString(value), System.currentTimeMillis())) }
    }

    suspend fun invalidate(key: String, valid: () -> Boolean = { true }) {
        access(valid) { dao.delete(key) }
    }

    suspend inline fun <T, reified Stored> fetch(
        key: String, minSavedAt: Long = Long.MIN_VALUE, noinline valid: () -> Boolean = { true },
        encode: (T) -> Stored, decode: (Stored) -> T, request: () -> Outcome<T>,
    ): Outcome<T> {
        val result = request()
        if (!valid()) return Outcome.Failure(AppError.SessionExpired)
        return when (result) {
            is Outcome.Success -> {
                put(key, encode(result.value), valid)
                if (valid()) result else Outcome.Failure(AppError.SessionExpired)
            }
            is Outcome.Failure -> if (result.error == AppError.Offline) {
                read<Stored>(key, minSavedAt, valid)?.let { Outcome.Success(decode(it.value)) } ?: result
            } else result
        }
    }

    private fun limitFor(key: String): CacheLimit? {
        val prefix = key.substringBefore(':')
        return CacheLimit.entries.firstOrNull { it.prefix == prefix }
    }

    private fun partition(key: String, limit: CacheLimit): String {
        val owner = key.substringAfter(':').substringBefore(':')
        return if (key.count { it == ':' } > 1) "${limit.prefix}:$owner:*" else limit.pattern
    }

    private suspend fun touch(key: String) {
        limitFor(key)?.let { dao.touch(key, partition(key, it)) }
    }

    private suspend fun store(entry: CacheEntry) {
        val limit = limitFor(entry.key)
        if (limit == null) dao.put(entry) else dao.putBounded(entry, partition(entry.key, limit), limit.count)
    }

    private suspend inline fun <T> access(crossinline valid: () -> Boolean, crossinline action: suspend () -> T): T? =
        withContext(Dispatchers.IO) {
            mutex.withLock { if (valid()) cacheIo { action() }.takeIf { valid() } else null }
        }
}

internal inline fun <T, R> Cached<T>.mapValue(transform: (T) -> R): Cached<R> =
    Cached(transform(value), savedAtMs)

internal inline fun <T> cacheIo(action: () -> T): T? = try {
    action()
} catch (_: IOException) {
    null
} catch (_: SQLiteException) {
    null
} catch (_: SerializationException) {
    null
}
