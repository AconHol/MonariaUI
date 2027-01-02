// Generated from docs/api-contract.md. Change the doc first, then this file.
package ink.music.core.model

// ---------- 结果和错误 ----------
sealed interface Outcome<out T> {
    data class Success<T>(val value: T) : Outcome<T>
    data class Failure(val error: AppError) : Outcome<Nothing>
}

sealed interface AppError {
    data object Offline : AppError                                    // 没网
    data object SessionExpired : AppError                             // 读取途中换了曲库，结果作废
    data object RateLimited : AppError                                // 太频繁
    data class NotAvailable(val reason: Unavailable) : AppError       // 无版权、需要 VIP 等
    data class Server(val code: Int, val message: String?) : AppError
    data class Unknown(val cause: String?) : AppError
}

enum class Unavailable { NO_COPYRIGHT, VIP_ONLY, PAID_ALBUM, REGION, REMOVED }

// ---------- v16 平台 ----------
/**
 * 歌曲、歌单、专辑、歌手来自哪里。LOCAL 是本机媒体和本地歌单，MUSICFREE 是插件曲库。本分支没有平台的接口和账号，
 * NETEASE、QQ、KUGOU、IMPORTED 只用来标明一首歌的 id 属于谁：洛雪音源按它取播放链接，从完整版备份恢复的歌曲也带着它。
 */
enum class Platform { NETEASE, QQ, LOCAL, KUGOU, MUSICFREE, IMPORTED }

/**
 * id 按平台分段，界面和存储里的 Long id 因此不会撞车：网易云原样（正数，小于 QQ_ID_BASE）；QQ 音乐是 QQ 的数字 id
 * 加 QQ_ID_BASE（歌曲 songid、歌单 dissid、专辑 albumid、歌手 singerid、账号 uin、排行榜 topId 都一样）；本地是负数。
 * QQ 里不是数字的 id（mid、评论 id）由后端自己映射。
 */
const val QQ_ID_BASE = 1L shl 44
/** 酷狗数字 id（audio_id、album_id、author_id、specialid、userid）均须小于 2^44。非数字歌单使用持久映射。 */
const val KUGOU_ID_BASE = 2L shl 44
/** 音源 UUID、实体种类及插件 id 组成稳定索引。 */
const val MUSICFREE_ID_BASE = 3L shl 44
const val IMPORTED_ID_BASE = 4L shl 44
fun platformOf(id: Long): Platform = when {
    id < 0 -> Platform.LOCAL
    id < QQ_ID_BASE -> Platform.NETEASE
    id < KUGOU_ID_BASE -> Platform.QQ
    id < MUSICFREE_ID_BASE -> Platform.KUGOU
    id < IMPORTED_ID_BASE -> Platform.MUSICFREE
    else -> Platform.IMPORTED
}
val Track.platform: Platform get() = platformOf(id)
val UserProfile.platform: Platform get() = platformOf(id)

/** 本地账号（不登录任何平台）的 id；它的 platform 为 LOCAL。 */
const val LOCAL_ACCOUNT_ID = -1L

/** 只有部分曲库有的功能。界面按 AuthRepository.features（当前曲库）显示或隐藏入口和首页栏目，按 track.platform.features 显示歌曲的评论、相似歌曲。 */
enum class Feature {
    FM, HEART_MODE, RADAR, BASED_ON, MUSIC_MEMORY, LISTEN_RANKING, CLOUD,
    DAILY, NEW_SONGS, TOPLISTS, RECOMMENDED_PLAYLISTS, COMMENTS, COMMENT_POST, WORD_LYRICS,
    FOLLOW_ARTIST, SIMILAR, EDIT_PLAYLISTS, SUBSCRIBE_PLAYLIST,
}

/** 歌曲自身的平台能提供的功能（评论、相似歌曲、歌手关注）。没有平台接口，所以都没有；界面照常询问，入口因此隐藏。 */
val Platform.features: Set<Feature> get() = emptySet()

// ---------- v16 本地音乐 ----------
sealed interface LocalState {
    /** 没有读取音频的权限：界面请求 READ_MEDIA_AUDIO（33+）或 READ_EXTERNAL_STORAGE，授予后调 rescan()。 */
    data object NeedsPermission : LocalState
    data class Scanning(val found: Int) : LocalState
    /** 扫描结果（已去掉排除的文件夹和短于 localMinSec 的），按标题排序。info 按歌曲 id 给出标签和文件信息；标签在扫描后陆续读出，读到新的会再发一次。 */
    data class Ready(val tracks: List<Track>, val info: Map<Long, LocalInfo> = emptyMap()) : LocalState
}
data class LocalFolder(val path: String, val trackCount: Int, val excluded: Boolean)

