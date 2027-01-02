package ink.music.ui

import ink.music.ui.theme.Appear
import ink.music.ui.theme.LeavingRow
import ink.music.ui.theme.rememberLeaving
import ink.music.ui.theme.pageSwap
import ink.music.ui.theme.rememberPageSwap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.activity.compose.BackHandler
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import ink.music.core.contract.PlaybackRateControl
import ink.music.core.contract.MIN_PLAYBACK_RATE
import ink.music.core.contract.MAX_PLAYBACK_RATE
import ink.music.core.contract.validPlaybackRate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.*
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.Refresh
import kotlinx.coroutines.launch

/** Cover or photo; a missing artist photo becomes a ring with the first character. */
@Composable
fun Avatar(url: String?, name: String, size: androidx.compose.ui.unit.Dp, round: Boolean) {
    val p = LocalInk.current.palette
    if (url == null && round) Box(Modifier.size(size).clip(CircleShape).border(1.5.dp, p.fg, CircleShape), contentAlignment = Alignment.Center) {
        Txt(name.take(1), (size.value * .4f).sp, weight = FontWeight.Bold, family = LocalInk.current.headFont)
    } else Cover(url, size, saveable = size >= 80.dp, shape = if (round) CircleShape else null)
}

/** One row for a playlist, artist or album (search results, artist page). */
@Composable
fun EntityRow(cover: String?, title: String, sub: String, round: Boolean = false, onClick: () -> Unit) {
    val p = LocalInk.current.palette
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp).tap(onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Avatar(cover, title, 46.dp, round)
        Column(Modifier.weight(1f)) { Txt(title, 14.sp, weight = FontWeight.Medium); Txt(sub, 11.sp, color = p.mu) }
        Icon(Ic.chevR, size = 16.dp, color = p.mu)
    }
}

/** Shared body for album, artist, recent and similar track lists. */
@Composable
internal fun TrackListPage(nav: Nav, header: String, data: Outcome<Pair<@Composable () -> Unit, List<Track>>>?, tool: (@Composable (List<Track>) -> Unit)? = null, empty: String? = null, acts: List<PickAct> = emptyList(),
                           ctx: (List<Track>) -> QueueContext) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("") }
    var finding by remember { mutableStateOf(false) }
    val tick0 = remember { nav.findTick }
    LaunchedEffect(nav.findTick) { if (nav.findTick != tick0) { finding = !finding; if (!finding) filter = "" } }
    val playingId = rememberPlayingIdState()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val tracks = (data as? Outcome.Success)?.value?.second.orEmpty()
    val shownNow = remember(tracks, filter) { filterTracks(tracks, filter) }
    val shownRows = rememberTrackRows(shownNow, group = filter)
    PickPage(tracks, shownNow, of = header, acts = acts) {
    InkLazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, header) }
        item {
            Loading(data) { (head, tracks) ->
                val c = ctx(tracks)
                Column {
                    head()
                    Row(Modifier.fillMaxWidth().rule(p.ln).padding(vertical = 6.dp).tap { if (tracks.isNotEmpty()) { b.playback.play(tracks, 0, c); nav.go(Route.Player) } },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(Modifier.size(26.dp).background(p.fg), contentAlignment = Alignment.Center) { Icon(Ic.play, size = 14.dp, color = p.bg, style = IcStyle.Fill) }
                        Txt(tx("播放全部"), 14.sp, weight = FontWeight.Bold)
                        if (tool == null) { Txt(txf("%d 首", tracks.size), 11.sp, color = p.mu); Spacer(Modifier.weight(1f)) }
                        else { Refresh(tracks.size, Modifier.weight(1f)) { Txt(txf("%d 首", it), 11.sp, color = p.mu) }; tool(tracks) }
                    }
                }
            }
        }
        if (empty != null && data is Outcome.Success && shownRows.isEmpty() && tracks.isEmpty())
            item { Appear { Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) { Txt(empty, 12.sp, color = p.mu) } } }
        (data as? Outcome.Success)?.value?.second?.let { tracks ->
            if (finding || tracks.size >= FILTER_FROM) stickyHeader { Box(Modifier.fillMaxWidth().background(p.bg)) { Appear { FilterField(filter, autoFocus = finding) { filter = it } } } }
            trackList(shownRows, ctx(tracks), playingId, liked, b, scope, playAll = shownNow)
            if (filter.isNotBlank() && shownNow.isEmpty()) item { NoMatch(filter) }
        }
        item { PickRoom() }
    }
    LocateCurrent(listState, shownNow, playingId)
    }
}

