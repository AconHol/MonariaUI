package ink.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.ui.theme.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filter

// ---------- 听歌时长: the tracks as each screen shows them. A: the paper of a player piano, wound from one roll onto another.
// C: the pattern of a step sequencer. D: level meters. The same holes and the same keys on all three. ----------

internal class Sheet(val period: Period, val holes: Punched) {
    /** Never so few rows that it looks like a strip. */
    val rows = max(if (period.reach == Reach.WEEK) 10 else 12, holes.rows)
    /** What fades as one: a track, or the day of a month. */
    fun key(track: Int, row: Int) = if (holes.block > 0) holes.part(track, row) else track
    /** Between the weeks of a month, and before and after it, there is nothing. */
    fun none(track: Int, row: Int) = holes.block > 0 && (row % holes.block == holes.block - 1 || holes.part(track, row) !in 0 until period.days)
}
/** A sheet and where on the endless paper it is. */
private class Placed(val sheet: Sheet, val at: Int)

private val Settle = CubicBezierEasing(.2f, .8f, .28f, 1f)
/** A: how wide the holes are, all the same: a track is [cell] wide and a row [pitch] high; [d] is a dp. */
internal fun punch(cell: Float, pitch: Float, reach: Reach, d: Float) = min(when (reach) { Reach.WEEK -> 8.4f; Reach.MONTH -> 7f; Reach.YEAR -> 6.4f } * d, min(cell * .62f, pitch * .64f))
/** A: a hole [w] wide from the middle of its first row at [x], [y] over [rows] rows, downwards or [lying]: a round one, or as long as the round ones it stands for, with the same ends. */
internal fun DrawScope.hole(c: Color, x: Float, y: Float, rows: Int, pitch: Float, w: Float, lying: Boolean = false) {
    val long = (rows - 1) * pitch + w
    drawRoundRect(c, Offset(x - w / 2, y - w / 2), if (lying) Size(long, w) else Size(w, long), CornerRadius(w / 2))
}
/** C: how dark each is. */
internal val GREY = floatArrayOf(.16f, .34f, .62f, 1f)

private val ROLL = 32.dp; private val FOOT = 26.dp; private val LEAD = 9.dp

/** The height of a row: as it looks best, and closer together where the screen is low, so that all of it can be seen at once. On C and D whole pixels ([pixel]). */
private fun pitch(ink: InkStyle, s: Sheet, room: Dp, pixel: Dp): Dp {
    val r = s.period.reach
    val (best, least) = when {
        ink.isA -> when (r) { Reach.WEEK -> 15f to 9f; Reach.MONTH -> 11f to 6.6f; Reach.YEAR -> 13.5f to 9f }
        ink.isC -> when (r) { Reach.WEEK -> 13.5f to 9f; Reach.MONTH -> 7.5f to 6f; Reach.YEAR -> 10.5f to 7.5f }
        else -> when (r) { Reach.WEEK -> 10.5f to 7.5f; Reach.MONTH -> 7.5f to 6f; Reach.YEAR -> 9f to 7.5f }
    }
    val rest = if (ink.isA) (ROLL + FOOT + LEAD * 2).value else 12f
    val high = min(best, max(least, (room.value - rest) / s.rows)).dp
    return if (ink.isA) high else pixel * floor(high / pixel + .01f)
}

/**
 * The tracks with what each is over (in D under) them: the day, its time and the cover of the song heard most. Another
 * week, month or year comes after the one before it on the same paper. A tap is [onPart]: the day of a week or month, the month of a year.
 */