/** 本地歌曲的标签（文件里的优先，没有的取 MediaStore）和文件信息。没有的项是 null、空或 0。 */
data class LocalInfo(
    val albumArtist: String? = null, val disc: Int? = null, val number: Int? = null, val total: Int? = null,
    val date: String? = null,                 // “2023” 或 “2023-05-01”
    val genres: List<String> = emptyList(),
    val composer: String? = null, val lyricist: String? = null, val arranger: String? = null,
    val label: String? = null, val copyright: String? = null, val isrc: String? = null, val language: String? = null,
    val bpm: Int? = null, val comment: String? = null, val gain: ReplayGain? = null,
    val codec: String? = null, val sampleRate: Int = 0, val bits: Int = 0, val channels: Int = 0, val bitrate: Long = 0,
    val sizeBytes: Long = 0, val folder: String = "", val fileName: String = "", val addedMs: Long = 0,
) {
    val year: Int? get() = date?.take(4)?.toIntOrNull()
}

/** 回放增益标签：单位 dB，峰值 1 为满幅。 */
data class ReplayGain(val trackDb: Float? = null, val trackPeak: Float? = null, val albumDb: Float? = null, val albumPeak: Float? = null)
/** 音量均衡：不调整、每首一样响、有专辑增益标签的本地歌曲保留专辑内的强弱（其他歌曲同“每首一样响”）。 */
enum class GainMode { OFF, TRACK, ALBUM }

/** 本地音乐里歌曲的顺序。 */
enum class LocalSort { TITLE, ARTIST, ALBUM, ADDED, YEAR, DURATION }

/** 歌单页里歌曲的顺序（每个歌单各记一份）。DEFAULT：歌单自己的顺序。按名称时中文按拼音，与英文混排。 */
enum class SongSort { DEFAULT, TITLE, ARTIST, ALBUM, DURATION }

/** 可排序、逐项启用的全局歌词渠道。文件标签与同目录歌词归 PLATFORM。 */
enum class LyricSource { PLATFORM, PLUGIN, LX, LRCLIB }

// ---------- v16 洛雪音源 ----------
/** Local account version selection. A source key is a platform name or an installed script UUID. */
data class SongVersion(val source: String, val song: Track)
val Track.sourceKey: String get() = if (platform == Platform.MUSICFREE) ref?.substringBefore(':') ?: platform.name else platform.name

enum class SourceType { LX, MUSICFREE }

/** 两类脚本共用一份清单。methods 是兼容旧名称的 MusicFree 方法或 LX 的 musicUrl。 */
data class LxScript(
    val id: String,
    val name: String,
    val description: String?,
    val version: String?,
    val author: String?,
    val homepage: String?,
    val platforms: Set<Platform>,     // 脚本支持、本应用能用的平台（wy → NETEASE，tx → QQ）
    val status: LxStatus,
    val updateNote: String? = null,   // 脚本发出的更新提示（updateAlert 的 log），没有就是 null
    val updateUrl: String? = null,
    val type: SourceType = SourceType.LX,
    val methods: Set<String> = setOf("musicUrl"),
    /** LX 的 lyric 能力独立于播放能力，LOCAL 仅传歌名、歌手、专辑和时长。 */
    val lyricPlatforms: Set<Platform> = emptySet(),
    val enabled: Boolean = true,
    /** Native keys keep kw and mg distinct within IMPORTED. */
    val musicKeys: Set<String> = emptySet(),
    val lyricKeys: Set<String> = emptySet(),
    val pictureKeys: Set<String> = emptySet(),
    /** MusicFree 插件要用户填写的内容（userVariables）。 */
    val variables: List<SourceVariable> = emptyList(),
) {
    val available get() = status == LxStatus.Ready && enabled
    val catalogFeatures get() = buildSet {
        if (available && type == SourceType.MUSICFREE) {
            if ("getTopLists" in methods && "getTopListDetail" in methods) add(Feature.TOPLISTS)
            if ("getRecommendSheetsByTag" in methods && "getMusicSheetInfo" in methods) add(Feature.RECOMMENDED_PLAYLISTS)
        }
    }
    val catalogCapable get() = available && type == SourceType.MUSICFREE &&
        ("search" in methods || "importMusicSheet" in methods || catalogFeatures.isNotEmpty())
}
/** 插件要用户填写的一项，如服务器地址。secret 为密码类，界面不明文显示。 */
data class SourceVariable(val key: String, val name: String, val hint: String? = null, val secret: Boolean = false)

sealed interface LxStatus {
    data object Loading : LxStatus
    data object Ready : LxStatus
    /** message 是界面有中英文的固定说明，detail 是脚本自己的报错（一行）。 */
    data class Failed(val message: String, val detail: String? = null) : LxStatus
}

data class Page<T>(val items: List<T>, val next: String?)   // next 为 null 表示没有更多

/** v3：上次成功读到的数据，存在本机磁盘。savedAtMs 是保存时间（System.currentTimeMillis）。 */
data class Cached<T>(val value: T, val savedAtMs: Long)

