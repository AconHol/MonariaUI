package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.contract.Alphabet
import ink.music.core.contract.sortedByName
import ink.music.core.model.*
import ink.music.ui.theme.*
import java.util.Locale
import kotlinx.coroutines.launch

// ---------- what the files say about the songs: order, groups, finding ----------

internal fun sortName(sort: LocalSort) = when (sort) {
    LocalSort.TITLE -> tx("标题"); LocalSort.ARTIST -> tx("歌手"); LocalSort.ALBUM -> tx("专辑")
    LocalSort.ADDED -> tx("添加时间"); LocalSort.YEAR -> tx("年份"); LocalSort.DURATION -> tx("时长")
}

/** The library's own order is by title. */
internal fun List<Track>.inOrder(sort: LocalSort, info: Map<Long, LocalInfo>): List<Track> {
    val key = Alphabet::key
    val inAlbum = compareBy<Track>({ info[it.id]?.disc ?: 1 }, { info[it.id]?.number ?: Int.MAX_VALUE })
    return when (sort) {
        LocalSort.TITLE -> this
        LocalSort.ARTIST -> sortedWith(compareBy<Track>({ key(it.artistText) }, { key(it.album.name) }).then(inAlbum))
        LocalSort.ALBUM -> sortedWith(compareBy<Track>({ key(it.album.name) }, { it.album.id }).then(inAlbum))
        LocalSort.ADDED -> sortedByDescending { info[it.id]?.addedMs ?: 0 }
        LocalSort.YEAR -> sortedWith(compareByDescending<Track> { info[it.id]?.date.orEmpty() }.thenBy { key(it.album.name) }.then(inAlbum))
        LocalSort.DURATION -> sortedByDescending { it.durationMs }
    }
}

/** [filterTracks], and what else is known of a song: who wrote it, its kind, its year, the file's name. */
internal fun filterLocal(tracks: List<Track>, info: Map<Long, LocalInfo>, q: String): List<Track> {
    val k = q.trim(); if (k.isEmpty()) return tracks
    fun String?.has() = this?.contains(k, true) == true
    return tracks.filter { t ->
        t.name.has() || t.artistText.has() || t.album.name.has() || info[t.id]?.let { i ->
            i.albumArtist.has() || i.composer.has() || i.lyricist.has() || i.arranger.has() || i.label.has() || i.fileName.has() ||
                i.genres.any { it.has() } || i.date?.startsWith(k) == true
        } == true
    }
}

enum class LocalGroupKind { GENRE, FOLDER }

internal class LocalGroup(val key: String, val tracks: List<Track>)

internal fun List<Track>.grouped(kind: LocalGroupKind, info: Map<Long, LocalInfo>): List<LocalGroup> {
    val groups = LinkedHashMap<String, Pair<String, MutableList<Track>>>()
    for (t in this) for (name in info[t.id].groupsOf(kind)) groups.getOrPut(name.lowercase()) { name to mutableListOf() }.second += t
    return groups.values.map { LocalGroup(it.first, it.second) }.sortedByName { it.key }
}
private fun LocalInfo?.groupsOf(kind: LocalGroupKind): List<String> = when {
    this == null -> emptyList()
    kind == LocalGroupKind.GENRE -> genres
    else -> listOf(folder).filter(String::isNotEmpty)
}
internal fun folderName(path: String) = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }

/** As a file manager shows it: from the phone's own storage on. */
internal fun folderPath(path: String) = path.replace(Regex("^/storage/emulated/\\d+/"), "")

/** The songs and what is known of them, kept while the phone is scanned again. */
@Composable
internal fun rememberLocal(): LocalState.Ready {
    val state by LocalBackend.current.local.state.collectAsStateWithLifecycle()
    var last by remember { mutableStateOf(LocalState.Ready(emptyList())) }
    val now = when (val s = state) { is LocalState.Ready -> s; is LocalState.Scanning -> last; LocalState.NeedsPermission -> LocalState.Ready(emptyList()) }
    SideEffect { if (state !is LocalState.Scanning) last = now }
    return now
}

// ---------- pages ----------

/** The songs of one kind, or of one folder. */
@Composable
fun LocalGroupPage(nav: Nav, r: Route.LocalGroup) {
    val local = rememberLocal()
    val sort = LocalBackend.current.settings.settings.collectAsStateWithLifecycle().value.localSort
    val songs = remember(local, sort, r) {
        local.tracks.filter { t -> local.info[t.id].groupsOf(r.kind).any { it.equals(r.key, true) } }.inOrder(sort, local.info)
    }
    val data = Outcome.Success<Pair<@Composable () -> Unit, List<Track>>>(Pair({
        Column(Modifier.padding(bottom = 10.dp)) {
            Txt(r.title, 20.sp, weight = FontWeight.Bold, family = LocalInk.current.headFont, maxLines = 2)
            if (r.kind == LocalGroupKind.FOLDER) Txt(folderPath(r.key), 11.sp, color = LocalInk.current.palette.mu, maxLines = 3, modifier = Modifier.padding(top = 4.dp))
        }
    }, songs))
    TrackListPage(nav, if (r.kind == LocalGroupKind.GENRE) tx("流派") else tx("文件夹"), data) { QueueContext(QueueContext.Type.CUSTOM, null, r.title) }
}

