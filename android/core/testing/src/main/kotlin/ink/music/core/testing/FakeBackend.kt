package ink.music.core.testing

import ink.music.core.contract.*
import ink.music.core.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Sample-data backend for UI work and screenshots. Same songs, playlists and lyrics as the style samples.
 * Every call answers after a short delay so loading states are visible. Nothing touches the network.
 */
class FakeBackend(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val latencyMs: Long = 120,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** What the listening record is made up of. */
    private val heard: List<Track> = SampleData.tracks,
) {
    private suspend fun <T> ok(v: T): Outcome<T> { delay(latencyMs); return Outcome.Success(v) }

    private val liked = MutableStateFlow(setOf(1L, 5L, 7L, 10L).map { SampleData.trackId(it.toInt()) }.toSet())
    private val historyFlow = MutableStateFlow(listOf("夜班便利店", "林间合唱", "雨天"))
    private val settingsFlow = MutableStateFlow(AppSettings(localSourceId = "catalog"))
    private val downloadsFlow = MutableStateFlow<List<DownloadItem>>(emptyList())
    private val recent = MutableStateFlow(listOf(12, 7, 5, 0).map { SampleData.tracks[it] })

    val record: ink.music.core.contract.ListeningRecord by lazy { FakeListeningRecord(songs = heard) }
    /** With the setting on, a DAC that has yet to be allowed. */
    val usb = object : ink.music.core.contract.UsbExclusiveOutput {
        private val allowed = MutableStateFlow(false)
        override val state = combine(settingsFlow, allowed) { settings, yes ->
            if (!settings.usbExclusive) ink.music.core.contract.UsbOutputState()
            else if (!yes) ink.music.core.contract.UsbOutputState(ink.music.core.contract.UsbOutputState.Stage.NEEDS_PERMISSION, "USB DAC")
            else ink.music.core.contract.UsbOutputState(ink.music.core.contract.UsbOutputState.Stage.ACTIVE, "USB DAC", 24, 96_000)
        }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, ink.music.core.contract.UsbOutputState())
        override fun askPermission() { allowed.value = settingsFlow.value.usbExclusive }
    }
    val local: LocalLibrary = FakeLocalLibrary(latencyMs) { settingsFlow.value.localMinSec }
    private val fakeSources = FakeAudioSources(::settleCatalog)
    val sources: AudioSources = fakeSources
    private val featuresFlow = MutableStateFlow(emptySet<Feature>())
    init { updateFeatures() }
    /** As the real sources do: the catalog in use, as long as it can be used, else the first that can. */
    private fun settleCatalog() {
        val usable = sources.scripts.value.filter { it.catalogCapable }.map { it.id }
        settingsFlow.update { s -> if (s.localSourceId in usable) s else s.copy(localSourceId = usable.firstOrNull()) }
        updateFeatures()
    }
    private fun updateFeatures() {
        featuresFlow.value = sources.scripts.value.find { it.id == settingsFlow.value.localSourceId }?.catalogFeatures.orEmpty() + Feature.EDIT_PLAYLISTS
    }
    /** Whether [source] (null: the catalog in use) can be read. Every sample plugin has the same songs. */
    private fun reads(source: String?) = (source ?: settingsFlow.value.localSourceId).let { id ->
        sources.scripts.value.any { it.id == id && it.catalogCapable }
    }
    private fun songs(source: String? = null) = if (reads(source)) SampleData.tracks else emptyList()
    private fun sheets(source: String? = null) = if (reads(source)) SampleData.recommended else emptyList()

    private val lists = SampleData.allPlaylists.filter { it.summary.isMine }.associateByTo(linkedMapOf()) { it.summary.id }
    private var nextList = -103L
    private val catalogTracks get() = SampleData.tracks + (local.state.value as? LocalState.Ready)?.tracks.orEmpty()
    private val favorites get() = catalogTracks.filter { it.id in liked.value }.let { tracks ->
        PlaylistDetail(SampleData.likedPlaylist(tracks.size).copy(coverUrl = tracks.firstOrNull()?.album?.coverUrl), tracks)
    }

    val auth = object : AuthRepository {
        override val session: StateFlow<Session> = MutableStateFlow(Session.LoggedIn(SampleData.me)).asStateFlow()
        override val platform = MutableStateFlow(Platform.LOCAL).asStateFlow()
        override val features = featuresFlow.asStateFlow()
    }

    val user = object : UserRepository {
        override val likedIds: StateFlow<Set<Long>> = liked.asStateFlow()
        override suspend fun setLiked(trackId: Long, liked: Boolean): Outcome<Unit> {
            this@FakeBackend.liked.update { if (liked) it + trackId else it - trackId }
            return ok(Unit)
        }
        override suspend fun profile() = ok(SampleData.me)
        override suspend fun myPlaylists() = ok(listOf(favorites.summary) + lists.values.map { it.summary })
        override suspend fun subscribedPlaylists() = ok(emptyList<PlaylistSummary>())
        override fun recentTracks(): Flow<List<Track>> = recent
        override suspend fun removeRecent(vararg trackIds: Long) = recent.update { list -> list.filterNot { it.id in trackIds } }
        override suspend fun clearRecent() { recent.value = emptyList() }
    }

    // each fetch of these answers a little differently (the list turned by one) and a little later, as the real
    // recommendations do: going back to the home page shows the remembered copy, then the fresh one replaces it
    private var recCalls = 0
    private var newCalls = 0
    private fun <T> List<T>.turned(k: Int) = if (isEmpty()) this else (k % size).let { drop(it) + take(it) }

    val discover = object : DiscoverRepository {
        override suspend fun dailySongs() = ok(SampleData.daily)
        override suspend fun recommendedPlaylists(): Outcome<List<PlaylistSummary>> { val items = sheets(); val k = recCalls++; delay(if (k == 0) 0 else 1500); return ok(items.turned(k)) }
        override suspend fun fmNext() = ok(listOf(5, 11, 6).map { SampleData.tracks[it] })
        override suspend fun fmTrash(trackId: Long) = ok(Unit)
        override suspend fun heartMode(seedTrackId: Long, playlistId: Long) =
            ok(SampleData.tracks.filter { it.id in liked.value }.shuffled())
        override suspend fun toplists(source: String?) = ok(sheets(source).take(3).map { it.copy(kind = PlaylistKind.TOPLIST) })
        override suspend fun newSongs(): Outcome<List<Track>> { val items = songs(); val k = newCalls++; delay(if (k == 0) 0 else 1500); return ok(items.reversed().take(10).turned(k)) }
        override suspend fun radarPlaylists() = ok(SampleData.radar)
        override suspend fun basedOnRecommendations() = ok(listOf(
            SampleData.tracks[3].let { seed -> SeededRecs("根据《${seed.name}》为你推荐", seed, SampleData.tracks.filter { it.id != seed.id }.take(6)) },
            SampleData.tracks[8].let { seed -> SeededRecs("根据《${seed.name}》为你推荐", seed, SampleData.tracks.reversed().filter { it.id != seed.id }.take(6)) },
        ))
        override suspend fun musicMemory(trackId: Long) = ok(MusicMemory(trackId, "2021.03.14",
            listOf("第一次听：2021.03.14 深夜", "相遇 1359 天", "累计播放 132 次", "听得最多的一天：2023.11.02（17 次）", "加入喜欢：2021.03.15")))
    }

    val playlists = object : PlaylistRepository {
        override suspend fun detail(id: Long): Outcome<PlaylistDetail> {
            if (id == SampleData.LIKED_ID) return ok(favorites)
            val list = lists[id] ?: SampleData.allPlaylists.firstOrNull { it.summary.id == id && !it.summary.isMine }
            return if (list != null) ok(list) else Outcome.Failure(AppError.Server(404, "歌单不存在"))
        }
        private fun save(name: String, tracks: List<Track>): PlaylistSummary {
            val summary = SampleData.summary(nextList--, name, null,
                tracks.size, PlaylistKind.NORMAL, mine = true).copy(coverUrl = tracks.firstOrNull()?.album?.coverUrl)
            lists[summary.id] = PlaylistDetail(summary, tracks)
            return summary
        }
        override suspend fun create(name: String, private: Boolean) = ok(save(name, emptyList()))
        private suspend fun manage(id: Long, name: String?): Outcome<Unit> {
            val list = lists[id] ?: return Outcome.Failure(AppError.NotAvailable(Unavailable.REMOVED))
            if (name == null) lists.remove(id)
            else if (name.isBlank()) return Outcome.Failure(AppError.Unknown(null))
            else lists[id] = list.copy(summary=list.summary.copy(name=name.trim()))
            return ok(Unit)
        }
        override suspend fun rename(playlistId: Long, name: String) = manage(playlistId,name)
        override suspend fun delete(playlistId: Long) = manage(playlistId,null)
        override suspend fun importPlaylist(link: String): Outcome<PlaylistSummary> {
            if (!reads(null)) return Outcome.Failure(AppError.NotAvailable(Unavailable.REMOVED))
            delay(600)
            val sheet = sheets().first()
            return when (val list = detail(sheet.id)) {
                is Outcome.Failure -> list
                is Outcome.Success -> ok(save(sheet.name, list.value.tracks))
            }
        }
        /** How many songs more or fewer there are then. */
        private fun edit(id: Long, change: (List<Track>) -> List<Track>): Int {
            val list = lists[id] ?: return 0
            val tracks = change(list.tracks)
            lists[id] = PlaylistDetail(list.summary.copy(trackCount = tracks.size, coverUrl = tracks.firstOrNull()?.album?.coverUrl), tracks)
            return tracks.size - list.tracks.size
        }
        override suspend fun addTracks(playlistId: Long, tracks: List<Track>): Outcome<Int> {
            if (playlistId == SampleData.LIKED_ID) liked.update { it + tracks.map(Track::id) }
            return ok(edit(playlistId) { (it + tracks).distinctBy(Track::id) })
        }
        override suspend fun removeTracks(playlistId: Long, trackIds: List<Long>): Outcome<Unit> {
            if (playlistId == SampleData.LIKED_ID) liked.update { it - trackIds.toSet() }
            edit(playlistId) { songs -> songs.filterNot { it.id in trackIds } }
            return ok(Unit)
        }
        override suspend fun setSubscribed(playlistId: Long, subscribed: Boolean) = ok(Unit)
    }

    val catalog = object : CatalogRepository {
        override suspend fun tracks(ids: List<Long>) = ok(ids.mapNotNull { id -> catalogTracks.firstOrNull { it.id == id } })
        override suspend fun album(id: Long): Outcome<AlbumDetail> {
            val tr = catalogTracks.filter { it.album.id == id }
            val a = tr.firstOrNull()?.album ?: return Outcome.Failure(AppError.Server(404, null))
            return ok(AlbumDetail(a, tr.first().artists, null, null, tr))
        }
        override suspend fun artist(id: Long): Outcome<ArtistDetail> {
            val tr = catalogTracks.filter { t -> t.artists.any { it.id == id } }
            val a = tr.firstOrNull()?.artists?.first { it.id == id } ?: return Outcome.Failure(AppError.Server(404, null))
            return ok(ArtistDetail(a, null, null, tr, tr.map { it.album.id }.distinct().size))
        }
    }

    val search = object : SearchRepository {
        // (a plugin has no list of what others search for)
        override suspend fun hot(source: String?) = ok(emptyList<HotSearch>())
        override suspend fun suggest(keyword: String, source: String?) =
            ok(songs(source).map { it.name }.filter { it.contains(keyword) }.take(6))
        override suspend fun search(keyword: String, type: SearchType, next: String?, source: String?): Outcome<Page<SearchHit>> {
            if (!reads(source)) return Outcome.Failure(AppError.NotAvailable(Unavailable.REMOVED))
            val library = songs(source)
            val recommendations = sheets(source)
            val k = keyword.lowercase()
            val hits: List<SearchHit> = when (type) {
                SearchType.TRACK -> library.filter { (it.name + it.artistText + it.album.name).lowercase().contains(k) }.map { SearchHit.T(it) }
                SearchType.PLAYLIST -> recommendations.filter { it.name.contains(keyword) }.map { SearchHit.P(it) }
                SearchType.ARTIST -> library.flatMap { it.artists }.distinct().filter { it.name.contains(keyword) }.map { SearchHit.Ar(it, null) }
                SearchType.ALBUM -> library.map { it.album to it.artists }.distinctBy { it.first.id }.filter { it.first.name.contains(keyword) }.map { SearchHit.Al(it.first, it.second) }
            }
            // Small fixture pages make the real search continuation path testable.
            val offset = if (next == null) 0 else next.toIntOrNull() ?: return ok(Page(emptyList(), null))
            if (offset !in hits.indices) return ok(Page(emptyList(), null))
            val batch = hits.drop(offset).take(4)
            val end = offset + batch.size
            return ok(Page(batch, end.toString().takeIf { end < hits.size }))
        }
        override suspend fun lyrics(words: String, next: String?): Outcome<Page<SearchHit>> {
            val wanted = LyricWords(words)
            val hits = catalogTracks.mapNotNull { track -> wanted.line(LyricWords.linesOf(SampleData.lyrics(track.id)))?.let { SearchHit.T(track, it) } }
            val offset = next?.toIntOrNull() ?: 0
            return ok(Page(hits.drop(offset).take(4), (offset + 4).takeIf { it < hits.size }?.toString()))
        }
        override val history: StateFlow<List<String>> = historyFlow.asStateFlow()
        override suspend fun addHistory(keyword: String) = historyFlow.update { (listOf(keyword) + it.filter { h -> h != keyword }).take(20) }
        override suspend fun removeHistory(keyword: String) {
            historyFlow.update { rows -> rows.filterNot { it.equals(keyword.trim(),ignoreCase=true) } }
        }
        override suspend fun clearHistory() { historyFlow.value = emptyList() }
    }

    val lyrics = object : LyricsRepository {
        private val chosen = mutableMapOf<Long, Lyrics>()
        override val tunings = MutableStateFlow<Map<Long, LyricTuning>>(emptyMap())
        override suspend fun lyrics(trackId: Long) = ok(chosen[trackId] ?: SampleData.lyrics(trackId))
        override suspend fun setOffset(trackId: Long, ms: Long) = tunings.update { it + (trackId to (it[trackId] ?: LyricTuning()).copy(offsetMs = ms.coerceIn(-MAX_LYRIC_OFFSET, MAX_LYRIC_OFFSET))) }
        // (what is asked for by other words: the same again, and nothing for "无")
        override fun options(track: Track, query: String?) = kotlinx.coroutines.flow.flow {
            delay(500)
            val rows = SampleData.lyricOptions(track).takeIf { query != "无" }.orEmpty()
            if (rows.isNotEmpty()) { emit(LyricSearch(rows.take(3), false)); delay(900) }
            emit(LyricSearch(rows, true))
        }
        override suspend fun choose(track: Track, option: LyricOption?): Outcome<Unit> {
            if (option != null && option.lyrics == null) { delay(700); return Outcome.Failure(AppError.Unknown("这一条没有歌词")) }
            return keep(track.id, option?.let { LyricChoice(it.id, it.source, it.song.name) }, option?.lyrics)
        }
        override suspend fun chooseFile(track: Track, uri: String) = keep(track.id, LyricChoice("$LYRIC_FILE/$uri", LYRIC_FILE, "歌词.lrc"), SampleData.lyrics)
        private fun keep(id: Long, choice: LyricChoice?, lyrics: Lyrics?): Outcome<Unit> {
            if (lyrics == null) chosen.remove(id) else chosen[id] = lyrics
            tunings.update { it + (id to LyricTuning(choice = choice)) }
            return Outcome.Success(Unit)
        }
    }

    val downloads = object : DownloadRepository {
        override val items: StateFlow<List<DownloadItem>> = downloadsFlow.asStateFlow()
        override fun isDownloaded(trackId: Long): Flow<Boolean> = downloadsFlow.map { l -> l.any { it.track.id == trackId && it.state == DownloadState.Done } }
        override suspend fun enqueue(tracks: List<Track>, quality: Quality?) = downloadsFlow.update { l ->
            l + tracks.filter { t -> l.none { it.track.id == t.id } }.map { DownloadItem(it, quality ?: settingsFlow.value.downloadQuality, DownloadState.Done, 9_400_000) }
        }
        override suspend fun cancel(trackId: Long) = delete(trackId)
        override suspend fun delete(trackId: Long) = downloadsFlow.update { l -> l.filter { it.track.id != trackId } }
        override val exporting = MutableStateFlow<ExportProgress?>(null)
        override val exported = kotlinx.coroutines.flow.MutableSharedFlow<ExportResult>(extraBufferCapacity = 4)
        private var export: kotlinx.coroutines.Job? = null
        override suspend fun export(trackIds: List<Long>?) {
            val waiting = downloadsFlow.value.filter { it.state == DownloadState.Done && !it.inMusic && (trackIds == null || it.track.id in trackIds) }
            export = scope.launch {
                try {
                    waiting.forEachIndexed { i, item ->
                        exporting.value = ExportProgress(i, waiting.size); delay(900)
                        downloadsFlow.update { l -> l.map { if (it.track.id == item.track.id) it.copy(inMusic = true) else it } }
                    }
                } finally { exporting.value = null }
                exported.emit(ExportResult(waiting.size, 0))
            }
        }
        override suspend fun cancelExport() { export?.cancel() }
    }

    val settings = object : SettingsRepository {
        override val backup = object : LocalBackup {
            override suspend fun export(uri: String, includeScripts: Boolean) = Outcome.Success(Unit)
            override suspend fun restore(uri: String, replace: Boolean) = Outcome.Success(Unit)
        }
        override val covers = object : CustomCovers {
            override val pictures = MutableStateFlow(emptyMap<String,String>())
            override suspend fun set(key: String, uri: String) = Outcome.Success(pictures.update { it + (key to uri) })
            override suspend fun reset(key: String) = pictures.update { it - key }
        }
        override val versions = object : LocalVersions {
            private val saved = mutableMapOf<Long,SongVersion>()
            override val unavailable = MutableStateFlow(emptySet<Long>())
            private fun onDevice(track: Track) = track.id < 0 || track.name == SampleData.tracks[3].name
            override suspend fun candidates(track: Track) =
                settingsFlow.value.playbackSources(sources.scripts.value,sources.activeId.value)
                    .filter { key -> key != "LOCAL" || onDevice(track) }.map { key -> SongVersion(key,if (key == "LOCAL") track.copy(maxQuality = Quality.STANDARD,songQuality = null) else track) }
            override suspend fun remembered(track: Track) = saved[track.id]
            override suspend fun select(track: Track, version: SongVersion?) {
                if (version == null) saved.remove(track.id) else saved[track.id] = version
            }
        }
        override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
        override suspend fun update(transform: (AppSettings) -> AppSettings) {
            val previous = settingsFlow.value.localMinSec
            settingsFlow.update(transform)
            settleCatalog()
            if (previous != settingsFlow.value.localMinSec && local.state.value is LocalState.Ready) local.rescan()
        }
        override suspend fun cacheSizeBytes() = 1_288_490_188L
        override suspend fun clearCache() {}
    }

    /** The source a song gets, as TrackResolver would go down the list: its name (null: a file here), and how good. */
    private suspend fun audio(track: Track): Pair<String?, Quality> {
        val chosen = settings.versions.remembered(track)?.source
        // a song of the phone's own plays its file, as in the real backend
        if (track.platform == Platform.LOCAL && chosen == null) return null to track.maxQuality
        val source = chosen ?: settings.versions.candidates(track).firstOrNull()?.source
        val script = sources.scripts.value.find { it.id == source }
        return if (source == Platform.LOCAL.name) source to Quality.STANDARD
            else script?.name to minOf(settingsFlow.value.streamQuality, track.topQuality(script != null))
    }
    val playback: PlaybackController = FakePlayback(clock, scope, ::audio)

    val comments = object : CommentRepository {
        private val liked = MutableStateFlow(setOf<Long>())
        override suspend fun count(trackId: Long) = ok(24_310)
        override suspend fun comments(trackId: Long, sort: CommentSort, next: String?) = ok(Page(SampleData.comments(sort).map { it.copy(liked = it.id in liked.value) }, null))
        override suspend fun setLiked(trackId: Long, commentId: Long, liked: Boolean): Outcome<Unit> {
            this.liked.update { if (liked) it + commentId else it - commentId }; return ok(Unit)
        }
        override suspend fun post(trackId: Long, text: String) = ok(Comment(System.currentTimeMillis(), SampleData.me.nickname, SampleData.me.avatarUrl, text, clock(), 0, false, null))
    }
}