// ---------- 曲库 ----------
data class ArtistRef(val id: Long, val name: String)
data class AlbumRef(val id: Long, val name: String, val coverUrl: String?)

enum class Quality { STANDARD, HIGHER, EXHIGH, LOSSLESS, HIRES }    // 对应 level: standard/higher/exhigh/lossless/hires

/** VIP：完整播放（标准音质）需要会员；只有下载或更高音质需要会员的歌是 FREE。PAID：只能单独购买。 */
enum class Fee { FREE, VIP, PAID, NO_COPYRIGHT }

/** MusicFree 条目的 LX 对应平台，未知曲库不向 LX 发送请求。 */
val Track.lxKey: String? get() = when (lxPlatform) {
    Platform.NETEASE -> "wy"
    Platform.QQ -> "tx"
    Platform.KUGOU -> "kg"
    Platform.LOCAL -> "local"
    Platform.IMPORTED -> when (ref?.substringBefore(':')) {
        "KUWO" -> "kw"
        "MIGU" -> "mg"
        else -> null
    }
    else -> null
}

fun LxScript.canResolve(track: Track) = if (musicKeys.isEmpty()) track.lxPlatform in platforms else track.lxKey in musicKeys

val Track.lxPlatform: Platform get() = if (platform != Platform.MUSICFREE) platform else when (ref?.split(':',limit = 3)?.getOrNull(1)) {
    "wy" -> Platform.NETEASE
    "tx" -> Platform.QQ
    "kg" -> Platform.KUGOU
    else -> Platform.MUSICFREE
}

/** ref 在酷狗为 audio hash:album_audio_id（后者同 MixSongID，缺失时为 0），在本地为 content URI，在 QQ 为 songmid，在 MusicFree 为音源 UUID:LX 平台键（未知为 -）:原始 id。 */
data class Track(
    val id: Long,
    val name: String,
    val artists: List<ArtistRef>,
    val album: AlbumRef,
    val durationMs: Long,
    val fee: Fee,
    val maxQuality: Quality,          // 账号能拿到的最高音质，界面显示“SQ”等标签
    val playable: Boolean,            // false 时列表置灰
    val unavailable: Unavailable?,    // playable=false 时的原因
    val trialOnly: Boolean = false,   // 只能听试听片段
    val translation: String? = null,  // v12：歌名的译名或别名（网易云 tns / alia），没有就是 null
    val ref: String? = null,          // v16：平台自己的字符串 id（QQ 音乐的 songmid；本地歌曲的 content uri），界面不用
    val songQuality: Quality? = null, // v0.28.2：这首歌在平台上的最高音质，不论账号有没有会员；null 不知道
) {
    val artistText: String get() = artists.joinToString(" / ") { it.name }
}

/** The best quality [this] can be asked for: the account's, or with a custom source in use ([custom]) whatever the song has. */
fun Track.topQuality(custom: Boolean): Quality = if (!custom) maxQuality else
    maxOf(maxQuality, songQuality ?: if (platform == Platform.NETEASE) Quality.HIRES else maxQuality)

enum class PlaylistKind { NORMAL, LIKED, DAILY, ALBUM, TOPLIST }

data class PlaylistSummary(
    val id: Long,
    val name: String,
    val coverUrl: String?,
    val creatorName: String,
    val creatorAvatarUrl: String?,
    val trackCount: Int,
    val playCount: Long,
    val description: String?,
    val kind: PlaylistKind,
    val isMine: Boolean,
    val isSubscribed: Boolean,
)

data class PlaylistDetail(val summary: PlaylistSummary, val tracks: List<Track>)   // 一次给全部曲目（后端负责分批拉取）

data class AlbumDetail(val album: AlbumRef, val artists: List<ArtistRef>, val publishTime: Long?, val description: String?, val tracks: List<Track>)
data class ArtistDetail(
    val artist: ArtistRef, val avatarUrl: String?, val briefDesc: String?, val hotSongs: List<Track>, val albumCount: Int,
    // v6：歌手页的详细信息（都有默认值）
    val alias: List<String> = emptyList(),          // 别名、译名
    val musicCount: Int = 0, val mvCount: Int = 0,
    val fans: Long? = null,                         // 粉丝数，拿不到就是 null
    val albums: List<AlbumBrief> = emptyList(),     // 最新的专辑，最多 30 张，按发行时间倒序
    val intro: List<IntroSection> = emptyList(),    // 详细介绍（“艺人介绍”“演艺经历”等分段）
    val followed: Boolean = false,                  // v7：当前账号是否关注了这个歌手
)
data class AlbumBrief(val album: AlbumRef, val publishTime: Long?, val trackCount: Int)
data class IntroSection(val title: String, val text: String)

