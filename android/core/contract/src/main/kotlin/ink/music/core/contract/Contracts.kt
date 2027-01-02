// Generated from docs/api-contract.md. Change the doc first, then this file.
package ink.music.core.contract

import ink.music.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** 本地账号和当前曲库。没有登录，也没有账号可以管理；名字与主线一致，方便同步。 */
interface AuthRepository {
    /** 一直是本地账号。 */
    val session: StateFlow<Session>
    /** 一直是 LOCAL。 */
    val platform: StateFlow<Platform>
    /** 当前曲库能用的功能：插件提供的部分加上 EDIT_PLAYLISTS。 */
    val features: StateFlow<Set<Feature>>
}

/** v16：本地音乐（手机里的音频文件，经 MediaStore 扫描）。歌曲 id 为负数，专辑、歌手页和歌词照常经 CatalogRepository / LyricsRepository 取。 */
interface LocalLibrary {
    val state: StateFlow<LocalState>
    /** 重新扫描：权限刚授予、用户点“重新扫描”、改了排除的文件夹之后调用。localMinSec 变化时后端自己重扫。 */
    suspend fun rescan()
    /** 扫到的所有文件夹（含排除的），按路径排序。 */
    val folders: StateFlow<List<LocalFolder>>
    suspend fun setFolderExcluded(path: String, excluded: Boolean)
    /** 用户用系统文件夹选择器授权的目录（content tree uri）；授权后能读到其中与歌曲同名的歌词文件（lrc、ttml、yrc、qrc、krc、lys、ass 等，安卓 13 起没有授权读不到）和图片。v0.28.7：其中系统曲库没有列出的 APE、AIFF 也会加入 state。 */
    val lyricTrees: StateFlow<List<String>>
    suspend fun addLyricTree(uri: String)
    suspend fun removeLyricTree(uri: String)
    /** 本地歌曲的封面：内嵌图片，没有时用同目录的 cover/folder 图片；缩到不小于 sizePx 后的图片字节，没有返回 null。 */
    suspend fun artwork(trackId: Long, sizePx: Int): ByteArray?
}

/** LX 与 MusicFree 自定义源。应用不内置任何脚本；脚本在沙盒里运行，拿不到本机文件。 */
interface AudioSources {
    val scripts: StateFlow<List<LxScript>>
    /** 当前播放缺少封面时，可请求已启用脚本的 pic 动作。 */
    suspend fun picture(track: Track): String? = null
    /** 默认脚本失败后按 lxOrder 尝试其他已启用脚本。null 为不用默认洛雪播放源。 */
    val activeId: StateFlow<String?>
    /** uri 是系统文件选择器给的 content uri。导入后自动启用（如果之前没有启用的脚本）。 */
    suspend fun importFile(uri: String): Outcome<LxScript>
    /** url 可以是脚本，也可以是 MusicFree 的插件订阅（plugins.json）：逐个导入，已有的改为更新，返回其中第一个。 */
    suspend fun importUrl(url: String): Outcome<LxScript>
    /** 用户给插件填写的内容（LxScript.variables 的 key → 值）。只存在本机，不进备份和日志。 */
    fun variables(id: String): Map<String, String> = emptyMap()
    suspend fun setVariables(id: String, values: Map<String, String>) {}
    /** 仅选择 LX 播放源。MusicFree 曲库通过 AppSettings.localSourceId 选择。 */
    suspend fun setActive(id: String?)
    suspend fun setEnabled(id: String, enabled: Boolean)
    /** 仅在新脚本验证成功后替换，保留 id。 */
    suspend fun update(id: String): Outcome<LxScript>
    /** 加载失败的脚本原样再运行一次（失败可能是网络原因，或旧版应用不兼容）。 */
    suspend fun reload(id: String): Outcome<LxScript> = Outcome.Failure(AppError.Unknown("not implemented"))
    /** 每源最近 500 条调试信息（脚本输出、联网请求、报错），密钥类内容打码，存在本机缓存目录。运行中实时更新。 */
    fun logs(id: String): StateFlow<List<String>>
    fun clearLogs(id: String)
    suspend fun remove(id: String)
}

