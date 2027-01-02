package ink.music.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ink.music.ui.theme.NavDir

sealed interface Route {
    data object Home : Route
    data object Search : Route
    data object Library : Route
    data class Playlist(val id: Long, val title: String) : Route
    data object Settings : Route
    data object Player : Route
    data object Lyrics : Route
    data class Album(val id: Long, val title: String) : Route
    data class Artist(val id: Long, val title: String) : Route
    data object Downloads : Route
    data object Recent : Route
    data class Comments(val trackId: Long, val title: String) : Route
    data object Toplists : Route
    data object NewSongs : Route
    data class SettingsChoice(val id: String) : Route
    data class CommentReplies(val trackId: Long, val commentId: Long, val userName: String) : Route
    data class Similar(val trackId: Long, val title: String) : Route
    data object Ranking : Route
    data object Listening : Route
    data object Cloud : Route
    data object About : Route
    data object Debug : Route
    data object HomeSections : Route
    data object LyricSources : Route
    data object LocalPlayback : Route
    /** The recordings a song can be played from. */
    data class Versions(val id: Long) : Route
    data class LyricPick(val id: Long) : Route
    data class CatalogSources(val charts: Boolean) : Route
    data object RecPlaylists : Route
    data object DesktopLyricSettings : Route
    data object Changelog : Route
    data class SettingsSection(val id: String) : Route
    data object DisplaySize : Route
    data object PanelWidth : Route
    data object Local : Route            // v16 本地音乐
    data object Sources : Route
    data class SourceLog(val id: String) : Route
    /** 用户变量: what the plugin with this id asks its user for. */
    data class SourceVariables(val id: String) : Route
    data object CrashLogs : Route
    data class CrashReport(val id: String) : Route
    data object LocalSettings : Route
    data object DownloadSettings : Route
    /** The songs of one kind (its name), or of one folder (its path). */
    data class LocalGroup(val kind: LocalGroupKind, val key: String) : Route
    data class SongInfo(val trackId: Long) : Route
    data object ListTools : Route
    data object ImportPlaylist : Route
    /** 查看封面: the picture at this address. */
    data class CoverView(val url: String) : Route
}

val Route.inPlayer get() = this == Route.Player || this == Route.Lyrics
val Route.title: String get() = when (this) {
    Route.Home -> tx("发现"); Route.Search -> tx("搜索"); Route.Library -> tx("我的"); is Route.Playlist -> title
    Route.Settings -> tx("设置"); Route.Player -> tx("播放"); Route.Lyrics -> tx("歌词")
    is Route.Album -> title; is Route.Artist -> title; Route.Downloads -> tx("本地与下载"); Route.Recent -> tx("最近播放"); is Route.Comments -> tx("评论")
    Route.Toplists -> tx("排行榜"); Route.RecPlaylists -> tx("推荐歌单"); Route.DesktopLyricSettings -> tx("桌面歌词样式"); Route.Changelog -> tx("更新日志"); Route.NewSongs -> tx("新歌速递"); is Route.SettingsChoice -> tx("设置"); is Route.SettingsSection -> settingsSectionTitle(id); Route.DisplaySize -> tx("显示大小")
    is Route.CommentReplies -> tx("回复"); is Route.Similar -> tx("相似歌曲"); Route.Ranking -> tx("听歌排行"); Route.Listening -> tx("听歌时长"); Route.Cloud -> tx("我的云盘"); Route.About -> tx("关于"); Route.Debug -> tx("调试信息"); Route.HomeSections -> tx("首页栏目")
    is Route.CatalogSources -> if (charts) tx("排行榜来源") else tx("搜索来源")
    Route.LocalPlayback -> tx("播放来源")
    is Route.Versions -> tx("换一个版本")
    is Route.LyricPick -> tx("切换歌词")
    Route.LyricSources -> tx("歌词来源顺序"); Route.PanelWidth -> tx("播放侧栏宽度")
    Route.ListTools -> tx("新建歌单")
    Route.ImportPlaylist -> tx("导入歌单")
    Route.Sources -> tx("音源管理"); is Route.SourceLog -> tx("调试日志"); is Route.SourceVariables -> tx("用户变量")
    Route.CrashLogs -> tx("崩溃日志"); is Route.CrashReport -> tx("崩溃")
    Route.Local -> tx("本地音乐"); Route.LocalSettings -> tx("本地音乐设置"); Route.DownloadSettings -> tx("下载设置")
    is Route.LocalGroup -> if (kind == LocalGroupKind.FOLDER) folderName(key) else key
    is Route.SongInfo -> tx("歌曲信息"); is Route.CoverView -> tx("封面")
}

/**
 * Back stack whose root is one of the three tabs, plus a history trail of whole stacks.
 * The trail feeds the C title bar ("the page you came from"); see design-spec 6 (C).
 */