// ---------- 用户 ----------
data class UserProfile(
    val id: Long,
    val nickname: String,
    val avatarUrl: String?,
    val vipLabel: String?,        // 例如 “黑胶 VIP”，没有就是 null
    val level: Int?,
    val city: String?,
    val follows: Int,
    val followers: Int,
    val listenCount: Int,         // 累计听歌数
)

sealed interface Session {
    data object Unknown : Session
    data class LoggedIn(val profile: UserProfile) : Session   // 只有本地账号，一直在用
}

// ---------- 搜索 ----------
data class HomeFeed(
    val songs: List<Track> = emptyList(),
    val playlists: List<PlaylistSummary> = emptyList(),
    val charts: List<PlaylistSummary> = emptyList(),
)

data class HotSearch(val word: String, val label: String?, val score: Long)      // label: “热”“新” 或 null
enum class SearchType { TRACK, PLAYLIST, ARTIST, ALBUM }
sealed interface SearchHit {
    data class T(val track: Track, val line: FoundLine? = null) : SearchHit   // line：按歌词找到时，命中的那一句
    data class P(val playlist: PlaylistSummary) : SearchHit
    data class Ar(val artist: ArtistRef, val avatarUrl: String?) : SearchHit
    data class Al(val album: AlbumRef, val artists: List<ArtistRef>) : SearchHit
}

/** 含有所找的字的一句歌词，marks 是它们在 text 里的位置。 */
data class FoundLine(val text: String, val marks: List<IntRange>)

// ---------- 歌词 ----------
data class LyricWord(val startMs: Long, val durationMs: Long, val text: String)
data class LyricLine(val startMs: Long, val durationMs: Long, val text: String, val words: List<LyricWord>?)  // words 为 null 表示没有逐字时间
data class Lyrics(
    val lines: List<LyricLine>,
    val translation: List<LyricLine>?,   // 和 lines 按时间对齐
    val credits: List<String>,           // 作词、作曲等信息行，单独给，不放进 lines
    val isPureMusic: Boolean,
)

/** 换歌词时可选的一条：[source] 是渠道（平台名、插件 id、LX、LRCLIB），[song] 是它所属的歌。[lyrics] 为 null 时选中后再取。 */
data class LyricOption(val source: String, val song: Track, val lyrics: Lyrics? = null) { val id get() = "$source/${song.id}" }
/** 换歌词时找到的。[done] 之前还会有更多；全部渠道都没有回应时有 [error]。 */
data class LyricSearch(val options: List<LyricOption>, val done: Boolean, val error: AppError? = null)
/** 用户为一首歌选定的歌词。[id] 每换一次都不同（同一条除外），[name] 是歌名和歌手，或文件名。 */
data class LyricChoice(val id: String, val source: String, val name: String)
/** 用户对一首歌的歌词做的调整。[offsetMs] 为正时歌词延后，为负时提前；[choice] 为 null 时自动选择歌词。 */
data class LyricTuning(val offsetMs: Long = 0, val choice: LyricChoice? = null)
/** LyricChoice.source：从文件导入的歌词。 */
const val LYRIC_FILE = "FILE"
/** 时间偏移的上限（前后各）。 */
const val MAX_LYRIC_OFFSET = 60_000L

// ---------- 播放 ----------
enum class RepeatMode { ALL, ONE, SHUFFLE }

data class QueueContext(val type: Type, val id: Long?, val title: String) {
    enum class Type { PLAYLIST, ALBUM, ARTIST, DAILY, LIKED, SEARCH, RECENT, FM, HEART, CUSTOM }
}

/** 换到别的列表之前播放过的队列：[track] 是停在的那首，[atMs] 是换走的时间（毫秒时间戳）。 */
data class PastQueue(val id: String, val context: QueueContext, val count: Int, val track: Track, val atMs: Long)

/**
 * 历史里区分两个队列是不是同一个列表：有 id 的按来源和 id，最近播放只算一个，其余按标题和歌曲。
 * 私人 FM、心动模式和没有来源的单曲不进历史，返回 null。
 */
fun queueKey(context: QueueContext, trackIds: () -> List<Long>): String? = when {
    context.type == QueueContext.Type.FM || context.type == QueueContext.Type.HEART -> null
    context.id != null -> "${context.type}:${context.id}"
    context.type == QueueContext.Type.RECENT -> "RECENT"
    else -> trackIds().takeIf { it.size > 1 }?.let { "${context.type}:${context.title}:${it.hashCode()}" }
}

