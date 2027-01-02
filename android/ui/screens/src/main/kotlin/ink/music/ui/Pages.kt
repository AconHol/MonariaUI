package ink.music.ui

import android.os.SystemClock
import ink.music.ui.theme.Appear
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.contract.Alphabet
import ink.music.core.contract.sortedByName
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- shared pieces ----------
internal val pad = 18.dp

@Composable
fun SectionHead(n: Int, title: String, right: String? = null, refreshTitle: Boolean = false, onRight: (() -> Unit)? = null) {
    val ink = LocalInk.current; val p = ink.palette
    // a heading whose text changes in place (the based-on pager) refreshes only its words, never the number or 全部
    @Composable fun T(size: androidx.compose.ui.unit.TextUnit, m: Modifier, weight: FontWeight = FontWeight.SemiBold, color: Color = p.fg, family: androidx.compose.ui.text.font.FontFamily = InkFonts.sans) =
        if (refreshTitle) Refresh(title, m) { Txt(it, size, weight = weight, color = color, family = family, maxLines = 1) } else Txt(title, size, weight = weight, color = color, family = family, modifier = m, maxLines = 1)
    val rm = if (onRight != null) Modifier.tap(onRight).padding(start = 12.dp, top = 4.dp, bottom = 4.dp) else Modifier
    when {
        ink.isA -> Row(Modifier.fillMaxWidth().rule(p.fg, bottom = false).padding(top = 7.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            Txt(n.toString().padStart(2, '0'), 11.sp, color = p.mu, family = InkFonts.serif, modifier = Modifier.padding(end = 8.dp))
            T(15.sp, Modifier.weight(1f), family = InkFonts.serif)
            right?.let { Txt(it, 11.sp, color = p.mu, modifier = rm) }
        }
        ink.isC -> Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f, fill = false).background(p.fg).padding(start = 6.dp, end = 8.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(5.dp).background(p.bg)); Spacer(Modifier.width(6.dp)); T(12.sp, Modifier, weight = FontWeight.Bold, color = p.bg)
            }
            Spacer(Modifier.weight(1f)); right?.let { Txt(it, 11.sp, color = p.mu, modifier = rm) }
        }
        else -> Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) { T(15.sp, Modifier.weight(1f)); right?.let { Txt(it, 11.sp, color = p.mu, modifier = rm) } }
    }
}

@Composable
fun TrackRow(t: Track, index: Int, playing: Boolean, liked: Boolean, onPlay: () -> Unit, onLike: () -> Unit, thumb: Boolean = false, line: FoundLine? = null) {
    val ink = LocalInk.current; val p = ink.palette
    val inv = playing && !ink.isA
    val fg = if (inv) p.bg else p.fg; val mu = if (inv) p.bg.copy(alpha = .75f) else p.mu
    val nav = LocalNav.current; val pick = LocalPick.current
    val cells: @Composable (Modifier) -> Unit = { place -> Row(place, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(if (thumb) 40.dp else 26.dp), contentAlignment = Alignment.Center) {
            if (thumb) Cover(t.cover, 40.dp)
            // number -> ♪ when it starts playing: refreshed in place like every other change
            else Refresh(playing) { pl -> Txt(if (pl) "♪" else (index + 1).toString().padStart(2, '0'), 12.sp, color = mu, family = if (ink.isA) InkFonts.serif else InkFonts.pixel) }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            // the song playing now shows its whole name (it scrolls when long); the rest stay still so lists stay calm
            // the translated name (when the song has one and translations are on) follows in the muted colour
            val tr = t.translation?.takeIf { showTranslation() }
            Refresh(playing) { pl -> Txt(if (tr != null) "${t.name}  ($tr)" else t.name, 14.sp, weight = if (pl) FontWeight.Bold else FontWeight.Medium, color = fg.copy(alpha = if (playableNow(t)) 1f else .4f), modifier = if (pl) Modifier.lyricScroll() else Modifier) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val tag = when { needsMembership(t) -> "VIP"; bestQuality(t) >= Quality.LOSSLESS -> "SQ"; else -> null }
                tag?.let { Box(Modifier.padding(end = 4.dp).border(1.dp, mu).padding(horizontal = 2.dp)) { Txt(it, 8.sp, weight = FontWeight.Bold, color = mu) } }
                Txt("${t.artistText} · ${t.album.name}", 11.sp, color = mu)
            }
        }
        if (ink.isD) Txt(fmt(t.durationMs), 9.sp, color = mu, family = InkFonts.pixel, modifier = Modifier.padding(horizontal = 4.dp))
        PickEnd(pick, t.id, 56.dp, fg, if (inv) p.fg else p.bg, mu) {
            if (ownTrack(t)) Box(Modifier.size(32.dp, 40.dp).tap(onLike), contentAlignment = Alignment.Center) {
                Refresh(liked) { Icon(Ic.heart, size = 18.dp, color = if (it) fg else mu, style = if (it) IcStyle.LineFill else IcStyle.Line) }
            } else Spacer(Modifier.width(32.dp))
            Box(Modifier.size(24.dp, 40.dp).tap { nav.menuTrack = t }, contentAlignment = Alignment.Center) { Icon(Ic.more, size = 18.dp, color = mu, weight = 2.8f) }
        }
    } }
    val look = Modifier.background(if (inv) p.fg else Color.Transparent)
        .rule(if (ink.isA) p.ln else p.fa, dotted = ink.isA || ink.isC).pickTap(pick, t.id, onPlay) { nav.menuTrack = t }.padding(horizontal = if (inv) 10.dp else 0.dp)
    if (line == null) cells(Modifier.fillMaxWidth().height(52.dp).then(look))
    else Column(Modifier.fillMaxWidth().then(look)) {
        cells(Modifier.fillMaxWidth().height(52.dp))
        FoundWords(line, fg, mu, Modifier.padding(start = if (thumb) 50.dp else 36.dp, bottom = 9.dp))
    }
}

/** The line of the lyrics a song was found by, the words that were looked for standing out. */
@Composable
private fun FoundWords(line: FoundLine, fg: Color, mu: Color, modifier: Modifier) {
    val parts = remember(line) { line.excerpt() }
    Row(modifier.fillMaxWidth()) {
        parts.forEachIndexed { i, (text, found) ->
            Txt(text, 12.sp, weight = if (found) FontWeight.Bold else FontWeight.Normal, color = if (found) fg else mu,
                modifier = if (i == parts.lastIndex) Modifier.weight(1f, fill = false) else Modifier)
        }
    }
}

/** The line in parts, true for those that were looked for. Where they are far into a long line it begins shortly before them. */
internal fun FoundLine.excerpt(): List<Pair<String, Boolean>> {
    fun Char.room() = if (code >= 0x1100) 2 else 1
    fun room(part: CharSequence) = part.sumOf { it.room() }
    val first = marks.firstOrNull() ?: return listOf(text to false)
    var from = 0
    if (room(text) > 40 && room(text.take(first.last + 1)) > 34) {
        from = first.first
        var left = 12
        while (from > 0 && left > 0) left -= text[--from].room()
        // (a word is not cut in two)
        while (from in 1 until first.first && text[from - 1].let { it.code < 0x1100 && !it.isWhitespace() }) from++
    }
    val parts = ArrayList<Pair<String, Boolean>>()
    var at = from
    fun part(end: Int, found: Boolean) { if (end > at) parts += text.substring(at, end) to found; at = maxOf(at, end) }
    for (mark in marks) { part(mark.first, false); part(mark.last + 1, true) }
    part(text.length, false)
    // (a space at the edge of a part keeps its width)
    fun String.kept() = replaceFirst(Regex("^\\s"), "\u00A0").replaceFirst(Regex("\\s$"), "\u00A0")
    return parts.mapIndexed { i, (part, found) -> (if (i == 0 && from > 0) "…" + part.trimStart() else part).let { if (parts.size > 1) it.kept() else it } to found }
}

/** The rows of a song list for [trackList]: songs taken out of it go the screen's way (see [rememberLeaving]). */
@Composable
fun rememberTrackRows(tracks: List<Track>, group: Any? = null): List<ShownRow<Track>> = rememberLeaving(tracks, group) { it.id }

/**
 * [playAll] is the track list backing [rows], in the same order. Each row observes just its own playing mark.
 */
fun LazyListScope.trackList(rows: List<ShownRow<Track>>, ctx: QueueContext, playingId: androidx.compose.runtime.State<Long?>,
                            liked: Set<Long>, b: Backend, scope: kotlinx.coroutines.CoroutineScope, playAll: List<Track>,
                            thumb: Boolean = false, cachedArrivalMs: Long? = null) {
    // keyed by the song (and its count when it is there twice), not its place: a row taken out used to renumber every
    // row after it, which all changed at once
    items(rows, key = { "${ctx.type}-${ctx.id}-${ctx.title}-${it.key}" }) { r ->
        val t = r.item; val i = r.index
        // a row that fresh data brought (the cached list replaced) comes in the screen's way where it stands; rows
        // scrolled to later just draw
        val page = LocalPageLoads.current
        val moving = LocalListMoving.current
        val fresh = remember {
            val cachedEntering = cachedArrivalMs?.let { android.os.SystemClock.uptimeMillis() - it < 900L } == true
            (cachedEntering || DataRefresh.recent(page)) && !moving()
        }
        val isCurrent by remember(playingId, t.id) {
            derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) { playingId.value == t.id }
        }
        val isLiked = t.id in liked
        val row = @Composable {
            // a row on its way out does nothing when tapped
            TrackRow(t, i, !r.leaving && isCurrent, isLiked, onPlay = {
                if (!r.leaving) b.playback.play(playAll, i, ctx)
            }, onLike = { if (!r.leaving) scope.launch { b.user.setLiked(t.id, !isLiked) } }, thumb = thumb)
        }
        LeavingRow(r) { if (fresh) Appear(stagger = true) { row() } else row() }
    }
}