@Composable
internal fun DetailHead(cover: String?, title: String, sub: String, desc: String?, round: Boolean = false) {
    val ink = LocalInk.current; val p = ink.palette
    Row(Modifier.padding(top = 4.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Avatar(cover, title, 104.dp, round)
        Column {
            Txt(title, 17.sp, weight = FontWeight.Bold, family = ink.headFont, maxLines = 2)
            Txt(sub, 12.sp, modifier = Modifier.padding(vertical = 6.dp))
            desc?.let { Txt(it, 11.sp, color = p.mu, maxLines = 3) }
        }
    }
}

@Composable
fun AlbumPage(nav: Nav, r: Route.Album) {
    fun view(a: AlbumDetail) = Pair<@Composable () -> Unit, List<Track>>({
        DetailHead(a.album.coverUrl, a.album.name, a.artists.joinToString(" / ") { it.name }, a.description)
    }, a.tracks)
    val data by load(r.id, memo = "album", cached = { catalog.cachedAlbum(r.id)?.value?.let { view(it) } }) {
        when (val a = catalog.album(r.id)) { is Outcome.Success -> Outcome.Success(view(a.value)); is Outcome.Failure -> a }
    }
    TrackListPage(nav, tx("专辑"), data) { QueueContext(QueueContext.Type.ALBUM, r.id, r.title) }
}

@Composable
fun ArtistPage(nav: Nav, r: Route.Artist) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val playingId = rememberPlayingIdState()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val data by load(r.id, memo = "artist", cached = { catalog.cachedArtist(r.id)?.value }) { catalog.artist(r.id) }
    var tab by remember(r.id) { mutableIntStateOf(0) }
    val swap = rememberPageSwap()
    val a = (data as? Outcome.Success)?.value
    val hotRows = rememberTrackRows(a?.hotSongs.orEmpty())
    val ctx = QueueContext(QueueContext.Type.ARTIST, r.id, r.title)
    PickPage(if (tab == 0) a?.hotSongs.orEmpty() else emptyList(), of = tab) {
    InkLazyColumn(Modifier.fillMaxSize().pageSwap(swap), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("歌手")) }
        item {
            Loading(data) { d ->
                Column(Modifier.padding(bottom = 10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(d.avatarUrl, d.artist.name, 96.dp, round = true)
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Txt(d.artist.name, 20.sp, weight = FontWeight.Bold, family = ink.headFont, maxLines = 2, modifier = Modifier.weight(1f, fill = false))
                                // follow / unfollow, optimistic
                                var followed by remember(d.artist.id, d.followed) { mutableStateOf(d.followed) }
                                if (Feature.FOLLOW_ARTIST in features() && b.auth.platform.value == platformOf(d.artist.id)) Refresh(followed) { f ->
                                    Box(Modifier.border(1.dp, p.fg).background(if (f) p.fg else Color.Transparent).tap {
                                        followed = !f
                                        scope.launch { if (b.catalog.setArtistFollowed(d.artist.id, !f) is Outcome.Failure) followed = f }
                                    }.padding(horizontal = 10.dp, vertical = 3.dp)) { Txt(if (f) tx("已关注") else tx("关注"), 11.sp, color = if (f) p.bg else p.fg) }
                                }
                            }
                            if (d.alias.isNotEmpty()) Txt(d.alias.joinToString(" / "), 11.sp, color = p.mu, maxLines = 2)
                            Spacer(Modifier.height(8.dp))
                            // the numbers, newspaper-box style
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                listOfNotNull(
                                    d.musicCount.takeIf { it > 0 }?.let { compactCount(it) to tx("单曲") },
                                    d.albumCount.takeIf { it > 0 }?.let { compactCount(it) to tx("专辑") },
                                    d.mvCount.takeIf { it > 0 }?.let { compactCount(it) to "MV" },
                                    d.fans?.let { compactCount(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) to tx("粉丝") },
                                ).forEach { (n, l) -> Column { Txt(n, 15.sp, weight = FontWeight.SemiBold, family = if (ink.isA) InkFonts.serif else InkFonts.sans); Txt(l, 10.sp, color = p.mu) } }
                            }
                        }
                    }
                    d.briefDesc?.takeIf { it.isNotBlank() }?.let { Txt(it, 12.sp, color = p.mu, maxLines = 3, modifier = Modifier.padding(top = 10.dp).tap { if (tab != 2) swap.run { tab = 2 } }) }
                }
            }
        }
        if (a != null) {
            item {
                Row(Modifier.fillMaxWidth().rule(p.fa).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    listOf(tx("热门歌曲"), tx("专辑"), tx("简介")).forEachIndexed { i, l ->
                        Column(Modifier.tap { if (tab != i) swap.run { tab = i } }) {
                            Txt(l, 13.sp, weight = if (tab == i) FontWeight.SemiBold else FontWeight.Normal, color = if (tab == i) p.fg else p.mu, modifier = Modifier.padding(vertical = 6.dp))
                            Box(Modifier.height(2.dp).width(26.dp).background(if (tab == i) p.fg else Color.Transparent))
                        }
                    }
                }
            }
            when (tab) {
                0 -> {
                    item {
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).tap { if (a.hotSongs.isNotEmpty()) { b.playback.play(a.hotSongs, 0, ctx); nav.go(Route.Player) } },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Box(Modifier.size(26.dp).background(p.fg), contentAlignment = Alignment.Center) { Icon(Ic.play, size = 14.dp, color = p.bg, style = IcStyle.Fill) }
                            Txt(tx("播放全部"), 14.sp, weight = FontWeight.Bold); Txt(txf("%d 首", a.hotSongs.size), 11.sp, color = p.mu)
                        }
                    }
                    trackList(hotRows, ctx, playingId, liked, b, scope, playAll = a.hotSongs)
                }
                1 -> {
                    if (a.albums.isEmpty()) item { Txt(txf("共 %d 张专辑", a.albumCount), 12.sp, color = p.mu, modifier = Modifier.padding(vertical = 20.dp)) }
                    items(a.albums.size) { i ->
                        val al = a.albums[i]
                        val date = al.publishTime?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() }
                        EntityRow(al.album.coverUrl, al.album.name, listOfNotNull(date, txf("%d 首", al.trackCount).takeIf { al.trackCount > 0 }).joinToString(" · ")) { nav.go(Route.Album(al.album.id, al.album.name)) }
                    }
                }
                else -> {
                    val sections = a.intro.ifEmpty { listOfNotNull(a.briefDesc?.takeIf { it.isNotBlank() }?.let { IntroSection(tx("简介"), it) }) }
                    if (sections.isEmpty()) item { Txt(tx("暂无简介"), 12.sp, color = p.mu, modifier = Modifier.padding(vertical = 20.dp)) }
                    items(sections.size) { i ->
                        Column(Modifier.padding(vertical = 10.dp)) {
                            Txt(sections[i].title, 14.sp, weight = FontWeight.SemiBold, family = ink.headFont)
                            Txt(sections[i].text, 13.sp, maxLines = 200, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
        item { PickRoom() }
    }
    }
}

/** Songs like this one (simi_song). */
@Composable
fun SimilarPage(nav: Nav, r: Route.Similar) {
    val res by load(r.trackId, memo = "similar") { catalog.similarTracks(r.trackId) }
    val data = when (val x = res) { null -> null; is Outcome.Failure -> x; is Outcome.Success -> Outcome.Success<Pair<@Composable () -> Unit, List<Track>>>(Pair({
        Txt(txf("和《%s》相似的歌", r.title), 13.sp, color = LocalInk.current.palette.mu, modifier = Modifier.padding(vertical = 8.dp)) }, x.value)) }
    TrackListPage(nav, tx("相似歌曲"), data) { QueueContext(QueueContext.Type.CUSTOM, null, tx("相似歌曲")) }
}

/** Listening ranking (user_record): the last week or all time, with play counts. */
@Composable
fun RankingPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val playingId = rememberPlayingId()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    var weekly by remember { mutableStateOf(true) }
    val res by load(weekly, memo = "ranking") { user.listeningRanking(weekly) }
    val list = (res as? Outcome.Success)?.value.orEmpty()
    val tracks = remember(list) { list.map { it.track } }
    PickPage(tracks, of = weekly) {
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("听歌排行")) }
        item {
            Row(Modifier.fillMaxWidth().rule(p.fa).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                listOf(true to tx("最近一周"), false to tx("所有时间")).forEach { (k, l) ->
                    Column(Modifier.tap { weekly = k }) {
                        Txt(l, 13.sp, weight = if (weekly == k) FontWeight.SemiBold else FontWeight.Normal, color = if (weekly == k) p.fg else p.mu, modifier = Modifier.padding(vertical = 6.dp))
                        Box(Modifier.height(2.dp).width(26.dp).background(if (weekly == k) p.fg else Color.Transparent))
                    }
                }
            }
        }
        item { Loading(res) { } }
        items(list.size) { i ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { TrackRow(tracks[i], i, playingId == tracks[i].id, tracks[i].id in liked,
                    onPlay = { b.playback.play(tracks, i, QueueContext(QueueContext.Type.CUSTOM, null, tx("听歌排行"))) },
                    onLike = { scope.launch { b.user.setLiked(tracks[i].id, tracks[i].id !in liked) } }) }
                Txt(txf("%d 次", list[i].score), 10.5.sp, color = p.mu, modifier = Modifier.padding(start = 6.dp))
            }
        }
        item { PickRoom() }
    }
    }
}