data class PlaybackState(
    val queue: List<Track>,
    val index: Int,                       // -1 表示队列为空
    val context: QueueContext?,
    val isPlaying: Boolean,               // 在播放，或者按了播放正在缓冲（缓冲不算暂停；这时 speed 为 0）
    val isBuffering: Boolean,
    val positionMs: Long,                 // 在 positionAtElapsedMs 这一刻的位置
    val positionAtElapsedMs: Long,        // SystemClock.elapsedRealtime()
    val speed: Float,                     // 播放时界面按 speed 插值
    val durationMs: Long,
    val bufferedMs: Long,
    val repeat: RepeatMode,
    val sleepTimerEndsAtElapsedMs: Long?, // null 表示没开定时
    val quality: Quality?,                // 当前这首实际播放的音质
    val error: AppError?,                 // 例如这首不能播，已自动跳过
    val sleepMode: Boolean = false,       // v15：定时关闭选了“睡眠”（静止检测）
    val upNext: List<Int>? = null,        // 接下来真正要播的队列下标（随机时是打乱后的顺序）；null 表示不知道
    val lxSource: String? = null,         // v16：当前这首的播放链接来自洛雪源时为脚本名，否则 null
    val fromFile: Boolean = false,        // 当前这首正在播放手机里的文件（本地歌曲、已下载的歌）
) {
    val current: Track? get() = queue.getOrNull(index)
    /** 本地歌曲播放自己的文件时没有别的音质可换；本地账号给它选了在线版本时可以换。 */
    val canChooseQuality: Boolean get() = current?.platform != Platform.LOCAL || quality != null && !fromFile
}

// ---------- 下载 ----------
sealed interface DownloadState {
    data object Queued : DownloadState
    data class Running(val progress: Float) : DownloadState
    data object Done : DownloadState
    data class Failed(val error: AppError) : DownloadState
    /** 下载完成过，但文件已不在（在别处删除或移走），可以重新下载。 */
    data object Missing : DownloadState
}
/** [inMusic]：手机的 Music/Monaria 文件夹里有这首歌的文件（下载时直接存入，或之后导出）。 */
data class DownloadItem(val track: Track, val quality: Quality, val state: DownloadState, val sizeBytes: Long?, val inMusic: Boolean = false)
/** 正在导出：已处理的首数与总数；刚开始、还没有数出来时 total 为 0。 */
data class ExportProgress(val done: Int, val total: Int)
data class ExportResult(val saved: Int, val failed: Int)

// ---------- 设置 ----------
enum class ThemeId { A, C, D }
enum class Transition { INK, ANIM, NONE }       // A 的切换效果：刷屏过渡 / 动画过渡 / 不要效果
enum class DownloadPlace { APP, MUSIC }          // 下载存放的位置：应用内（其他应用看不到）/ 手机的 Music/Monaria 文件夹
enum class LyricTag { OFF, LINE, WORD }          // 存入 Music/Monaria 的歌曲文件里写入的歌词：不写入 / 逐行 LRC / 逐字 LRC
enum class AppLanguage { SYSTEM, ZH, EN }        // 界面语言；SYSTEM 跟随系统（中文以外都用英文）
enum class EinkMode { AUTO, ON, OFF }            // 墨水屏优化；AUTO 表示识别到墨水屏机型时打开

