package ink.music.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.contract.offsetOf
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------- where the lyrics are ----------

@Composable
internal fun lyricTuning(trackId: Long?): LyricTuning? = LocalBackend.current.lyrics.tunings.collectAsStateWithLifecycle().value[trackId]

/** Playback's place in the lyrics: everything that follows them goes by this, not by the song's own time (歌词时间偏移). */
@Composable
internal fun rememberLyricPosition(st: PlaybackState, pos: State<Long> = rememberPosition(st)): State<Long> =
    rememberLyricPosition(pos, st.current?.id, lyricTuning(st.current?.id))

/** A new offset is slid to, so the words being filled do not jump; another song, or other lyrics, have their own at once. */
@Composable
internal fun rememberLyricPosition(pos: State<Long>, trackId: Long?, tuning: LyricTuning?): State<Long> {
    val offset = tuning?.offsetMs ?: 0L
    val lyrics = trackId to tuning?.choice?.id
    val shift = remember { mutableFloatStateOf(offset.toFloat()) }
    val shown = remember { arrayOf(lyrics) }
    if (shown[0] != lyrics) { shown[0] = lyrics; shift.floatValue = offset.toFloat() }
    val still = LocalInk.current.instant
    LaunchedEffect(lyrics, offset) {
        val to = offset.toFloat()
        if (still) shift.floatValue = to
        else if (shift.floatValue != to) animate(shift.floatValue, to, animationSpec = tween(300)) { v, _ -> shift.floatValue = v }
    }
    return remember(pos) { derivedStateOf { pos.value - shift.floatValue.toLong() } }
}

/** When [line] is sung in the song that plays. */
internal fun Backend.timeOf(line: LyricLine): Long = (line.startMs + lyrics.offsetOf(playback.state.value.current?.id)).coerceAtLeast(0)
internal fun Backend.seekTo(line: LyricLine) = playback.seekTo(timeOf(line))

// ---------- 歌词时间偏移 ----------

internal fun lyricOffsetLabel(ms: Long) = when {
    ms < 0 -> txf("提前 %.1f 秒", -ms / 1000.0)
    ms > 0 -> txf("延后 %.1f 秒", ms / 1000.0)
    else -> txf("%d 秒", 0)
}

/** A tap does [step]; held, it goes on doing it. */
@Composable
private fun Modifier.tapOrHold(step: () -> Unit): Modifier {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val latest by rememberUpdatedState(step)
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        held = false
        if (pressed) { delay(450); held = true; while (true) { latest(); delay(100) } }
    }
    return then(KeyPlace()).clickable(touch, InkPress) { if (!held) latest() }
}

/** The line being sung, and the keys that move the lyrics against the song that plays. */
@Composable
internal fun LyricTiming(t: Track) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val st by b.playback.state.collectAsStateWithLifecycle()
    val ly = rememberLyrics(t)
    val now = currentLine(st); val step = rememberIntroStep(st); val pos = rememberLyricPosition(st)
    Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
        Refresh<Any?>(if (ly != null && ly.lines.isEmpty()) tx("暂无歌词") else if (step != null) CountIn(step) else now, Modifier.fillMaxWidth(),
            contentKey = { if (it is LyricLine) it.changeKey() else countInKey(it) }) { v ->
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                when (v) {
                    is CountIn -> IntroDots(v.step, dot = 10.dp)
                    is String -> Txt(v, 14.sp, color = p.mu, family = ink.headFont)
                    else -> SungLine(v as LyricLine?, pos, 14.sp)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        for ((name, steps) in listOf(tx("提前") to listOf(-500L, -100L), tx("延后") to listOf(100L, 500L)))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt(name, 12.sp, color = p.mu)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (by in steps) {
                        val label = txf("%.1f 秒", kotlin.math.abs(by) / 1000.0)
                        Box(Modifier.weight(1f).height(42.dp).border(if (ink.isC) 1.5.dp else 1.dp, if (ink.isC) p.fg else p.ln).semantics { contentDescription = "$name $label" }
                            .tapOrHold { scope.launch { b.lyrics.setOffset(t.id, b.lyrics.offsetOf(t.id) + by) } }, contentAlignment = Alignment.Center) { Txt(label, 13.sp) }
                    }
                }
            }
    }
}

/** 歌词时间偏移 in the song's menu. */
@Composable
internal fun LyricTimingPanel(t: Track, onBack: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val offset = lyricTuning(t.id)?.offsetMs ?: 0L
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 42.dp).rule(p.fa, dotted = ink.isC), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).fingerOnly().tap(onBack), contentAlignment = Alignment.Center) { Txt("‹", 26.sp, color = p.fg) }
            Txt(tx("歌词时间偏移"), 15.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.weight(1f))
            Txt(lyricOffsetLabel(offset), 14.sp, color = p.fg)
        }
        LyricTiming(t)
        SettingRow(tx("取消偏移"), enabled = offset != 0L) { scope.launch { b.lyrics.setOffset(t.id, 0) } }
    }
}

// ---------- 切换歌词 ----------

private val LyricOption.about: List<String> @Composable get() {
    val scripts by LocalBackend.current.sources.scripts.collectAsStateWithLifecycle()
    return listOfNotNull(fmt(song.durationMs).takeIf { song.durationMs > 0 }, sourceLabel(source, scripts) { source }, lyrics?.let {
        when {
            it.isPureMusic -> tx("纯音乐")
            it.lines.any { line -> !line.words.isNullOrEmpty() } -> tx("逐字")
            it.lines.none { line -> line.startMs > 0 } -> tx("无时间")
            else -> null
        }
    })
}

