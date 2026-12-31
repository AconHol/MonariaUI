package ink.music.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.HOUR_MS
import ink.music.core.model.ListenedMoment
import ink.music.core.model.ListenedSong
import ink.music.core.model.KUGOU_ID_BASE
import ink.music.core.model.MUSICFREE_ID_BASE
import ink.music.core.model.Platform
import ink.music.core.model.QQ_ID_BASE
import ink.music.core.model.platform
import ink.music.ui.theme.*
import java.time.LocalDate
import java.util.TreeMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

// ---------- 听歌时长: the artists, each a track of its own from the past to now: a hole for every few days they were listened to ----------

internal enum class Bond { MOST, STEADY, NEW, BACK }

/** [id]: 0 without a page of their own; below 0 for songs on the phone. [on]: the days with them, counted from the first of the paper. */
internal class Heard(val id: Long, val name: String, val cover: String?, val ms: Long, val bond: Bond, val on: List<Int>)
internal class Artists(val from: LocalDate, val days: Int, val list: List<Heard>) {
    /** The paper in [n] steps: those with a day of [h] in them. */
    fun steps(h: Heard, n: Int) = BooleanArray(n).also { a -> for (d in h.on) a[d * n / days] = true }
    /** Those in a row together. */
    fun runs(h: Heard, n: Int): List<IntRange> = ArrayList<IntRange>().also { out -> steps(h, n).forEachIndexed { k, on -> if (on) { val a = out.lastOrNull(); if (a != null && a.last == k - 1) out[out.lastIndex] = a.first..k else out += k..k } } }
}

/** What an artist without an id has on each platform. */
private val NO_ID = setOf(0L, QQ_ID_BASE, KUGOU_ID_BASE, MUSICFREE_ID_BASE)

/** How far back the paper of the artists goes: twelve weeks or months, a year only itself. */
internal fun Period.back(): LocalDate = when (reach) { Reach.WEEK -> day(days - 1).minusDays(83); Reach.MONTH -> from.minusMonths(11); Reach.YEAR -> from }

/**
 * Those there before too, met in [period], and back after a time away; those heard most where the record is too young to tell.
 * [moments] and [all]: since [Period.back]; [now]: the songs of the period itself.
 */
internal fun artists(period: Period, today: LocalDate, moments: List<ListenedMoment>, all: List<ListenedSong>, now: List<ListenedSong>, c: Company?): Artists? {
    // by the name alone: the same artist has another id on every platform and on the phone
    val ms = HashMap<String, Long>(); val songs = HashMap<String, ArrayList<ListenedSong>>(); val name = HashMap<String, String>()
    for (s in now.sortedByDescending(ListenedSong::ms)) for (a in s.track.artists) artistKey(a.name).let { k -> ms.merge(k, s.ms, Long::plus); songs.getOrPut(k) { ArrayList() } += s; name.putIfAbsent(k, a.name) }
    if (ms.isEmpty()) return null
    val who = if (c == null) ms.entries.sortedByDescending { it.value }.take(5).map { it.key to Bond.MOST }
        else c.steady.take(4).map { artistKey(it) to Bond.STEADY } + c.new.take(2).map { artistKey(it) to Bond.NEW } + c.back.take(2).map { artistKey(it) to Bond.BACK }
    if (who.isEmpty()) return null
    // from the first day there is anything of, but not too short a time, up to today
    val end = minOf(period.day(period.days - 1), today); val first = moments.minOfOrNull { it.at / (24 * HOUR_MS) } ?: period.first
    val from = minOf(maxOf(period.back(), LocalDate.ofEpochDay(first)), maxOf(period.back(), end.minusDays(if (period.reach == Reach.WEEK) 27 else 89)))
    val days = (end.toEpochDay() - from.toEpochDay() + 1).toInt().coerceAtLeast(1)
    val names = who.map { it.first }.toSet(); val of = all.associate { s -> s.track.id to s.track.artists.map { artistKey(it.name) }.filter { it in names }.distinct() }
    val heard = HashMap<String, TreeMap<Int, Long>>()
    for (m in moments) for (n in of[m.trackId].orEmpty()) heard.getOrPut(n) { TreeMap() }.merge((m.at / (24 * HOUR_MS) - from.toEpochDay()).toInt(), m.ms, Long::plus)
    return Artists(from, days, who.map { (n, bond) ->
        val l = heard[n].orEmpty().filterKeys { it in 0 until days }; val some = l.filterValues { it >= 2 * 60_000 }.ifEmpty { l }
        val own = songs[n].orEmpty().map(ListenedSong::track)
        // the page of the platform they were heard on most that has one of theirs; none for songs that are only in a list, or where the platform did not say who it is
        val page = own.firstNotNullOfOrNull { t -> if (t.platform == Platform.IMPORTED) null else t.artists.firstOrNull { artistKey(it.name) == n }?.id?.takeIf { it !in NO_ID } } ?: 0
        Heard(page, name[n].orEmpty(), own.firstNotNullOfOrNull { it.album.coverUrl }, ms[n] ?: 0, bond, some.keys.sorted())
    })
}