/** My cloud disk (user_cloud), paged as you scroll. */
@Composable
fun CloudPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val playingId = rememberPlayingIdState()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val items = remember { mutableStateListOf<Track>() }
    var next by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<AppError?>(null) }
    fun more() { if (busy || done) return; busy = true; scope.launch {
        when (val r = b.user.cloudTracks(next)) { is Outcome.Success -> { items += r.value.items; next = r.value.next; done = r.value.next == null; err = null }; is Outcome.Failure -> err = r.error }
        busy = false } }
    LaunchedEffect(Unit) { more() }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val nearEnd by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 4 } ?: false } }
    LaunchedEffect(nearEnd, items.size) { if (nearEnd) more() }
    val ctx = QueueContext(QueueContext.Type.CUSTOM, null, tx("我的云盘"))
    // (a copy only when the list grows or shrinks: a new copy on every recomposition rebuilt every row)
    val cloudList = remember(items.size) { items.toList() }
    val cloudRows = rememberTrackRows(cloudList)
    PickPage(cloudList) {
    InkLazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("我的云盘")) }
        trackList(cloudRows, ctx, playingId, liked, b, scope, playAll = cloudList)
        item {
            Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                when { busy -> LoadingMark(); err != null -> Txt(errorText(err!!), 12.sp, color = p.mu, modifier = Modifier.tap { more() })
                       done && items.isEmpty() -> Txt(tx("云盘里还没有歌"), 12.sp, color = p.mu); done -> Txt(tx("没有更多了"), 11.sp, color = p.mu) }
            }
            PickRoom(0.dp)
        }
    }
    }
}

