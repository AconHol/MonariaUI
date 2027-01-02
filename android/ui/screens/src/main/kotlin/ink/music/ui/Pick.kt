package ink.music.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------- 多选: several songs of a list at once ----------

/** The songs ticked on one page. Kept while the page waits under another one. */
@Stable
internal class Pick {
    /** Whether the page is to show its boxes, and whether it does: the rows make [ready] for the change one frame before it. */
    var asked by mutableStateOf(false); private set
    var ready by mutableStateOf(false); private set
    var on by mutableStateOf(false)
    private var ids by mutableStateOf(emptySet<Long>())
    /** The songs of the page, and those of them that are shown, in their order. */
    private var songs by mutableStateOf(emptyList<Track>(), referentialEqualityPolicy())
    private var shown by mutableStateOf(emptyList<Track>(), referentialEqualityPolicy())
    private var of: Any? = null
    /** The song ticked last: a long press ticks all from there on. */
    private var last: Long? = null

    /** Something is being done with the songs. */
    var busy by mutableStateOf(false)
    /** What came of it, where the count was. With it the boxes go, unless there is something [left] to do. */
    var note by mutableStateOf<String?>(null); private set
    var left by mutableStateOf(true); private set

    /** How much of the page the keys take. */
    var room by mutableStateOf(0.dp)
    val keys = FocusRequester()
    /** The remote is at one of them. */
    var held = false

    val able by derivedStateOf { songs.isNotEmpty() }
    /** (a song that has gone from the page is no longer meant) */
    val chosen by derivedStateOf { if (ids.isEmpty()) emptyList() else songs.filter { it.id in ids }.distinctBy(Track::id) }
    val whole by derivedStateOf { shown.isNotEmpty() && shown.all { it.id in ids } }
    operator fun contains(id: Long) = id in ids
    fun has(t: Track) = songs.any { it.id == t.id }

    fun offer(songs: List<Track>, shown: List<Track>, of: Any?) {
        if (this.of != of) { if (this.of != null) stop(); this.of = of }
        this.songs = songs; this.shown = shown
    }

    fun start(id: Long? = null) { ids = setOfNotNull(id); last = id; say(null); ready = true; asked = true }
    fun stop() { asked = false }
    fun toggle(id: Long) { say(null); last = id; ids = if (id in ids) ids - id else ids + id }
    fun upTo(id: Long) {
        val from = shown.indexOfFirst { it.id == last }; val to = shown.indexOfFirst { it.id == id }
        if (from < 0 || to < 0) { toggle(id); return }
        say(null); last = id
        ids = ids + shown.subList(minOf(from, to), maxOf(from, to) + 1).map(Track::id)
    }
    fun all() { say(null); last = null; val these = shown.mapTo(LinkedHashSet(), Track::id); ids = if (whole) ids - these else ids + these }

    fun say(text: String?, done: Boolean = false) {
        note = text; left = !done
        if (done) { ids = emptySet(); last = null }
    }
}

/** Given by pages whose songs can be ticked (see [PickPage]). */
internal val LocalPick = staticCompositionLocalOf<Pick?> { null }

/** The page on top while its boxes are shown: back puts them away first. */
internal val Nav.picking get() = picks[top]?.takeIf { it.asked }

/** What came of something done with the ticked songs; not [done]: they stay ticked. */
internal class PickSaid(val text: String, val done: Boolean = true)

internal class PickWork(val b: Backend, private val pick: Pick, private val nav: Nav, private val scope: CoroutineScope) {
    /** Goes on when the page is left, as songs already on their way would be left half done; what came of it is then said over the page that is shown. */
    fun run(block: suspend () -> PickSaid) {
        if (pick.busy) return
        pick.busy = true; pick.say(null)
        scope.launch {
            val said = try { block() } finally { pick.busy = false }
            if (nav.picks[nav.top] === pick) pick.say(said.text, said.done)
            else { if (said.done) pick.stop(); HeartMode.notes.tryEmit(said.text) }
        }
    }
    fun say(text: String) = pick.say(text, done = true)
    /** Reads something first; nothing comes of it once the page is left. */
    fun <T> ask(read: suspend () -> T, then: (T) -> Unit) {
        if (pick.busy) return
        pick.busy = true; pick.say(null)
        scope.launch {
            val answer = try { read() } finally { pick.busy = false }
            if (nav.picks[nav.top] === pick) then(answer)
        }
    }