/** 歌曲信息: everything the file and its tags say. */
@Composable
fun SongInfoPage(nav: Nav, r: Route.SongInfo) {
    val ink = LocalInk.current; val p = ink.palette
    val local = rememberLocal()
    val track = remember(local, r.trackId) { local.tracks.find { it.id == r.trackId } }
    // (a song that has gone keeps its page until it is left)
    var kept by remember { mutableStateOf<Pair<Track, LocalInfo>?>(null) }
    val found = track?.let { t -> local.info[t.id]?.let { t to it } }
    SideEffect { if (found != null) kept = found }
    val (t, info) = found ?: kept ?: return
    @Composable fun row(name: String, value: String?, go: (() -> Unit)? = null) {
        if (value.isNullOrBlank()) return
        Refresh(value) { text ->
            Row(Modifier.fillMaxWidth().rule(p.fa, dotted = ink.isC).then(if (go != null) Modifier.tap(go) else Modifier).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(name, 13.sp, color = p.mu, modifier = Modifier.width(92.dp).align(Alignment.Top))
                Txt(text, 13.sp, maxLines = 12, modifier = Modifier.weight(1f))
                if (go != null) Icon(Ic.chevR, size = 14.dp, color = p.mu)
            }
        }
    }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 10.dp else 0.dp)) {
        item { PageHeader(nav, tx("歌曲信息")) }
        item { DetailHead(t.album.coverUrl, t.name, t.artistText, null) }
        item {
            Group(tx("歌曲"))
            for (a in t.artists) row(tx("歌手"), a.name) { nav.go(Route.Artist(a.id, a.name)) }
            row(tx("专辑"), t.album.name) { nav.go(Route.Album(t.album.id, t.album.name)) }
            row(tx("专辑艺术家"), info.albumArtist)
            row(tx("碟号"), info.disc?.toString())
            row(tx("曲目号"), info.number?.let { n -> info.total?.takeIf { it >= n }?.let { "$n / $it" } ?: "$n" })
            row(tx("发行日期"), info.date)
            for (g in info.genres) row(tx("流派"), g) { nav.go(Route.LocalGroup(LocalGroupKind.GENRE, g)) }
            row(tx("作词"), info.lyricist); row(tx("作曲"), info.composer); row(tx("编曲"), info.arranger)
            row(tx("语言"), info.language?.let(::languageName)); row("BPM", info.bpm?.toString())
            row(tx("发行公司"), info.label); row(tx("版权"), info.copyright); row("ISRC", info.isrc); row(tx("备注"), info.comment)
            Group(tx("文件"))
            row(tx("格式"), listOfNotNull(info.codec, info.sampleRate.takeIf { it > 0 }?.let { "${figure(it / 1000.0)} kHz" }, info.bits.takeIf { it > 0 }?.let { "$it bit" }).joinToString(" · "))
            row(tx("声道"), when (info.channels) { 0 -> null; 1 -> tx("单声道"); 2 -> tx("立体声"); else -> "${info.channels}" })
            row(tx("码率"), info.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" })
            row(tx("时长"), "%d:%02d".format(Locale.ROOT, t.durationMs / 60_000, t.durationMs / 1000 % 60))
            row(tx("大小"), info.sizeBytes.takeIf { it > 0 }?.let { "${figure(it / 1048576.0)} MB" })
            row(tx("回放增益"), info.gain?.let { g -> listOfNotNull(g.trackDb?.let { txf("歌曲 %s dB", "%+.2f".format(Locale.ROOT, it)) }, g.albumDb?.let { txf("专辑 %s dB", "%+.2f".format(Locale.ROOT, it)) }).joinToString(" · ") })
            row(tx("添加时间"), info.addedMs.takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() })
            row(tx("文件名"), info.fileName)
            row(tx("文件夹"), folderPath(info.folder)) { nav.go(Route.LocalGroup(LocalGroupKind.FOLDER, info.folder)) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun figure(value: Double) = "%.1f".format(Locale.ROOT, value).removeSuffix(".0")
/** Tags write a language as a code ("chi", "eng") or as a word. */
private fun languageName(tag: String): String {
    if (tag.length !in 2..3) return tag
    val code = mapOf("chi" to "zh", "cht" to "zh", "chs" to "zh", "ger" to "de", "fre" to "fr")[tag.lowercase()] ?: tag.lowercase()
    return Locale(code).getDisplayLanguage(if (Lang.en) Locale.ENGLISH else Locale.CHINESE).takeUnless { it.isBlank() || it == code } ?: tag
}

// ---------- drawers ----------

/** Opens the orders of a list. In full ink once the list has an order of its own; [name] says which, where there is room for it. */
@Composable
internal fun SortButton(ordered: Boolean, name: String? = null, onClick: () -> Unit) {
    val p = LocalInk.current.palette
    Row(Modifier.height(38.dp).widthIn(min = 38.dp).tap(onClick = onClick).padding(start = if (name == null) 0.dp else 9.dp, end = if (name == null) 0.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        name?.let { Txt(it, 12.sp, color = p.mu); Spacer(Modifier.width(7.dp)) }
        Icon(Ic.sort, color = if (ordered) p.fg else p.mu)
    }
}

/** 本地音乐's order. */
@Composable
fun LocalSortSheet(onClose: () -> Unit) {
    val b = LocalBackend.current
    SortSheet(LocalSort.entries, b.settings.settings.collectAsStateWithLifecycle().value.localSort, ::sortName, ::sortIcon, onClose) { sort -> b.settings.update { it.copy(localSort = sort) } }
}

/** The order of one playlist's songs. */
@Composable
fun SongSortSheet(list: Long, onClose: () -> Unit) {
    val b = LocalBackend.current
    SortSheet(SongSort.entries, b.settings.settings.collectAsStateWithLifecycle().value.songSorts[list] ?: SongSort.DEFAULT, ::sortName, ::sortIcon, onClose) { sort ->
        b.settings.update { it.copy(songSorts = if (sort == SongSort.DEFAULT) it.songSorts - list else it.songSorts + (list to sort)) }
    }
}

private fun sortIcon(sort: LocalSort) = when (sort) {
    LocalSort.TITLE -> Ic.letter; LocalSort.ARTIST -> Ic.user; LocalSort.ALBUM -> Ic.disc
    LocalSort.ADDED -> Ic.plus; LocalSort.YEAR -> Ic.calendar; LocalSort.DURATION -> Ic.clock
}

private fun sortIcon(sort: SongSort) = when (sort) {
    SongSort.DEFAULT -> Ic.list; SongSort.TITLE -> Ic.letter; SongSort.ARTIST -> Ic.user; SongSort.ALBUM -> Ic.disc; SongSort.DURATION -> Ic.clock
}

internal fun sortName(sort: SongSort) = when (sort) {
    SongSort.DEFAULT -> tx("默认顺序"); SongSort.TITLE -> tx("标题"); SongSort.ARTIST -> tx("歌手"); SongSort.ALBUM -> tx("专辑"); SongSort.DURATION -> tx("时长")
}

/** What [inOrder] compares, worked out beforehand. */
internal suspend fun List<Track>.learn(sort: SongSort) = when (sort) {
    SongSort.TITLE -> Alphabet.learn(map { it.name }); SongSort.ARTIST -> Alphabet.learn(flatMap { listOf(it.artistText, it.name) })
    SongSort.ALBUM -> Alphabet.learn(map { it.album.name }); else -> {}
}

internal fun List<Track>.inOrder(sort: SongSort): List<Track> = when (sort) {
    SongSort.DEFAULT -> this
    SongSort.TITLE -> sortedByName { it.name }
    SongSort.ARTIST -> sortedWith(compareBy({ Alphabet.key(it.artistText) }, { Alphabet.key(it.name) }))
    // (the songs of an album stay as they are in the list)
    SongSort.ALBUM -> sortedWith(compareBy({ Alphabet.key(it.album.name) }, { it.album.id }))
    SongSort.DURATION -> sortedByDescending { it.durationMs }
}

@Composable
private fun <T> SortSheet(all: List<T>, chosen: T, name: (T) -> String, icon: (T) -> String, onClose: () -> Unit, choose: suspend (T) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().background(p.bg).padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp)) {
        Txt(tx("排序"), 15.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.padding(bottom = 6.dp))
        for (sort in all) Row(Modifier.fillMaxWidth().height(46.dp).rule(p.fa, dotted = ink.isC)
            .tap { scope.launch { choose(sort); onClose() } },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Refresh(sort == chosen) { on -> Box(Modifier.size(14.dp).border(1.5.dp, p.fg).padding(3.dp)) { if (on) Box(Modifier.fillMaxSize().background(p.fg)) } }
            Icon(icon(sort), size = 18.dp)
            Txt(name(sort), 14.sp)
        }
    }
}