/** Charts (toplists): every official chart as a row; each opens as a playlist. */
@Composable
fun ToplistsPage(nav: Nav) {
    val ink = LocalInk.current
    val groups = chartGroups()
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("排行榜")) }
        for ((source, charts) in groups) {
            item(key = "header/${source.id}") {
                if (groups.size > 1) Group(source.name)
                Loading(charts) { }
            }
            val list = (charts as? Outcome.Success)?.value.orEmpty()
            items(list, key = { "chart/${source.id}/${it.id}" }) { pl ->
                Appear {
                    EntityRow(pl.cover, pl.name, pl.description ?: if (pl.trackCount > 0) txf("%d 首", pl.trackCount) else pl.creatorName) {
                        nav.go(Route.Playlist(pl.id, pl.name))
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** New songs (contract v3). */
@Composable
fun NewSongsPage(nav: Nav) {
    val r by load(memo = "new", cached = { discover.cachedNewSongs()?.value }) { discover.newSongs() }
    val data = when (val x = r) { null -> null; is Outcome.Failure -> x; is Outcome.Success -> Outcome.Success<Pair<@Composable () -> Unit, List<Track>>>(Pair({}, x.value)) }
    TrackListPage(nav, tx("新歌速递"), data) { QueueContext(QueueContext.Type.CUSTOM, null, tx("新歌速递")) }
}

/** 清空: the first tap asks, the second does it. Left alone, it goes back to what it was. */
@Composable
private fun ClearKey(shown: Boolean, onClear: () -> Unit) {
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(asked, shown) { if (asked) { if (shown) kotlinx.coroutines.delay(4_000); asked = false } }
    Refresh(if (!shown) 0 else if (asked) 2 else 1, Modifier.heightIn(min = 38.dp), contentAlignment = Alignment.CenterEnd) { state ->
        if (state != 0) Box(Modifier.height(38.dp).tap { if (asked) onClear() else asked = true }.padding(horizontal = 4.dp), contentAlignment = Alignment.CenterEnd) {
            Txt(if (state == 2) tx("确认清空") else tx("清空"), 11.sp, weight = if (state == 2) FontWeight.Bold else FontWeight.Normal, color = if (state == 2) LocalInk.current.palette.fg else LocalInk.current.palette.mu)
        }
    }
}

@Composable
fun RecentPage(nav: Nav) {
    val b = LocalBackend.current
    val recent by remember(b) { b.user.recentTracks() }.collectAsStateWithLifecycle(null)
    val data = recent?.let { Outcome.Success<Pair<@Composable () -> Unit, List<Track>>>(Pair({}, it)) }
    val scope = rememberCoroutineScope()
    // (the list is empty for a moment before it is read)
    val none by produceState(false, recent?.isEmpty()) { value = false; if (recent?.isEmpty() == true) { kotlinx.coroutines.delay(250); value = true } }
    TrackListPage(nav, tx("最近播放"), data, tool = { ClearKey(it.isNotEmpty()) { scope.launch { b.user.clearRecent() } } }, empty = if (none) tx("还没有播放记录") else null,
        acts = listOf(PickAct(Ic.trash, tx("移除"), sure = tx("确认移除")) { songs -> run { b.user.removeRecent(*songs.map(Track::id).toLongArray()); PickSaid(txf("已从最近播放移除 %d 首", songs.size)) } })) { QueueContext(QueueContext.Type.RECENT, null, tx("最近播放")) }
}

@Composable
fun DownloadsPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val items by b.downloads.items.collectAsStateWithLifecycle()
    val wifiOnly = b.settings.settings.collectAsStateWithLifecycle().value.downloadOnWifiOnly
    val ds = rememberDeviceStatus()
    // a download deleted or cancelled goes the screen's way, then the rows below close up
    val rows = rememberLeaving(items) { it.track.id }
    val access = rememberMusicFolderAccess()
    val songs = remember(items) { items.map { it.track } }
    val entries = remember(items) { items.associateBy { it.track.id } }
    PickPage(songs, download = false, acts = listOf(
        PickAct(Ic.share, tx("导出"), fits = { entries[it.id]?.canExport == true }) { some -> access { run { b.downloads.export(some.map(Track::id)); PickSaid(txf("正在导出 %d 首", some.size)) } } },
        PickAct(Ic.trash, tx("删除"), sure = tx("确认删除")) { some ->
            run { for (t in some) if (entries[t.id]?.finished != false) b.downloads.delete(t.id) else b.downloads.cancel(t.id); PickSaid(txf("已删除 %d 首", some.size)) }
        })) {
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("本地与下载")) { Box(Modifier.size(38.dp).tap { nav.go(Route.DownloadSettings) }, contentAlignment = Alignment.Center) { Icon(Ic.gear) } } }
        // (by the rows shown: the last download deleted still has to go before the page says there are none)
        if (rows.isEmpty()) item { Appear { Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) { Txt(tx("还没有下载的歌。歌曲菜单里可以下载。"), 12.sp, color = p.mu, maxLines = 2) } } }
        else {
            val done = items.filter { it.state == DownloadState.Done }.map { it.track }
            item {
                // (only the words play: where the export key was, a late tap must not start anything)
                Row(Modifier.fillMaxWidth().rule(p.ln), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(Modifier.weight(1f, fill = false).padding(vertical = 6.dp).tap { if (done.isNotEmpty()) { b.playback.play(done, 0, QueueContext(QueueContext.Type.CUSTOM, null, tx("本地与下载"))); nav.go(Route.Player) } },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(Modifier.size(26.dp).background(p.fg), contentAlignment = Alignment.Center) { Icon(Ic.play, size = 14.dp, color = p.bg, style = IcStyle.Fill) }
                        Txt(tx("播放已下载"), 14.sp, weight = FontWeight.Bold); Txt(txf("%d 首 · %s MB", done.size, "%.1f".format(items.sumOf { it.sizeBytes ?: 0 } / 1048576.0)), 11.sp, color = p.mu)
                    }
                    ExportKey(items)
                }
            }
            items(rows, key = { it.key }) { r -> val d = r.item; LeavingRow(r) {
                val pick = LocalPick.current
                Row(Modifier.fillMaxWidth().height(52.dp).rule(p.fa, dotted = ink.isA || ink.isC)
                    .then(if (pick?.asked == true && !r.leaving) Modifier.pickTap(pick, d.track.id, {}) { } else Modifier), verticalAlignment = Alignment.CenterVertically) {
                    // a failed download: tap it to try again
                    Column(Modifier.weight(1f).then(if ((d.state is DownloadState.Failed || d.state == DownloadState.Missing) && !r.leaving && pick?.asked != true) Modifier.tap { scope.launch { b.downloads.enqueue(listOf(d.track), d.quality) } } else Modifier)) {
                        Txt(d.track.name, 14.sp, weight = FontWeight.Medium)
                        Txt(when (val s = d.state) {
                            // on mobile data with "Wi-Fi only" on, say what it waits for (it looked stuck)
                            DownloadState.Queued -> if (wifiOnly && ds.net == Net.CELL) tx("等待 Wi-Fi（可在设置里关闭“只在 Wi-Fi 下下载”）") else tx("等待下载")
                            is DownloadState.Running -> txf("下载中 %d%%", (s.progress * 100).toInt())
                            DownloadState.Done -> "${d.track.artistText} · ${qualityName(d.quality)}" + if (d.inMusic) " · Music/Monaria" else ""
                            DownloadState.Missing -> tx("文件已删除或移走 · 点按重新下载"); is DownloadState.Failed -> errorText(s.error) + tx(" · 点按重试")
                        }, 11.sp, color = p.mu)
                    }
                    PickEnd(pick, d.track.id, 76.dp, p.fg, p.bg, p.mu) {
                    Refresh(d.canExport) { can ->
                        if (can) Box(Modifier.size(38.dp).tap { if (!r.leaving) access { scope.launch { b.downloads.export(listOf(d.track.id)) } } }, contentAlignment = Alignment.Center) {
                            Icon(Ic.share, size = 16.dp, color = p.mu)
                        }
                    }
                    Box(Modifier.size(38.dp).tap { if (!r.leaving) scope.launch { if (d.finished) b.downloads.delete(d.track.id) else b.downloads.cancel(d.track.id) } }, contentAlignment = Alignment.Center) {
                        Icon(if (d.finished) Ic.trash else Ic.close, size = 16.dp, color = p.mu)
                    }
                    }
                }
            } }
            item { PickRoom(0.dp) }
        }
    }
    }
}