    fun <T> Outcome<T>.said(text: (T) -> String) = when (this) {
        is Outcome.Success -> PickSaid(text(value))
        is Outcome.Failure -> PickSaid(errorText(error), done = false)
    }
}

/** One thing to do with the ticked songs that it [fits]. [sure]: what its key says the second time, for what cannot be taken back. */
internal class PickAct(val icon: String, val label: String, val sure: String? = null, val fits: (Track) -> Boolean = { true },
                       val act: PickWork.(List<Track>) -> Unit)

/** The user's playlists, to put [songs] into one of them. */
internal class PickInto(val songs: List<Track>, val lists: Outcome<List<PlaylistSummary>>, val work: PickWork)

/**
 * A page with [songs] several of which can be ticked; [shown] are those not filtered out. The keys for the ticked ones
 * come in over the foot of [content], its own [acts] last. When [of] changes it is another list, and the ticks go.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PickPage(songs: List<Track>, shown: List<Track> = songs, of: Any? = Unit, acts: List<PickAct> = emptyList(), download: Boolean = true,
                      content: @Composable BoxScope.() -> Unit) {
    val nav = LocalNav.current; val me = LocalPageRoute.current; val b = LocalBackend.current
    val pick = rememberKept("pick") { Pick() }
    val account = (b.auth.session.collectAsStateWithLifecycle().value as? Session.LoggedIn)?.profile?.id
    val whose = Pair(account, of)
    SideEffect { pick.offer(songs, shown, whose) }
    if (me != null) DisposableEffect(me, pick) {
        nav.picks[me] = pick
        onDispose { if (nav.picks[me] === pick) nav.picks.remove(me) }
    }
    val focus = LocalFocusManager.current
    LaunchedEffect(pick.asked) {
        if (pick.asked && !pick.on) repeat(2) { withFrameNanos { } }
        // the keys go: with a remote, back from them (two rows) to the list
        if (!pick.asked) repeat(3) { if (pick.held) focus.moveFocus(FocusDirection.Up) }
        pick.on = pick.asked
    }
    // what was done stands there long enough to be read
    LaunchedEffect(pick.note, pick.left) { if (pick.note != null && !pick.left) { delay(1_800); pick.stop() } }
    val here = rememberCoroutineScope()
    val work = remember(b, pick, nav) { PickWork(b, pick, nav, nav.work ?: here) }
    // with a remote: the row it goes to is brought up over the keys, not only into the page
    val into = LocalBringIntoViewSpec.current; val d = LocalDensity.current
    val over = remember(into, pick, d) { object : BringIntoViewSpec {
        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
            into.calculateScrollDistance(offset, size, if (pick.asked) (containerSize - with(d) { pick.room.toPx() }).coerceAtLeast(size) else containerSize)
    } }
    CompositionLocalProvider(LocalPick provides pick) {
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides over) { content() }
            PickBar(pick, work, commonActs(nav, download) + acts, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun commonActs(nav: Nav, download: Boolean): List<PickAct> {
    val platform by LocalBackend.current.auth.platform.collectAsStateWithLifecycle()
    return listOfNotNull(
        // (an online account takes only its own platform's songs, see ownTrack)
        if (Feature.EDIT_PLAYLISTS in features()) PickAct(Ic.plus, tx("加到歌单"), fits = { platform == Platform.LOCAL || it.platform == platform }) { songs ->
            pickInto(songs) { nav.pickInto = it }
        } else null,
        PickAct(Ic.play, tx("下一首播放")) { songs -> b.playback.playNext(songs); say(txf("已将 %d 首加入播放队列", songs.size)) },
        if (download) PickAct(Ic.download, tx("下载"), fits = { it.platform != Platform.LOCAL && it.platform != Platform.IMPORTED }) { songs ->
            run { b.downloads.enqueue(songs); PickSaid(txf("已将 %d 首加入下载", songs.size)) }
        } else null,
    )
}

/** The playlists are read before the sheet opens: it comes in with them, at its full height. */
private fun PickWork.pickInto(songs: List<Track>, open: (PickInto) -> Unit) = ask(
    { b.user.cachedMyPlaylists()?.let { Outcome.Success(it.value) } ?: b.user.myPlaylists() }) { open(PickInto(songs, it, this)) }