/** A player that only keeps time. Good enough to drive progress bars, lyrics and the queue. */
class FakePlayback(private val clock: () -> Long, private val scope: CoroutineScope, private val audio: suspend (Track) -> Pair<String?, Quality> = { null to Quality.EXHIGH }) : PlaybackController, PlaybackRateControl {
    private val s = MutableStateFlow(
        PlaybackState(
            queue = SampleData.commute.tracks, index = 0,
            context = QueueContext(QueueContext.Type.PLAYLIST, SampleData.commute.summary.id, SampleData.commute.summary.name),
            isPlaying = true, isBuffering = false, positionMs = 67_000, positionAtElapsedMs = clock(), speed = 1f,
            durationMs = SampleData.commute.tracks[0].durationMs, bufferedMs = 120_000, repeat = RepeatMode.ALL,
            sleepTimerEndsAtElapsedMs = null, quality = Quality.EXHIGH, error = null,
        )
    )
    override val state: StateFlow<PlaybackState> = s.asStateFlow()
    private val selectedRate = MutableStateFlow(1f)
    override val playbackRate: StateFlow<Float> = selectedRate.asStateFlow()
    // every song that starts first buffers for a moment, as a stream does (so the buffering look can be seen)
    private var bufferUntil = 0L

    init {
        scope.launch {
            var heard: Long? = null
            while (isActive) {
                delay(250)
                s.value.current?.id.let { if (it != heard) { heard = it; reloadCurrent() } }
                if (s.value.isBuffering && clock() >= bufferUntil) s.update { it.copy(isBuffering = false, speed = selectedRate.value, positionAtElapsedMs = clock(), bufferedMs = it.durationMs) }
                val st = s.value
                if (st.isPlaying && position(st) >= st.durationMs) advance(auto = true)
                val end = st.sleepTimerEndsAtElapsedMs
                if (end != null && clock() >= end) s.update { freeze(it).copy(isPlaying = false, sleepTimerEndsAtElapsedMs = null) }
            }
        }
    }

