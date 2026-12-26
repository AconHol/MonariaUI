package ink.music.data.repo

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.LocalBackup
import ink.music.core.model.*
import ink.music.data.lx.LxSources
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

private const val LIMIT = 24 * 1024 * 1024

@Serializable
internal data class BackupRecent(val time: Long, val song: StoredTrack)

/**
 * An allowlist. Never serialize AppSettings or arbitrary preference files.
 *
 * The format is the full app's, so a backup made with either can be restored in the other. That one also has online
 * catalogs: without a plugin [catalog] is the one it starts with, and what a backup says of them means nothing here.
 */
@Serializable
internal data class BackupOptions(
    val catalog: String, val sourceId: String?, val home: Map<String,List<String>>,
    val lxOrder: List<String> = emptyList(),
    val mode: String, val search: List<String>, val charts: List<String>, val playback: List<String>?,
) {
    constructor(s: AppSettings) : this(if (s.localSourceId == null) "NETEASE" else "MUSICFREE",s.localSourceId,s.localHomeSections,s.lxOrder,
        "ACCOUNT_FIRST",s.searchSources,s.toplistSources,s.localPlaybackOrder)

    fun apply(old: StoredSettings, replace: Boolean, installed: List<LxScript>): StoredSettings {
        val usable = installed.filter { it.catalogCapable }.map { it.id }
        val before = old.localSourceId?.takeIf { it in usable }
        val saved = sourceId?.takeIf { it in usable }
        fun union(existing: List<String>, incoming: List<String>) =
            if (replace) incoming else (existing + incoming).distinct()
        return old.copy(
            lxOrder = union(old.lxOrder,lxOrder),
            localSourceId = (if (replace) saved ?: before else before ?: saved) ?: usable.firstOrNull(),
            localHomeSections = if (replace) home else home + old.localHomeSections,
            searchSources = union(old.searchSources,search), toplistSources = union(old.toplistSources,charts),
            localPlaybackOrder = if (replace || old.localPlaybackOrder == null) playback
                else union(old.localPlaybackOrder,playback.orEmpty()))
    }
}

@Serializable
internal data class LocalArchive(
    val format: Int, val name: String, val library: LocalCollection,
    val recent: List<BackupRecent>, val versions: Map<Long,StoredVersion>,
    val options: BackupOptions, val sources: List<JsonObject>, val active: String?,
) {
    fun checkFormat() = apply {
        require(format == 1 && name.isNotBlank() && recent.size <= 100)
        require((options.sourceId != null) == (options.catalog == Platform.MUSICFREE.name))
        val ids = library.rows.map { it.summary.id }
        require(ids.first() == FAVORITES && ids.size == ids.distinct().size)
        require(library.next in -1000000000L until ids.min() && ids.all { it <= FAVORITES })
        fun valid(song: StoredTrack) {
            if (song.id < 0) require(song.ref == null || song.ref.startsWith("content://media/") || song.ref.startsWith(UnlistedSongs.DOCUMENTS))
            require(song.duration >= 0)
        }
        for (row in library.rows) {
            val s = row.summary
            require(s.mine && s.name.isNotBlank() && (s.kind == PlaylistKind.LIKED) == (s.id == FAVORITES))
            require(row.tracks.size == s.trackCount && row.tracks.distinctBy { it.id }.size == s.trackCount)
            row.tracks.forEach(::valid)
        }
        recent.forEach { valid(it.song) }
        versions.values.forEach { valid(it.song) }
    }
}

internal fun LocalCollection.combineBackup(incoming: LocalCollection): LocalCollection {
    var out = this
    for (row in incoming.rows) {
        val existing = out.rows.find {
            if (row.summary.id == FAVORITES) it.summary.id == FAVORITES
            else it.summary.id != FAVORITES && it.summary.name == row.summary.name
        }
        val songs = row.model().tracks
        out = if (existing == null) out.create(row.summary.name,songs) else {
            val id = existing.summary.id
            out.update(id) { localList(id,it.summary.name,(it.tracks + songs).distinctBy(Track::id)) }
        }
    }
    return out
}

@Singleton
internal class BackupService @Inject constructor(
    @ApplicationContext private val context: Context, private val storage: SettingsStorage,
    private val playlists: LocalPlaylists,
    private val database: BackendDatabase, private val dao: BackendDao, private val versions: VersionResolver,
    private val sources: LxSources,
) : LocalBackup {
    private val lock = Mutex()
    private val owner = LOCAL_ACCOUNT_ID

    private suspend fun snapshot(includeScripts: Boolean): LocalArchive {
        val recent = dao.recent(owner).first().map { BackupRecent(it.playedAt,storageJson.decodeFromString(it.track)) }
        return LocalArchive(1,localUser.nickname,playlists.snapshot(),recent,versions.snapshot(),BackupOptions(storage.current()),
            sources.archive(includeScripts),sources.activeId.value)
    }

    private suspend fun perform(uri: String, block: suspend (Uri) -> Unit): Outcome<Unit> = withContext(Dispatchers.IO) {
        try {
            lock.withLock { block(Uri.parse(uri).also { require(it.scheme == "content") }) }
            Outcome.Success(Unit)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Outcome.Failure(AppError.Unknown("Cannot access or validate Monaria backup")) }
    }

    override suspend fun export(uri: String, includeScripts: Boolean) = perform(uri) { dest ->
        val bytes = storageJson.encodeToString(snapshot(includeScripts).checkFormat()).toByteArray()
        require(bytes.size <= LIMIT)
        checkNotNull(context.contentResolver.openOutputStream(dest,"wt")).use { it.write(bytes) }
    }

    override suspend fun restore(uri: String, replace: Boolean) = perform(uri) { src ->
        val data = checkNotNull(context.contentResolver.openInputStream(src)).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(out.size() + n <= LIMIT)
                out.write(buf,0,n)
            }
            storageJson.decodeFromString<LocalArchive>(out.toString("UTF-8")).checkFormat()
        }
        val before = snapshot(true)
        withContext(NonCancellable) {
            try {
                apply(data,replace)
            } catch (error: Exception) {
                apply(before,true)
                throw error
            }
        }
    }

    private suspend fun apply(data: LocalArchive, replace: Boolean) {
        sources.restoreArchive(data.sources,replace,data.active)
        playlists.restore(data.library,replace)
        versions.restore(data.versions,replace)
        database.withTransaction {
            if (replace) dao.clearRecent(owner)
            for ((time,song) in data.recent) {
                if ((dao.recentTrack(owner,song.id)?.playedAt ?: Long.MIN_VALUE) < time)
                    dao.addRecent(RecentEntry(owner,song.id,time,storageJson.encodeToString(song)))
            }
            dao.trimRecent(owner)
        }
        val installed = sources.installed()
        storage.edit { data.options.apply(it,replace,installed) }
    }
}