/** On a page whose songs can be ticked: shows the boxes, or puts them away. */
@Composable
internal fun PickToggle(pick: Pick? = LocalPick.current, width: Dp = 38.dp, height: Dp = 38.dp) {
    if (pick == null) return
    val name = tx("多选")
    Refresh(pick.able) { able ->
        if (able) Box(Modifier.size(width, height).semantics { contentDescription = name }.tap { if (pick.asked) pick.stop() else pick.start() },
            contentAlignment = Alignment.Center) { Icon(Ic.pick) }
    }
}

/** What a row's end is while songs are ticked: a box in the place of ♡ and ···. */
@Composable
internal fun RowScope.PickEnd(pick: Pick?, id: Long, width: Dp, fg: Color, bg: Color, mu: Color, ends: @Composable RowScope.() -> Unit) {
    if (pick == null || !pick.ready) { ends(); return }
    Refresh(pick.on) { boxes ->
        Box(Modifier.size(width, 40.dp), contentAlignment = Alignment.CenterEnd) {
            if (!boxes) Row(verticalAlignment = Alignment.CenterVertically, content = ends)
            else {
                val ticked by remember(pick, id) { derivedStateOf { id in pick } }
                val line = if (LocalInk.current.isA) 1.dp else 1.5.dp
                Refresh(ticked, Modifier.padding(end = 3.dp)) { on ->
                    Box(Modifier.size(18.dp).background(if (on) fg else Color.Transparent).border(line, if (on) fg else mu), contentAlignment = Alignment.Center) {
                        if (on) Icon(Ic.check, size = 14.dp, color = bg, weight = 2.6f)
                    }
                }
            }
        }
    }
}

/** A row's tap and long press: what they are for the song, or while songs are ticked its box, and all from the last one to it. */
@Composable
internal fun Modifier.pickTap(pick: Pick?, id: Long, onClick: () -> Unit, onLongClick: () -> Unit): Modifier {
    val asked = pick?.asked == true
    val ticked by remember(pick, id) { derivedStateOf { pick != null && pick.asked && id in pick } }
    return then(if (pick == null || !asked) Modifier else Modifier.focusProperties { right = pick.keys }.semantics { role = Role.Checkbox; toggleableState = ToggleableState(ticked) })
        .tapHold({ if (pick?.asked == true) pick.toggle(id) else onClick() }, { if (pick?.asked == true) pick.upTo(id) else onLongClick() })
}

/** The end of a list on such a page: [base], and room for the keys that lie over it. */
@Composable
internal fun PickRoom(base: Dp = 16.dp) {
    val pick = LocalPick.current
    val lift by animateDpAsState(if (pick?.on == true) pick.room else 0.dp, tween(if (LocalInk.current.instant) 0 else 300), label = "pick")
    Spacer(Modifier.height(base + lift))
}

// ---------- the keys ----------

private sealed interface Word {
    data class Count(val n: Int) : Word
    data class Note(val text: String) : Word
    data object Busy : Word
}