    private fun snapshot() = freeze(s.value).copy(isPlaying = false, isBuffering = false, speed = 0f)

    private fun position(st: PlaybackState) =
        if (st.isPlaying) st.positionMs + ((clock() - st.positionAtElapsedMs) * st.speed).toLong() else st.positionMs
    private fun freeze(st: PlaybackState) = st.copy(positionMs = position(st).coerceAtMost(st.durationMs), positionAtElapsedMs = clock())
    private fun at(index: Int, st: PlaybackState): PlaybackState {
        bufferUntil = clock() + 1600
        return st.copy(
            index = index, positionMs = 0, positionAtElapsedMs = clock(),
            durationMs = st.queue.getOrNull(index)?.durationMs ?: 0, error = null,
            isBuffering = index >= 0, speed = if (index >= 0) 0f else st.speed, bufferedMs = 0,
        )
    }
    private fun advance(auto: Boolean) = s.update { now ->
        if (now.queue.isEmpty()) return@update now
        // a paused player goes on with the new song
        val st = now.copy(isPlaying = true)
        when {
            auto && st.repeat == RepeatMode.ONE -> at(st.index, st)
            st.repeat == RepeatMode.SHUFFLE && st.queue.size > 1 -> at((st.queue.indices - st.index).random(), st)
            else -> at((st.index + 1) % st.queue.size, st)
        }
    }