@Composable
internal fun PageHeader(nav: Nav, title: String, sub: String? = null, big: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    val ink = LocalInk.current; val p = ink.palette
    if (ink.isC) return // the window title bar names the page
    // back only on pages that are not the root of their stack, judged by the page's own route: Home leaving for a
    // playlist used to grow a back key next to its greeting for the length of the change
    val me = LocalPageRoute.current
    // (fixed when the page first appears: a page leaving after Back keeps its key too, instead of losing it mid-change)
    val canBack = if (me != null) remember(me) { nav.stack.indexOf(me) > 0 } else nav.stack.size > 1
    Row(Modifier.fillMaxWidth().height(if (big) 68.dp else 48.dp).padding(start = if (canBack) 6.dp else pad, end = 8.dp)
        .then(if (ink.isA && big) Modifier.drawDoubleRule(p.fg) else Modifier), verticalAlignment = Alignment.CenterVertically) {
        if (canBack) Box(Modifier.size(38.dp).fingerOnly().tap { nav.back() }, contentAlignment = Alignment.Center) { Icon(Ic.chevL) }
        Column(Modifier.weight(1f)) {
            sub?.let { Txt(it, 10.sp, color = p.mu, family = ink.headFont) }
            Txt(title, if (big) 23.sp else 17.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.lyricScroll())
        }
        PickToggle()
        actions()
    }
}

private fun Modifier.drawDoubleRule(c: Color) = this.padding(end = 10.dp).drawBehind {
    drawRect(c, Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 1.dp.toPx()))
    drawRect(c, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx()))
}

/**
 * Loading mark while null, the error with a retry button on failure, the content on success. The content gets the
 * value it draws: during a change the leaving side keeps drawing its own value while the caller's state already holds
 * the next one (often still null: reading that one crashed the search tabs).
 */
@Composable
internal fun <T> Loading(o: Outcome<T>?, onRetry: (() -> Unit)? = null, of: (T) -> Any? = { null }, content: @Composable (T) -> Unit) =
    Loading(LoadDisplay(o), onRetry, of, content)

@Composable
private fun <T> Loading(display: LoadDisplay<T>, onRetry: (() -> Unit)? = null, of: (T) -> Any? = { null }, content: @Composable (T) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    // loading -> content (or error) changes with the screen's small-change physics instead of popping in
    // each side of the change draws its own outcome: the leaving "loading" used to be drawn as the new content too,
    // so the rows popped in and then went through the change a second time (heavy on pages full of covers)
    // (the size jumps to the larger of the two at once: growing from the loading mark's height pushed the rows below,
    // which arrive on their own, down the page over the whole change)
    // ([of]: what the answer is to. One that comes before the change to "loading" has got anywhere would otherwise turn that
    // change back: the new rows stood where the old were at once, went, and came)
    Refresh(display, contentKey = {
        when (val o = it.outcome) { null -> if (it.checkingCache) -1 else 0; is Outcome.Failure -> 1; is Outcome.Success -> 2 to of(o.value) }
    }, animateSize = false) { phase -> when (val o = phase.outcome) {
        // The page host only waits for this local probe. No loading UI is painted until it misses.
        null -> if (phase.checkingCache) Unit
                else Box(Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) { LoadingMark() }
        is Outcome.Failure -> Column(Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt(errorText(o.error), 12.sp, color = p.mu, maxLines = 3)
            if (onRetry != null) Box(Modifier.border(1.dp, p.fg).tap(onRetry).padding(horizontal = 16.dp, vertical = 6.dp)) { Txt(tx("重试"), 12.sp) }
        }
        // A memo hit starts this Refresh already at success; explicitly give that first
        // summary the normal per-part entrance. Disk/cold paths still come in via Refresh.
        is Outcome.Success -> {
            val memoEntrance = remember { phase.cachedArrival?.fromMemory == true }
            if (memoEntrance) Appear { content(o.value) } else content(o.value)
        }
    } }
}

/**
 * Loading, in each screen's own way (design-spec 8.7):
 * A three ink dots set one after another (no motion on e-ink, just the words);
 * C an old desktop busy bar, one block marching through eight;
 * D the disc indicator stepping round, with LOADING lit beside it.
 */
@Composable
fun LoadingMark(modifier: Modifier = Modifier) {
    val ink = LocalInk.current; val p = ink.palette
    val tick by produceState(0, ink.eink, ink.theme) { if (!ink.eink) while (true) { kotlinx.coroutines.delay(if (ink.isA) 320L else if (ink.isC) 120L else 110L); value++ } }
    when {
        ink.isA -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Txt(tx("正在加载"), 12.sp, color = p.mu, family = InkFonts.serif)
            if (!ink.eink) Canvas(Modifier.padding(start = 4.dp).size(18.dp, 12.dp).graphicsLayer()) {
                val n = tick % 4
                for (i in 0 until 3) drawCircle(p.mu.copy(alpha = if (i < n) 1f else .18f), 1.4.dp.toPx(), Offset(size.width * (i + .5f) / 3f, size.height * .72f))
            } else Txt("…", 12.sp, color = p.mu, family = InkFonts.serif)
        }
        ink.isC -> Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Canvas(Modifier.size(104.dp, 14.dp).border(1.5.dp, p.fg).padding(2.dp).graphicsLayer()) {
                val n = 8; val g = 2.dp.toPx(); val w = (size.width - g * (n - 1)) / n
                for (i in 0 until n) { val d = (tick - i).mod(n); drawRect(p.fg.copy(alpha = when (d) { 0 -> 1f; 1 -> .55f; 2 -> .25f; else -> .08f }), Offset(i * (w + g), 0f), Size(w, size.height)) }
            }
            Txt("LOADING", 10.sp, family = InkFonts.pixel, color = p.mu)
        }
        else -> Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.size(22.dp).graphicsLayer()) {
                val r = size.minDimension / 2; val c = center
                for (k in 0 until 8) {
                    val a = Math.toRadians(k * 45.0); val on = k == tick % 8 || k == (tick + 7) % 8
                    val dx = kotlin.math.sin(a).toFloat(); val dy = -kotlin.math.cos(a).toFloat()
                    drawLine(p.fg.copy(alpha = if (on) 1f else .1f), Offset(c.x + dx * r * .45f, c.y + dy * r * .45f), Offset(c.x + dx * r, c.y + dy * r), 2.4.dp.toPx())
                }
            }
            Txt("LOADING", 9.sp, family = InkFonts.pixel)
        }
    }
}

fun errorText(e: AppError) = when (e) {
    AppError.Offline -> tx("没有网络，连上以后再试")
    AppError.SessionExpired -> tx("曲库已更换，请重新加载")
    AppError.RateLimited -> tx("操作太快了，等一会儿再试")
    is AppError.NotAvailable -> tx("这首歌现在放不了")
    is AppError.Server -> e.message ?: txf("出错了（%d）", e.code)
    is AppError.Unknown -> tx("出错了")
}