@Composable
internal fun Tracks(heard: HeardDays?, holes: Punched?, period: Period, covers: Map<Long, String?>, chosen: Int, box: MusicBox, u: Float, room: Dp, low: Boolean, onPart: (Int) -> Unit) {
    val ink = LocalInk.current
    val strip = remember { mutableStateListOf<Placed>() }; val at = remember { Animatable(-1f) }; val level = remember { Animatable(0f) }
    LaunchedEffect(heard, holes) {
        val new = Sheet(heard?.period ?: return@LaunchedEffect, holes ?: return@LaunchedEffect)
        val last = strip.lastOrNull(); val same = last?.sheet?.period == new.period
        val to = if (last == null) 0 else if (same) last.at else last.at + if (new.period.reach.ordinal.compareTo(last.sheet.period.reach.ordinal).let { if (it != 0) it else new.period.first.compareTo(last.sheet.period.first) } < 0) -1 else 1
        if (ink.isD && last != null && !same && !ink.instant) level.animateTo(0f, tween((260 * level.value).toInt(), easing = FastOutLinearInEasing))
        strip.removeAll { it.at == to }; strip += Placed(new, to)
        if (ink.instant || ink.isD) at.snapTo(to.toFloat()) else at.animateTo(to.toFloat(), tween(if (last == null) 1200 else 900, easing = Settle))
        if (ink.instant) level.snapTo(1f) else if (ink.isD) level.animateTo(1f, tween((800 * (1 - level.value)).toInt(), easing = Settle)) else level.snapTo(1f)
        strip.removeAll { it.at != to }
    }
    val pixel = with(LocalDensity.current) { u.toDp() }
    val now = strip.lastOrNull()?.sheet; val n = holes?.days?.size ?: now?.holes?.days?.size ?: 7
    val usual = when (period.reach) { Reach.WEEK -> 14; Reach.MONTH -> 29; Reach.YEAR -> 31 }
    val each = pitch(ink, now ?: Sheet(period, Punched(1, usual, emptyList(), emptyList())), room, pixel); val inside = each * (now?.rows ?: usual)
    // a month has the cover of each week beside it
    val aside by animateDpAsState(if (period.reach == Reach.MONTH) 46.dp else 0.dp, if (ink.instant) snap() else tween(420), label = "covers")
    val high by animateDpAsState(inside + if (ink.isA) ROLL + FOOT + LEAD * 2 else 12.dp, if (ink.instant) snap() else tween(420), label = "tracks")
    val dim = List(31) { i -> animateFloatAsState(if (chosen >= 0 && chosen != i) 1f else 0f, if (ink.instant) snap() else tween(260), label = "track") }
    // the row being played; it goes back to the first when the music ends
    val head = remember { Animatable(0f) }
    LaunchedEffect(box.playing) { if (box.playing) snapshotFlow { box.head() }.filter { it >= 0 }.collect { head.snapTo(it) } else head.animateTo(0f, tween((90 * head.value).toInt().coerceIn(0, 900), easing = FastOutSlowInEasing)) }
    val bar by animateFloatAsState(if (box.playing) 1f else 0f, if (ink.instant) snap() else tween(300), label = "bar")
    val edge = if (ink.isA) 9.dp else 4.dp
    val picture = @Composable {
        val place = rememberPanelPlace(); val p = ink.palette
        val ghost = if (LocalSimGrid.current != null) .13f else .075f            // the panel has few levels: fainter ones would go
        Canvas(Modifier.padding(start = aside).fillMaxWidth().height(high).panelPlace(place)) {
            val o = if (ink.isA) Offset.Zero else place.snap(0f, 0f)
            val s = strip.lastOrNull()?.sheet
            translate(o.x, o.y) {
                val g = Ground(ink, u, edge.toPx(), size.width)
                fun shade(i: Int, c: Color, to: Float) = dim[i.coerceIn(0, 30)].value.let { if (it == 0f) c else lerp(c, if (ink.isD) c.copy(alpha = c.alpha * to) else lerp(p.bg, c, to), it) }
                when {
                    ink.isA -> roll(g, strip, at.value, { pitch(ink, it, room, pixel).toPx() }, head.value, bar) { shade(it, p.fg, .24f) }
                    ink.isC -> pattern(g, strip, at.value, { pitch(ink, it, room, pixel).toPx() }, head.value, box.playing) { i, c -> shade(i, c, .3f) }
                    s != null -> meters(g, s, pitch(ink, s, room, pixel).toPx(), (1 - bar) * level.value, if (bar > 0) floor(head.value) + 1 else 0f, ghost) { shade(it, p.fg, .3f) }
                }
            }
        }
    }
    val top = if (ink.isA) ROLL + LEAD else if (ink.isC) pixel * 3 else 0.dp
    val month = holes?.takeIf { it.block > 0 }; val tall = each * (month?.block ?: 1)
    val board = @Composable {
        Box(Modifier.fillMaxWidth()) {
            picture()
            if (aside > 0.dp) Box(Modifier.width(aside).height(high).clipToBounds()) {
                // as high as its own weeks, also while it goes
                Refresh(month?.let { Triple(period, it, tall) }, contentKey = { it?.let { (a, h) -> a to h.most } }) { m -> if (m != null) WeekCovers(m.first, m.second, covers, m.third, Modifier.padding(top = top)) }
            }
            if (month != null) Column(Modifier.padding(start = aside + edge, end = edge, top = top)) { for (w in 0..(month.rows / month.block)) Row(Modifier.fillMaxWidth().height(tall)) {
                for (t in 0 until 7) key(period, w, t) { Box(Modifier.weight(1f).fillMaxHeight().then(if (month.days[t].any { it.row / month.block == w }) Modifier.tap { onPart(month.part(t, w * month.block)) } else Modifier)) }
            } }
        }
    }
    Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Column(Modifier.fillMaxWidth()) {
            val heads = @Composable { Heads(heard, holes, period, covers, chosen, edge, low, Modifier.padding(start = aside)) }
            if (!ink.isD) { heads(); Spacer(Modifier.height(if (ink.isA) 4.dp else 6.dp)) }
            board()
            if (ink.isD) { Spacer(Modifier.height(4.dp)); heads() }
        }
        if (month == null) Row(Modifier.matchParentSize().padding(horizontal = edge)) {
            Beside(n)
            // others for another number of tracks: the press of one must not turn up on another
            for (i in 0 until n) key(n, i) { Box(Modifier.weight(1f).fillMaxHeight().then(if (holes?.days?.getOrNull(i)?.isNotEmpty() == true) Modifier.tap { onPart(holes.part(i, 0)) } else Modifier)) }
            Beside(n)
        }
    }
}