interface UserRepository {
    /** 我喜欢的歌的 id。点喜欢时先改这里（界面马上变），再同步到账号，失败就改回来并返回错误。 */
    val likedIds: StateFlow<Set<Long>>
    suspend fun setLiked(trackId: Long, liked: Boolean): Outcome<Unit>
    suspend fun profile(): Outcome<UserProfile>
    suspend fun myPlaylists(): Outcome<List<PlaylistSummary>>          // 第一项是“我喜欢的音乐”（kind = LIKED）
    suspend fun subscribedPlaylists(): Outcome<List<PlaylistSummary>>
    // v3 缓存：只读本机，不联网，几毫秒内返回；没有缓存返回 null。对应的联网接口成功后要更新缓存。
    suspend fun cachedProfile(): Cached<UserProfile>? = null
    /** v7：听歌排行（user_record），weekly=true 最近一周，false 所有时间。 */
    suspend fun listeningRanking(weekly: Boolean): Outcome<List<RankedTrack>> = Outcome.Failure(AppError.Unknown("not implemented"))
    /** v7：我的云盘（user_cloud），分页。 */
    suspend fun cloudTracks(next: String? = null): Outcome<Page<Track>> = Outcome.Failure(AppError.Unknown("not implemented"))
    suspend fun cachedMyPlaylists(): Cached<List<PlaylistSummary>>? = null
    suspend fun cachedSubscribedPlaylists(): Cached<List<PlaylistSummary>>? = null
    /** 最近播放：本机记录和账号记录合并，按时间倒序。 */
    fun recentTracks(): Flow<List<Track>>
    /** 从最近播放里移除（可以一次多首），或清空。只改本机的记录：平台上的不动，之后也不再合并回来，再次播放时重新出现。 */
    suspend fun removeRecent(vararg trackIds: Long)
    suspend fun clearRecent()
}

interface DiscoverRepository {
    /** 手机端首页音乐卡片，按当前账号及曲库加载。 */
    suspend fun homeFeed(): Outcome<HomeFeed> = Outcome.Success(HomeFeed())
    suspend fun dailySongs(): Outcome<List<Track>>
    suspend fun recommendedPlaylists(): Outcome<List<PlaylistSummary>>
    /** v3：新歌速递（华语，参考实现 personalized_newsong）。 */
    suspend fun newSongs(): Outcome<List<Track>> = Outcome.Failure(AppError.Unknown("not implemented"))
    suspend fun cachedDailySongs(): Cached<List<Track>>? = null              // 只返回今天（早上 6 点以后）的
    suspend fun cachedRecommendedPlaylists(): Cached<List<PlaylistSummary>>? = null
    suspend fun cachedToplists(source: String? = null): Cached<List<PlaylistSummary>>? = null
    /** 私人 FM 的下一批（通常 3 首）。 */
    suspend fun fmNext(): Outcome<List<Track>>
    suspend fun fmTrash(trackId: Long): Outcome<Unit>
    /** 心动模式：以 seed 为起点，从歌单 playlistId 里智能续播。 */
    suspend fun heartMode(seedTrackId: Long, playlistId: Long): Outcome<List<Track>>
    /** source 同 SearchRepository。 */
    suspend fun toplists(source: String? = null): Outcome<List<PlaylistSummary>>
    /** v13：新歌速递的缓存。 */
    suspend fun cachedNewSongs(): Cached<List<Track>>? = null
    /** v13：雷达歌单（私人雷达、时光雷达等，按网易云给的顺序），需要登录。 */
    suspend fun radarPlaylists(): Outcome<List<PlaylistSummary>> = Outcome.Failure(AppError.Unknown("not implemented"))
    suspend fun cachedRadarPlaylists(): Cached<List<PlaylistSummary>>? = null
    /** v13：“根据《xx》为你推荐”，需要登录。 */
    suspend fun basedOnRecommendations(): Outcome<List<SeededRecs>> = Outcome.Failure(AppError.Unknown("not implemented"))
    suspend fun cachedBasedOnRecommendations(): Cached<List<SeededRecs>>? = null
    /** v13：音乐回忆（回忆坐标），需要登录。 */
    suspend fun musicMemory(trackId: Long): Outcome<MusicMemory> = Outcome.Failure(AppError.Unknown("not implemented"))
}