// ---------- home ----------
@Composable
fun HomePage(nav: Nav) {
    val ink = LocalInk.current; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    // (each catalog has its own home: choosing another one loads it again)
    val settings by b.settings.settings.collectAsStateWithLifecycle()
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    val platform = settings.catalogKey
    val sections = settings.homeOrder()
    val f = features()
    val showLists = "playlists" in sections && Feature.RECOMMENDED_PLAYLISTS in f
    val lists by load(platform,showLists,memo = "rec",cached = { if (showLists) discover.cachedRecommendedPlaylists()?.value else null }) {
        if (showLists) discover.recommendedPlaylists() else Outcome.Success(emptyList())
    }
    val rec = lists
    val newSongs by load(platform, f, memo = "new", cached = { discover.cachedNewSongs()?.value }) {
        if (Feature.NEW_SONGS in f) discover.newSongs() else Outcome.Success(emptyList())
    }
    val signedIn = b.auth.session.collectAsStateWithLifecycle().value is Session.LoggedIn
    val radar by load(signedIn, memo = "radar", cached = { discover.cachedRadarPlaylists()?.value }) { discover.radarPlaylists() }
    val basedOn by load(signedIn, memo = "basedon", cached = { discover.cachedBasedOnRecommendations()?.value }) { discover.basedOnRecommendations() }
    val chartGroups = chartGroups("toplists" in sections)
    val playingId = rememberPlayingIdState()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val recent by remember(b) { b.user.recentTracks() }.collectAsStateWithLifecycle(emptyList())
    // (the same five while the list is the same: a new copy each time rebuilt every row)
    val newFive = (newSongs as? Outcome.Success)?.value.orEmpty().let { remember(it) { it.take(5) } }
    val newRows = rememberTrackRows(newFive)
    val recentRows = rememberTrackRows(recent)
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, greeting(null), mastheadLine(), big = true) { Box(Modifier.size(38.dp).tap { nav.tab(Route.Search) }, contentAlignment = Alignment.Center) { Icon(Ic.search) } } }
        // the sections in the order chosen in settings (首页栏目); hidden ones are left out, numbers follow the order
        var n = 0
        sections.forEach { sec -> when (sec) {
            "tiles" -> item {
                when {
                    Feature.DAILY !in f || Feature.FM !in f -> {
                        SettingRow(tx("本地音乐"),icon=Ic.folder) { nav.go(Route.Local) }
                        SettingRow(tx("我喜欢的音乐"),icon=Ic.heart) { nav.go(Route.Playlist(LIKED_ID,tx("我喜欢的音乐"))) }
                        // nothing online to show until a plugin is in: say where that is done
                        ScreenVisibility(scripts.none { it.catalogCapable }) {
                            SettingRow(tx("添加曲库"),icon=Ic.plus) { nav.go(Route.Sources) }
                        }
                    }
                    ink.isC -> TilesC(nav, rec)
                    ink.isD -> MenuD(nav)
                    else -> DuoA(nav)
                }
            }
            "playlists" -> if (Feature.RECOMMENDED_PLAYLISTS in f) { val no = ++n
                item { Spacer(Modifier.height(if (ink.isA) 20.dp else 4.dp)); SectionHead(no, tx("推荐歌单"), tx("更多")) { nav.go(Route.RecPlaylists) } }
                item { Loading(rec) { PlaylistGrid(nav, it) } }
            }
            // radar playlists (私人雷达, 时光雷达 …): signed-in only; hidden when there are none
            "radar" -> if (Feature.RADAR in f && signedIn && (radar as? Outcome.Success)?.value?.isEmpty() != true && radar !is Outcome.Failure) { val no = ++n
                item { Spacer(Modifier.height(if (ink.isA) 4.dp else 0.dp)); SectionHead(no, tx("雷达歌单")) }
                item { Loading(radar) { PlaylistGrid(nav, it) } }
            }
            // "根据《xx》为你推荐": one block per seed song, three songs each, the rest under 全部 (similar songs)
            "basedon" -> if (Feature.BASED_ON in f && signedIn) (basedOn as? Outcome.Success)?.value.orEmpty().filter { it.tracks.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { all -> val no = ++n
                item(key = "basedon") { BasedOnPager(no, all, nav, playingId.value, liked) }
            }
            "newsongs" -> if (Feature.NEW_SONGS in f) { val no = ++n
                // new songs: five here, the rest one tap away
                item { SectionHead(no, tx("新歌速递"), tx("全部")) { nav.go(Route.NewSongs) } }
                val fresh = (newSongs as? Outcome.Success)?.value.orEmpty()
                if (fresh.isEmpty()) item { Loading(newSongs) { } }
                trackList(newRows, QueueContext(QueueContext.Type.CUSTOM, null, tx("新歌速递")), playingId, liked, b, scope, thumb = true, playAll = fresh)
            }
            "toplists" -> if (chartGroups.isNotEmpty()) { val no = ++n
                item { Spacer(Modifier.height(12.dp)); SectionHead(no, tx("排行榜"), tx("全部")) { nav.go(Route.Toplists) } }
                for ((source, charts) in chartGroups) item(key = "charts/${source.id}") {
                    Column(Modifier.padding(bottom = 14.dp)) {
                        if (chartGroups.size > 1) Group(source.name)
                        Loading(charts) { lists ->
                            Column {
                                lists.take(3).forEach { pl ->
                                    EntityRow(pl.cover, pl.name, pl.description ?: if (pl.trackCount > 0) txf("%d 首", pl.trackCount) else pl.creatorName) {
                                        nav.go(Route.Playlist(pl.id, pl.name))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // (by the rows shown: the last one taken out still has to go)
            "recent" -> if (recentRows.isNotEmpty()) { val no = ++n
                item { SectionHead(no, tx("最近播放"), tx("全部")) { nav.go(Route.Recent) } }
                trackList(recentRows, QueueContext(QueueContext.Type.RECENT, null, tx("最近播放")), playingId, liked, b, scope, playAll = recent, thumb = true)
            }
        } }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** Playlist covers in a grid (three a row, two rows); D shows one row of four. */
@Composable
private fun PlaylistGrid(nav: Nav, list: List<PlaylistSummary>, limit: Int = 6) {
    val ink = LocalInk.current
    if (ink.isD) Row(Modifier.padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // four equal columns that always fit the panel (fixed 76 dp covers ran past its edge on narrow phones)
        list.take(4).forEach { pl -> Column(Modifier.weight(1f).tap { nav.go(Route.Playlist(pl.id, pl.name)) }) { BoxWithConstraints { Cover(pl.cover, maxWidth) }; Txt(pl.name, 11.sp, modifier = Modifier.padding(top = 4.dp)) } }
        repeat(4 - list.take(4).size) { Spacer(Modifier.weight(1f)) }
    } else Column(Modifier.padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        list.take(limit).chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { pl ->
                    Column(Modifier.weight(1f).tap { nav.go(Route.Playlist(pl.id, pl.name)) }) {
                        BoxWithConstraints { Cover(pl.cover, maxWidth) }
                        Txt(pl.name, 11.5.sp, modifier = Modifier.padding(top = 5.dp), family = ink.headFont, maxLines = 2)
                    }
                }
                // a short last row keeps the column width of a full one
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun DuoA(nav: Nav) {
    val p = LocalInk.current.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1f).rule(p.fg, bottom = false).padding(top = 10.dp).tap { nav.go(Route.Playlist(DAILY_ID, tx("每日推荐"))) }, verticalAlignment = Alignment.Top) {
            Column { Txt(weekdayShort(), 9.sp, color = p.mu); Txt(java.time.LocalDate.now().dayOfMonth.toString(), 34.sp, weight = FontWeight.SemiBold, family = InkFonts.serif) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.padding(top = 4.dp)) { Txt(tx("每日推荐"), 14.sp, weight = FontWeight.SemiBold, family = InkFonts.serif); Txt(tx("6:00 更新"), 11.sp, color = p.mu) }
        }
        Row(Modifier.weight(1f).rule(p.fg, bottom = false).padding(top = 10.dp).tap { scope.launch { startFm(b, nav) } }, verticalAlignment = Alignment.Top) {
            Icon(Ic.radio, size = 26.dp, modifier = Modifier.padding(top = 4.dp)); Spacer(Modifier.width(10.dp))
            Column(Modifier.padding(top = 4.dp)) { Txt(tx("私人 FM"), 14.sp, weight = FontWeight.SemiBold, family = InkFonts.serif); Txt(tx("猜你喜欢"), 11.sp, color = p.mu) }
        }
    }
}

const val DAILY_ID = -1L

suspend fun startFm(b: Backend, nav: Nav) {
    val r = b.discover.fmNext()
    if (r is Outcome.Success && r.value.isNotEmpty()) { b.playback.play(r.value, 0, QueueContext(QueueContext.Type.FM, null, tx("私人 FM"))); nav.go(Route.Player) }
}

/**
 * A live tile (design-spec 6, C), like a desktop live tile: every few seconds it changes face, alternating a 3D flip
 * and a push (the other face slides up from below and pushes this one out). Smooth, at full frame rate: a tile
 * moving is a window moving (design-spec 8.9). [phase] staggers tiles. E-ink and "instant" screens keep the front.
 */
@Composable
private fun LiveTile(modifier: Modifier, phase: Long, front: @Composable BoxScope.() -> Unit, back: (@Composable BoxScope.() -> Unit)?) {
    // like the style samples: every 10 s the whole face is pushed up and the other face slides in from below
    // (hold, then a quick push with a soft landing); no 3D turn
    val ink = LocalInk.current
    var showBack by remember { mutableStateOf(false) }
    val push = remember { androidx.compose.animation.core.Animatable(0f) }
    if (back != null && !ink.instant) LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(4200 + phase)
        while (true) {
            push.snapTo(0f)
            push.animateTo(1f, tween(800, easing = androidx.compose.animation.core.CubicBezierEasing(.6f, 0f, .2f, 1f)))
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { showBack = !showBack }
            push.snapTo(0f)
            kotlinx.coroutines.delay(4200)
        }
    }
    @Composable fun face(b: Boolean, m: Modifier) = Box(m.fillMaxSize()) { if (b && back != null) back() else front() }
    Box(modifier.clipToBounds()) {
        if (push.value > 0f) {
            face(showBack, Modifier.graphicsLayer { translationY = -size.height * push.value })
            face(!showBack, Modifier.graphicsLayer { translationY = size.height * (1f - push.value) })
        } else face(showBack, Modifier)
    }
}

@Composable
private fun TilesC(nav: Nav, rec: Outcome<List<PlaylistSummary>>?) {
    val p = LocalInk.current.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val recent by remember(b) { b.user.recentTracks() }.collectAsStateWithLifecycle(emptyList())
    val daily by load(memo = "daily", cached = { discover.cachedDailySongs()?.value }) { discover.dailySongs() }
    val firstDaily = (daily as? Outcome.Success)?.value?.firstOrNull()
    val list = (rec as? Outcome.Success)?.value.orEmpty()
    Column(Modifier.padding(bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.height(126.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiveTile(Modifier.weight(1f).fillMaxHeight().background(p.fg).tap { nav.go(Route.Playlist(DAILY_ID, tx("每日推荐"))) }, 0,
                front = { Box(Modifier.fillMaxSize().padding(8.dp)) {
                    Txt(java.time.LocalDate.now().dayOfMonth.toString(), 60.sp, color = p.bg, weight = FontWeight.Light); Txt(tx("每日推荐"), 11.sp, color = p.bg, modifier = Modifier.align(Alignment.BottomStart))
                } },
                // the other face: today's first song, its cover filling the tile with the name on a tag
                back = firstDaily?.let { t -> { BoxWithConstraints(Modifier.fillMaxSize()) {
                    Cover(t.cover, maxOf(maxWidth, maxHeight), Modifier.align(Alignment.Center))
                    Box(Modifier.align(Alignment.BottomStart).background(p.fg).padding(horizontal = 5.dp, vertical = 1.dp)) { Txt(t.name, 11.sp, color = p.bg) }
                } } })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LiveTile(Modifier.weight(1f).fillMaxWidth().border(1.5.dp, p.fg).tap { scope.launch { startFm(b, nav) } }, 1700,
                    front = { Box(Modifier.fillMaxSize().padding(8.dp)) { Icon(Ic.radio, size = 24.dp); Txt(tx("私人 FM"), 11.sp, modifier = Modifier.align(Alignment.BottomStart)) } },
                    back = null)
                LiveTile(Modifier.weight(1f).fillMaxWidth().background(p.fg).tap { nav.go(Route.Playlist(LIKED_ID, tx("我喜欢的音乐"))) }, 3400,
                    front = { Box(Modifier.fillMaxSize().padding(8.dp)) {
                        Icon(Ic.heart, size = 24.dp, color = p.bg, style = IcStyle.Fill); Txt(txf("我喜欢 · %d", liked.size), 11.sp, color = p.bg, modifier = Modifier.align(Alignment.BottomStart))
                    } },
                    back = null)
            }
        }
        // on a wide screen four in a row (two in a row made tablet covers half the screen wide)
        val perRow = if (LocalWindow.current == WindowKind.Phone) 2 else 4
        list.take(4).chunked(perRow).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { pl ->
                    BoxWithConstraints(Modifier.weight(1f).tap { nav.go(Route.Playlist(pl.id, pl.name)) }) {
                        Cover(pl.cover, maxWidth)
                        Box(Modifier.align(Alignment.BottomStart).background(p.fg).padding(horizontal = 5.dp, vertical = 1.dp)) { Txt(pl.name, 11.sp, color = p.bg) }
                    }
                }
            }
        }
    }
}

const val LIKED_ID = Long.MIN_VALUE

@Composable
private fun MenuD(nav: Nav) {
    val p = LocalInk.current.palette; val ink = LocalInk.current; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val items = listOf(Triple(Ic.clock, tx("每日推荐"), "30"), Triple(Ic.radio, tx("私人 FM"), "FM"), Triple(Ic.heart, tx("我喜欢的音乐"), "${liked.size}"), Triple(Ic.clock, tx("最近播放"), ""))
    Column(Modifier.padding(top = 2.dp, bottom = 18.dp).rule(ink.faceLine, bottom = false)) {
        items.forEachIndexed { i, (icon, name, v) ->
            val sel = i == 0; val fg = if (sel) p.bg else p.fg; val mu = if (sel) p.bg else p.mu
            Row(Modifier.fillMaxWidth().height(44.dp).background(if (sel) p.fg else Color.Transparent).rule(p.fa).padding(horizontal = 10.dp).tap {
                when (i) { 0 -> nav.go(Route.Playlist(DAILY_ID, tx("每日推荐"))); 1 -> scope.launch { startFm(b, nav) }; 2 -> nav.go(Route.Playlist(LIKED_ID, tx("我喜欢的音乐"))); else -> nav.go(Route.Recent) }
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, size = 18.dp, color = fg); Txt(name, 14.sp, weight = FontWeight.SemiBold, color = fg, modifier = Modifier.weight(1f))
                Txt(v, 9.sp, family = InkFonts.pixel, color = mu); Icon(Ic.chevR, size = 14.dp, color = mu)
            }
        }
    }
}

// ---------- playlist ----------
@Composable
fun PlaylistPage(nav: Nav, r: Route.Playlist) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val playingId = rememberPlayingIdState()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    var filter by remember(r.id) { mutableStateOf("") }
    var finding by remember(r.id) { mutableStateOf(false) }
    // the C title bar's search key
    val tick0 = remember(r.id) { nav.findTick }
    LaunchedEffect(nav.findTick) { if (nav.findTick != tick0) { finding = !finding; if (!finding) filter = "" } }
    val ctxP = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(r.id) { RecentPlaylists.touch(ctxP, r.id) }
    fun daily(tracks: List<Track>) = PlaylistDetail(PlaylistSummary(DAILY_ID, tx("每日推荐"), null, platformName(b.auth.platform.value), null, tracks.size, 0, tx("根据你的听歌口味，每天 6:00 更新"), PlaylistKind.DAILY, false, false), tracks)
    val swap = rememberPageSwap()
    val wanted = b.settings.settings.collectAsStateWithLifecycle().value.songSorts[r.id] ?: SongSort.DEFAULT
    var sort by remember(r.id) { mutableStateOf(wanted) }
    val display by loadDisplay(r.id, memo = "playlist", cacheInEntrance = true, cached = {
        (if (r.id == DAILY_ID) discover.cachedDailySongs()?.value?.let { daily(it) } else playlists.cachedDetail(r.id)?.value)?.also { it.tracks.learn(sort) }
    }) {
        val found = if (r.id == DAILY_ID) when (val d = discover.dailySongs()) {
            is Outcome.Success -> Outcome.Success(daily(d.value))
            is Outcome.Failure -> d
        } else if (r.id == LIKED_ID) {
            when (val result = user.myPlaylists()) {
                is Outcome.Failure -> result
                is Outcome.Success -> result.value.firstOrNull { it.kind == PlaylistKind.LIKED }?.let {
                    playlists.detail(it.id)
                } ?: Outcome.Failure(AppError.NotAvailable(Unavailable.REMOVED))
            }
        } else playlists.detail(r.id)
        found.also { (it as? Outcome.Success)?.value?.tracks?.learn(sort) }
    }
    val data = display.outcome
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val detail = (data as? Outcome.Success)?.value
    var removed by remember(r.id) { mutableStateOf(emptySet<Long>()) }
    val mine by produceState(false, detail?.summary, b) { value = detail?.summary?.let { s -> s.kind == PlaylistKind.NORMAL && (s.isMine || (b.user.cachedMyPlaylists()?.value ?: (b.user.myPlaylists() as? Outcome.Success)?.value).orEmpty().any { it.id == s.id && it.isMine }) } == true }
    LaunchedEffect(nav.removedFromList, detail?.summary?.id) {
        val event = nav.removedFromList
        if (event != null && detail?.summary?.id == event.first) {
            removed = removed + event.second
            nav.removedFromList = null
        }
    }
    LaunchedEffect(wanted) { if (sort != wanted) { detail?.tracks?.learn(wanted); swap.run { sort = wanted } } }
    val tracks = remember(detail,removed,sort) { detail?.tracks.orEmpty().filterNot { it.id in removed }.inOrder(sort) }
    val shownNow = remember(tracks, filter) { filterTracks(tracks, filter) }
    val plRows = rememberTrackRows(shownNow, group = sort to filter)
    PickPage(tracks, shownNow, of = r.id, acts = if (mine && Feature.EDIT_PLAYLISTS in features()) listOf(PickAct(Ic.trash, tx("移除"), sure = tx("确认移除")) { songs ->
        run {
            b.playlists.removeTracks(r.id, songs.map(Track::id)).said { clearMemo(); removed = removed + songs.map(Track::id); txf("已从歌单移除 %d 首", songs.size) }
        }
    }) else emptyList()) {
    InkLazyColumn(Modifier.fillMaxSize().pageSwap(swap), state = listState, contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("歌单")) }
        item {
            Loading(display) { d ->
                val s = d.summary
                val ctx = QueueContext(if (s.kind == PlaylistKind.DAILY) QueueContext.Type.DAILY else if (s.kind == PlaylistKind.LIKED) QueueContext.Type.LIKED else QueueContext.Type.PLAYLIST, s.id, s.name)
                Column {
                    Row(Modifier.padding(top = 4.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Refresh(!s.heart && (s.cover != null || s.kind != PlaylistKind.DAILY)) { picture -> if (picture) Cover(s.cover, 104.dp, saveable = true) else Box(Modifier.size(104.dp).background(p.fg), contentAlignment = Alignment.Center) {
                            if (s.kind == PlaylistKind.LIKED) Icon(Ic.heart, size = 44.dp, color = p.bg, style = IcStyle.Fill) else Txt(java.time.LocalDate.now().dayOfMonth.toString(), 34.sp, weight = FontWeight.Bold, color = p.bg)
                        } }
                        Column(Modifier.weight(1f)) {
                            Txt(s.name, 17.sp, weight = FontWeight.Bold, family = ink.headFont, maxLines = 2)
                            Txt(s.creatorName, 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                            s.description?.let { Txt(it, 11.sp, color = p.mu, maxLines = 3) }
                        }
                        val options = txf("歌单封面：%s", s.name)
                        if (s.kind != PlaylistKind.DAILY) Box(Modifier.size(38.dp).semantics { contentDescription = options }.tap { nav.coverList = s }, contentAlignment = Alignment.Center) { Icon(Ic.more, size = 18.dp, color = p.mu) }
                    }
                    Row(Modifier.fillMaxWidth().rule(p.ln).padding(vertical = 6.dp).tap { if (tracks.isNotEmpty()) { b.playback.play(tracks, 0, ctx); nav.go(Route.Player) } },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(Modifier.size(26.dp).background(p.fg), contentAlignment = Alignment.Center) { Icon(Ic.play, size = 14.dp, color = p.bg, style = IcStyle.Fill) }
                        Txt(tx("播放全部"), 14.sp, weight = FontWeight.Bold); Refresh(tracks.size, Modifier.weight(1f)) { Txt(txf("%d 首", it), 11.sp, color = p.mu) }
                        // (a chart and the day's songs have an order that says something)
                        if (s.kind != PlaylistKind.TOPLIST && s.kind != PlaylistKind.DAILY && d.tracks.size > 1) Refresh(sort) { by -> SortButton(by != SongSort.DEFAULT) { nav.sortList = r.id } }
                        if (s.kind == PlaylistKind.LIKED && Feature.HEART_MODE in features() && d.tracks.isNotEmpty()) Box(Modifier.size(38.dp).tap {
                            // heart mode: smart continuation seeded with the playing (or first) liked song
                            scope.launch {
                                val seed = b.playback.state.value.current?.takeIf { c -> d.tracks.any { it.id == c.id } } ?: d.tracks.first()
                                when (val hm = b.discover.heartMode(seed.id, s.id)) {
                                    is Outcome.Success -> if (hm.value.isEmpty()) HeartMode.notes.tryEmit(tx("心动模式暂时没有推荐")) else {
                                        HeartMode.remember(b.playback.state.value)
                                        b.playback.play(listOf(seed) + hm.value.filter { it.id != seed.id }, 0, QueueContext(QueueContext.Type.HEART, s.id, tx("心动模式")))
                                        b.playback.setRepeat(RepeatMode.ALL)
                                        nav.go(Route.Player)
                                    }
                                    is Outcome.Failure -> HeartMode.notes.tryEmit(errorText(hm.error))
                                }
                            }
                        }, contentAlignment = Alignment.Center) { Icon(Ic.heart, style = IcStyle.LineFill) }
                        if (!s.isMine && s.id > 0 && s.kind != PlaylistKind.TOPLIST && Feature.SUBSCRIBE_PLAYLIST in features() && b.auth.platform.value == platformOf(s.id)) {
                            var sub by remember(s.id) { mutableStateOf(s.isSubscribed) }
                            Box(Modifier.size(38.dp).tap { sub = !sub; scope.launch { if (b.playlists.setSubscribed(s.id, sub) is Outcome.Failure) sub = !sub } }, contentAlignment = Alignment.Center) {
                                Refresh(sub) { on -> Icon(Ic.plus, style = if (on) IcStyle.Fill else IcStyle.Line, color = if (on) p.fg else p.mu) }
                            }
                        }
                        if (tracks.any { it.platform != Platform.LOCAL && it.platform != Platform.IMPORTED }) Box(Modifier.size(38.dp).tap { scope.launch { b.downloads.enqueue(tracks.filter { it.platform != Platform.LOCAL && it.platform != Platform.IMPORTED }) } }, contentAlignment = Alignment.Center) { Icon(Ic.download) }
                    }
                }
            }
        }
        (data as? Outcome.Success)?.value?.let { d ->
            val s = d.summary
            val ctx = QueueContext(if (s.kind == PlaylistKind.DAILY) QueueContext.Type.DAILY else if (s.kind == PlaylistKind.LIKED) QueueContext.Type.LIKED else QueueContext.Type.PLAYLIST, s.id, s.name)
            // find in this playlist: the search key in the action row opens it (long lists show it straight away)
            // the find box stays at the top while the list scrolls under it
            if (finding || d.tracks.size >= FILTER_FROM) stickyHeader { Box(Modifier.fillMaxWidth().background(p.bg)) { Appear { FilterField(filter, autoFocus = finding) { filter = it } } } }
            trackList(plRows, ctx, playingId, liked, b, scope, playAll = shownNow,
                cachedArrivalMs = display.cachedArrival?.atMs)
            if (filter.isNotBlank() && shownNow.isEmpty()) item { NoMatch(filter) }
        }
        item { PickRoom() }
    }
    LocateCurrent(listState, shownNow, playingId)
    }
}

// ---------- find in a long list ----------
const val FILTER_FROM = 20

fun filterTracks(tracks: List<Track>, q: String): List<Track> {
    val k = q.trim(); if (k.isEmpty()) return tracks
    return tracks.filter { it.name.contains(k, true) || it.artistText.contains(k, true) || it.album.name.contains(k, true) }
}

/** Nothing in this list matches [q]. */
@Composable
fun NoMatch(q: String) {
    val p = LocalInk.current.palette
    Appear(Modifier.fillMaxWidth()) { Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) { Txt(txf("没有匹配“%s”的歌", q.trim()), 12.sp, color = p.mu) } }
}

/** "Find in this playlist": filters by title, artist or album while typing. */
@Composable
fun FilterField(q: String, autoFocus: Boolean = false, hint: String = tx("在列表里找"), onSearch: (() -> Unit)? = null, onChange: (String) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(autoFocus) { if (autoFocus) runCatching { focus.requestFocus() } }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).border(1.dp, p.ln).padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(if (onSearch != null) Modifier.tap(onSearch) else Modifier) { Icon(Ic.search, size = 15.dp, color = p.mu) }; Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (q.isEmpty()) Txt(hint, 12.sp, color = p.mu)
            val hide = rememberHideKeyboard()
            BasicTextField(q, onChange, singleLine = true, textStyle = fieldStyle(12.sp), cursorBrush = SolidColor(p.fg), modifier = Modifier.fillMaxWidth().focusRequester(focus),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = if (onSearch != null) androidx.compose.ui.text.input.ImeAction.Search else androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { hide() }, onSearch = { onSearch?.invoke() }))
        }
        if (q.isNotEmpty()) Box(Modifier.size(22.dp).tap { onChange("") }, contentAlignment = Alignment.Center) { Icon(Ic.close, size = 13.dp, color = p.mu) }
    }
}