data class AppSettings(
    val theme: ThemeId = ThemeId.A,
    val coverTint: Boolean = true,
    val backlight: Boolean = false,
    val partialRefresh: Boolean = true,
    val transition: Transition = Transition.INK,
    val autoFullRefreshEvery: Int = 0,          // 0 关；N 表示每 N 次换页全刷一次
    val streamQuality: Quality = Quality.EXHIGH,
    val downloadQuality: Quality = Quality.LOSSLESS,
    val cacheWhilePlaying: Boolean = true,
    val cacheLimitMb: Int = 2048,
    val pauseOnUnplug: Boolean = true,
    val wordByWordLyrics: Boolean = true,
    val showTranslation: Boolean = true,       // v5：默认开启
    val lockscreenLyrics: Boolean = false,
    val downloadOnWifiOnly: Boolean = true,
    val fontScale: Float = 1f,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val eink: EinkMode = EinkMode.AUTO,
    val trueScreen: Boolean = false,           // v4：真实屏幕模拟（A 16 级灰度，C 8 级灰阶像素，D 彩色点阵），需要 Android 13+
    val inkOnImages: Boolean = false,          // v5：A 的整屏墨色是否也盖在封面图片上
    val iconStyle: IconStyle = IconStyle.THEME, // v6：图标风格
    val einkFlash: Boolean = true,             // v7：墨水屏模式下换页、局部变化时先反色闪一下（像墨水屏的局部刷新）
    val ditherEffects: Boolean = true,         // v7：二值插值的阴影和模糊（只有墨点和底色两种颜色）
    val imageReveal: Boolean = true,           // v7：图片加载出来时按屏幕方式显出
    val playlistOrder: PlaylistOrder = PlaylistOrder.DEFAULT,  // v8：“我的”里歌单的顺序
    val inkMorph: Boolean = true,              // v10：电子纸上元素替换时，墨迹先散开再聚成新的（关掉用原来的淡入淡出）
    val edgeDissolve: Boolean = true,          // v12：电子纸上内容滚到顶栏/底栏边缘时溶解消失（false：直接裁切）
    val motionBlur: Boolean = false,           // v12：快速滚动和换页时加一点动态模糊
    val deviceSim: Boolean = false,            // v12：真仿真：按真实设备的刷新率、残影和刷新方式显示
    val desktopLyrics: Boolean = false,        // v12：桌面歌词悬浮窗
    val persistentNotification: Boolean = false, // v13：暂停后通知也常驻（不能划掉），直到退出或清空队列
    val sleepDetection: Boolean = false,       // v13（v15 起不再使用，睡眠改为定时关闭里的一个选项，见 PlaybackController.setSleepMode）
    val lcdColor: Boolean = false,             // v14：C 灰阶液晶改为彩色像素（false：原来的黑白灰阶）
    val desktopLyricStyle: DesktopLyricStyle = DesktopLyricStyle(),  // v14：桌面歌词外观
    /**
     * v14：三种显示模式各自的显示设置。切换模式时，界面把当前模式的显示设置存进这里，再把目标模式的取出来
     * 放回上面的平铺字段（平铺字段始终是“当前模式”的值）。没有存过的模式用 DisplayPrefs() 的默认值。
     */
    val themeDisplay: Map<ThemeId, DisplayPrefs> = emptyMap(),
    val sleepWaitSong: Boolean = false,        // v15：定时关闭（倒计时和睡眠）到点后播完当前这首再停；false 立即暂停
    val uiDpi: Int = 0,                        // v0.17：应用内 DPI（显示大小）；0 跟随系统
    val inkGlow: Boolean = false,              // v0.18：背景墨色噪点随音乐律动（v0.19 起为“墨点律动”，原墨痕光团）
    val motionInk: Boolean = false,            // v0.18：墨迹消散/出现的轨迹跟随手机方位（陀螺仪）和晃动（加速度计）
    val coverDust: Boolean = false,            // v0.18：电子纸播放时封面边缘脱落墨粒
    val inkGlowLevel: Float = 1f,              // v0.19：上面三项各自的强度，0.25..2
    val motionInkLevel: Float = 1f,
    val coverDustLevel: Float = 1f,
    val inkSpread: Float = 1f,                 // v0.21：墨迹消散时墨粒扩散的范围，0..2（1 为默认）
    val coverDustBorderless: Boolean = false,  // v0.25：封面粒子无边框：去掉封面的边框，封面边缘化成渐疏的墨点，粒子直接从边缘脱落
    val legacyScreen: Boolean = false,         // v0.25（调试）：安卓 13 以下用 OpenGL 渲染同款屏幕效果
    val fullEffects: Boolean = false,          // v0.29.0：安卓 10–12 用 OpenGL 呈现与安卓 13 及以上相同的效果（其他版本不使用）；默认关闭，由用户开启
    val coverPress: CoverPress = CoverPress.SAVE,   // 长按封面的动作
    val desktopLyricsLocked: Boolean = false,  // 桌面歌词锁定位置，不能拖动
    val listeningRecord: Boolean = true,       // 在本机记录听歌时长
    val playWithOthers: Boolean = false,        // 与其他应用同时播放: neither pauses the other
    val usbExclusive: Boolean = false,          // USB 独占输出: the app drives the USB DAC itself
    val speakerRate: Boolean = true,            // 扬声器与蓝牙播放优化: the app converts songs to the sampling rate the phone mixes at
    val coverDustErosion: Boolean = false,    // false keeps the original stippled corona; true selects the 0.24.10 erosion effect.
    // v0.25.0：无边框封面的个性化、封面切换、墨韵律动悬浮窗
    val coverEdgeSoft: Float = 1f,            // 柔边宽度，.5..2
    val coverGrain: Float = 1f,               // 墨粒大小：1 细（一个像素，同文字消散），1.75 中（同有边框的日冕），2.5 粗
    val coverChange: Int = 0,                 // 封面切换：0 跟随样式（有边框墨迹过渡、无边框碎裂下落），1 墨迹过渡，2 碎裂下落
    val coverSand3d: Boolean = false,         // 碎裂下落时封面化作细沙，顺着重力（含纵深）透视地落下
    val inkGlowOverlay: Boolean = false,      // 墨韵律动在其他应用和桌面上以悬浮窗显示（不可点击，不挡操作）
    val coverScaleSmall: Boolean = true,      // 封面较小时，墨粒和飘散范围同比缩小
    val coverEdgeFlow: Float = 1f,            // v0.25.6：柔边墨粒流动的活跃度，0..2（0 静止，1 默认）
    val coverEdgeInk: Boolean = false,        // v0.25.8：柔边轮廓，false 方正（看得出方形，边缘略有起伏），true 墨迹（随封面自然起伏）
    val showUpNext: Boolean = true,           // v0.26：平板和横屏的侧栏在播放控制下方列出接下来播放的歌曲
    val localSort: LocalSort = LocalSort.TITLE,
    val gainMode: GainMode = GainMode.OFF,
    val localMinSec: Int = 30,                // v16：本地音乐忽略短于这个秒数的音频（录音、提示音），0 不过滤
    /** 当前曲库：已启用的 MusicFree 插件的 UUID，没有曲库时为空。 */
    val localSourceId: String? = null,
    /** 按曲库保存首页选择。没有配置的曲库默认隐藏推荐歌单。 */
    val localHomeSections: Map<String,List<String>> = emptyMap(),
    val keepScreenOn: Boolean = false,
    val keepScreenOnPaused: Boolean = false,
    /** 空列表跟随曲库，否则为 MusicFree 脚本 UUID。 */
    val searchSources: List<String> = emptyList(),
    /** null is the default order. Empty explicitly disables all providers. */
    val localPlaybackOrder: List<String>? = null,
    val toplistSources: List<String> = emptyList(),
    /** Shared LX fallback order after the selected default. Script UUIDs, independent of local playback overrides. */
    val lxOrder: List<String> = emptyList(),
    val lyricOrder: List<LyricSource> = LyricSource.entries,
    val disabledLyricSources: Set<LyricSource> = emptySet(),
    val downloadPlace: DownloadPlace = DownloadPlace.APP,   // v0.28.6
    val downloadLyrics: LyricTag = LyricTag.LINE,
    val songSorts: Map<Long, SongSort> = emptyMap(),        // v0.28.7：没有的歌单为默认顺序
    val sidePanelTablet: Float = 1f,          // v0.29.0：平板上播放侧栏的宽度，1 为默认宽度，.8..1.5
    val sidePanelLandscape: Float = 1f,       // 手机横屏时的播放侧栏，同上
)

