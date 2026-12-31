package ink.music.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.contract.ListeningRecord
import ink.music.core.contract.PlaylistRepository
import ink.music.core.model.AppError
import ink.music.core.model.ListenedMoment
import ink.music.core.model.ListenedSong
import ink.music.core.model.Outcome
import ink.music.core.model.Platform
import ink.music.core.model.QueueContext
import ink.music.core.model.Session
import ink.music.core.model.Track
import ink.music.core.model.platform
import ink.music.ui.theme.*
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- 听歌时长: the page ----------

private fun clock(minute: Float) = minute.roundToInt().let { "%d:%02d".format(it / 60 % 24, it % 60) }

/** Where the days are counted. The picture test has it done at once. */
internal var Counting: CoroutineDispatcher = Dispatchers.Default

/** What there is about the days shown. */
private class Loaded(period: Period, moments: List<ListenedMoment>, val songs: List<ListenedSong>) { val ones = songs.united(); val heard = HeardDays(period, moments.under(ones)); val holes = heard.punched(); val mark = heard.mark() }

@Composable
fun ListeningPage(nav: Nav) {
    val ink = LocalInk.current; val b = LocalBackend.current; val dens = LocalDensity.current; val box = rememberMusicBox()
    val today = remember { LocalDate.now() }
    var reach by rememberSaveable { mutableStateOf(nav.reach) }
    var asked by rememberSaveable { mutableLongStateOf(Period.of(nav.reach, today, today).first) }        // the first of the days shown
    var day by rememberSaveable { mutableIntStateOf(-1) }           // of them; -1: all
    fun show(r: Reach, d: LocalDate) { val x = Period.of(r, if (d > today) today else d, today); reach = r; nav.reach = r; asked = x.first; day = -1 }
    val wanted = remember(reach, asked) { LocalDate.ofEpochDay(asked).let { if (reach == Reach.WEEK) Period(it, 7) else Period.of(reach, it, today) } }
    val loaded by remember(wanted) { combine(b.record.moments(wanted.first, wanted.last), b.record.songs(wanted.first, wanted.last)) { x, y -> Loaded(wanted, x, y) }.flowOn(Counting) }.collectAsStateWithLifecycle(null)
    val period = loaded?.heard?.period ?: wanted
    val songs = loaded?.songs.orEmpty()
    val ones = loaded?.ones.orEmpty()
    val names = remember(ones) { ones.associate { it.song.track.id to it.song.track.name } }
    val covers = remember(ones) { ones.associate { it.song.track.id to it.song.track.album.coverUrl } }
    val holes = loaded?.holes
    // a pixel of C's and D's own size
    val u = LocalSimGrid.current?.cell?.toFloat()?.let { g -> maxOf(1f, (with(dens) { 1.5.dp.toPx() } / g).roundToInt().toFloat()) * g } ?: maxOf(2f, with(dens) { 1.5.dp.toPx() }.roundToInt().toFloat())
    LaunchedEffect(period, day) { box.stop() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // side by side where there is room for both; on a phone lying down and a television everything over the tracks is kept low
        val two = maxWidth >= 600.dp; val low = maxHeight < 480.dp
        // what is left under everything over the tracks, so that all of them can be seen without scrolling
        val room = maxHeight - (if (low) 140.dp else 190.dp) - when (reach) { Reach.WEEK -> if (low) 66.dp else 96.dp; Reach.MONTH -> 28.dp; Reach.YEAR -> if (low || (holes?.days?.size ?: 12) > 7) 57.dp else 84.dp }
        val head = @Composable {
            val last = period.last >= today.toEpochDay(); val move = { by: Int -> show(reach, period.move(by).from) }
            val play = @Composable { if (holes != null && (loaded?.heard?.sum ?: 0) > 0) Box(Modifier.fillMaxSize().tap { box.toggle(holes, if (reach == Reach.WEEK) day else -1) }, contentAlignment = Alignment.Center) { Icon(if (box.playing) Ic.stop else Ic.play, size = 18.dp) } }
            ReachTabs(reach, { if (it != reach) show(it, period.day(period.days - 1)) }) { if (low) PeriodKeys(period, last, play = play, onMove = move) }
            if (!low) PeriodKeys(period, last, Modifier.fillMaxWidth().padding(top = 6.dp), play, move)
            PeriodTime(loaded?.heard?.sum, low, { nav.slip = period })
            Tracks(loaded?.heard, holes, period, covers, day, box, u, room, low) { i -> if (reach == Reach.YEAR) show(Reach.MONTH, period.from.plusMonths(i.toLong())) else day = if (i == day) -1 else i }
            MarkLine(loaded?.mark, period, names) { if (reach == Reach.YEAR) show(Reach.MONTH, period.day(it.day)) else day = it.day }
        }
        val lists = @Composable {
            if (day in 0 until period.days) DaySongs(period, period.day(day)) { day = -1 }
            else MostHeard(period, ones)
            ArtistRoll(period, today, songs, u)
        }
        InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
            item { PageHeader(nav, tx("听歌时长")) }
            item(key = "days") {
                if (two) Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(Modifier.weight(1f)) { head() }
                    Column(Modifier.weight(1f)) { lists() }
                }
                else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { Column(Modifier.widthIn(max = 520.dp)) { head(); lists(); Spacer(Modifier.height(24.dp)) } }
            }
        }
    }
}