// ---------- search ----------
/** A request identity includes a generation so a rapid A → B → A never exposes A's previous rows. */
internal data class SearchRequest(val query: String, /** Null: in the lyrics that are on the device. */ val type: SearchType?, val generation: Int, val source: String? = null)

internal class SearchRows(
    val request: SearchRequest,
    hits: List<SearchHit>,
    val next: String? = null,
    private val consumed: Set<String> = emptySet(),
    val recentStart: Int = 0,
) {
    fun belongsTo(active: SearchRequest, typed: String): Boolean = request == active && request.query == typed
    val hits: List<SearchHit> = hits.distinctBy(SearchHit::searchKey)
    val tracks: List<Track> = this.hits.filterIsInstance<SearchHit.T>().map { it.track }
    val trackIndices: List<Int> = buildList {
        var trackIndex = 0
        this@SearchRows.hits.forEach { add(if (it is SearchHit.T) trackIndex++ else -1) }
    }

    /** Apply only the currently requested cursor. End if the server returns an already consumed cursor. */
    fun append(cursor: String, page: Page<SearchHit>): SearchRows {
        if (cursor != next || cursor in consumed) return this
        val seenCursors = consumed + cursor
        val continuation = page.next?.takeUnless { it.isBlank() || it in seenCursors }
        return SearchRows(request, hits + page.items, continuation, seenCursors, hits.size)
    }
}