/** The lyrics of a song, chosen by hand: found by name in the channels that are on, or a file. */
@Composable
internal fun LyricPickPage(nav: Nav, route: Route.LyricPick) {
    val t = nav.lyricTarget?.takeIf { it.id == route.id } ?: return
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val playing by remember(b, t.id) { derivedStateOf { b.playback.state.value.current?.id == t.id } }
    val tuning = lyricTuning(t.id) ?: LyricTuning()
    val choice = tuning.choice
    val own = remember(t) { listOf(t.name, t.artists.firstOrNull()?.name.orEmpty()).filter(String::isNotBlank).joinToString(" ") }
    var q by rememberSaveable(t.id) { mutableStateOf(own) }
    var asked by rememberSaveable(t.id) { mutableStateOf<String?>(null) }
    var pass by remember { mutableIntStateOf(0) }
    val page = LocalPageLoads.current
    val words = remember { arrayOf(asked) }
    val found by produceState(LyricSearch(emptyList(), false), t.id, asked, pass, LocalPageRefresh.current?.tick) {
        // what other words found goes when there is something new; asked again by the same ones, every row stays until all have answered
        val before = value.options.takeIf { words[0] == asked }.orEmpty()
        words[0] = asked
        value = value.copy(done = false)
        b.lyrics.options(t, asked).collect { new ->
            page.awaitEntered()
            value = if (new.done) new else new.copy(options = new.options + before.filter { old -> new.options.none { it.id == old.id } })
        }
    }
    // what is being fetched, or why it could not be: shown in its own row
    var said by remember(t.id) { mutableStateOf<Pair<String, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun change(id: String, block: suspend () -> Outcome<Unit>) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                said = null
                val slow = launch { delay(250); said = id to tx("正在加载…") }
                val r = block()
                slow.cancel()
                said = if (r is Outcome.Failure) id to ((r.error as? AppError.Unknown)?.cause?.let(::tx) ?: errorText(r.error)) else null
            } finally { busy = false }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) change(LYRIC_FILE) { b.lyrics.chooseFile(t, uri.toString()) } }
    val rows = rememberLeaving(found.options) { it.id }
    val hide = rememberHideKeyboard()
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad)) {
        item(key = "head") {
            PageHeader(nav, tx("切换歌词"))
            if (playing) {
                LyricTiming(t)
                Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                    Refresh(tuning.offsetMs, Modifier.fillMaxWidth()) { ms ->
                        // (the key on the right, as much room on the left: the value stays in the middle)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.width(36.dp))
                            Txt(lyricOffsetLabel(ms), 12.sp, color = p.mu)
                            Box(Modifier.size(36.dp).then(if (ms == 0L) Modifier else Modifier.semantics { contentDescription = tx("取消偏移") }.tap { scope.launch { b.lyrics.setOffset(t.id, 0) } }),
                                contentAlignment = Alignment.Center) { if (ms != 0L) Icon(Ic.close, size = 13.dp, color = p.mu) }
                        }
                    }
                }
            }
            @Composable fun choiceRow(title: String, value: String, on: Boolean, onClick: () -> Unit) =
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).rule(p.fa, dotted = ink.isC).tap(onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Txt(title, 14.sp, weight = FontWeight.SemiBold)
                    Refresh(value, Modifier.weight(1f)) { Txt(it, 12.sp, color = p.mu, align = TextAlign.End, modifier = Modifier.fillMaxWidth()) }
                    Box(Modifier.size(18.dp)) { Refresh(on) { if (it) Icon(Ic.check, size = 18.dp) } }
                }
            choiceRow(tx("自动选择"), said?.takeIf { it.first == "" }?.second.orEmpty(), choice == null) { if (choice != null) change("") { b.lyrics.choose(t, null) } }
            choiceRow(tx("从文件导入"), (said?.takeIf { it.first == LYRIC_FILE }?.second ?: choice?.takeIf { it.source == LYRIC_FILE }?.name).orEmpty(),
                choice?.source == LYRIC_FILE) { if (!busy) runCatching { pick.launch(arrayOf("*/*")) } }
            Spacer(Modifier.height(10.dp))
            FilterField(q, hint = tx("歌名、歌手"), onSearch = { hide(); asked = q.trim().takeIf { it.isNotEmpty() && it != own }; pass++ }) { q = it }
            Row(Modifier.fillMaxWidth().height(44.dp).then(if (found.done && found.error != null) Modifier.tap { pass++ } else Modifier), verticalAlignment = Alignment.CenterVertically) {
                Txt(tx("搜索结果"), 12.sp, color = p.mu, modifier = Modifier.weight(1f))
                val stage = when { !found.done -> tx("正在加载…"); found.error != null -> errorText(found.error!!); found.options.isEmpty() -> tx("没有找到"); else -> txf("%d 条", found.options.size) }
                Refresh(stage, contentAlignment = Alignment.CenterEnd) { Txt(it, 12.sp, color = p.mu) }
            }
        }
        items(rows, key = { it.key }) { row ->
            val option = row.item
            LeavingRow(row) { Appear(stagger = true) {
                Row(Modifier.fillMaxWidth().rule(p.fa, dotted = ink.isC).tap { if (!row.leaving && choice?.id != option.id) change(option.id) { b.lyrics.choose(t, option) } }
                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Txt(option.song.name, 14.sp, weight = FontWeight.SemiBold)
                        Txt(listOf(option.song.artistText, option.song.album.name).filter(String::isNotBlank).joinToString(" · "), 12.sp, color = p.mu)
                        Refresh(said?.takeIf { it.first == option.id }?.second ?: option.about.joinToString(" · ")) { Txt(it, 12.sp, color = p.mu) }
                    }
                    Box(Modifier.size(18.dp)) { Refresh(choice?.id == option.id) { if (it) Icon(Ic.check, size = 18.dp) } }
                }
            } }
        }
        item(key = "end") { Spacer(Modifier.height(24.dp)) }
    }
}