/** The artists' part of the page. [u]: a pixel of C's and D's own size. */
@Composable
internal fun ArtistRoll(period: Period, today: LocalDate, songs: List<ListenedSong>, u: Float) {
    val b = LocalBackend.current
    val shown by remember(period, songs) {
        fun of(x: Period) = b.record.songs(x.first, x.last)
        val since = period.back().toEpochDay()
        val before = combine(of(period.move(-1)), of(period.move(-2)), b.record.songs(0, period.move(-2).first - 1)) { x, y, z -> company(songs, x, y, z) }
        combine(b.record.moments(since, period.last), b.record.songs(since, period.last), before) { x, y, c -> period to artists(period, today, x, y, songs, c) }.flowOn(Counting)
    }.collectAsStateWithLifecycle(null)
    val l = shown?.second ?: return
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).height(38.dp), verticalAlignment = Alignment.CenterVertically) { Txt(tx("歌手"), 13.sp, weight = FontWeight.SemiBold, color = LocalInk.current.palette.mu) }
    Refresh(shown!!.first to l, Modifier.fillMaxWidth(), contentKey = { (a, x) -> a to x.list.map { it.name to it.on } }) { (_, x) -> ArtistPaper(x, u) }
}

private val TALL = 54.dp; private val PAST = 50.dp