private val DownloadItem.finished get() = state == DownloadState.Done || state == DownloadState.Missing

fun qualityName(q: Quality) = when (q) { Quality.STANDARD -> tx("标准"); Quality.HIGHER -> tx("较高"); Quality.EXHIGH -> tx("极高"); Quality.LOSSLESS -> tx("无损"); Quality.HIRES -> "Hi-Res" }

/** The "more" menu for a song: play next, add to a playlist (or a new one), download, go to the artist or album. */
@Composable
fun TrackMenu(nav: Nav, t: Track) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val playback = b.playback.state.collectAsStateWithLifecycle()
    val currentTrackId by remember(playback) { derivedStateOf { playback.value.current?.id } }
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // (the landscape and the tablet players have ♡ beside the title)
    val likeInHeader = ink.isA && LocalWindow.current != WindowKind.Phone && nav.top.inPlayer && currentTrackId == t.id
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    var likePending by remember(t.id) { mutableStateOf(false) }
    val rateControl = b.playback as? PlaybackRateControl
    // (opened by a speed key: straight at its page)
    var editingRate by remember(t.id) { mutableStateOf(nav.menuRate && rateControl != null) }
    var timing by remember(t.id) { mutableStateOf(false) }
    BackHandler(enabled = (editingRate || timing) && nav.menuTrack?.id == t.id) { editingRate = false; timing = false }
    LaunchedEffect(nav.menuTrack?.id) { if (nav.menuTrack?.id != t.id) { editingRate = false; timing = false } }
    LaunchedEffect(nav.menuRate, nav.menuTrack?.id) {
        if (nav.menuRate && nav.menuTrack?.id == t.id) { if (rateControl != null) editingRate = true; nav.menuRate = false }
    }
    var picking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    fun close() { nav.menuTrack = null }
    // the user's playlists, read as the menu opens (the disk copy within a frame or two): read only once "加到歌单" was
    // tapped, the drawer fell to the height of "正在加载" and rose again with the list
    // (read again after a playlist is made here, and on a retry)
    var minePass by remember { mutableIntStateOf(0) }
    val mine by load(minePass, memo = "menuMine", cached = { user.cachedMyPlaylists()?.value }) { user.myPlaylists() }
    // tapped before they were read: the list comes in when they are, from the full menu straight to the full list
    var wantPick by remember { mutableStateOf(false) }
    LaunchedEffect(wantPick, mine) { if (wantPick && mine != null) { wantPick = false; picking = true } }
    run {
        Column(Modifier.fillMaxWidth().background(p.bg).still().padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                Cover(t.cover, 44.dp)
                Column(Modifier.weight(1f)) { Txt(t.name, 15.sp, weight = FontWeight.Bold, family = ink.headFont); Txt("${t.artistText} · ${t.album.name}", 11.sp, color = p.mu) }
            }
            // the drawer's content changes in place (a note appears, the list of playlists replaces the menu and back):
            // with the screen's own change, the panel's height following, never a jump
            Refresh(note ?: "") { n -> if (n.isNotEmpty()) Txt(n, 12.sp, weight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 6.dp)) }
            Refresh(if (editingRate) 1 else if (timing) 2 else 0) { page ->
                if (page == 1 && rateControl != null) {
                    PlaybackRatePanel(rateControl) { editingRate = false }
                } else if (page == 2) {
                    LyricTimingPanel(t) { timing = false }
                } else Refresh(picking) { pk -> Column { if (!pk) {
                @Composable fun item(icon: String, label: String, onClick: () -> Unit) =
                    Row(Modifier.fillMaxWidth().height(46.dp).rule(p.fa, dotted = ink.isC).tap(onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Icon(icon, size = 20.dp); Txt(label, 14.sp)
                    }
                if (landscape && !likeInHeader && ownTrack(t)) SettingRow(tx("喜欢"), sw = t.id in liked, enabled = !likePending, icon = Ic.heart) {
                    likePending = true
                    scope.launch {
                        try {
                            val result = b.user.setLiked(t.id, t.id !in b.user.likedIds.value)
                            if (result is Outcome.Failure) note = errorText(result.error)
                        } finally {
                            likePending = false
                        }
                    }
                }
                if (currentTrackId == t.id) {
                    if (rateControl != null) {
                        val rate by rateControl.playbackRate.collectAsStateWithLifecycle()
                        SettingRow(tx("播放速度"), value = if (rate == 1f) "" else playbackRateLabel(rate), icon = Ic.speed) {
                            editingRate = true
                        }
                    }
                    SettingRow(tx("歌词时间偏移"), value = lyricTuning(t.id)?.offsetMs?.takeIf { it != 0L }?.let(::lyricOffsetLabel).orEmpty(), icon = Ic.clock) { timing = true }
                    val settings by b.settings.settings.collectAsStateWithLifecycle()
                    val overlayContext = androidx.compose.ui.platform.LocalContext.current
                    if (landscape) SettingRow(tx("显示翻译"), sw = settings.showTranslation, icon = Ic.translate) {
                        scope.launch { b.settings.update { it.copy(showTranslation = !it.showTranslation) } }
                    }
                    SettingRow(tx("播放界面屏幕常亮"), sw = settings.keepScreenOn, icon = Ic.awake) {
                        scope.launch { b.settings.update { it.copy(keepScreenOn = !it.keepScreenOn) } }
                    }
                    SettingRow(tx("桌面歌词"), sw = settings.desktopLyrics, icon = Ic.desktopLyrics) {
                        requestDesktopLyricPermission(overlayContext, enabling = !b.settings.settings.value.desktopLyrics)
                        scope.launch { b.settings.update { it.copy(desktopLyrics = !it.desktopLyrics) } }
                    }
                }
                // what the song's platform (and, for account actions, the account in use) can do
                val tp = t.platform; val own = ownTrack(t); val cur = features()
                val versions = Route.Versions(t.id)
                item(Ic.loop, versions.title) {
                    nav.versionTarget = t
                    close()
                    nav.go(versions)
                }
                item(Ic.lyrics, tx("切换歌词")) { nav.lyricTarget = t; close(); nav.go(Route.LyricPick(t.id)) }
                if (Feature.COMMENTS in tp.features) item(Ic.comment, tx("评论")) { close(); nav.go(Route.Comments(t.id, t.name)) }
                item(Ic.timer, tx("定时关闭")) { close(); nav.sheetSleep = true }
                val ctxO = androidx.compose.ui.platform.LocalContext.current
                item(Ic.output, tx("切换播放设备")) { close(); openOutputSwitcher(ctxO) }
                if (tp != Platform.LOCAL && tp != Platform.IMPORTED) item(Ic.download, tx("下载")) { scope.launch { b.downloads.enqueue(listOf(t)); note = tx("已加入下载") } }
                if (tp == Platform.NETEASE && currentTrackId == t.id && b.playback.state.value.context?.type == QueueContext.Type.FM)
                    item(Ic.close, tx("不喜欢")) {
                        scope.launch {
                            b.discover.fmTrash(t.id)
                            if (b.playback.state.value.current?.id == t.id) b.playback.next()
                            close()
                        }
                    }
                val route = nav.top as? Route.Playlist
                val editable = (mine as? Outcome.Success)?.value?.firstOrNull {
                    it.isMine && it.kind == PlaylistKind.NORMAL && it.id == route?.id
                }
                if (editable != null && Feature.EDIT_PLAYLISTS in cur) item(Ic.close,tx("从歌单移除")) {
                    scope.launch {
                        when (val result = b.playlists.removeTracks(editable.id,listOf(t.id))) {
                            is Outcome.Success -> {
                                nav.removedFromList = editable.id to t.id
                                clearMemo()
                                close()
                            }
                            is Outcome.Failure -> note = errorText(result.error)
                        }
                    }
                }
                if (nav.top == Route.Recent) item(Ic.close, tx("从最近播放移除")) { scope.launch { b.user.removeRecent(t.id); close() } }
                if (nav.top == Route.Listening) {
                    var sure by remember(t.id) { mutableStateOf(false) }
                    LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(3000); sure = false } }
                    Refresh(sure) { s -> item(Ic.trash, if (s) tx("确认删除") else tx("删除这首歌的听歌记录")) { if (s) scope.launch { b.record.removeSongs(t); close() } else sure = true } }
                }
                item(Ic.play, tx("下一首播放")) { b.playback.playNext(t); close() }
                CoverRows(t) { note = it }
                // (they could not be read: read them again, and the list, or why not, comes in when that is done)
                if (own && Feature.EDIT_PLAYLISTS in cur) item(Ic.plus, tx("加到歌单")) { when (mine) { null -> wantPick = true; is Outcome.Failure -> { minePass++; wantPick = true }; else -> picking = true } }
                nav.picks[nav.top]?.takeIf { it.has(t) }?.let { pick -> item(Ic.pick, tx("多选")) { close(); pick.start(t.id) } }
                if (tp != Platform.IMPORTED) t.artists.firstOrNull()?.let { a -> item(Ic.user, txf("歌手：%s", a.name)) { close(); nav.go(Route.Artist(a.id, a.name)) } }
                if (tp != Platform.IMPORTED) item(Ic.cloud, txf("专辑：%s", t.album.name)) { close(); nav.go(Route.Album(t.album.id, t.album.name)) }
                if (tp == Platform.LOCAL && t.id in (b.local.state.collectAsStateWithLifecycle().value as? LocalState.Ready)?.info.orEmpty()) item(Ic.list, tx("歌曲信息")) { close(); nav.go(Route.SongInfo(t.id)) }
                if (Feature.SIMILAR in tp.features) item(Ic.radio, tx("相似歌曲")) { close(); nav.go(Route.Similar(t.id, t.name)) }
                if (own && Feature.MUSIC_MEMORY in cur) item(Ic.memory, tx("音乐回忆")) { close(); nav.memoryTrack = t }
                item(Ic.quote, tx("歌词分享")) {
                    close()
                    // the playing song starts from the line being sung (-1: worked out once its lyrics are in)
                    nav.lyricShare = LyricShareReq(t, if (b.playback.state.value.current?.id == t.id) -1 else 0)
                }
                val ctx = androidx.compose.ui.platform.LocalContext.current
                item(Ic.share, tx("分享")) { shareTrack(ctx, t); close() }
            } else {
                PlaylistChoice(mine, onRetry = { minePass++ }, onNew = { name ->
                    scope.launch {
                        when (val c = b.playlists.create(name, false)) {
                            is Outcome.Success -> {
                                // the playlist exists now; say so honestly if adding the song to it failed
                                note = when (val add = b.playlists.addTracks(c.value.id, listOf(t))) {
                                    is Outcome.Success -> addedText(c.value.name, 1, add.value)
                                    is Outcome.Failure -> txf("歌单“%s”已建好，但没加进去：%s", c.value.name, errorText(add.error))
                                }
                                picking = false; minePass++
                            }
                            is Outcome.Failure -> note = errorText(c.error)
                        }
                    }
                }, onPick = { pl ->
                    scope.launch {
                        note = when (val r = b.playlists.addTracks(pl.id, listOf(t))) { is Outcome.Success -> addedText(pl.name, 1, r.value); is Outcome.Failure -> errorText(r.error) }
                        picking = false
                    }
                })
                } } }
            }
        }
    }
}