private suspend fun ink.music.core.contract.SearchRepository.find(request: SearchRequest, next: String? = null): Outcome<Page<SearchHit>> =
    request.type?.let { search(request.query, it, next, request.source) } ?: lyrics(request.query, next)

private fun SearchHit.searchKey(): Pair<SearchType, Long> = when (this) {
    is SearchHit.T -> SearchType.TRACK to track.id
    is SearchHit.P -> SearchType.PLAYLIST to playlist.id
    is SearchHit.Ar -> SearchType.ARTIST to artist.id
    is SearchHit.Al -> SearchType.ALBUM to album.id
}

private sealed interface SearchFooter {
    data object Idle : SearchFooter
    data object Loading : SearchFooter
    data object End : SearchFooter
    data class Retry(val error: AppError) : SearchFooter
}


/** Don't let the old first row still drawn by Refresh receive taps or long presses. */
private fun Modifier.ignoreSearchTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

@Composable
fun SearchPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    var q by rememberSaveable { mutableStateOf("") }
    val history by b.search.history.collectAsStateWithLifecycle()
    val sources = readSources(charts = false)
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val provider = sources.find { it.id == selected } ?: sources.firstOrNull()
    val hot by load(provider, memo = "hot", cached = { provider?.let { search.cachedHot(it.id)?.value } }) {
        if (provider == null) Outcome.Success(emptyList()) else search.hot(provider.id)
    }
    val hotWords = (hot as? Outcome.Success)?.value.orEmpty()
    val hotArrived = remember(hotWords) { SystemClock.uptimeMillis() }
    val hotTail = remember(hotWords) { hotWords.drop(1) }
    val hotRows = rememberLeaving(hotTail) { it.word }
    val playingId = rememberPlayingIdState()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    var type by rememberSaveable { mutableStateOf<SearchType?>(SearchType.TRACK) }
    // Typing shows suggestions (debounced); the search itself runs on Enter, a suggestion, history or a hot word.
    var committed by rememberSaveable { mutableStateOf("") }
    var generation by rememberSaveable { mutableIntStateOf(0) }
    val searchList = androidx.compose.foundation.lazy.rememberLazyListState()
    val hideKeyboard = rememberHideKeyboard()
    val (readingCard, selectCard) = rememberLyricCardImport(nav, hideKeyboard)
    fun submit(k: String) {
        val query = k.trim()
        q = k
        if (committed != query) { committed = query; generation++; searchList.requestScrollToItem(0) }
        hideKeyboard()
        if (query.isNotEmpty()) scope.launch { b.search.addHistory(query) }
    }
    fun clear() {
        q = ""
        if (committed.isNotEmpty()) { committed = ""; generation++; searchList.requestScrollToItem(0) }
    }
    // The tab and query change immediately. Unlike PageSwap, this path neither takes a synchronous
    // screenshot nor waits for network/layout before displaying the new tab's loading state.
    val request = SearchRequest(committed, type, generation, provider?.id)
    val activeRequest by rememberUpdatedState(request)
    val activeQuery by rememberUpdatedState(q.trim())
    val response by load(request) {
        if (request.query.isBlank() || provider == null && request.type != null) Outcome.Success(SearchRows(request, emptyList()))
        else when (val result = search.find(request)) {
            is Outcome.Failure -> result
            is Outcome.Success -> Outcome.Success(SearchRows(request, result.value.items, result.value.next))
        }
    }
    // Even a fast local answer must not introduce expensive result composition in the frame that
    // acknowledges a tab/query change. Keep loading mounted until a frame has had a chance to draw.
    var ready by remember(request, response) { mutableStateOf<Outcome<SearchRows>?>(null) }
    LaunchedEffect(request, response) {
        val answer = response ?: return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        ready = answer
    }
    val initialRows = (ready as? Outcome.Success)?.value
    var appendedRows by remember(initialRows) { mutableStateOf<SearchRows?>(null) }
    val rows = appendedRows ?: initialRows
    val display = if (rows != null) Outcome.Success(rows) else ready
    val arrived = remember(rows) { SystemClock.uptimeMillis() }
    val typed = q.trim()
    val searching = typed.isNotEmpty() && typed == committed
    var loadingMore by remember(initialRows) { mutableStateOf(false) }
    var moreError by remember(initialRows) { mutableStateOf<AppError?>(null) }
    var moreAttempt by remember(initialRows) { mutableIntStateOf(0) }
    LaunchedEffect(b, request, searching, rows?.next, moreAttempt) {
        val current = rows ?: return@LaunchedEffect
        val cursor = current.next ?: return@LaunchedEffect
        if (!searching || moreError != null) return@LaunchedEffect
        // Footer is always present once page one arrives. Check its expected item count so that
        // an earlier query/category's LazyListLayoutInfo cannot start this page's continuation.
        val itemCount = maxOf(1, current.hits.size) + 3
        snapshotFlow {
            val layout = searchList.layoutInfo
            layout.totalItemsCount == itemCount &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= maxOf(0, itemCount - 5)
        }.first { it }
        if (!current.belongsTo(activeRequest, activeQuery)) return@LaunchedEffect
        loadingMore = true
        try {
            when (val result = withContext(Dispatchers.Default) {
                when (val nextPage = b.search.find(request, cursor)) {
                    is Outcome.Success -> Outcome.Success(current.append(cursor, nextPage.value))
                    is Outcome.Failure -> nextPage
                }
            }) {
                is Outcome.Success -> if (current.belongsTo(activeRequest, activeQuery)) appendedRows = result.value
                is Outcome.Failure -> if (current.belongsTo(activeRequest, activeQuery)) moreError = result.error
            }
        } finally {
            loadingMore = false
        }
    }
    LaunchedEffect(searchList.isScrollInProgress) { if (searchList.isScrollInProgress) hideKeyboard() }
    var suggestions by remember(typed, committed, provider) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(b, typed, committed, provider) {
        if (provider == null || typed.isEmpty() || typed == committed) return@LaunchedEffect
        kotlinx.coroutines.delay(260)
        suggestions = (b.search.suggest(typed, provider.id) as? Outcome.Success)?.value.orEmpty().take(8)
    }
    @Composable fun ResultRow(rows: SearchRows, index: Int) {
        val h = rows.hits[index]
        val enabled = rows.belongsTo(activeRequest, activeQuery)
        Box(if (enabled) Modifier else Modifier.ignoreSearchTouches()) {
            when (h) {
                is SearchHit.T -> {
                    val i = rows.trackIndices[index]
                    val playing = remember(playingId, h.track.id) { derivedStateOf { playingId.value == h.track.id } }
                    TrackRow(h.track, i, playing.value, h.track.id in liked, thumb = true, line = h.line,
                        onPlay = { if (enabled) b.playback.play(rows.tracks, i, QueueContext(QueueContext.Type.SEARCH, null, tx("搜索结果"))) },
                        onLike = { if (enabled) scope.launch { b.user.setLiked(h.track.id, h.track.id !in liked) } })
                }
                is SearchHit.P -> EntityRow(h.playlist.cover, h.playlist.name, txf("%d 首 · %s", h.playlist.trackCount, h.playlist.creatorName)) { if (enabled) nav.go(Route.Playlist(h.playlist.id, h.playlist.name)) }
                is SearchHit.Ar -> EntityRow(h.avatarUrl, h.artist.name, tx("歌手"), round = true) { if (enabled) nav.go(Route.Artist(h.artist.id, h.artist.name)) }
                is SearchHit.Al -> EntityRow(h.album.coverUrl, h.album.name, h.artists.joinToString(" / ") { it.name }) { if (enabled) nav.go(Route.Album(h.album.id, h.album.name)) }
            }
        }
    }
    PickPage(rows?.tracks.orEmpty().takeIf { searching }.orEmpty(), of = request) {
    InkLazyColumn(Modifier.fillMaxSize(), state = searchList, contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = 10.dp)) {
        item(key = "search-field") {
            Row(Modifier.fillMaxWidth().height(if (ink.isC) 30.dp else 36.dp).border(if (ink.isC) 1.5.dp else 1.dp, if (ink.isC) p.fg else p.ln).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Ic.search, size = 16.dp, color = p.mu)
                Box(Modifier.weight(1f)) {
                    if (q.isEmpty()) Txt(tx("搜索歌曲、歌手、专辑、歌词"), 13.sp, color = p.mu)
                    BasicTextField(q, { if (it.isBlank()) { clear(); q = it } else q = it }, singleLine = true, textStyle = fieldStyle(13.sp), cursorBrush = SolidColor(p.fg), modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { submit(q) }))
                }
                if (q.isNotEmpty()) Box(Modifier.size(26.dp).tap { clear() }, contentAlignment = Alignment.Center) { Icon(Ic.close, size = 14.dp, color = p.mu) }
                LyricCardImportButton(readingCard, selectCard)
            }
            Spacer(Modifier.height(18.dp))
        }
        if (typed.isBlank()) {
            // nowhere to search yet: the one thing to do here is adding a plugin
            item(key = "no-catalog") { ScreenVisibility(provider == null) {
                Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
                    Txt(tx("还没有可搜索的曲库"), 16.sp, weight = FontWeight.SemiBold)
                    Txt(tx("导入 MusicFree 插件后，即可搜索和播放在线歌曲。"), 12.sp, color = p.mu, maxLines = 3, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
                    Box(Modifier.border(1.dp, p.fg).tap { hideKeyboard(); nav.go(Route.Sources) }.padding(horizontal = 14.dp, vertical = 7.dp)) { Txt(tx("音源管理"), 13.sp) }
                }
            } }
            item(key = "history-heading") { SectionHead(1, tx("搜索历史")) }
            item(key = "history") {
                FlowRow(Modifier.padding(bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val owner = (b.auth.session.collectAsStateWithLifecycle().value as? Session.LoggedIn)?.profile?.id
                    val entries = rememberLeaving(history,group = owner) { it }
                    entries.forEach { entry -> key(entry.key) {
                        LeavingRow(entry) {
                            Box(Modifier.border(1.dp,p.ln).tapHold(
                                onClick = { if (!entry.leaving) submit(entry.item) },
                                onLongClick = {
                                    if (!entry.leaving) {
                                        hideKeyboard()
                                        nav.historyMenu = HistoryMenu(entry.item,owner) {
                                            scope.launch { b.search.removeHistory(entry.item) }
                                        }
                                    }
                                }
                            ).padding(horizontal = 11.dp,vertical = 5.dp)) { Txt(entry.item,12.sp) }
                        }
                    } }
                }
            }
            // no plugin has such a list: nothing is shown of it, its loading neither
            if (hotWords.isNotEmpty()) item(key = "hot-heading") { SectionHead(2, tx("热搜榜"), shortDate()) }
            // Morph the loading mark into just the first row, not an off-screen, all-rows-high layer.
            // Every other row is independently laid out/revealed by the lazy list, with the same screen effects.
            if (hotWords.isNotEmpty()) item(key = "hot-state") { Loading(hot) { words -> words.firstOrNull()?.let { HotSearchRow(it, 0, ::submit) } } }
            items(hotRows, key = { "hot/${it.key}" }, contentType = { "hot-row" }) { r ->
                val moving = LocalListMoving.current
                val fresh = remember { SystemClock.uptimeMillis() - hotArrived < 250 && !moving() }
                LeavingRow(r) {
                    Appear(enabled = fresh, stagger = true) {
                        HotSearchRow(r.item, r.index + 1) { if (!r.leaving) submit(it) }
                    }
                }
            }
        } else if (typed != committed) {
            item(key = "suggestions") {
                Column {
                    (listOf(typed) + suggestions.filter { it != typed }).forEachIndexed { i, sgt ->
                        Row(Modifier.fillMaxWidth().height(42.dp).rule(p.fa, dotted = ink.isC).tap { submit(sgt) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Ic.search, size = 14.dp, color = p.mu)
                            Txt(if (i == 0) txf("搜索“%s”", sgt) else sgt, 13.sp, color = p.fg, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            item(key = "search-types") {
                Column {
                    // (the lyrics on the device are the same for every source)
                    Refresh(sources.takeIf { type != null }.orEmpty()) { options ->
                        if (options.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            options.forEach { option ->
                                val active = option == provider
                                Row(Modifier.heightIn(min = 40.dp).tap {
                                    if (!active) {
                                        selected = option.id
                                        generation++
                                        searchList.requestScrollToItem(0)
                                    }
                                }, verticalAlignment = Alignment.CenterVertically) {
                                    Refresh(active) { if (it) Icon(Ic.check, size = 15.dp) }
                                    Txt(option.name, 13.sp, weight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) p.fg else p.mu)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().rule(p.fa), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    listOf(SearchType.TRACK to tx("单曲"), SearchType.PLAYLIST to tx("歌单"), SearchType.ARTIST to tx("歌手"), SearchType.ALBUM to tx("专辑"), null to tx("歌词")).forEach { (k, l) ->
                        Column(Modifier.tap { if (type != k) { type = k; generation++; searchList.requestScrollToItem(0) } }) {
                            Txt(l, 13.sp, weight = if (type == k) FontWeight.SemiBold else FontWeight.Normal, color = if (type == k) p.fg else p.mu, modifier = Modifier.padding(vertical = 6.dp))
                            Box(Modifier.height(2.dp).width(26.dp).background(if (type == k) p.fg else Color.Transparent))
                        }
                    }
                    }
                    // (C has it in the title bar)
                    if (!ink.isC) PickToggle(height = 32.dp)
                }
                }
            }
            // Keep the slot stable across tab switches, so the loader plays both its entrance and
            // its exit. This first-row transition does not snapshot or compose the whole list.
            item(key = "search-state") {
                Loading(display, onRetry = { generation++ }, of = { it.request }) { answer ->
                    if (answer.hits.isEmpty()) Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                        Txt(if (provider == null && type != null) tx("没有可用的搜索来源") else txf("没有找到“%s”", answer.request.query), 13.sp, color = p.mu)
                    } else ResultRow(answer, 0)
                }
            }
            if (rows != null) {
                items(count = (rows.hits.size - 1).coerceAtLeast(0),
                    key = { i -> "hit/${request.generation}/$i" },
                    contentType = { i -> rows.hits[i + 1]::class }) { i ->
                    val index = i + 1
                    val moving = LocalListMoving.current
                    val fresh = remember { index >= rows.recentStart && SystemClock.uptimeMillis() - arrived < 250 && !moving() }
                    Appear(enabled = fresh, stagger = true) { ResultRow(rows, index) }
                }
                val footer = when {
                    moreError != null -> SearchFooter.Retry(checkNotNull(moreError))
                    loadingMore -> SearchFooter.Loading
                    rows.next == null && rows.hits.isNotEmpty() -> SearchFooter.End
                    else -> SearchFooter.Idle
                }
                item(key = "search-more") { Column {
                    Refresh(footer, modifier = Modifier.fillMaxWidth(), animateSize = false) { state ->
                        when (state) {
                            SearchFooter.Idle -> Unit
                            SearchFooter.Loading -> Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) { LoadingMark() }
                            SearchFooter.End -> Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                                Txt(tx("没有更多了"), 11.sp, color = p.mu)
                            }
                            is SearchFooter.Retry -> Column(Modifier.fillMaxWidth().padding(vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Txt(errorText(state.error), 12.sp, color = p.mu, maxLines = 3)
                                Box(Modifier.border(1.dp, p.fg).tap {
                                    if (moreError != null) { moreError = null; moreAttempt++ }
                                }.padding(horizontal = 16.dp, vertical = 6.dp)) { Txt(tx("重试"), 12.sp) }
                            }
                        }
                    }
                    PickRoom(0.dp)
                } }
            }
        }
    }
    }
}

internal class HistoryMenu(val word: String,val owner: Long?,val remove: () -> Unit)

@Composable
internal fun HistorySheet(request: HistoryMenu,nav: Nav,release: () -> Unit) {
    val backend = LocalBackend.current
    val session by backend.auth.session.collectAsStateWithLifecycle()
    var delete by remember { mutableStateOf(false) }
    fun close() { if (nav.historyMenu === request) nav.historyMenu = null }
    LaunchedEffect(session) {
        if ((session as? Session.LoggedIn)?.profile?.id != request.owner) close()
    }
    DisposableEffect(request) {
        onDispose {
            if (delete && (backend.auth.session.value as? Session.LoggedIn)?.profile?.id == request.owner) request.remove()
            release()
        }
    }
    Column(Modifier.fillMaxWidth().background(LocalInk.current.palette.bg).padding(horizontal=pad,vertical=16.dp)) {
        Txt(request.word,16.sp,weight=FontWeight.SemiBold,maxLines=2)
        SettingRow(tx("删除")) { delete = true; close() }
        SettingRow(tx("取消")) { close() }
    }
}

@Composable
private fun HotSearchRow(h: HotSearch, i: Int, onSelect: (String) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    Row(Modifier.fillMaxWidth().height(40.dp).rule(p.fa, dotted = ink.isC).tap { onSelect(h.word) }, verticalAlignment = Alignment.CenterVertically) {
        Txt("${i + 1}", 13.sp, weight = FontWeight.SemiBold, color = if (i < 3) p.fg else p.mu, modifier = Modifier.width(24.dp), family = if (ink.isA) InkFonts.serif else InkFonts.pixel)
        Txt(h.word, 13.sp, modifier = Modifier.weight(1f))
        h.label?.let { Box(Modifier.padding(end = 6.dp).background(p.fg).padding(horizontal = 3.dp)) { Txt(it, 9.sp, weight = FontWeight.Bold, color = p.bg) } }
        if (h.score > 0) {
            val amount = when {
                Lang.en && h.score >= 1000 -> "${h.score / 1000}k"
                !Lang.en && h.score >= 10000 -> "${h.score / 10000}万"
                else -> h.score.toString()
            }
            Txt(amount,10.5.sp,color=p.mu)
        }
    }
}


// ---------- library ----------
@Composable
fun LibraryPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val session by b.auth.session.collectAsStateWithLifecycle()
    val result = nav.playlistResult
    LaunchedEffect(result) {
        if (result != null) kotlinx.coroutines.delay(4500)
        if (nav.top == Route.Library && nav.playlistResult == result) nav.playlistResult = null
    }
    suspend fun List<PlaylistSummary>.learn() = also { if (b.settings.settings.value.playlistOrder == PlaylistOrder.NAME) Alphabet.learn(map { it.name }) }
    suspend fun Outcome<List<PlaylistSummary>>.learn() = also { (it as? Outcome.Success)?.value?.learn() }
    val mine by load(session, memo = "mine", cached = { user.cachedMyPlaylists()?.value?.learn() }) { user.myPlaylists().learn() }
    val owner = (session as? Session.LoggedIn)?.profile
    val edits = remember(owner?.id) { mutableStateMapOf<Long, String?>() }
    val raw = (mine as? Outcome.Success)?.value.orEmpty().mapNotNull { list ->
        if (list.id !in edits) list else edits[list.id]?.let { list.copy(name = it) }
    }
    val order = b.settings.settings.collectAsStateWithLifecycle().value.playlistOrder
    val ctxL = androidx.compose.ui.platform.LocalContext.current
    val curList = remember(raw, order, RecentPlaylists.version) { when (order) {
        PlaylistOrder.DEFAULT -> raw
        PlaylistOrder.RECENT -> RecentPlaylists.order(ctxL, raw)
        PlaylistOrder.NAME -> raw.partition { it.kind == PlaylistKind.LIKED }.let { (liked, rest) -> liked + rest.sortedByName { it.name } }
    } }
    // a playlist deleted goes the screen's way; the other order just shows
    val plRows = rememberLeaving(curList, group = order) { it.id }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("我的")) { Box(Modifier.size(38.dp).tap { nav.go(Route.Settings) }, contentAlignment = Alignment.Center) { Icon(Ic.gear) } } }
        item {
            val f = features()
            val entries = listOfNotNull(Triple(Ic.folder, tx("本地音乐"), Route.Local), Triple(Ic.download, tx("我的下载"), Route.Downloads), Triple(Ic.clock, tx("最近播放"), Route.Recent),
                Triple(Ic.grains, tx("听歌时长"), Route.Listening),
                Triple(Ic.list, tx("听歌排行"), Route.Ranking).takeIf { Feature.LISTEN_RANKING in f },
                Triple(Ic.cloud, tx("我的云盘"), Route.Cloud).takeIf { Feature.CLOUD in f })
            BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                // Where the longest word would touch the one beside it (English on a narrow phone): A sets all the names a size
                // smaller; the pixels of C and D cannot be made smaller, and each name takes the room of its longest word there.
                val measurer = androidx.compose.ui.text.rememberTextMeasurer(); val density = androidx.compose.ui.platform.LocalDensity.current
                val names = entries.map { it.second }; val gap = with(density) { 4.dp.toPx() }
                val words = remember(names, density, ink.theme) {
                    val style = if (ink.isA) ts(11.sp) else pixelSnapped(ts(11.sp, family = InkFonts.pixelCjk), density)
                    names.map { name -> name.split(' ').maxOf { measurer.measure(it, style).size.width } }
                }
                val tight = words.max() > constraints.maxWidth / entries.size - gap
                Row(Modifier.fillMaxWidth()) {
                    entries.forEachIndexed { i, (icon, label, r) ->
                        Column(Modifier.weight(if (tight && !ink.isA) words[i] + gap else 1f).tap { nav.go(r) }.padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Icon(icon, size = 22.dp)
                            Txt(label, if (tight && ink.isA) 10.sp else 11.sp, if (tight && ink.isA) Modifier.wholeWords() else Modifier,
                                maxLines = 2, align = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().rule(p.fa).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Column {
                    Txt(tx("创建的歌单"), 13.sp, weight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 6.dp))
                    Box(Modifier.height(2.dp).width(60.dp).background(p.fg))
                }
                Spacer(Modifier.weight(1f))
                Row(Modifier.heightIn(min = 40.dp).tap { nav.go(Route.ImportPlaylist) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Ic.download, size = 17.dp)
                    Txt(tx("导入"),13.sp)
                }
            }
            Refresh(result) { it?.let { message -> Txt(message.second, 13.sp, maxLines = 2, modifier = Modifier.padding(vertical=8.dp)) } }
        }
        item {
            SettingRow(tx("新建歌单"),icon=Ic.plus) { nav.go(Route.ListTools) }
            if (mine !is Outcome.Success) Loading(mine) {}
        }
        items(plRows, key = { it.key }) { r ->
            val pl = r.item
            // a playlist that fresh data brought comes in the screen's way (see trackList)
            val page = LocalPageLoads.current
            val moving = LocalListMoving.current
            val fresh = remember { DataRefresh.recent(page) && !moving() }
            LeavingRow(r) { Appear(enabled = fresh || result?.first == pl.id, stagger = true) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp).tap { if (!r.leaving) nav.go(Route.Playlist(pl.id, pl.name)) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Refresh(pl.heart) { heart -> if (heart) Box(Modifier.size(46.dp).background(p.fg), contentAlignment = Alignment.Center) { Icon(Ic.heart, size = 20.dp, color = p.bg, style = IcStyle.Fill) } else Cover(pl.cover, 46.dp) }
                        Column(Modifier.weight(1f)) {
                            Refresh(pl.name) { Txt(it,14.sp,weight=FontWeight.Medium) }
                            Refresh(pl.trackCount) { Txt(txf("%d 首 · %s", it, pl.creatorName),11.sp,color=p.mu) }
                        }
                        val menuLabel = txf("管理歌单：%s", pl.name)
                        if (canManage(pl,owner)) Box(Modifier.size(40.dp).semantics { contentDescription = menuLabel }.tap {
                            if (!r.leaving && owner != null) nav.playlistMenu = PlaylistMenu(owner.id,pl) { name ->
                                edits[pl.id] = name
                            }
                        },contentAlignment=Alignment.Center) { Icon(Ic.more,size=18.dp,color=p.mu) }
                        else Icon(Ic.chevR, size = 16.dp, color = p.mu)
                    }
            } }
        }
    }
}