/** Fewer tracks than a week has are in the middle, no further apart than its are. */
@Composable
private fun RowScope.Beside(tracks: Int) { if (tracks < 7) Spacer(Modifier.weight((7 - tracks) / 2f)) }

/** Beside a month: for each of its weeks the cover of the song heard most, and its days. */
@Composable
private fun WeekCovers(period: Period, holes: Punched, covers: Map<Long, String?>, tall: Dp, modifier: Modifier) {
    val ink = LocalInk.current; val weeks = period.weeks(); val side = min(34f, tall.value - 18f).dp
    Column(modifier) { weeks.forEachIndexed { w, days -> Column(Modifier.height(tall)) {
        val song = holes.most.getOrNull(w)
        Box(Modifier.size(side)) { song?.let { Cover(covers[it], side) } }
        Txt(if (days.first == days.last) "${days.first + 1}" else "${days.first + 1}–${days.last + 1}", 10.sp, color = if (song == null) ink.palette.fa else ink.palette.mu, family = ink.headFont)
    } } }
}

/** Over the tracks: each day of a week, the days a month's weeks are made of, a year's months. */
@Composable
private fun Heads(heard: HeardDays?, holes: Punched?, period: Period, covers: Map<Long, String?>, chosen: Int, edge: Dp, low: Boolean, modifier: Modifier) {
    val ink = LocalInk.current; val p = ink.palette
    class Head(val label: String, val minutes: Int?, val song: Long?, val none: Boolean)
    val heads = remember(heard, holes, period, Lang.en) {
        when (period.reach) {
            Reach.WEEK -> List(7) { holes?.most?.get(it).let { s -> Head(weekdayText(period.day(it)), heard?.total?.get(it) ?: 0, s, s == null) } }
            Reach.MONTH -> List(7) { Head(weekdayText(MONDAY.plusDays(it.toLong())), null, null, false) }
            Reach.YEAR -> List(holes?.days?.size ?: 12) { m -> holes?.most?.get(m).let { s -> Head("${m + 1 + (holes?.from ?: 0)}", null, s, s == null) } }
        }
    }
    // the tracks move over covers that are still going when there is less room for them: those go behind, not over it
    Refresh(period to heads, modifier.fillMaxWidth().drawWithContent { clipRect(-size.width, -size.height, size.width * 2, size.height) { this@drawWithContent.drawContent() } }, contentKey = { (a, l) -> (if (a.reach == Reach.MONTH) a.reach else a) to l.map { listOf(it.label, it.minutes, it.song) } }) { (shown, l) ->
        Row(Modifier.fillMaxWidth().padding(horizontal = edge)) {
            Beside(l.size)
            l.forEachIndexed { i, h -> Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                val on = chosen >= 0 && when (shown.reach) { Reach.WEEK -> chosen == i; Reach.MONTH -> (chosen - (holes?.from ?: 0)) % 7 == i; Reach.YEAR -> false }
                Txt(h.label, if (shown.reach == Reach.YEAR) 11.sp else 12.sp, weight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (h.none) p.fa else p.fg, family = ink.headFont)
                h.minutes?.let { m -> Txt(if (m == 0) "–" else "%d:%02d".format(m / 60, m % 60), 11.sp, color = if (h.none) p.fa else if (on) p.fg else p.mu, family = ink.headFont) }
                if (shown.reach != Reach.MONTH) {
                    Spacer(Modifier.height(if (low) 2.dp else 5.dp))
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val side = min(maxWidth.value - if (shown.reach == Reach.YEAR) 3f else 6f, if (low) 30f else 56f).dp
                        Box(Modifier.size(side)) { h.song?.let { Cover(covers[it], side) } }
                    }
                }
            } }
            Beside(l.size)
        }
    }
}