    override fun reloadCurrent() {
        val t = s.value.current ?: return
        scope.launch {
            val (source, quality) = audio(t)
            s.update { st -> if (st.current?.id == t.id) freeze(st).copy(quality = quality, lxSource = source,
                fromFile = source == Platform.LOCAL.name || source == null && t.platform == Platform.LOCAL) else st }
        }
    }

    private fun startQueue(st: PlaybackState, queue: List<Track>, index: Int, context: QueueContext): PlaybackState =
        if (queue.isEmpty()) at(-1, st.copy(queue = queue, context = context, isPlaying = false))
        else at(index.coerceIn(queue.indices), st.copy(queue = queue, context = context, isPlaying = true))

    override fun play(queue: List<Track>, startIndex: Int, context: QueueContext) {
        keep(context, queue)
        s.update { startQueue(it, queue, startIndex, context) }
    }
    override fun replaceQueue(queue: List<Track>, currentIndex: Int, context: QueueContext) {
        keep(context, queue)
        s.update { st ->
            if (currentIndex in queue.indices && st.queue.getOrNull(st.index)?.id == queue[currentIndex].id) st.copy(queue = queue, index = currentIndex, context = context)
            else startQueue(st, queue, currentIndex, context)
        }
    }

    // the queues played before, as the real player keeps them
    private class Kept(val key: String, val state: PlaybackState, val shown: PastQueue)
    private val kept = MutableStateFlow(listOf(
        QueueContext(QueueContext.Type.CUSTOM, null, "独立新声 · 周榜") to SampleData.daily,
        QueueContext(QueueContext.Type.ALBUM, 7001L, "夏日短波") to SampleData.tracks.takeLast(4),
    ).mapIndexed { i, (context, songs) -> past(context, s.value.copy(queue = songs, index = 1, context = context, positionMs = 42_000), (i + 1) * 5 * 3_600_000L) })
    private val historyFlow = MutableStateFlow(kept.value.map(Kept::shown))
    override val history: StateFlow<List<PastQueue>> = historyFlow.asStateFlow()