/**
 * "Where is the song playing now": a small key at the bottom right while that song is in this list but off screen;
 * a tap brings it to the upper third. [shown] are the rows on screen in order; [trailing] the lazy items after them.
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.LocateCurrent(list: androidx.compose.foundation.lazy.LazyListState, shown: List<Track>, currentId: androidx.compose.runtime.State<Long?>, trailing: Int = 1) {
    val ink = LocalInk.current; val p = ink.palette; val scope = rememberCoroutineScope()
    val indexes = remember(shown) {
        HashMap<Long, Int>(shown.size).apply { shown.forEachIndexed { i, track -> putIfAbsent(track.id, i) } }
    }
    val target by remember(list, indexes, currentId, trailing) {
        derivedStateOf {
            val at = currentId.value?.let(indexes::get)
            if (at == null) -1 else list.layoutInfo.totalItemsCount - trailing - shown.size + at
        }
    }
    val off by remember(list, indexes, currentId, trailing) {
        derivedStateOf { target >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == target } }
    }
    // (not over the boxes while songs are ticked)
    ScreenVisibility(off && LocalPick.current?.asked != true, Modifier.align(Alignment.BottomEnd).padding(16.dp), fadeOnly = true) {
        Box(Modifier.size(40.dp).drawBehind { if (ink.isA) inkShadow(ink, Offset(3.dp.toPx(), 3.dp.toPx()), size) }
            .background(p.bg).border(if (ink.isA) 1.dp else 1.5.dp, p.fg)
            .tap { scope.launch { val h = list.layoutInfo.viewportSize.height / 3; if (ink.instant) list.scrollToItem(target, -h) else list.animateScrollToItem(target, -h) } },
            contentAlignment = Alignment.Center) { Icon(Ic.locate, size = 20.dp) }
    }
}

/** 推荐歌单 › 更多: every recommended playlist, three covers a row (D: a list, its panel is too narrow for a grid). */
@Composable
fun RecPlaylistsPage(nav: Nav) {
    val ink = LocalInk.current
    val rec by load(memo = "rec", cached = { discover.cachedRecommendedPlaylists()?.value }) { discover.recommendedPlaylists() }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("推荐歌单")) }
        item { Loading(rec) { } }
        val list = (rec as? Outcome.Success)?.value.orEmpty()
        if (ink.isD) items(list.size) { i -> val pl = list[i]; EntityRow(pl.cover, pl.name, txf("%d 首", pl.trackCount)) { nav.go(Route.Playlist(pl.id, pl.name)) } }
        else item { PlaylistGrid(nav, list, limit = list.size) }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/**
 * "根据《xx》为你推荐" as one section: one page per seed song, swiped sideways; the heading names the page in view and
 * 全部 opens that seed's similar songs. Dots under the rows tell how many there are.
 */