private val MONDAY = java.time.LocalDate.of(2024, 1, 1)

/** Where things go. On C and D everything is whole pixels of the panel ([u]). */
private class Ground(val ink: InkStyle, val u: Float, val edge: Float, width: Float) {
    val a = ink.isA; val wide = q(width)
    fun q(v: Float) = if (a) v else floor(v / u + .01f) * u
    /** The width of a track, of few no more than of seven; many narrow ones on C and D are all the same number of pixels, or the gaps between them would differ. */
    fun cell(n: Int) = ((wide - 2 * edge) / max(n, 7)).let { if (a || n < 20) it else q(it) }
    /** The left side of something [w] wide in the middle of track [i]. */
    fun x(i: Int, n: Int, w: Float) = q((wide - cell(n) * n) / 2 + cell(n) * (i + .5f) - w / 2 + if (a) 0f else u / 2)
    /** An odd number of pixels: it has a middle one. */
    fun odd(v: Float) = if (a) v else (max(0f, round((v / u - 1) / 2)) * 2 + 1) * u
}

// ---------- A: the paper ----------

private fun DrawScope.roll(g: Ground, strip: List<Placed>, at: Float, pitchOf: (Sheet) -> Float, head: Float, bar: Float, shade: (Int) -> Color) {
    val p = g.ink.palette; val d = density; val w = g.wide
    val top = ROLL.toPx(); val foot = size.height - FOOT.toPx(); val over = 4 * d; val lead = LEAD.toPx(); val travel = foot - top
    val left = 7 * d; val line = .9f * d
    for (x in listOf(left, w - left - line)) drawRect(p.fg, Offset(x, top - over), Size(line, travel + 2 * over))
    var moved = 0f; var first = 0f
    clipRect(top = top - over, bottom = foot + over) {
        for (q in strip) {
            val s = q.sheet; val n = s.holes.days.size; val pitch = pitchOf(s); val y0 = top + lead + (q.at - at) * travel - head * pitch
            if (q === strip.last()) { moved = head * pitch; first = top + lead + pitch / 2 }
            if (abs(q.at - at) >= 1f) continue
            val hw = punch(g.cell(n), pitch, s.period.reach, d)
            // between the tracks, printed on the paper: they move with it
            val gap = 7 * d; val dash = 3.2f * d; val y1 = y0 - lead - over; val far = travel + 2 * over + head * pitch
            for (i in 1 until n) { val x = (g.x(i - 1, n, 0f) + g.x(i, n, 0f)) / 2; var y = y1; while (y < y1 + far) { drawRect(p.fg.copy(alpha = .34f), Offset(x, y), Size(.7f * d, dash)); y += gap } }
            for (i in 0 until n) for (h in s.holes.joined[i]) hole(if (q === strip.last()) shade(s.key(i, h.row)) else p.fg, g.x(i, n, 0f), y0 + (h.row + .5f) * pitch, h.rows, pitch, hw)
        }
    }
    val wound = at * travel + moved
    if (bar > 0f && strip.isNotEmpty()) clipRect(top = top - over) {
        // the bar the paper runs over: a small opening for each track, wide where a hole is over it
        val s = strip.last().sheet; val n = s.holes.days.size; val open = punch(g.cell(n), pitchOf(s), s.period.reach, d) + d; val tall = 12 * d; val y = first - tall / 2 - (1 - bar) * (first - top + tall)
        drawRoundRect(p.fg, Offset(0f, y), Size(w, tall), CornerRadius(2 * d))
        for (i in 0 until n) { val on = s.holes.days[i].any { head + .5f >= it.row && head + .5f < it.row + it.rows }; drawCircle(p.bg, (if (on) open else open * .4f) / 2, Offset(g.x(i, n, 0f), y + tall / 2)) }
    }
    spool(p, 0f, top, over, w, wound); spool(p, foot, size.height - foot, over, w, wound)
}

/** A roll of paper from the front: wound up between two round plates, its lines closer together where it turns away. [wound]: how much went onto it. */
internal fun DrawScope.spool(p: Palette, y: Float, h: Float, over: Float, w: Float, wound: Float) {
    val d = density; val f = 5 * d; val y0 = y + over; val h0 = h - 2 * over; val n = 9; val step = PI.toFloat() * h0 / 2 / n
    drawRect(p.bg, Offset(f, y0), Size(w - 2 * f, h0))
    for (k in 0 until n) { val t = (k + 1 - (wound / step + .3f).mod(1f)) / n * PI.toFloat(); drawRect(lerp(p.bg, p.fg, .2f + .5f * abs(cos(t))), Offset(f, y0 + h0 / 2 - cos(t) * h0 / 2), Size(w - 2 * f, .7f * d)) }
    for (yy in listOf(y0, y0 + h0 - 1.2f * d)) drawRect(p.fg, Offset(f, yy), Size(w - 2 * f, 1.2f * d))
    for (x in listOf(0f, w - f)) drawRoundRect(p.fg, Offset(x, y), Size(f, h), CornerRadius(1.8f * d))
}

