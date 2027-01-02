package ink.music.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.contract.sortedByName
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// v16: 本地音乐, 音源 (洛雪自定义源、MusicFree 插件).

/** The sources songs play from, best first (see localPlaybackOrder). */
@Composable
internal fun usedSources(): List<String> {
    val b = LocalBackend.current
    val settings by b.settings.settings.collectAsStateWithLifecycle()
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    val first by b.sources.activeId.collectAsStateWithLifecycle()
    return remember(settings, scripts, first) { settings.playbackSources(scripts, first) }
}

/** The best quality to be had of [t] as things are set up. */
@Composable
fun bestQuality(t: Track): Quality {
    if (t.topQuality(true) == t.maxQuality) return t.maxQuality
    val used = usedSources()
    val scripts by LocalBackend.current.sources.scripts.collectAsStateWithLifecycle()
    return t.topQuality(scripts.any { it.id in used && (it.type == SourceType.MUSICFREE || it.canResolve(t)) })
}

/** Whether [t] can be played now: until every source has been tried for it without success. */
@Composable
fun playableNow(t: Track): Boolean =
    t.id !in LocalBackend.current.settings.versions.unavailable.collectAsStateWithLifecycle().value

/** Whether to mark [t] as members only: never, there is no membership here. (The full app asks what the account may hear.) */
@Suppress("UNUSED_PARAMETER")
fun needsMembership(t: Track): Boolean = false

/** Whether [t] can be liked or added to a playlist here: any song can. (The full app asks which account it belongs to.) */
@Suppress("UNUSED_PARAMETER")
fun ownTrack(t: Track): Boolean = true

/** The features of the catalog in use (AuthRepository.features): entries it lacks are left out. */
@Composable
fun features(): Set<Feature> {
    val f by LocalBackend.current.auth.features.collectAsStateWithLifecycle()
    return f
}

internal fun platformName(p: Platform) = when (p) { Platform.NETEASE -> tx("网易云音乐"); Platform.QQ -> tx("QQ 音乐"); Platform.KUGOU -> tx("酷狗音乐"); Platform.MUSICFREE -> "MusicFree"; Platform.IMPORTED -> tx("导入"); Platform.LOCAL -> tx("本地账号") }

// ---------- 本地音乐 ----------

private val audioPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