interface PlaylistRepository {
    suspend fun detail(id: Long): Outcome<PlaylistDetail>
    suspend fun create(name: String, private: Boolean): Outcome<PlaylistSummary>
    /** v16：只可重命名当前账号创建的普通歌单，不能修改“我喜欢的音乐”。 */
    suspend fun rename(playlistId: Long, name: String): Outcome<Unit> = Outcome.Failure(AppError.Unknown("not implemented"))
    /** v16：删除当前账号创建的普通歌单，不可删除“我喜欢的音乐”或收藏的歌单。 */
    suspend fun delete(playlistId: Long): Outcome<Unit> = Outcome.Failure(AppError.Unknown("not implemented"))
    /**
     * 返回真正新加的数量，歌单里原来就有的不算。很多首时分批发送，中途失败返回失败，已加的保留，再试一次只补没加上的。
     * 在线账号只能加自己平台的歌曲，本地账号都可以，不联网。
     */
    suspend fun addTracks(playlistId: Long, tracks: List<Track>): Outcome<Int>
    suspend fun removeTracks(playlistId: Long, trackIds: List<Long>): Outcome<Unit>
    suspend fun setSubscribed(playlistId: Long, subscribed: Boolean): Outcome<Unit>
    suspend fun cachedDetail(id: Long): Cached<PlaylistDetail>? = null
    /** 用当前曲库的插件读取链接里的歌单，复制成本地歌单。插件不支持时失败。 */
    suspend fun importPlaylist(link: String): Outcome<PlaylistSummary> = Outcome.Failure(AppError.Unknown("not implemented"))
}

interface CatalogRepository {
    suspend fun tracks(ids: List<Long>): Outcome<List<Track>>
    suspend fun album(id: Long): Outcome<AlbumDetail>
    suspend fun artist(id: Long): Outcome<ArtistDetail>
    suspend fun cachedAlbum(id: Long): Cached<AlbumDetail>? = null
    /** v7：关注 / 取消关注歌手（artist_sub）。 */
    suspend fun setArtistFollowed(id: Long, followed: Boolean): Outcome<Unit> = Outcome.Failure(AppError.Unknown("not implemented"))
    /** v7：相似歌曲（simi_song）。 */
    suspend fun similarTracks(trackId: Long): Outcome<List<Track>> = Outcome.Failure(AppError.Unknown("not implemented"))
    suspend fun cachedArtist(id: Long): Cached<ArtistDetail>? = null
}

interface SearchRepository {
    /** source 为空时用当前曲库，否则是插件的 UUID。续页必须传回同一来源。 */
    suspend fun hot(source: String? = null): Outcome<List<HotSearch>>
    suspend fun cachedHot(source: String? = null): Cached<List<HotSearch>>? = null
    suspend fun suggest(keyword: String, source: String? = null): Outcome<List<String>>
    suspend fun search(keyword: String, type: SearchType, next: String? = null, source: String? = null): Outcome<Page<SearchHit>>
    /**
     * 在本机的歌词里找歌：当前账号缓存过的、手动选定的、本机歌曲文件自带的和旁边的歌词文件。不联网，与来源无关。
     * 连在一起的在前，分散在各处的在后。本机歌曲的歌词还没有读完时先给出已找到的，续页等后面的。
     */
    suspend fun lyrics(words: String, next: String? = null): Outcome<Page<SearchHit>> = Outcome.Success(Page(emptyList(), null))
    val history: StateFlow<List<String>>          // 只存在本机，最多 20 条
    suspend fun addHistory(keyword: String)
    /** 仅删除当前账号的一条历史。 */
    suspend fun removeHistory(keyword: String)
    suspend fun clearHistory()
}

interface LyricsRepository {
    /** 有逐字歌词（yrc）就给 words，没有就只给行。结果要缓存。 */
    suspend fun lyrics(trackId: Long): Outcome<Lyrics>
    /** 优先使用播放条目的原平台引用。缺失时按歌名、歌手和时长匹配备用渠道。 */
    suspend fun lyrics(track: Track): Outcome<Lyrics> = lyrics(track.id)
    /** 调试信息中最近一次获取歌词的渠道，按当前账号隔离。 */
    val lyricChannel: Flow<String?> get() = kotlinx.coroutines.flow.flowOf(null)
    suspend fun cachedLyrics(trackId: Long): Cached<Lyrics>? = null