/** What sets the week apart, in one line. A tap shows where in it that is. */
@Composable
private fun MarkLine(mark: Mark?, week: Period, names: Map<Long, String>, onShow: (Mark) -> Unit) {
    val p = LocalInk.current.palette
    fun date(m: Mark) = dayText(week.day(m.day))
    val text = when (mark) {
        null -> null
        is Mark.Again -> txf("%1\$s，《%2\$s》听了 %3\$d 遍", date(mark), names[mark.track].orEmpty(), mark.times)
        is Mark.Late -> txf("最晚听到凌晨 %2\$s，在 %1\$s", date(mark), clock(mark.minute))
        is Mark.OnEnd -> txf("%1\$s，连续听了 %2\$s", date(mark), listenedText(mark.minutes))
        is Mark.Row -> txf("连续 %d 天都听了歌", mark.days)
        is Mark.Longest -> txf("%1\$s听得最久，%2\$s", date(mark), listenedText(mark.minutes))
    }
    Refresh(text, Modifier.fillMaxWidth()) { t ->
        if (t != null) Box(Modifier.fillMaxWidth().tap { mark?.let(onShow) }.padding(vertical = 10.dp)) {
            Txt(t, if (LocalInk.current.isA) 17.sp else 13.sp, weight = FontWeight.SemiBold, family = LocalInk.current.headFont, maxLines = 2)
        }
    }
}

@Composable
private fun Head(title: String, side: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).height(38.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(title, 13.sp, weight = FontWeight.SemiBold, color = LocalInk.current.palette.mu, modifier = Modifier.weight(1f)); side()
    }
}

@Composable
private fun Rows(songs: List<ListenedSong>) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val nav = LocalNav.current
    Column(Modifier.fillMaxWidth()) {
        songs.forEachIndexed { i, h ->
            Row(Modifier.fillMaxWidth().height(56.dp).rule(p.ln, dotted = true)
                .tapHold({ b.playback.play(songs.map { it.track }, i, QueueContext(QueueContext.Type.CUSTOM, null, tx("听歌时长"))) }) { nav.menuTrack = h.track },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Cover(h.track.album.coverUrl, 40.dp)
                Column(Modifier.weight(1f)) { Txt(h.track.name, 14.sp, weight = FontWeight.Medium); Txt(h.track.artistText, 11.sp, color = p.mu) }
                Column(horizontalAlignment = Alignment.End) {
                    Txt(listenedText((h.ms / 60_000.0).roundToInt().coerceAtLeast(1)), 12.sp)
                    if (h.plays > 0) Txt(txf("%d 次", h.plays), 11.sp, color = p.mu)
                }
            }
        }
    }
}