/** 本地音乐: the songs on the phone, by song, album or artist. */
@Composable
fun LocalPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val state by b.local.state.collectAsStateWithLifecycle()
    val playingId = rememberPlayingIdState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) scope.launch { b.local.rescan() } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val swap = rememberPageSwap()
    val local = rememberLocal()
    // the order shown: another one chosen in the drawer changes the page the screen's way
    val wanted = b.settings.settings.collectAsStateWithLifecycle().value.localSort
    var sort by remember { mutableStateOf(wanted) }
    LaunchedEffect(wanted) { if (sort != wanted) swap.run { sort = wanted } }
    val tracks = remember(local, sort) { local.tracks.inOrder(sort, local.info) }
    var filter by rememberSaveable { mutableStateOf("") }
    val shown = remember(tracks, filter) { filterLocal(tracks, local.info, filter) }
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val rows = rememberTrackRows(shown, group = sort to filter)
    val albums = remember(local) { local.tracks.inOrder(LocalSort.ALBUM, local.info).groupBy { it.album.id }.values.toList() }
    val albumRows = rememberLeaving(albums) { it.first().album.id }
    val artists = remember(local) {
        // (a song of several artists is under each of them)
        local.tracks.flatMap { t -> t.artists.map { it to t } }.groupBy({ it.first.id }) { it }.values
            .map { it.first().first to it.map { (_, track) -> track } }.sortedByName { it.first.name }
    }
    val artistRows = rememberLeaving(artists) { it.first.id }
    val genres = remember(local) { local.tracks.grouped(LocalGroupKind.GENRE, local.info) }
    val genreRows = rememberLeaving(genres) { it.key }
    val folders = remember(local) { local.tracks.grouped(LocalGroupKind.FOLDER, local.info) }
    val folderRows = rememberLeaving(folders) { it.key }
    val arrived = remember(tracks) { android.os.SystemClock.uptimeMillis() }
    val ctx = QueueContext(QueueContext.Type.CUSTOM, null, tx("本地音乐"))
    PickPage(if (tab == 0) tracks else emptyList(), if (tab == 0) shown else emptyList(), of = tab, download = false) {
    InkLazyColumn(Modifier.fillMaxSize().pageSwap(swap), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("本地音乐")) { Box(Modifier.size(38.dp).tap { nav.go(Route.LocalSettings) }, contentAlignment = Alignment.Center) { Icon(Ic.gear) } } }
        item {
            // the page's state changes in place: no permission → scanning → the songs
            Refresh(when (state) { LocalState.NeedsPermission -> 0; is LocalState.Scanning -> 1; else -> if (tracks.isEmpty()) 2 else 3 }) { k ->
                when (k) {
                    0 -> Column(Modifier.fillMaxWidth().padding(vertical = 24.dp)) {
                        Txt(tx("读取手机里的音乐"), 16.sp, weight = FontWeight.SemiBold)
                        Txt(tx("需要访问音频文件的权限。音乐只在本机读取，不会上传。"), 12.sp, color = p.mu, maxLines = 3, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
                        Box(Modifier.border(1.dp, p.fg).tap { ask.launch(audioPermission) }.padding(horizontal = 14.dp, vertical = 7.dp)) { Txt(tx("允许访问"), 13.sp) }
                    }
                    1 -> Row(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LoadingMark()
                        Refresh((state as? LocalState.Scanning)?.found ?: 0) { Txt(txf("正在扫描，已找到 %d 首", it), 13.sp, color = p.mu) }
                    }
                    2 -> Column(Modifier.fillMaxWidth().padding(vertical = 24.dp)) {
                        Txt(tx("没有找到音乐"), 16.sp, weight = FontWeight.SemiBold)
                    }
                    else -> Column {
                        Row(Modifier.fillMaxWidth().rule(p.fa).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            listOf(tx("歌曲"), tx("专辑"), tx("歌手"), tx("流派"), tx("文件夹")).forEachIndexed { i, l ->
                                Column(Modifier.tap { if (tab != i) swap.run { tab = i } }) {
                                    Txt(l, 13.sp, weight = if (tab == i) FontWeight.SemiBold else FontWeight.Normal, color = if (tab == i) p.fg else p.mu, modifier = Modifier.padding(vertical = 6.dp))
                                    Box(Modifier.height(2.dp).width(40.dp).background(if (tab == i) p.fg else Color.Transparent))
                                }
                            }
                        }
                    }
                }
            }
        }
        when (tab) {
            0 -> {
                item {
                    if (tracks.isNotEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Refresh(shown.size, Modifier.weight(1f)) { count ->
                            Row(Modifier.fillMaxWidth().tap { if (shown.isNotEmpty()) b.playback.play(shown, 0, ctx) }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Ic.play, size = 16.dp)
                                Txt(txf("播放全部 · %d 首", count), 13.sp, weight = FontWeight.SemiBold)
                            }
                        }
                        Refresh(sort) { by -> SortButton(true, sortName(by)) { nav.sheetSort = true } }
                    }
                }
                if (tracks.size >= FILTER_FROM) stickyHeader { Box(Modifier.fillMaxWidth().background(p.bg)) { FilterField(filter) { filter = it } } }
                trackList(rows, ctx, playingId, liked, b, scope, shown, thumb = true, cachedArrivalMs = arrived)
                if (filter.isNotBlank() && shown.isEmpty()) item { NoMatch(filter) }
            }
            1 -> {
                items(albumRows, key = { it.key }) { row ->
                    val first = row.item.first()
                    val album = first.album
                    val about = local.info[first.id]
                    LeavingRow(row) {
                        Refresh(Triple(row.item.size, about?.albumArtist ?: first.artistText, about?.year)) { (count, by, year) ->
                            EntityRow(album.coverUrl, album.name, listOfNotNull(txf("%d 首", count), by, year?.toString()).joinToString(" · ")) {
                                if (!row.leaving) nav.go(Route.Album(album.id, album.name))
                            }
                        }
                    }
                }
            }
            2 -> {
                items(artistRows, key = { it.key }) { row ->
                    val (artist, songs) = row.item
                    LeavingRow(row) {
                        Refresh(songs.size) { count ->
                            EntityRow(songs.first().album.coverUrl, artist.name, txf("%d 首", count), round = true) {
                                if (!row.leaving) nav.go(Route.Artist(artist.id, artist.name))
                            }
                        }
                    }
                }
            }
            else -> {
                val kind = if (tab == 3) LocalGroupKind.GENRE else LocalGroupKind.FOLDER
                val groups = if (tab == 3) genreRows else folderRows
                items(groups, key = { it.key }) { row ->
                    val group = row.item
                    LeavingRow(row) {
                        Refresh(group.tracks.size) { count ->
                            EntityRow(group.tracks.first().album.coverUrl, if (tab == 4) folderName(group.key) else group.key,
                                listOfNotNull(txf("%d 首", count), folderPath(group.key).takeIf { tab == 4 }).joinToString(" · ")) {
                                if (!row.leaving) nav.go(Route.LocalGroup(kind, group.key))
                            }
                        }
                    }
                }
                if (tab == 3 && tracks.isNotEmpty() && groups.isEmpty()) item {
                    Txt(tx("这些歌曲没有流派标签"), 12.sp, color = p.mu, modifier = Modifier.padding(vertical = 20.dp))
                }
            }
        }
        item { PickRoom() }
    }
    }
}