    /**
     * 用户调整过歌词的歌，只存在本机，不随缓存清除。choice 变化后要重新取歌词（lyrics 与 cachedLyrics 都改给选定的那一份）；
     * offsetMs 不改歌词里的时间，由显示的一方处理：歌词进度 = 播放位置 - offsetMs，跳到某一句 = 该句时间 + offsetMs。
     */
    val tunings: StateFlow<Map<Long, LyricTuning>> get() = NO_TUNINGS
    suspend fun setOffset(trackId: Long, ms: Long) {}
    /**
     * 在已启用的歌词渠道里找，[query] 为 null 时按歌名和歌手找。先回应的先给出，同一首歌在前；后来的接在后面，已给出的不再移动。
     * 最后一个值的 done 为 true。
     */
    fun options(track: Track, query: String? = null): Flow<LyricSearch> = kotlinx.coroutines.flow.flowOf(LyricSearch(emptyList(), true))
    /** 换成这一条，null 恢复自动选择；时间偏移随之归零。取不到歌词时返回失败，原来的不变。 */
    suspend fun choose(track: Track, option: LyricOption?): Outcome<Unit> = Outcome.Failure(AppError.Unknown("not implemented"))
    /** uri 是系统文件选择器给的 content uri。格式同本地歌词文件。 */
    suspend fun chooseFile(track: Track, uri: String): Outcome<Unit> = Outcome.Failure(AppError.Unknown("not implemented"))
}
private val NO_TUNINGS: StateFlow<Map<Long, LyricTuning>> = kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
fun LyricsRepository.offsetOf(trackId: Long?): Long = tunings.value[trackId]?.offsetMs ?: 0L

interface PlaybackController {
    val state: StateFlow<PlaybackState>
    fun play(queue: List<Track>, startIndex: Int, context: QueueContext)
    fun playNext(track: Track) = playNext(listOf(track))
    /** 按顺序排在当前歌曲之后。 */
    fun playNext(tracks: List<Track>)
    fun enqueue(tracks: List<Track>)
    /** 换歌（skipTo、next、previous）和跳转（seekTo）时，暂停着的播放器会接着播放；[resume] = false 时保持暂停（一起听照着对方的状态走）。 */
    fun skipTo(index: Int, resume: Boolean = true)
    fun removeAt(index: Int)
    fun move(from: Int, to: Int)
    fun toggle()
    fun next()
    fun previous()            // 上一首（随机播放时按随机顺序；没有上一首时回到开头）
    fun seekTo(positionMs: Long, resume: Boolean = true)
    fun setRepeat(mode: RepeatMode)
    fun setSleepTimer(minutes: Int?)       // null 关闭；到点后按设置 sleepWaitSong 立即暂停或播完这首再停（v15）；会关掉睡眠模式
    /**
     * v15：定时关闭里的“睡眠”（和网易云的智能关闭一样）：不倒计时，看加速度传感器，手机静止 15 分钟后判定睡着，
     * 再过 30 分钟停止播放（同样按 sleepWaitSong），然后自动关闭。打开会取消倒计时；PlaybackState.sleepMode 反映状态。
     */
    fun setSleepMode(on: Boolean) {}
    /** v9：按现在设置里的在线音质重新取当前这首的地址，从原来的位置接着播（播放页切换音质）。已下载的歌不变。 */
    fun reloadCurrent()
    /**
     * v15：换掉整个队列，但不打断正在播的这首：它必须就是 queue[currentIndex]（同一首 id），播放位置、暂停与否都不变，
     * 只换前后的歌和来源。不是同一首时等同 play。心动模式进出用（进入时不重播，退出时回到原来的歌单）。
     */
    fun replaceQueue(queue: List<Track>, currentIndex: Int, context: QueueContext) = play(queue, currentIndex, context)
    /** v19：当前账号之前播放过的队列，最近换走的在前，最多 20 个；不含正在播的，也不含私人 FM 和心动模式。 */
    val history: StateFlow<List<PastQueue>> get() = NO_HISTORY
    /** v19：换回 [history] 里的一个队列，从当时的歌和位置接着播。正在播的队列随之进入历史。 */
    fun resume(id: String) {}
    /** v19：从 [history] 里删掉一个。 */
    fun forget(id: String) {}
}

private val NO_HISTORY: StateFlow<List<PastQueue>> = kotlinx.coroutines.flow.MutableStateFlow(emptyList())