internal fun playbackRateLabel(rate: Float) =
    String.format(java.util.Locale.ROOT, "%.3f", rate).trimEnd('0').trimEnd('.') + "×"

@Composable
private fun PlaybackRatePanel(control: PlaybackRateControl, onBack: () -> Unit) {
    val ink = LocalInk.current
    val p = ink.palette
    val rate by control.playbackRate.collectAsStateWithLifecycle()
    val drag = remember { mutableStateOf<Float?>(null) }
    val range = MAX_PLAYBACK_RATE - MIN_PLAYBACK_RATE
    val progress = drag.value ?: ((rate - MIN_PLAYBACK_RATE) / range).coerceIn(0f, 1f)
    val displayed = drag.value?.let { MIN_PLAYBACK_RATE + it * range } ?: rate
    val title = tx("播放速度")
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 42.dp).rule(p.fa, dotted = ink.isC), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).fingerOnly().tap(onBack), contentAlignment = Alignment.Center) {
                Txt("‹", 26.sp, color = p.fg)
            }
            Txt(title, 15.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.weight(1f))
            Txt(playbackRateLabel(displayed), 14.sp, color = p.fg)
        }
        Box(Modifier.fillMaxWidth().height(48.dp).semantics {
            contentDescription = title
            progressBarRangeInfo = ProgressBarRangeInfo(displayed, MIN_PLAYBACK_RATE..MAX_PLAYBACK_RATE)
            setProgress { target ->
                val selected = validPlaybackRate(target)
                if (selected == null) false else { control.setPlaybackRate(selected); true }
            }
        }.seekable(drag, 3750L) { offset -> control.setPlaybackRate(MIN_PLAYBACK_RATE + offset / 1000f) }
            .barKeys { control.setPlaybackRate((kotlin.math.round(rate * 20) + it).div(20f).coerceIn(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)) }
            .drawBehind {
                val y = size.height / 2f
                val end = size.width * progress
                drawLine(p.ln, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx())
                drawLine(p.fg, Offset(0f, y), Offset(end, y), strokeWidth = 2.dp.toPx())
                val thumb = 5.dp.toPx()
                val x = end.coerceIn(thumb, size.width.coerceAtLeast(2 * thumb) - thumb)
                drawRect(p.fg, Offset(x - thumb, y - thumb), Size(thumb * 2, thumb * 2))
            })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Txt(playbackRateLabel(MIN_PLAYBACK_RATE), 12.sp, color = p.mu)
            Txt(playbackRateLabel(MAX_PLAYBACK_RATE), 12.sp, color = p.mu)
        }
        SettingRow(tx("恢复 1×"), enabled = rate != 1f) { control.setPlaybackRate(1f) }
    }
}