@Composable
private fun DaySongs(period: Period, day: LocalDate, onAll: () -> Unit) {
    val b = LocalBackend.current
    val songs by remember(day) { b.record.songs(day.toEpochDay(), day.toEpochDay()).map { day to it.united().take(50).map(OneSong::song) } }.collectAsStateWithLifecycle(null)
    val l = songs ?: return
    Head(dayText(l.first)) { Box(Modifier.tap(onAll).padding(horizontal = 6.dp, vertical = 6.dp)) { Txt(if (period.reach == Reach.MONTH) tx("看整月") else tx("看整周"), 12.sp) } }
    Refresh(l, Modifier.fillMaxWidth(), contentKey = { (d, x) -> d to x.map { it.track.id } }) { Rows(it.second) }
}

@Composable
private fun MostHeard(week: Period, all: List<OneSong>) {
    val ctx = LocalContext.current; val b = LocalBackend.current; val nav = LocalNav.current; val scope = rememberCoroutineScope()
    val songs = remember(all) { all.take(10).map(OneSong::song) }
    if (songs.isEmpty()) return
    var made by remember(week) { mutableStateOf<Long?>(null) }; var busy by remember(week) { mutableStateOf(false) }; var wrong by remember(week) { mutableStateOf<String?>(null) }
    val title = txf("%s听得最多", periodText(week, year = true))
    Head(when (week.reach) { Reach.WEEK -> tx("这一周听得最多"); Reach.MONTH -> tx("这个月听得最多"); Reach.YEAR -> tx("这一年听得最多") }) {
        Box(Modifier.tap {
            made?.let { nav.go(Route.Playlist(it, title)) } ?: run { if (!busy) { busy = true; wrong = null; scope.launch {
                wrong = when (val r = b.playlists.saveAsList(title, all.take(30), (b.auth.session.value as? Session.LoggedIn)?.profile?.platform)) {
                    is Outcome.Failure -> errorText(r.error)
                    is Outcome.Success -> { val (id, left) = r.value; made = id
                        if (left > 0) android.widget.Toast.makeText(ctx, txf("有 %d 首不在当前账号的平台上，没有存入", left), android.widget.Toast.LENGTH_LONG).show(); null }
                }
                busy = false
            } } }
        }.padding(horizontal = 6.dp, vertical = 6.dp)) { Refresh(wrong ?: if (made != null) tx("查看歌单") else tx("存成歌单")) { Txt(it, 12.sp) } }
    }
    Refresh(week to songs, Modifier.fillMaxWidth(), contentKey = { (w, x) -> w to x.map { it.track.id } }) { Rows(it.second) }
}

/**
 * A playlist of [songs] on the account in use, each in the version its platform ([home]) has; and how many it has none of.
 * Only the local account takes them from anywhere.
 */
internal suspend fun PlaylistRepository.saveAsList(title: String, songs: List<OneSong>, home: Platform?): Outcome<Pair<Long, Int>> {
    val any = home == null || home == Platform.LOCAL
    val ids = songs.mapNotNull { s -> (if (any) s.song.track else s.all.firstOrNull { it.platform == home })?.id }
    if (ids.isEmpty()) return Outcome.Failure(AppError.Server(0, tx("这些歌都不在当前账号的平台上")))
    val list = when (val r = create(title, true)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value.id }
    var kept = ids.size
    val all = addTracks(list, ids)
    if (all is Outcome.Failure) {
        // one that is gone (a file, a plugin) keeps none of the others out
        kept = if (any && ids.size > 1) ids.count { addTracks(list, listOf(it)) is Outcome.Success } else 0
        if (kept == 0) { delete(list); return all }
    }
    return Outcome.Success(list to songs.size - kept)
}

/** Takes [t] out of the record in every version it was heard in: the page shows them as one. */
internal suspend fun ListeningRecord.removeSongs(t: Track) {
    val all = songs(0, LocalDate.now().toEpochDay() + 1).first()
    val versions = withContext(Counting) { all.united().firstOrNull { o -> o.all.any { it.id == t.id } } }?.all ?: listOf(t)
    versions.forEach { removeSong(it.id) }
}