interface DownloadRepository {
    val items: StateFlow<List<DownloadItem>>
    fun isDownloaded(trackId: Long): Flow<Boolean>
    suspend fun enqueue(tracks: List<Track>, quality: Quality? = null)   // null 用设置里的下载音质
    suspend fun cancel(trackId: Long)
    /** 应用内有文件时只删应用内的，导出的那一份留下；直接存入 Music/Monaria 的下载连同文件一起删除。 */
    suspend fun delete(trackId: Long)
    /**
     * v0.28.6：把下载完成的歌曲复制到手机的 Music/Monaria 文件夹，以“歌手 - 歌名”命名，写入歌曲信息、封面与歌词。
     * null 为全部；已经在那里的跳过。离开页面后继续进行。安卓 9 及以下需要先取得存储权限。
     */
    suspend fun export(trackIds: List<Long>? = null) {}
    suspend fun cancelExport() {}
    /** 没有在导出时为 null。 */
    val exporting: StateFlow<ExportProgress?> get() = NOT_EXPORTING
    /** 每次导出结束时发出一次。取消的不发。 */
    val exported: Flow<ExportResult> get() = kotlinx.coroutines.flow.emptyFlow()
}
private val NOT_EXPORTING = kotlinx.coroutines.flow.MutableStateFlow<ExportProgress?>(null)

interface CommentRepository {
    suspend fun count(trackId: Long): Outcome<Int>
    suspend fun comments(trackId: Long, sort: CommentSort, next: String? = null): Outcome<Page<Comment>>
    /** 乐观更新由界面自己做，这里只同步到账号。 */
    suspend fun setLiked(trackId: Long, commentId: Long, liked: Boolean): Outcome<Unit>
    /** 失败时不要自动重试。 */
    suspend fun post(trackId: Long, text: String): Outcome<Comment>
    /** v7：楼层回复（参考实现 comment_floor），分页。 */
    suspend fun replies(trackId: Long, commentId: Long, next: String? = null): Outcome<Page<Comment>> = Outcome.Failure(AppError.Unknown("not implemented"))
    /** v7：回复一条评论。失败规则同 post。 */
    suspend fun reply(trackId: Long, commentId: Long, text: String): Outcome<Comment> = Outcome.Failure(AppError.Unknown("not implemented"))
    /** v13：评论第一页的缓存（comments(next = null) 成功后保存）。 */
    suspend fun cachedComments(trackId: Long, sort: CommentSort): Cached<Page<Comment>>? = null
}

interface LocalVersions {
    /** 所有来源都试过、播放不了的歌。 */
    val unavailable: StateFlow<Set<Long>>
    suspend fun candidates(track: Track): List<SongVersion>
    suspend fun remembered(track: Track): SongVersion?
    suspend fun select(track: Track, version: SongVersion?)
}

/** Local data only. The caller confirms merge or replacement before handing over the SAF URI. */
interface LocalBackup {
    suspend fun export(uri: String, includeScripts: Boolean): Outcome<Unit>
    suspend fun restore(uri: String, replace: Boolean): Outcome<Unit>
}

/**
 * 自定义封面：用户给歌曲和歌单选的图片。只存在本机，只在显示时代替原封面，不写进歌曲和歌单数据，所以随时可以恢复。
 * 键是 [songCover] 或 [listCover]，值是 file:// 地址；每次换图地址都不同。
 */
interface CustomCovers {
    val pictures: StateFlow<Map<String, String>>
    /** uri 是系统图片选择器给的 content uri。图片居中裁成正方形后存一份，不依赖原图。 */
    suspend fun set(key: String, uri: String): Outcome<Unit>
    suspend fun reset(key: String)
}
fun songCover(id: Long) = "song_$id"
fun listCover(id: Long) = "list_$id"
/** 这首歌、这张歌单要显示的封面。 */
fun Map<String, String>.coverOf(track: Track): String? = this[songCover(track.id)] ?: track.album.coverUrl
fun Map<String, String>.coverOf(list: PlaylistSummary): String? = this[listCover(list.id)] ?: list.coverUrl

interface SettingsRepository {
    val backup: LocalBackup
    val versions: LocalVersions
    val covers: CustomCovers
    val settings: StateFlow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
    suspend fun cacheSizeBytes(): Long
    suspend fun clearCache()
}