@Composable
private fun BasedOnPager(no: Int, all: List<SeededRecs>, nav: Nav, playingId: Long?, liked: Set<Long>) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val pager = androidx.compose.foundation.pager.rememberPagerState { all.size }
    val now = all[pager.currentPage.coerceIn(0, all.lastIndex)]
    Column(Modifier.padding(bottom = 10.dp)) {
        SectionHead(no, now.title, now.seed?.let { tx("全部") }, refreshTitle = true) { now.seed?.let { nav.go(Route.Similar(it.id, it.name)) } }
        androidx.compose.foundation.pager.HorizontalPager(pager, Modifier.fillMaxWidth(), pageSpacing = 16.dp, verticalAlignment = Alignment.Top,
            flingBehavior = androidx.compose.foundation.pager.PagerDefaults.flingBehavior(pager,
                snapAnimationSpec = if (ink.instant) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(stiffness = 500f))) { page ->
            val recs = all[page]
            val ctx = QueueContext(QueueContext.Type.CUSTOM, null, recs.title)
            Column {
                recs.tracks.take(3).forEachIndexed { i, t ->
                    TrackRow(t, i, playingId == t.id, t.id in liked, onPlay = { b.playback.play(recs.tracks, recs.tracks.indexOf(t).coerceAtLeast(0), ctx) },
                        onLike = { scope.launch { b.user.setLiked(t.id, t.id !in liked) } }, thumb = true)
                }
            }
        }
        if (all.size > 1) Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.Center) {
            repeat(all.size) { i ->
                val on = i == pager.currentPage
                Box(Modifier.padding(horizontal = 3.dp).size(if (ink.isA) 5.dp else 6.dp)
                    .then(if (ink.isA) Modifier.clip(androidx.compose.foundation.shape.CircleShape) else Modifier)
                    .background(if (on) (if (ink.isD) ink.accent else p.fg) else p.ln))
            }
        }
    }
}
