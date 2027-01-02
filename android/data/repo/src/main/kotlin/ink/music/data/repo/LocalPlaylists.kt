package ink.music.data.repo

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.model.*
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable

private val Context.lists by preferencesDataStore("local_playlists")
private val libraryKey = stringPreferencesKey("library")
internal const val FAVORITES = -100L

@Serializable
internal data class LocalCollection(
    val next: Long = FAVORITES - 1,
    val rows: List<StoredPlaylistDetail> = listOf(StoredPlaylistDetail(localList(FAVORITES, "我喜欢的音乐", emptyList()))),
) {
    fun create(name: String, songs: List<Track>) = copy(next = next - 1,
        rows = rows + StoredPlaylistDetail(localList(next, name, songs.distinctBy(Track::id))))

    /** With [songs] after what list [id] has, and how many of them are new to it. */
    fun add(id: Long, songs: List<Track>): Pair<LocalCollection, Int> {
        var new = 0
        return update(id) { before ->
            val after = (before.tracks + songs).distinctBy(Track::id)
            new = after.size - before.tracks.size
            localList(id, before.summary.name, after)
        } to new
    }

    fun update(id: Long, transform: (PlaylistDetail) -> PlaylistDetail?) = copy(rows = rows.mapNotNull {
        if (it.summary.id == id) transform(it.model())?.let(::StoredPlaylistDetail) else it
    })
}

internal fun localList(id: Long, name: String, songs: List<Track>) = PlaylistDetail(
    PlaylistSummary(id, name, songs.firstOrNull()?.album?.coverUrl, "本地账号", null, songs.size, 0, null,
        if (id == FAVORITES) PlaylistKind.LIKED else PlaylistKind.NORMAL, true, false), songs)

@Singleton
/** What the settings say of the catalog, without the settings themselves (they are built on top of it). */
internal class CatalogSetting @Inject constructor(@ApplicationContext context: Context) {
    val lyricSources = context.localPreferences().map {
        (decodeStored<StoredSettings>(it[stringPreferencesKey("settings")]) ?: StoredSettings()).model().enabledLyricSources
    }.distinctUntilChanged()
    val choice = context.localPreferences().map {
        decodeStored<StoredSettings>(it[stringPreferencesKey("settings")])?.localSourceId
    }.distinctUntilChanged()
}

/** Local lists outlive cache eviction. Mutations use one DataStore transaction. */
@Singleton
internal class LocalPlaylists @Inject constructor(
    @ApplicationContext private val context: Context,
    private val catalog: LiveCatalogRepository,
) {
    private fun read(value: String?) = if (value == null) LocalCollection() else
        decodeStored<LocalCollection>(value) ?: throw IOException("Cannot read local playlists")
    private val library = context.lists.data.map { read(it[libraryKey]) }
    internal suspend fun snapshot() = library.first()
    internal suspend fun restore(value: LocalCollection, replace: Boolean) {
        context.lists.edit {
            val result = if (replace) value else read(it[libraryKey]).combineBackup(value)
            it[libraryKey] = storageJson.encodeToString(result)
        }
    }
    internal val likes = library.map { lists -> lists.rows.first().tracks.mapTo(linkedSetOf()) { it.id } }.distinctUntilChanged()
    internal suspend fun all() = guarded { library.first().rows.map { it.summary.model() } }
    internal suspend fun detail(id: Long) = guarded { library.first().rows.find { it.summary.id == id }?.model() }

    private suspend fun <T : Any> guarded(block: suspend () -> T?): Outcome<T> = try {
        block()?.let { Outcome.Success(it) } ?: unsupported
    } catch (_: IOException) { Outcome.Failure(AppError.Unknown("Cannot access local playlists")) }

    private suspend fun edit(owner: CacheAccount, id: Long? = null, block: (LocalCollection) -> LocalCollection) = guarded {
        var saved: LocalCollection? = null
        context.lists.edit { preferences ->
            val before = read(preferences[libraryKey])
            if (owner.valid() && (id == null || before.rows.any { it.summary.id == id })) {
                val after = block(before)
                preferences[libraryKey] = storageJson.encodeToString(after)
                saved = after
            }
        }
        saved?.takeIf { owner.valid() }
    }

    internal suspend fun create(owner: CacheAccount, name: String, tracks: List<Track> = emptyList()): Outcome<PlaylistSummary> {
        if (name.isBlank()) return unsupported
        return when (val result = edit(owner) { it.create(name.trim(), tracks) }) {
            is Outcome.Success -> Outcome.Success(result.value.rows.last().summary.model())
            is Outcome.Failure -> result
        }
    }

    /** The songs as they are shown: nothing is asked of the network. How many of them were not there yet. */
    internal suspend fun add(owner: CacheAccount, id: Long, songs: List<Track>): Outcome<Int> {
        var new = 0
        return when (val result = edit(owner, id) { lists -> lists.add(id, songs).also { (_, n) -> new = n }.first }) {
            is Outcome.Failure -> result
            is Outcome.Success -> Outcome.Success(new)
        }
    }

    internal suspend fun change(owner: CacheAccount, id: Long, ids: List<Long>, add: Boolean): Outcome<Unit> {
        val requested = ids.toSet()
        val songs = if (!add) emptyList() else {
            val saved = library.first().rows.flatMap { it.tracks }.associate { it.id to it.model() }
            val needed = requested.filterNot(saved::containsKey)
            val found = when (val result = catalog.tracks(needed, owner)) {
                is Outcome.Failure -> return result
                is Outcome.Success -> saved + result.value.associateBy(Track::id)
            }
            requested.map { found[it] ?: return unsupported }
        }
        return edit(owner, id) { lists ->
            if (add) lists.add(id, songs).first
            else lists.update(id) { before -> localList(id, before.summary.name, before.tracks.filterNot { it.id in requested }) }
        }.unitResult()
    }

    suspend fun rename(owner: CacheAccount, id: Long, name: String): Outcome<Unit> {
        if (id >= FAVORITES || name.isBlank()) return unsupported
        return edit(owner, id) { lists ->
            lists.update(id) { localList(id, name.trim(), it.tracks) }
        }.unitResult()
    }

    suspend fun delete(owner: CacheAccount, id: Long): Outcome<Unit> {
        if (id >= FAVORITES) return unsupported
        return edit(owner, id) { it.update(id) { null } }.unitResult()
    }
    private fun Outcome<*>.unitResult() = if (this is Outcome.Failure) this else Outcome.Success(Unit)
}