/** 本地音乐 › 设置: what the scan leaves out, the folders, and the folders granted for lyrics, covers and the songs the system does not list. */
@Composable
fun LocalSettingsPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val folders by b.local.folders.collectAsStateWithLifecycle()
    val trees by b.local.lyricTrees.collectAsStateWithLifecycle()
    val treeRows = rememberLeaving(trees) { it }
    val folderRows = rememberLeaving(folders) { it.path }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) scope.launch { b.local.addLyricTree(uri.toString()) } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp)) {
        item { PageHeader(nav, tx("本地音乐设置")) }
        item {
            SettingRow(tx("忽略短音频"), value = if (s.localMinSec == 0) tx("不过滤") else txf("短于 %d 秒", s.localMinSec)) { nav.go(Route.SettingsChoice("localMin")) }
            SettingRow(tx("重新扫描")) { scope.launch { b.local.rescan() } }
            Group(tx("文件夹"))
            if (folders.isEmpty()) Txt(tx("还没有扫描到文件夹"), 12.sp, color = p.mu, modifier = Modifier.padding(vertical = 10.dp))
        }
        items(folderRows, key = { it.key }) { row ->
            val f = row.item
            LeavingRow(row) {
                Refresh(f.trackCount) { count ->
                    SettingRow(f.path,value = txf("%d 首", count), sw = !f.excluded) {
                        if (!row.leaving) scope.launch { b.local.setFolderExcluded(f.path, !f.excluded) }
                    }
                }
            }
        }
        item {
            Group(tx("授权文件夹"))
        }
        items(treeRows, key = { it.key }) { row ->
            val t = row.item
            LeavingRow(row) { Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).rule(p.fa, dotted = ink.isC), verticalAlignment = Alignment.CenterVertically) {
                Txt(treeName(t), 14.sp, modifier = Modifier.weight(1f))
                Box(Modifier.tap { if (!row.leaving) scope.launch { b.local.removeLyricTree(t) } }.padding(horizontal = 10.dp, vertical = 8.dp)) { Txt(tx("移除"), 12.sp, color = p.mu) }
            } }
        }
        item {
            SettingRow(tx("添加授权文件夹")) { runCatching { pick.launch(null) }.onFailure { android.widget.Toast.makeText(ctx, tx("无法打开文件夹选择器"), android.widget.Toast.LENGTH_SHORT).show() } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** A granted tree uri as the folder's name ("primary:Music/Lyrics" → "Music/Lyrics"). */
private fun treeName(uri: String): String =
    java.net.URLDecoder.decode(uri.substringAfterLast("/tree/"), "UTF-8").substringAfter(':').ifEmpty { uri }

// ---------- 音源 ----------

@Composable
internal fun SourcesSection(nav: Nav) {
    val b = LocalBackend.current
    val sources = b.sources
    val settings by b.settings.settings.collectAsStateWithLifecycle()
    val scripts by sources.scripts.collectAsStateWithLifecycle()
    val active by sources.activeId.collectAsStateWithLifecycle()
    SettingRow(tx("音源管理"), value = "") { nav.go(Route.Sources) }
    Group(tx("曲库"))
    val catalog = scripts.find { it.id == settings.localSourceId && it.catalogCapable }?.name
    SettingRow(tx("曲库"), value = catalog ?: tx("未选择")) {
        nav.go(if (scripts.any { it.catalogCapable }) Route.SettingsChoice("localCatalog") else Route.Sources)
    }
    if (scripts.any { it.catalogCapable }) for (charts in listOf(false, true)) {
        val route = Route.CatalogSources(charts)
        val names = settings.selectedSources(charts, scripts).let {
            if (it.size > 1) txf("%d 个来源", it.size) else it.singleOrNull()?.name.orEmpty()
        }
        SettingRow(route.title,
            value = if (settings.sourceKeys(charts).isEmpty()) tx("跟随曲库") else names.ifEmpty { tx("未选择") }) {
            nav.go(route)
        }
    }
    Group(tx("播放与歌词"))
    SettingRow(tx("播放来源"), value = "") { nav.go(Route.LocalPlayback) }
    SettingRow(tx("歌词来源顺序"), value = "") { nav.go(Route.LyricSources) }
    SettingRow(tx("默认洛雪播放源"), value = scripts.find { it.id == active }?.name ?: tx("未选择")) {
        nav.go(Route.SettingsChoice("defaultLx"))
    }
}

@Composable
internal fun SourcesPage(nav: Nav) {
    val ink = LocalInk.current
    val p = ink.palette
    val b = LocalBackend.current
    val scope = rememberCoroutineScope()
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    val scriptRows = rememberLeaving(scripts) { it.id }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun done(r: Outcome<LxScript>, update: Boolean = false) {
        busy = false
        note = when (r) {
            is Outcome.Success -> if (update) txf("已更新“%s”",r.value.name) else txf("已导入“%s”",r.value.name)
            is Outcome.Failure -> if (update) tx("更新失败，已保留原音源")
                else (r.error as? AppError.Unknown)?.cause?.let(::tx) ?: errorText(r.error)
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { busy = true; scope.launch { done(b.sources.importFile(uri.toString())) } } }
    InkLazyColumn(Modifier.fillMaxSize(),contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad)) {
        item {
            PageHeader(nav,tx("音源管理"))
            Refresh(busy to note) { (working,message) ->
                if (working) LoadingMark() else if (message != null) Txt(message,12.sp,maxLines=3)
            }
        }
        items(scriptRows,key = { it.key }) { row ->
            var confirm by remember { mutableStateOf(false) }
            LeavingRow(row) {
                Refresh(row.item) { sc ->
                    Column {
                        Group(sc.name)
                        val type = if (sc.type == SourceType.LX) "LX" else "MusicFree"
                        Txt(listOfNotNull(type,sc.version,sc.author).joinToString(" · "),13.sp,maxLines=2)
                        val status = when (val st = sc.status) {
                            LxStatus.Loading -> tx("正在加载…")
                            LxStatus.Ready -> tx("就绪")
                            is LxStatus.Failed -> tx("加载失败：") + listOfNotNull(tx(st.message),st.detail).joinToString("\n")
                        }
                        Refresh(status) { Txt(it,12.sp,color=p.mu,maxLines=4) }
                        fun provider(key: String) = when (key) {
                            "kw" -> tx("酷我音乐")
                            "mg" -> tx("咪咕音乐")
                            "wy" -> platformName(Platform.NETEASE)
                            "tx" -> platformName(Platform.QQ)
                            "kg" -> platformName(Platform.KUGOU)
                            else -> tx("本地音乐")
                        }
                        // where it works, then what it does there
                        val capabilities = if (sc.type == SourceType.LX) listOf(
                            (sc.musicKeys + sc.lyricKeys + sc.pictureKeys).map(::provider).ifEmpty { sc.platforms.map(::platformName) },
                            listOfNotNull(tx("播放").takeIf { sc.musicKeys.isNotEmpty() },tx("歌词").takeIf { sc.lyricKeys.isNotEmpty() },
                                tx("封面").takeIf { sc.pictureKeys.isNotEmpty() }))
                        else listOf(sc.methods.toList())
                        capabilities.filter { it.isNotEmpty() }.forEach { Txt(it.distinct().joinToString(" · "),12.sp,color=p.mu,maxLines=4) }
                        sc.updateNote?.let { Txt(it,12.sp,maxLines=3) }
                        if (sc.status is LxStatus.Failed) SettingRow(tx("重新加载"), enabled = !row.leaving && !busy) {
                            busy = true
                            scope.launch { done(b.sources.reload(sc.id)) }
                        }
                        SettingRow(tx("启用"), sw=sc.enabled,enabled = !row.leaving && !busy) {
                            scope.launch { b.sources.setEnabled(sc.id,!sc.enabled) }
                        }
                        if (sc.variables.isNotEmpty()) SettingRow(tx("用户变量"), enabled = !row.leaving,
                            value = if (b.sources.variables(sc.id).isEmpty()) tx("未填写") else "") { nav.go(Route.SourceVariables(sc.id)) }
                        if (sc.catalogCapable) {
                            SettingRow(tx("曲库"), value = "", enabled = !row.leaving) {
                                nav.go(Route.SettingsChoice("localCatalog"))
                            }
                        }
                        if (sc.updateUrl != null) SettingRow(tx("更新音源"), enabled = !row.leaving && !busy) {
                            busy = true
                            scope.launch { done(b.sources.update(sc.id),update = true) }
                        }
                        SettingRow(tx("调试日志")) { nav.go(Route.SourceLog(sc.id)) }
                        Refresh(confirm) { ask ->
                            if (ask) Column {
                                SettingRow(tx("确认移除音源"), enabled = !row.leaving) { scope.launch { b.sources.remove(sc.id) } }
                                SettingRow(tx("取消")) { confirm = false }
                            } else SettingRow(tx("移除"), enabled = !busy) { confirm = true }
                        }
                    }
                }
            }
        }
        item { Column {
            Refresh(scriptRows.isEmpty()) { empty ->
                if (empty) Txt(tx("还没有导入音源"), 12.sp, color = p.mu, modifier = Modifier.padding(vertical = 10.dp))
            }
            SettingRow(tx("从文件导入")) { if (!busy) pick.launch(arrayOf("*/*")) }
            ImportLink(busy) { url -> busy = true; scope.launch { done(b.sources.importUrl(url)) } }
            Txt(tx("应用不内置任何音源。自定义源由第三方编写，在隔离环境中运行，拿不到本机文件；请只导入你信任的脚本，并遵守版权与当地法律。"),
                11.sp, color = p.mu, maxLines = 4, modifier = Modifier.padding(top = 10.dp))
            Spacer(Modifier.height(24.dp))
        } }
    }
}

/** An https link to a source script, pasted or typed. */
@Composable
internal fun ImportLink(busy: Boolean, playlist: Boolean = false, onImport: (String) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    var link by remember { mutableStateOf("") }
    val valid = link.trim().let { if (playlist) it.isNotBlank() else Regex("^https?://.+").matches(it) }
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val hide = rememberHideKeyboard()
    Row(Modifier.padding(top = 10.dp).fillMaxWidth().height(42.dp).border(1.dp, p.ln).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (link.isEmpty()) Txt(if (playlist) tx("分享文字或歌单链接") else tx("音源脚本链接"), 13.sp, color = p.mu)
            androidx.compose.foundation.text.BasicTextField(link, { link = it }, singleLine = true, textStyle = fieldStyle(13.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(p.fg), modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { hide() }))
        }
        Refresh(if (link.isBlank()) 0 else if (busy) 2 else 1) { k ->
            Box(Modifier.fillMaxHeight().width(84.dp).then(if (k == 1 && valid) Modifier.background(p.fg) else Modifier).tap {
                when (k) {
                    0 -> clip.getText()?.text?.let { link = it.trim() }
                    1 -> if (valid) { hide(); onImport(link.trim()); if (!playlist) link = "" }
                }
            }, contentAlignment = Alignment.Center) {
                Txt(when (k) { 0 -> tx("粘贴"); 2 -> tx("正在导入…"); else -> tx("导入") }, 13.sp, weight = FontWeight.SemiBold,
                    color = if (k == 1 && valid) p.bg else if (k == 1) p.mu else p.fg)
            }
        }
    }
}

/** What a plugin asks its user for: the address of their own server, a name, a password. */
@Composable
internal fun SourceVariablesPage(nav: Nav, id: String) {
    val ink = LocalInk.current; val p = ink.palette
    val sources = LocalBackend.current.sources
    val scope = rememberCoroutineScope()
    val scripts by sources.scripts.collectAsStateWithLifecycle()
    val source = scripts.find { it.id == id }
    val asked = source?.variables.orEmpty()
    val values = remember(id) { mutableStateMapOf<String, String>().apply { putAll(sources.variables(id)) } }
    var kept by remember(id) { mutableStateOf(values.toMap()) }
    // (spaces around an address or a name are a slip of the keyboard; a password is taken as it is typed)
    val filled = asked.associate { it.key to values[it.key].orEmpty().let { text -> if (it.secret) text else text.trim() } }.filterValues { it.isNotEmpty() }
    val hide = rememberHideKeyboard()
    InkLazyColumn(Modifier.fillMaxSize().aboveKeyboard(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad)) {
        item {
            PageHeader(nav, tx("用户变量"))
            source?.let { Group(it.name) }
        }
        items(asked, key = { it.key }) { ask ->
            var open by remember { mutableStateOf(!ask.secret) }
            Column(Modifier.padding(top = 12.dp)) {
                Txt(ask.name, 13.sp, maxLines = 2)
                Row(Modifier.padding(top = 6.dp).fillMaxWidth().heightIn(min = 42.dp).border(1.dp, p.ln).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(vertical = 8.dp).padding(end = 10.dp), contentAlignment = Alignment.CenterStart) {
                        val text = values[ask.key].orEmpty()
                        // (stays in place behind the text, so the field keeps its height)
                        ask.hint?.let { Txt(it, 13.sp, color = p.mu, maxLines = 3, modifier = Modifier.alpha(if (text.isEmpty()) 1f else 0f)) }
                        BasicTextField(text, { values[ask.key] = it }, singleLine = true, textStyle = fieldStyle(13.sp),
                            cursorBrush = SolidColor(p.fg), modifier = Modifier.fillMaxWidth(),
                            visualTransformation = if (open) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (ask.secret) KeyboardType.Password else KeyboardType.Text,
                                imeAction = if (ask == asked.last()) ImeAction.Done else ImeAction.Next))
                    }
                    if (ask.secret) Box(Modifier.size(64.dp, 42.dp).tap { open = !open }, contentAlignment = Alignment.Center) {
                        Refresh(open) { Txt(if (it) tx("隐藏") else tx("显示"), 13.sp, weight = FontWeight.SemiBold) }
                    }
                }
            }
        }
        item {
            val changed = filled != kept
            Refresh(changed to kept.isNotEmpty(), Modifier.padding(top = 18.dp).fillMaxWidth()) { (ready, some) ->
                Box(Modifier.fillMaxWidth().height(42.dp).border(1.dp, if (ready) p.fg else p.ln).background(if (ready) p.fg else p.bg).tap {
                    if (ready && filled != kept) scope.launch {
                        hide()
                        sources.setVariables(id, filled)
                        kept = filled
                        clearMemo()   // (lists that came from the server before)
                    }
                }, contentAlignment = Alignment.Center) {
                    Txt(if (!ready && some) tx("已保存") else tx("保存"), 13.sp, weight = FontWeight.SemiBold, color = if (ready) p.bg else p.mu)
                }
            }
            Txt(tx("填写的内容只保存在本机，并提供给这个插件使用。"), 11.sp, color = p.mu, maxLines = 3, modifier = Modifier.padding(top = 10.dp))
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
internal fun SourceLogPage(nav: Nav,id: String) {
    val ink = LocalInk.current
    val sources = LocalBackend.current.sources
    val lines by remember(id) { sources.logs(id) }.collectAsStateWithLifecycle()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // newest first; a line is known by what it says and how many times that was said before
    val rows = rememberLeaving(remember(lines) {
        val seen = HashMap<String,Int>()
        lines.map { it to seen.merge(it,1,Int::plus)!! }.asReversed()
    }) { it.first + "#" + it.second }
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(600); opened = true }
    InkLazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=if (ink.isC) 12.dp else pad)) {
        item {
            PageHeader(nav,tx("调试日志"))
            SettingRow(tx("复制"),enabled=lines.isNotEmpty()) {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(lines.joinToString("\n")))
            }
            SettingRow(tx("清空"),enabled=lines.isNotEmpty()) { sources.clearLogs(id) }
        }
        items(rows,key={ it.key }) { row ->
            val appear = remember { opened }
            LeavingRow(row) { Appear(enabled = appear) {
                val (time,text) = row.item.first.split(' ',limit = 2).let { it.first() to it.getOrElse(1) { "" } }
                Row(Modifier.fillMaxWidth().rule(ink.palette.fa,dotted = ink.isC).padding(vertical = 6.dp),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Txt(time,11.sp,color = ink.palette.mu,modifier = Modifier.padding(top = 1.dp))
                    Txt(text,12.sp,maxLines = 12,weight = if (text.startsWith("error")) FontWeight.SemiBold else FontWeight.Normal,modifier = Modifier.weight(1f))
                }
            } }
        }
    }
}