@Composable
private fun ArtistPaper(a: Artists, u: Float) {
    val ink = LocalInk.current; val p = ink.palette; val nav = LocalNav.current; val place = rememberPanelPlace(); val side = 6.dp
    val ghost = if (LocalSimGrid.current != null) .13f else .075f
    val after = if (ink.isA) 30.dp else if (ink.isC) 8.dp else 0.dp; val before = if (ink.isA) 10.dp else if (ink.isC) 8.dp else 0.dp
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Box(Modifier.fillMaxWidth().height(TALL * a.list.size + side * 2)) {
            Canvas(Modifier.padding(start = PAST).fillMaxSize().panelPlace(place)) {
                val o = if (ink.isA) Offset.Zero else place.snap(0f, 0f)
                translate(o.x, o.y) {
                    // where the hole of each is: under the name
                    fun y(i: Int) = side.toPx() + TALL.toPx() * (i + .72f)
                    if (ink.isA) paper(ink, a, before.toPx(), size.width - after.toPx(), ::y) else cells(ink, a, u, before.toPx(), size.width - after.toPx(), ghost, ::y)
                }
            }
            Column(Modifier.padding(vertical = side)) { a.list.forEach { h ->
                Row(Modifier.fillMaxWidth().height(TALL).then(if (h.id != 0L) Modifier.tap { nav.go(Route.Artist(h.id, h.name)) } else Modifier), verticalAlignment = Alignment.CenterVertically) {
                    Cover(h.cover, 40.dp)
                    Row(Modifier.fillMaxHeight().padding(start = PAST - 40.dp + before, end = after, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Txt(h.name, 14.sp, weight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Txt(when (h.bond) { Bond.MOST -> listenedText((h.ms / 60_000.0).roundToInt().coerceAtLeast(1)); Bond.STEADY -> tx("一直在听"); Bond.NEW -> tx("新认识"); Bond.BACK -> tx("又回来了") }, 11.sp, color = p.mu)
                    }
                }
            } }
        }
        Row(Modifier.fillMaxWidth().padding(start = PAST + before, end = after, top = 5.dp)) {
            Txt(dayText(a.from), 11.sp, color = p.mu, family = ink.headFont, modifier = Modifier.weight(1f)); Txt(dayText(a.from.plusDays(a.days - 1L)), 11.sp, color = p.mu, family = ink.headFont)
        }
    }
}

/** A: paper off a roll on the right, where it is punched; the past goes out to the left. */
private fun DrawScope.paper(ink: InkStyle, a: Artists, x0: Float, x1: Float, at: (Int) -> Float) {
    val p = ink.palette; val d = density; val line = .9f * d; val roll = 24 * d; val w = size.width; val h = size.height; val hw = 7f * d
    for (y in listOf(5 * d, h - 5 * d - line)) drawRect(p.fg, Offset(0f, y), Size(w - roll / 2, line))
    drawRect(p.fg, Offset(0f, 5 * d), Size(line, h - 10 * d))
    val n = min(a.days, ((x1 - x0 - hw) / (11 * d)).toInt() + 1); val step = (x1 - x0 - hw) / max(1, n - 1)
    a.list.forEachIndexed { i, l -> for (r in a.runs(l, n)) hole(p.fg, x0 + hw / 2 + r.first * step, at(i), r.last - r.first + 1, step, hw, lying = true) }
    for (i in 1 until a.list.size) { val y = (at(i - 1) + at(i)) / 2 - 12 * d; var x = 0f; while (x < w - roll) { drawRect(p.fg.copy(alpha = .34f), Offset(x + 4 * d, y), Size(3.2f * d, .7f * d)); x += 7 * d } }
    withTransform({ translate(w, 0f); rotate(90f, Offset.Zero) }) { spool(p, 0f, roll, 4 * d, h, 3 * d) }
}

/** C: steps in a frame. D: the segments of a meter lying down. As many as there is room for, up to now on the right, each a day or a few. */
private fun DrawScope.cells(ink: InkStyle, a: Artists, u: Float, x0: Float, x1: Float, ghost: Float, at: (Int) -> Float) {
    val p = ink.palette; fun q(v: Float) = floor(v / u + .01f) * u
    val free = ((x1 - x0) / u).toInt() + 1
    // the size that leaves the least over, so that they begin under the name
    val each = (5..8).minBy { free % it }; val cell = each * u; val n = min(a.days, max(1, free / each)); val tall = 5 * u; val left = q(x1) - n * cell + u; val w = q(size.width); val h = q(size.height)
    a.list.forEachIndexed { i, l ->
        val y = q(at(i) - tall / 2); val on = a.steps(l, n)
        for (k in 0 until n) { val x = left + k * cell
            if (ink.isC) { if (on[k]) drawRect(p.fg, Offset(x, y), Size(if (k + 1 < n && on[k + 1]) cell else cell - u, tall)) else drawRect(p.fg.copy(alpha = .3f), Offset(x + q(cell / 2), y + 2 * u), Size(u, u)) }
            else drawRect(if (on[k]) p.fg else p.fg.copy(alpha = ghost), Offset(x, y), Size(cell - u, tall))
        }
    }
    if (ink.isC) { for (y in listOf(0f, h - u)) drawRect(p.fg, Offset(0f, y), Size(w, u)); for (x in listOf(0f, w - u)) drawRect(p.fg, Offset(x, 0f), Size(u, h)) }
}