// ---------- C: the pattern ----------

private fun DrawScope.pattern(g: Ground, strip: List<Placed>, at: Float, pitchOf: (Sheet) -> Float, head: Float, playing: Boolean, shade: (Int, Color) -> Color) {
    val p = g.ink.palette; val u = g.u; val w = g.wide; val high = g.q(size.height); val inset = 3 * u
    for (q in strip) {
        val s = q.sheet; val n = s.holes.days.size; val pitch = g.q(pitchOf(s)); if (abs(q.at - at) >= 1f) continue
        // a row at a time, as a screen of text moves
        val y0 = inset + round((q.at - at) * (high - 2 * inset) / pitch) * pitch
        val block = g.odd(min(g.cell(n) - (if (n > 20) 1 else 3) * u, 44 * density)); val tall = pitch - u
        clipRect(top = inset, bottom = high - inset) {
            for (i in 0 until n) {
                val x = g.x(i, n, block); val filled = BooleanArray(s.rows)
                for (h in s.holes.days[i]) for (r in h.row until min(s.rows, h.row + h.rows)) filled[r] = true
                for (r in 0 until s.rows) if (!filled[r] && !s.none(i, r)) drawRect(p.fg.copy(alpha = .3f), Offset(g.x(i, n, u), y0 + r * pitch + g.q(tall / 2)), Size(u, u))
                for (h in s.holes.days[i]) drawRect(shade(s.key(i, h.row), p.fg.copy(alpha = GREY[s.holes.size(i, h) - 1])), Offset(x, y0 + h.row * pitch), Size(block, h.rows * pitch - u))
            }
            if (playing && q === strip.last()) {
                // the step being played: the whole row the other way round
                val r = floor(head); val y = y0 + r * pitch - u
                drawRect(p.fg, Offset(inset, y), Size(w - 2 * inset, pitch + u))
                for (i in 0 until n) { val on = s.holes.days[i].any { r >= it.row && r < it.row + it.rows }; val b = if (on) block else u; drawRect(p.bg, Offset(g.x(i, n, b), if (on) y + 2 * u else y + u + g.q(tall / 2)), Size(b, if (on) pitch - 3 * u else u)) }
            }
        }
    }
    for (y in listOf(0f, high - u)) drawRect(p.fg, Offset(0f, y), Size(w, u))
    for (x in listOf(0f, w - u)) drawRect(p.fg, Offset(x, 0f), Size(u, high))
}

// ---------- D: the meters ----------

private fun DrawScope.meters(g: Ground, s: Sheet, pitch0: Float, rise: Float, played: Float, ghost: Float, shade: (Int) -> Color) {
    val p = g.ink.palette; val u = g.u; val n = s.holes.days.size; val pitch = g.q(pitch0); val tall = pitch - (if (pitch >= 6 * u) 2 else 1) * u
    val high = g.q(size.height); val foot = high - 3 * u
    val block = g.odd(if (n > 20) g.cell(n) - u else min(g.cell(n) * .8f, 46 * density))
    for (i in 0 until n) {
        val x = g.x(i, n, block); val lit = IntArray(s.rows); for (h in s.holes.days[i]) for (r in h.row until min(s.rows, h.row + h.rows)) lit[r] = s.holes.size(i, h)
        val k = s.holes.block
        for (r in 0 until s.rows) {
            if (s.none(i, r)) continue
            // from the foot upwards; of a month each week from its own
            val y = (if (k > 0) foot - (s.rows - s.holes.stand(r)) * pitch else foot - (r + 1) * pitch) + (pitch - tall); drawRect(p.fg.copy(alpha = ghost), Offset(x, y), Size(block, tall))
            // all as wide: how thick a segment is says what the size of a hole does
            if (lit[r] > 0 && (r < played || if (k > 0) r % k < rise * k else r < rise * s.rows)) { val t = max(u, g.q(tall * lit[r] / 4f)); drawRect(shade(s.key(i, r)), Offset(x, y + tall - t), Size(block, t)) }
        }
    }
    drawRect(p.fg, Offset(0f, high - u), Size(g.wide, u))
}