@Stable
class Nav(start: List<Route> = listOf(Route.Home)) {
    var stack by mutableStateOf(start); private set
    var dir by mutableStateOf(NavDir.None); private set
    var trail by mutableStateOf(listOf<List<Route>>()); private set
    var sheetQueue by mutableStateOf(false)
    /** 历史播放列表 on its own, over C's wide player (elsewhere it is inside the queue's sheet). */
    var sheetPast by mutableStateOf(false)
    var sheetSleep by mutableStateOf(false)
    /** 本地音乐: the order of the songs. */
    var sheetSort by mutableStateOf(false)
    /** The playlist whose order is being chosen. */
    var sortList by mutableStateOf<Long?>(null)
    /** 歌词分享 open for this song, starting at this line. */
    var lyricShare by mutableStateOf<LyricShareReq?>(null)
    /** 听歌小票 of these days. */
    internal var slip by mutableStateOf<Period?>(null)
    /** 听歌时长 opens with what was looked at last: a week, a month or a year. */
    internal var reach = Reach.WEEK
    var sheetMode by mutableStateOf(false)
    var sheetQuality by mutableStateOf(false)
    /** Song whose 音乐回忆 sheet is open. */
    var memoryTrack by mutableStateOf<ink.music.core.model.Track?>(null)
    /** Bumped by the C title bar's search key: the track list on top opens (or closes) its find box. */
    var findTick by androidx.compose.runtime.mutableIntStateOf(0)
    /** Song whose "more" menu is open. */
    var removedFromList by mutableStateOf<Pair<Long,Long>?>(null)
    /** The songs ticked on the pages that can show boxes (多选), and those being put into a playlist. */
    internal val picks = androidx.compose.runtime.mutableStateMapOf<Route, Pick>()
    internal var pickInto by mutableStateOf<PickInto?>(null)
    /** Work that goes on when its page is left. */
    internal var work: kotlinx.coroutines.CoroutineScope? = null
    internal var historyMenu by mutableStateOf<HistoryMenu?>(null)
    internal var versionTarget by mutableStateOf<ink.music.core.model.Track?>(null)
    internal var lyricTarget by mutableStateOf<ink.music.core.model.Track?>(null)
    internal var playlistResult by mutableStateOf<Pair<Long,String>?>(null)
    /** the playlist whose cover is being chosen */
    var coverList by mutableStateOf<ink.music.core.model.PlaylistSummary?>(null)
    internal var playlistMenu by mutableStateOf<PlaylistMenu?>(null)
    var menuTrack by mutableStateOf<ink.music.core.model.Track?>(null)
    /** The "more" menu opens at its 播放速度 page (a speed key); taken by the menu as it opens. */
    var menuRate by mutableStateOf(false)

    val top: Route get() = stack.last()
    val root: Route get() = stack.first()
    val previous: List<Route>? get() = trail.lastOrNull()

    /** The page now on top was already in the stack before the last move (it comes back as it was). */
    var returned = false; private set

    private fun move(next: List<Route>, d: NavDir) {
        if (next == stack) return
        returned = next.lastOrNull()?.let { it in stack } == true
        trail = if (trail.lastOrNull() == next) trail.dropLast(1) else (trail + listOf(stack)).takeLast(12)
        // the page's place is kept only while it waits under another page (gone to see the replies, the player, an
        // album, and coming back); a page that leaves the stack (back from it, another tab) starts afresh next time
        val gone = stack.filter { it !in next }
        stack = next; dir = d
        gone.forEach(forget)
    }

    /** Set by the shell: forgets a page's kept state (scroll position…), so opening it anew starts at the top. */
    var forget: (Route) -> Unit = {}
    /**
     * Opens [r] on top. A page is in the stack once: opening one that already waits below moves it up instead of
     * stacking a second copy. The player counts as one page with its lyrics (lyrics always sit on the player, so back
     * from lyrics shows the cover): player → comments → (the song changes) →
     * the mini bar's player → comments again leaves home → comments → player → comments, so going back passes the
     * player once and the first comments lead straight to the page before the player.
     */
    fun go(r: Route) {
        if (top == r) return
        if (r !in stack) forget(r)
        if (r.inPlayer) {
            // lyrics sit on the player (back from lyrics shows the cover again); the player under lyrics is just back
            if (r == Route.Player && top == Route.Lyrics && stack.getOrNull(stack.size - 2) == Route.Player) { pop(); return }
            val outside = stack.filterIndexed { i, it -> i == 0 || !it.inPlayer }
            move(outside + Route.Player + (if (r == Route.Lyrics) listOf(Route.Lyrics) else emptyList()), NavDir.Forward)
            return
        }
        val rest = stack.filterIndexed { i, it -> i == 0 || it != r }
        move(rest + r, NavDir.Forward)
    }
    /**
     * Set by the wide A/C shells, whose player shows the lyrics beside the cover: there player and lyrics are one
     * screen, so back from lyrics leaves the player too (it used to take two taps, the first changing nothing visible).
     */
    var playerWithLyrics = false
    fun back(): Boolean {
        if (stack.size < 2) return false
        val both = playerWithLyrics && top == Route.Lyrics && stack.size > 2 && stack[stack.size - 2] == Route.Player
        move(stack.dropLast(if (both) 2 else 1), NavDir.Back); return true
    }
    private fun pop() { if (stack.size > 1) move(stack.dropLast(1), NavDir.Back) }
    fun tab(r: Route) {
        val tabs = listOf(Route.Home, Route.Search, Route.Library)
        if (stack == listOf(r)) return
        val d = if (top.inPlayer || stack.size > 1) NavDir.Back else if (tabs.indexOf(r) > tabs.indexOf(root)) NavDir.Forward else NavDir.Back
        sheetQueue = false; sheetPast = false
        move(listOf(r), d)
    }
    /** From lyrics to the player: back if the player is under it, else lyrics turns into the player (opened elsewhere). */
    fun toPlayer() {
        if (top != Route.Lyrics) return
        if (stack.getOrNull(stack.size - 2) == Route.Player) pop() else move(stack.dropLast(1) + Route.Player, NavDir.Back)
    }
    /** C title bar: jump straight back to the previous page in the trail. */
    fun toPrevious() { previous?.let { move(it, NavDir.Back) } }
    fun reset(next: List<Route>) { move(next, NavDir.Tab) }
}