fun List<LxScript>.orderedLx(order: List<String>, first: String?) = filter { it.available && it.type == SourceType.LX }
    .sortedBy { if (it.id == first) -1 else order.indexOf(it.id).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }

fun AppSettings.playbackSources(scripts: List<LxScript>, defaultLx: String?): List<String> {
    val builtIn = listOf(Platform.LOCAL.name)
    val available = scripts.filter { it.available && (if (it.type == SourceType.LX) it.platforms.isNotEmpty()
        else "getMediaSource" in it.methods || "search" in it.methods) }
    val enabled = builtIn + available.map { it.id }
    if (localPlaybackOrder != null) return localPlaybackOrder.distinct().filter { it in enabled }
    val official = builtIn + available.filter { it.type == SourceType.MUSICFREE }.map { it.id }
    val custom = available.orderedLx(lxOrder,defaultLx).map { it.id }
    return official + custom
}

fun Long.isShortPreview(expected: Long) = this > 0 && expected > 0 && this + 8_000 < expected && this < expected * 4 / 5

val AppSettings.enabledLyricSources: List<LyricSource>
    get() = (lyricOrder + LyricSource.entries).distinct().filterNot { it in disabledLyricSources }

/** v14：跟着显示模式走的设置（每个模式一份）。字段含义同 AppSettings 里的同名字段。 */
data class DisplayPrefs(
    val coverTint: Boolean = true,
    val backlight: Boolean = false,
    val partialRefresh: Boolean = true,
    val transition: Transition = Transition.INK,
    val trueScreen: Boolean = false,
    val inkOnImages: Boolean = false,
    val iconStyle: IconStyle = IconStyle.THEME,
    val einkFlash: Boolean = true,
    val ditherEffects: Boolean = true,
    val imageReveal: Boolean = true,
    val inkMorph: Boolean = true,
    val edgeDissolve: Boolean = true,
    val motionBlur: Boolean = false,
    val deviceSim: Boolean = false,
    val lcdColor: Boolean = false,
)

/** 当前平铺字段里的显示设置。 */
fun AppSettings.display(): DisplayPrefs = DisplayPrefs(coverTint, backlight, partialRefresh, transition, trueScreen, inkOnImages, iconStyle,
    einkFlash, ditherEffects, imageReveal, inkMorph, edgeDissolve, motionBlur, deviceSim, lcdColor)

/** 把 [d] 放回平铺字段。 */
fun AppSettings.withDisplay(d: DisplayPrefs): AppSettings = copy(coverTint = d.coverTint, backlight = d.backlight, partialRefresh = d.partialRefresh,
    transition = d.transition, trueScreen = d.trueScreen, inkOnImages = d.inkOnImages, iconStyle = d.iconStyle, einkFlash = d.einkFlash,
    ditherEffects = d.ditherEffects, imageReveal = d.imageReveal, inkMorph = d.inkMorph, edgeDissolve = d.edgeDissolve,
    motionBlur = d.motionBlur, deviceSim = d.deviceSim, lcdColor = d.lcdColor)