@Composable
private fun PickBar(pick: Pick, work: PickWork, acts: List<PickAct>, modifier: Modifier) {
    val ink = LocalInk.current; val p = ink.palette; val d = LocalDensity.current
    val side = if (ink.isC) 12.dp else pad
    ScreenVisibility(pick.on, modifier.fillMaxWidth()) {
        @Composable fun Said(place: Modifier) = Refresh(if (pick.busy) Word.Busy else pick.note?.let { Word.Note(it) } ?: Word.Count(pick.chosen.size), place, contentAlignment = Alignment.CenterStart) { word ->
            when (word) {
                Word.Busy -> LoadingMark()
                is Word.Note -> Txt(word.text, 13.sp, weight = FontWeight.SemiBold, maxLines = 2)
                is Word.Count -> Txt(txf("已选 %d 首", word.n), 13.sp, weight = FontWeight.SemiBold, family = ink.headFont)
            }
        }
        @Composable fun Words() {
            Box(Modifier.height(40.dp).tap { if (!pick.busy) pick.all() }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { Refresh(pick.whole) { whole -> Txt(if (whole) tx("全不选") else tx("全选"), 13.sp) } }
            Box(Modifier.height(40.dp).tap { pick.stop() }.padding(start = 8.dp), contentAlignment = Alignment.Center) { Txt(tx("取消"), 13.sp) }
        }
        // (a long word more, as in English, and a label takes two lines: then all keys are as high)
        @Composable fun Acts(place: Modifier) = Row(place.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) { acts.forEach { ActKey(it, pick, work, Modifier.weight(1f)) } }
        DisposableEffect(pick) { onDispose { pick.held = false } }
        Column(Modifier.fillMaxWidth().onSizeChanged { pick.room = with(d) { it.height.toDp() } }
            .background(p.bg).then(if (ink.isD) Modifier.dotField() else Modifier)
            .drawBehind { drawRect(p.fg, size = Size(size.width, if (ink.isA) 1f else 1.5.dp.toPx())) }
            .still().onFocusChanged { pick.held = it.hasFocus }.focusRequester(pick.keys).focusGroup().padding(horizontal = side)) {
            if (LocalWindow.current == WindowKind.Landscape) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Said(Modifier.weight(1.3f)); Acts(Modifier.weight(acts.size.toFloat())); Words()
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) { Said(Modifier.weight(1f)); Words() }
                Acts(Modifier.fillMaxWidth().padding(bottom = if (ink.isA) 8.dp else 10.dp))
            }
        }
    }
}