    private fun past(context: QueueContext, st: PlaybackState, ago: Long = 0): Kept = Kept(
        queueKey(context) { st.queue.map(Track::id) }.orEmpty(), st,
        PastQueue(java.util.UUID.randomUUID().toString(), context, st.queue.size, st.queue[st.index.coerceIn(st.queue.indices)], System.currentTimeMillis() - ago))
    private fun show(list: List<Kept>) { kept.value = list; historyFlow.value = list.map(Kept::shown) }
    private fun keep(next: QueueContext, songs: List<Track>) {
        val st = snapshot(); val was = st.context
        val to = queueKey(next) { songs.map(Track::id) }
        val key = was?.let { c -> queueKey(c) { st.queue.map(Track::id) } }
        val out = if (was == null || key == null || key == to || st.queue.isEmpty()) emptyList() else listOf(past(was, st))
        show((out + kept.value.filter { it.key != key && it.key != to }).take(20))
    }
    override fun resume(id: String) {
        val found = kept.value.firstOrNull { it.shown.id == id }?.state ?: return
        play(found.queue, found.index, found.context!!)
        seekTo(found.positionMs)
    }
    override fun forget(id: String) = show(kept.value.filter { it.shown.id != id })
    override fun playNext(tracks: List<Track>) = s.update { it.copy(queue = it.queue.toMutableList().apply { addAll((it.index + 1).coerceAtMost(size), tracks) }) }
    override fun enqueue(tracks: List<Track>) = s.update { it.copy(queue = it.queue + tracks) }
    override fun skipTo(index: Int, resume: Boolean) = s.update { at(index, it.copy(isPlaying = resume || it.isPlaying)) }
    override fun removeAt(index: Int) = s.update { st ->
        if (index == st.index || st.queue.size < 2) st
        else st.copy(queue = st.queue.filterIndexed { i, _ -> i != index }, index = if (index < st.index) st.index - 1 else st.index)
    }
    override fun move(from: Int, to: Int) = s.update { st ->
        val q = st.queue.toMutableList(); val cur = q[st.index]; q.add(to, q.removeAt(from))
        st.copy(queue = q, index = q.indexOf(cur))
    }
    override fun toggle() = s.update { freeze(it).copy(isPlaying = !it.isPlaying) }
    override fun next() = advance(auto = false)
    override fun previous() = s.update { st ->
        if (st.queue.isEmpty()) st.copy(positionMs = 0, positionAtElapsedMs = clock())
        else at((st.index - 1 + st.queue.size) % st.queue.size, st.copy(isPlaying = true))
    }
    override fun seekTo(positionMs: Long, resume: Boolean) = s.update { it.copy(positionMs = positionMs.coerceIn(0, it.durationMs), positionAtElapsedMs = clock(), isPlaying = it.isPlaying || resume && it.queue.isNotEmpty()) }
    override fun setPlaybackRate(rate: Float) {
        val supported = validPlaybackRate(rate) ?: return
        s.update { freeze(it).copy(speed = if (it.isBuffering) 0f else supported) }
        selectedRate.value = supported
    }
    override fun setRepeat(mode: RepeatMode) = s.update { it.copy(repeat = mode) }
    override fun setSleepTimer(minutes: Int?) = s.update { it.copy(sleepTimerEndsAtElapsedMs = minutes?.let { m -> clock() + m * 60_000L }, sleepMode = false) }
    override fun setSleepMode(on: Boolean) = s.update { it.copy(sleepMode = on, sleepTimerEndsAtElapsedMs = null) }
}