/** v14：换到 [to] 模式：当前模式的显示设置存起来，取出 [to] 的。 */
fun AppSettings.switchTheme(to: ThemeId): AppSettings {
    if (to == theme) return this
    val saved = themeDisplay + (theme to display())
    return withDisplay(saved[to] ?: DisplayPrefs()).copy(theme = to, themeDisplay = saved)
}

/**
 * v14：桌面歌词外观。frame 边框，background 底色（关掉只剩文字，带一圈描边保证看得清），opacity 整体不透明度
 * 0.2–1，scale 字号倍数 0.7–1.8，autoWidth 宽度随歌词长短变化（false：固定宽度，长句滚动），
 * followTheme 跟随当前显示模式的配色（false：浅色文字配深色底，适合放在任意壁纸上）。
 */
data class DesktopLyricStyle(
    val frame: Boolean = true,
    val background: Boolean = true,
    val opacity: Float = 1f,
    val scale: Float = 1f,
    val autoWidth: Boolean = true,
    val followTheme: Boolean = true,
    /** v15：歌词有翻译时，在下面一行显示翻译。 */
    val translation: Boolean = true,
)

/**
 * 首页栏目：tiles 每日推荐/私人FM 等入口，playlists 推荐歌单，radar 雷达歌单（v13），basedon “根据《xx》推荐”（v13），
 * newsongs 新歌速递，toplists 排行榜，recent 最近播放。
 */
val ALL_HOME_SECTIONS = listOf("tiles", "discover", "playlists", "radar", "basedon", "newsongs", "toplists", "recent")
val DEFAULT_HOME_SECTIONS = listOf("tiles", "playlists", "radar", "basedon", "newsongs", "toplists", "recent")

/** The catalog in use, as the settings kept for each one name it. */
val AppSettings.catalogKey: String get() = localSourceId ?: Platform.LOCAL.name

/** Keep explicitly arranged sections, for each catalog on its own. */
fun AppSettings.homeOrder(): List<String> = localHomeSections[catalogKey] ?: (DEFAULT_HOME_SECTIONS - "playlists")

/** 长按封面：查看封面、保存图片、不响应。 */
enum class CoverPress { VIEW, SAVE, OFF }

enum class PlaylistOrder { DEFAULT, RECENT, NAME }   // DEFAULT：网易云的顺序；RECENT：最近打开的在前；NAME：名称从 A 到 Z，中文按拼音（“我喜欢的音乐”始终第一）

enum class IconStyle { THEME, LINE }   // THEME：C 像素图标、D 点阵图标；LINE：所有主题都用线条图标

// ---------- 评论 ----------
enum class CommentSort { HOT, NEW }
data class Comment(
    val id: Long,
    val userName: String,
    val avatarUrl: String?,
    val text: String,
    val timeMs: Long,
    val likedCount: Int,
    val liked: Boolean,
    val replyTo: String?,      // 回复的那条评论的内容摘要，没有就是 null
    // v7
    val replyCount: Int = 0,           // 楼层回复数
    val replyToUser: String? = null,   // 回复的那条评论的作者
)

/** v13：按一首歌推荐的一组歌（首页“根据《xx》为你推荐”）。seed 是那首歌，拿不到时为 null，title 是完整标题。 */
data class SeededRecs(val title: String, val seed: Track?, val tracks: List<Track>)

/** v13：音乐回忆（网易云“回忆坐标”）。facts 是可以直接显示的几行，例如“第一次听：2019.03.21”“累计播放 132 次”。 */
data class MusicMemory(val trackId: Long, val firstListen: String?, val facts: List<String>)

/** v7：听歌排行的一项。 */
data class RankedTrack(val track: Track, val score: Int)

// ---------- 小工具 ----------
/** 图片按显示尺寸取：网易云加 param；QQ 音乐的 T002R300x300M000… 换成不小于 px 的档位；其他（本地等）原样。 */
/** 酷狗封面模板选最接近的 150、240、400 或 800 档。 */
fun String.sized(px: Int): String = when {
    contains("{size}") -> replace("{size}", listOf(150, 240, 400, 800).minBy { kotlin.math.abs(it.toLong() - px) }.toString())
    contains(".126.net") || contains("music.163.com") -> if (contains("?")) this else "$this?param=${px}y$px"
    // QQ chart cards are published at one size. Rewriting T052 to 150 gives HTTP 404.
    contains("y.gtimg.cn/music/photo_new/T052") -> this
    contains("y.gtimg.cn") -> Regex("""R\d+x\d+""").replace(this) { val s = listOf(150, 300, 500, 800).firstOrNull { it >= px } ?: 800; "R${s}x$s" }
    else -> this
}
