package ink.music.data.repo

import ink.music.core.contract.*
import ink.music.data.cloud.cloudCall
import ink.music.core.model.*
import ink.music.data.cloud.parseLrc
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

@Singleton
internal class LiveCatalogRepository @Inject constructor(
    private val cache: LocalCache, private val session: SessionRuntime,
    private val device: DeviceMusic? = null,
) : CatalogRepository {

    override suspend fun tracks(ids: List<Long>) = tracks(ids, session.cacheAccount())

    suspend fun tracks(ids: List<Long>, account: CacheAccount): Outcome<List<Track>> {
        val results = mutableMapOf<Long, Track>()
        for ((platform, group) in ids.distinct().groupBy(::platformOf)) {
            if (platform == Platform.LOCAL) {
                val wanted = group.toSet()
                device?.tracks()?.filter { it.id in wanted }?.associateByTo(results, Track::id)
                continue
            }
            for (batch in group.chunked(200)) {
                if (!account.valid()) return Outcome.Failure(AppError.SessionExpired)
                when (val fetched = account.remote(platform) { tracks(batch) }) {
                    is Outcome.Success -> for (track in fetched.value) {
                        results[track.id] = track
                        cache.put("track:${account.key}:${track.id}", StoredTrack(track), account.valid)
                    }
                    is Outcome.Failure -> {
                        if (fetched.error != AppError.Offline) return fetched
                        for (id in batch) {
                            val track = cache.read<StoredTrack>("track:${account.key}:$id", valid = account.valid) ?: return fetched
                            results[id] = track.value.model()
                        }
                    }
                }
            }
        }
        return if (account.valid()) Outcome.Success(ids.mapNotNull(results::get)) else Outcome.Failure(AppError.SessionExpired)
    }

    override suspend fun album(id: Long): Outcome<AlbumDetail> {
        if (id < 0) return device?.album(id) ?: unsupported
        val account = session.cacheAccount()
        return cache.fetch("album:${account.key}:$id", valid = account.valid,
            encode = ::StoredAlbumDetail, decode = StoredAlbumDetail::model) {
            account.remote(platformOf(id)) { album(id) }
        }
    }

    override suspend fun cachedAlbum(id: Long): Cached<AlbumDetail>? {
        val account = session.cacheAccount()
        return cache.read<StoredAlbumDetail>("album:${account.key}:$id", valid = account.valid)?.mapValue(StoredAlbumDetail::model)
    }

    override suspend fun artist(id: Long): Outcome<ArtistDetail> {
        if (id < 0) return device?.artist(id) ?: unsupported
        val account = session.cacheAccount()
        return cache.fetch("artist:${account.key}:$id", valid = account.valid,
            encode = ::StoredArtistDetail, decode = StoredArtistDetail::model) {
            account.remote(platformOf(id)) { artist(id) }
        }
    }

    override suspend fun similarTracks(trackId: Long): Outcome<List<Track>> {
        val account = session.cacheAccount()
        return account.remote(platformOf(trackId)) { similar(trackId) }
    }

    override suspend fun cachedArtist(id: Long): Cached<ArtistDetail>? {
        val account = session.cacheAccount()
        return cache.read<StoredArtistDetail>("artist:${account.key}:$id", valid = account.valid)?.mapValue(StoredArtistDetail::model)
    }
}