@Composable
private fun ActKey(a: PickAct, pick: Pick, work: PickWork, modifier: Modifier) {
    val ink = LocalInk.current; val p = ink.palette
    val songs = pick.chosen.filter(a.fits)
    // the first tap asks, the second does it. Left alone, or with other songs ticked, it goes back to what it was
    var sure by remember(a.label) { mutableStateOf(false) }
    LaunchedEffect(sure, songs) { if (sure) { delay(4_000); sure = false } }
    var asked by remember(a.label) { mutableStateOf(songs) }
    if (sure && asked != songs) sure = false
    fun press() {
        if (songs.isEmpty() || pick.busy) return
        if (a.sure != null && !sure) { asked = songs; sure = true } else { sure = false; a.act(work, songs) }
    }
    // (the key itself stays as what it shows changes: a remote that is at it stays there)
    Box(modifier.fillMaxHeight().tap(::press)) { Refresh(Pair(songs.isNotEmpty() && !pick.busy, sure && a.sure != null), Modifier.fillMaxSize()) { (able, again) ->
        val flip = again && !ink.isA
        val fg = (if (flip) p.bg else p.fg).copy(alpha = if (able) 1f else .32f)
        val frame = when {
            ink.isC -> Modifier.border(1.5.dp, p.fg.copy(alpha = if (able) 1f else .32f))
            ink.isD -> Modifier.border(1.dp, p.fg.copy(alpha = if (able) 1f else .32f))
            else -> Modifier
        }
        @Composable fun Label(text: String, bold: Boolean, modifier: Modifier = Modifier) = Txt(text, if (ink.isC) 10.sp else 11.sp, modifier, if (bold) FontWeight.Bold else FontWeight.Medium, fg,
            if (ink.isA) InkFonts.serif else InkFonts.sans, maxLines = 2, align = TextAlign.Center)
        Column(Modifier.fillMaxSize().background(if (flip) p.fg else Color.Transparent).then(frame).padding(horizontal = 2.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(a.icon, size = if (ink.isA) 20.dp else 18.dp, color = fg)
            Box(contentAlignment = Alignment.TopCenter) {
                // (as high for the question as for the name: nothing moves when it is asked)
                if (a.sure != null) Label(if (again) a.label else a.sure, !again, Modifier.clearAndSetSemantics { }.drawWithContent { })
                Label(if (again) a.sure!! else a.label, again)
            }
        }
    } }
}

// ---------- into a playlist ----------

/** What is said once [asked] songs were put into [list], [new] of which were not there. */
internal fun addedText(list: String, asked: Int, new: Int) = when {
    asked == 1 -> if (new == 0) txf("“%s”中已有这首歌曲", list) else txf("已加到“%s”", list)
    new == 0 -> txf("“%s”中已有这些歌曲", list)
    new < asked -> txf("已将 %d 首加到“%s”，其余 %d 首已在其中", new, list, asked - new)
    else -> txf("已将 %d 首加到“%s”", new, list)
}

@Composable
internal fun PickIntoSheet(into: PickInto, onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val work = into.work; val lists = work.b.playlists
    var pass by remember { mutableIntStateOf(0) }
    val fresh by load(pass) { user.myPlaylists() }
    fun add(to: PlaylistSummary) {
        onClose()
        work.run { with(work) { lists.addTracks(to.id, into.songs).said { addedText(to.name, into.songs.size, it) } } }
    }
    Column(Modifier.fillMaxWidth().background(p.bg).still().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 24.dp)) {
        Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(tx("加到歌单"), 15.sp, weight = FontWeight.Bold, family = ink.headFont); Txt(txf("%d 首", into.songs.size), 11.sp, color = p.mu)
        }
        PlaylistChoice((fresh as? Outcome.Success) ?: into.lists as? Outcome.Success ?: fresh, onRetry = { pass++ }, onNew = { name ->
            onClose()
            work.run {
                when (val made = lists.create(name, false)) {
                    is Outcome.Failure -> PickSaid(errorText(made.error), done = false)
                    is Outcome.Success -> when (val add = lists.addTracks(made.value.id, into.songs)) {
                        is Outcome.Success -> PickSaid(addedText(made.value.name, into.songs.size, add.value))
                        // the playlist exists now; say so honestly if adding the songs to it failed
                        is Outcome.Failure -> PickSaid(txf("歌单“%s”已建好，但没加进去：%s", made.value.name, errorText(add.error)), done = false)
                    }
                }
            }
        }, onPick = ::add)
    }
}

/** The playlists songs can be put in, a new one first. */
@Composable
internal fun PlaylistChoice(mine: Outcome<List<PlaylistSummary>>?, onRetry: () -> Unit, onNew: (String) -> Unit, onPick: (PlaylistSummary) -> Unit) {
    val p = LocalInk.current.palette
    var newName by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().height(46.dp).rule(p.fa), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Ic.plus, size = 20.dp)
        Box(Modifier.weight(1f)) {
            if (newName.isEmpty()) Txt(tx("新建歌单，输入名字"), 14.sp, color = p.mu)
            val hide = rememberHideKeyboard()
            BasicTextField(newName, { newName = it }, singleLine = true, textStyle = fieldStyle(14.sp), cursorBrush = SolidColor(p.fg), modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { hide() }))
        }
        if (newName.isNotBlank()) Box(Modifier.border(1.dp, p.fg).tap { onNew(newName.trim()) }.padding(horizontal = 10.dp, vertical = 4.dp)) { Txt(tx("创建"), 12.sp) }
    }
    Loading(mine, onRetry = onRetry) { lists ->
        Column { lists.filter { it.isMine && it.kind != PlaylistKind.LIKED }.forEach { pl -> EntityRow(pl.cover, pl.name, txf("%d 首", pl.trackCount)) { onPick(pl) } } }
    }
}