@Singleton
internal class LivePlaylistRepository @Inject constructor(
    private val cache: LocalCache, private val session: SessionRuntime, private val local: LocalPlaylists? = null,
) : PlaylistRepository {
    /** Copies the songs behind [link] into a list of this device, if the catalog in use can read it. */
    override suspend fun importPlaylist(link: String): Outcome<PlaylistSummary> {
        val owner = session.cacheAccount()
        val plugin = owner.plugin ?: return unsupported
        return when (val found = owner.checked { cloudCall { plugin.importLink(link) } }) {
            is Outcome.Failure -> found
            is Outcome.Success -> local?.create(owner,found.value.first,found.value.second) ?: unsupported
        }
    }

    override suspend fun detail(id: Long): Outcome<PlaylistDetail> {
        if (id < 0) return local?.detail(id) ?: unsupported
        val account = session.cacheAccount()
        return cache.fetch("playlist:${account.key}:$id", valid = account.valid,
            encode = ::StoredPlaylistDetail, decode = StoredPlaylistDetail::model) {
            account.remote(platformOf(id)) { playlist(id) }
        }
    }

    override suspend fun cachedDetail(id: Long): Cached<PlaylistDetail>? {
        val account = session.cacheAccount()
        if (id < 0) {
            val saved = local?.detail(id) as? Outcome.Success ?: return null
            return Cached(saved.value, System.currentTimeMillis())
        }
        return cache.read<StoredPlaylistDetail>("playlist:${account.key}:$id", valid = account.valid)
            ?.mapValue(StoredPlaylistDetail::model)
    }

    override suspend fun create(name: String, private: Boolean) = edit { create(it, name) }

    override suspend fun rename(playlistId: Long, name: String): Outcome<Unit> =
        if (name.isBlank()) unsupported else edit { rename(it, playlistId, name.trim()) }

    override suspend fun delete(playlistId: Long) = edit { delete(it, playlistId) }

    override suspend fun addTracks(playlistId: Long, tracks: List<Track>) = edit { add(it, playlistId, tracks) }
    override suspend fun removeTracks(playlistId: Long, trackIds: List<Long>) = edit { change(it, playlistId, trackIds, false) }

    override suspend fun setSubscribed(playlistId: Long, subscribed: Boolean) = unsupported

    private suspend fun <T> edit(change: suspend LocalPlaylists.(CacheAccount) -> Outcome<T>): Outcome<T> =
        local?.change(session.cacheAccount()) ?: unsupported
}

/** What the catalog in use puts forward. What takes an account with a platform is not to be had here. */
@Singleton
internal class LiveDiscoverRepository @Inject constructor(
    private val session: SessionRuntime, private val cache: LocalCache,
) : DiscoverRepository {
    override suspend fun dailySongs() = unsupported

    override suspend fun recommendedPlaylists(): Outcome<List<PlaylistSummary>> {
        val account = session.cacheAccount()
        return cache.fetch("recommended:${account.catalogKey}", valid = account.valid, encode = { playlists -> playlists.map(::StoredPlaylist) },
            decode = { playlists -> playlists.map(StoredPlaylist::model) }) { account.remote(account.catalog) { recommended() } }
    }

    override suspend fun cachedRecommendedPlaylists(): Cached<List<PlaylistSummary>>? {
        val account = session.cacheAccount()
        return cache.read<List<StoredPlaylist>>("recommended:${account.catalogKey}", valid = account.valid)
            ?.mapValue { playlists -> playlists.map(StoredPlaylist::model) }
    }

    override suspend fun newSongs(): Outcome<List<Track>> {
        val account = session.cacheAccount()
        return cache.fetch("newsongs:${account.catalogKey}", valid = account.valid,
            encode = { rows -> rows.map(::StoredTrack) }, decode = { rows -> rows.map(StoredTrack::model) }) {
            account.remote(account.catalog) { newSongs() }
        }
    }

    override suspend fun cachedNewSongs(): Cached<List<Track>>? {
        val account = session.cacheAccount()
        return cache.read<List<StoredTrack>>("newsongs:${account.catalogKey}", valid = account.valid)
            ?.mapValue { rows -> rows.map(StoredTrack::model) }
    }

    override suspend fun fmNext() = unsupported
    override suspend fun fmTrash(trackId: Long) = unsupported
    override suspend fun heartMode(seedTrackId: Long, playlistId: Long) = unsupported

    override suspend fun toplists(source: String?): Outcome<List<PlaylistSummary>> {
        val account = session.catalogAccount(source) ?: return unsupported
        return cache.fetch("toplists:${account.catalogKey}", valid = account.valid,
            encode = { rows -> rows.map(::StoredPlaylist) }, decode = { rows -> rows.map(StoredPlaylist::model) }) {
            account.remote(account.catalog) { charts() }
        }
    }

    override suspend fun cachedToplists(source: String?): Cached<List<PlaylistSummary>>? {
        val account = session.catalogAccount(source) ?: return null
        return cache.read<List<StoredPlaylist>>("toplists:${account.catalogKey}", valid = account.valid)
            ?.mapValue { rows -> rows.map(StoredPlaylist::model) }
    }
}

@Singleton
internal class LiveLyricsRepository @Inject constructor(
    private val cache: LocalCache, private val session: SessionRuntime,
    private val device: DeviceMusic? = null, private val channels: LyricChannels? = null,
    private val catalog: LiveCatalogRepository? = null, private val files: LyricFiles? = null,
) : LyricsRepository {
    override val tunings get() = files?.all ?: super.tunings
    override suspend fun setOffset(trackId: Long, ms: Long) { files?.offset(trackId,ms) }

    override fun options(track: Track, query: String?): Flow<LyricSearch> = flow {
        val found = mutableListOf<LyricOption>()
        var silent = true
        var asked = false
        coroutineScope {
            val answers = (channels?.run { find(track,query?.trim()?.takeIf(String::isNotEmpty),order()) } ?: emptyFlow()).buffer(Channel.UNLIMITED).produceIn(this)
            for (first in answers) {
                // (those that answer at about the same time are put in order together)
                val batch = mutableListOf(first)
                delay(300)
                while (true) { val more = answers.tryReceive(); if (more.isSuccess) batch += more.getOrNull() else break }
                asked = true
                if (batch.any { it != null }) silent = false
                val fresh = track.inOrder(batch.filterNotNull()).filter { new -> found.none { it.id == new.id } }
                if (fresh.isNotEmpty()) { found += fresh; emit(LyricSearch(found.toList(),false)) }
            }
        }
        emit(LyricSearch(found.toList(),true,AppError.Offline.takeIf { asked && silent }))
    }.flowOn(Dispatchers.IO)

    override suspend fun choose(track: Track, option: LyricOption?): Outcome<Unit> {
        if (option == null) return keep(track,null,null)
        val found = withContext(Dispatchers.IO) { attempt { channels?.read(option) } } ?: return Outcome.Failure(AppError.Offline)
        if (!found.found()) return Outcome.Failure(AppError.Unknown("这一条没有歌词"))
        return keep(track,LyricChoice(option.id,option.source,listOf(option.song.name,option.song.artistText).filter(String::isNotBlank).joinToString(" · ")),found)
    }

    override suspend fun chooseFile(track: Track, uri: String): Outcome<Unit> {
        val (name, text) = device?.lyricFile(uri) ?: return Outcome.Failure(AppError.Unknown("无法读取这个文件"))
        val found = plainOrLrc(text,track.durationMs)
        if (!found.found()) return Outcome.Failure(AppError.Unknown("这个文件里没有歌词"))
        return keep(track,LyricChoice("$LYRIC_FILE/${System.currentTimeMillis()}",LYRIC_FILE,name),found)
    }

    private suspend fun keep(track: Track, choice: LyricChoice?, lyrics: Lyrics?): Outcome<Unit> =
        if (files?.choose(track.id,choice,lyrics,track) == true) Outcome.Success(Unit) else Outcome.Failure(AppError.Unknown("无法保存歌词"))

    private suspend fun chosen(trackId: Long): Lyrics? = files?.chosen(trackId)?.let { (choice, lyrics) ->
        last.value = session.cacheAccount().key to if (choice.source in CHANNELS) choice.source else "MusicFree"
        lyrics
    }

    private val last = MutableStateFlow<Pair<Long,String>?>(null)
    override val lyricChannel = combine(last,session.session) { hit, current ->
        hit?.takeIf { it.first == current.ownerId }?.second
    }

    override suspend fun lyrics(track: Track) = chosen(track.id)?.let { Outcome.Success(it) } ?: load(track.id,track)
    override suspend fun lyrics(trackId: Long) = chosen(trackId)?.let { Outcome.Success(it) } ?: load(trackId,null)

    // Widgets, the player and the media session can all request the same lyrics at track change.
    private val inFlight = ConcurrentHashMap<String,CompletableDeferred<Outcome<Lyrics>?>>()

    private suspend fun load(trackId: Long, track: Track?): Outcome<Lyrics> = withContext(Dispatchers.IO) {
        val account = session.cacheAccount()
        val order = channels?.order() ?: LyricSource.entries
        val key = lyricKey(account, trackId, order)
        val pending = CompletableDeferred<Outcome<Lyrics>?>()
        while (true) {
            if (!account.valid()) return@withContext Outcome.Failure(AppError.SessionExpired)
            val other = inFlight.putIfAbsent(key,pending) ?: break
            val shared = other.await() ?: continue
            if (!account.valid()) return@withContext Outcome.Failure(AppError.SessionExpired)
            if (shared != Outcome.Failure(AppError.SessionExpired)) return@withContext shared
        }
        try {
            lookup(account,key,trackId,track,order).also { pending.complete(it) }
        } finally {
            inFlight.remove(key,pending)
            // A cancelled caller leaves any other interested surface free to retry.
            pending.complete(null)
        }
    }

    private fun lyricKey(account: CacheAccount, id: Long, order: List<LyricSource>): String {
        val base = "lyrics:${account.catalogKey}:$id"
        return if (order == LyricSource.entries) base else "$base:${order.joinToString("-")}"
    }

    private suspend fun original(account: CacheAccount, trackId: Long, track: Track?): Outcome<Lyrics> {
        val platform = platformOf(trackId)
        return try {
            withTimeoutOrNull(15_000) {
                when (platform) {
                    Platform.IMPORTED -> Outcome.Success(parseLrc(""))
                    Platform.LOCAL -> Outcome.Success(device?.lyrics(trackId) ?: parseLrc(""))
                    else -> account.remote(platform) { if (track == null) lyrics(trackId) else lyrics(track) }
                }
            } ?: Outcome.Failure(AppError.Offline)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Outcome.Failure(AppError.Unknown(null)) }

    }

    private suspend fun lookup(account: CacheAccount, key: String, trackId: Long, track: Track?,
                               order: List<LyricSource>): Outcome<Lyrics> {
        val platform = platformOf(trackId)
        val primary = if (platform == Platform.MUSICFREE) LyricSource.PLUGIN else LyricSource.PLATFORM
        var own: Outcome<Lyrics> = Outcome.Success(parseLrc(""))
        var song = track
        var triedMetadata = track != null
        suspend fun fallback(sources: List<LyricSource>): LyricHit? {
            if (channels == null || sources.isEmpty() || !account.valid()) return null
            if (!triedMetadata) {
                triedMetadata = true
                song = cache.read<StoredTrack>("track:${account.key}:$trackId",valid=account.valid)?.value?.model()
                    ?: (catalog?.tracks(listOf(trackId),account) as? Outcome.Success)?.value?.singleOrNull()
            }
            return song?.takeIf { it.id == trackId }?.let { channels.resolve(it, sources, account.valid) }
        }

        // Try the sources before the original first. Never reuse a hit from another order.
        val before = order.takeWhile { it != primary }
        var found = fallback(before)
        if (found == null && primary in order && account.valid()) {
            own = original(account,trackId,track)
            found = (own as? Outcome.Success)?.value?.takeIf { it.found() }?.let { LyricHit(platform.name,it) }
        }
        if (!account.valid()) return Outcome.Failure(AppError.SessionExpired)
        if (found == null && order.isNotEmpty()) {
            cached(account,key)?.let { return Outcome.Success(it.value) }
            val after = order.drop(before.size + 1)
            found = fallback(if (primary == LyricSource.PLUGIN && primary in order) listOf(primary) + after else after)
        }
        if (!account.valid()) return Outcome.Failure(AppError.SessionExpired)
        val hit = found ?: run { last.value = null; return own }
        cache.put(key,StoredLyrics(hit.value).copy(channel=hit.channel,song=song?.takeIf { it.id == trackId && platform != Platform.LOCAL }?.let(::StoredTrack)),account.valid)
        if (!account.valid()) return Outcome.Failure(AppError.SessionExpired)
        last.value = account.key to hit.channel
        return Outcome.Success(hit.value)
    }

    private suspend fun cached(account: CacheAccount, key: String): Cached<Lyrics>? {
        val row = cache.read<StoredLyrics>(key, valid=account.valid) ?: return null
        if (!account.valid()) return null
        val result = row.mapValue(StoredLyrics::model).takeIf { it.value.found() } ?: return null
        row.value.channel?.let { last.value = account.key to it }
        return result
    }

    override suspend fun cachedLyrics(trackId: Long): Cached<Lyrics>? {
        chosen(trackId)?.let { return Cached(it,System.currentTimeMillis()) }
        val order = channels?.order() ?: LyricSource.entries
        if (order.isEmpty()) return null
        val account = session.cacheAccount()
        return cached(account, lyricKey(account, trackId, order))
    }
}

private val CHANNELS = listOf("LX","LRCLIB",LYRIC_FILE)   // (a plugin is known by its id)
