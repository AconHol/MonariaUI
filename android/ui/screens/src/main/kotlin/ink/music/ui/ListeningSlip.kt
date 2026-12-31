package ink.music.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.core.model.HOUR_MS
import ink.music.core.model.ListenedMoment
import ink.music.core.model.ListenedSong
import ink.music.ui.theme.*
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- 听歌小票: the listening of a week, a month or a year as a till receipt ----------

/** Over a track, or beside a week of a month: what it is, and its time. */
internal class SlipHead(val label: String, val time: String?)

/** [hours]: how long in each hour of the day. */
internal class Slip(val period: Period, val songs: List<ListenedSong>, val days: Int, val longest: Int, val total: Int, val heads: List<SlipHead>, val holes: Punched, val weeks: List<SlipHead> = emptyList(), val hours: LongArray = LongArray(24)) {
    companion object {
        fun of(period: Period, moments: List<ListenedMoment>, songs: List<ListenedSong>): Slip {
            val ones = songs.united(); val m = HeardDays(period, moments.under(ones)); fun time(v: Int) = if (v == 0) "–" else "%d:%02d".format(v / 60, v % 60)
            val holes = m.punched()
            val heads = when (period.reach) {
                Reach.WEEK -> List(7) { SlipHead(weekdayText(period.day(it)), time(m.total[it])) }
                Reach.MONTH -> List(7) { SlipHead(weekdayText(period.day((7 + it + holes.from) % 7)).removePrefix("周"), null) }
                Reach.YEAR -> holes.days.indices.map { SlipHead("${it + 1 + holes.from}", null) }
            }
            val weeks = if (period.reach == Reach.MONTH) period.weeks().map { SlipHead("${it.first + 1}–${it.last + 1}", time(m.total.slice(it).sum())) } else emptyList()
            val hours = LongArray(24); for (x in moments) if (x.at / (24 * HOUR_MS) in period.first..period.last) hours[(x.at / HOUR_MS % 24).toInt()] += x.ms
            return Slip(period, ones.take(5).map(OneSong::song), m.total.count { it > 0 }, m.total.max(), m.sum, heads, holes, weeks, hours)
        }
    }
}

private class Printout(val bitmap: Bitmap, val lines: IntArray)

/** The receipt comes out of its slot line by line, each felt in the hand; then it can be kept or passed on as a picture. */
@Composable
internal fun SlipSheet(period: Period, onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val ctx = LocalContext.current
    val printout by produceState<Printout?>(null, period, ink.theme, p, Lang.en) {
        val slip = Slip.of(period, b.record.moments(period.first, period.last).first(), b.record.songs(period.first, period.last).first())
        value = withContext(Dispatchers.Default) { slipPicture(ctx, ink, slip).let { Printout(it, printed(it, LINES)) } }
    }
    val picture = printout?.bitmap; val feel = remember { PrinterFeel(ctx) }
    val out = remember(period) { Animatable(if (ink.instant) 1f else 0f) }
    LaunchedEffect(printout != null) {
        val lines = printout?.lines ?: return@LaunchedEffect
        if (out.value < 1f) {
            kotlinx.coroutines.delay(320); var fed = -1
            out.animateTo(1f, tween(2200, easing = LinearEasing)) { val line = (value * LINES).toInt(); if (line != fed && line < LINES) { fed = line; feel.line(lines[line]) } }
            kotlinx.coroutines.delay(110)
        }
        feel.tear()
    }
    Column(Modifier.fillMaxWidth().background(p.bg).still().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false), contentAlignment = Alignment.TopCenter) {
            // as wide as with five songs, whatever the count
            val usual = slipHeight(period.reach, 5, when (period.reach) { Reach.WEEK -> 18; Reach.MONTH -> 29; Reach.YEAR -> 31 })
            val w = minOf(maxHeight * (SLIP_W / usual.toFloat()), 312.dp, maxWidth - 24.dp); val h = w * ((picture?.height ?: usual) / SLIP_W.toFloat())
            Box(Modifier.padding(top = 3.dp).size(w, h).clipToBounds()) {
                picture?.let { pic -> Image(pic.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer {
                    // fed line by line, each line with a short stop after it, as the printer's roller does
                    val at = out.value * LINES; val line = floor(at); val k = ((at - line) / .55f).coerceAtMost(1f)
                    translationY = -size.height * (1f - ((line + k * k * (3 - 2 * k)) / LINES).coerceAtMost(1f))
                }, contentScale = ContentScale.FillBounds) }
            }
            // the slot
            Box(Modifier.width(w + 20.dp).height(5.dp).background(p.fg))
        }
        PictureKeys(picture, "Monaria_receipt", "receipt_${period.from}.png", tx("听歌小票"), onClose)
    }
}

/** Keeps [picture] in the album as [kept], or passes it on. */
@Composable
internal fun PictureKeys(picture: Bitmap?, kept: String, file: String, title: String, onClose: () -> Unit) {
    val p = LocalInk.current.palette; val ctx = LocalContext.current; val scope = rememberCoroutineScope(); var busy by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        @Composable fun key(label: String, primary: Boolean, act: suspend (Bitmap) -> Unit) {
            val on = picture != null && !busy
            Box(Modifier.weight(1f).height(42.dp).then(if (primary) Modifier.background(p.fg) else Modifier.border(1.dp, p.fg))
                .tap { picture?.takeIf { on }?.let { c -> busy = true; scope.launch { try { act(c) } finally { busy = false } } } }, contentAlignment = Alignment.Center) {
                Txt(label, 14.sp, weight = FontWeight.SemiBold, color = if (primary) p.bg else p.fg)
            }
        }
        key(tx("保存图片"), false) { c -> savePng(ctx, kept) { c.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        key(tx("分享图片"), true) { c -> if (sharePng(ctx, file, title) { c.compress(Bitmap.CompressFormat.PNG, 100, it) }) onClose() }
    }
}

private const val LINES = 28
internal const val SLIP_W = 960
private fun rowHigh(r: Reach) = when (r) { Reach.WEEK -> 28; Reach.MONTH -> 20; Reach.YEAR -> 24 }
private fun slipHeight(r: Reach, songs: Int, rows: Int) = 806 + songs * 126 + rows * rowHigh(r) - if (r == Reach.WEEK) 0 else 40

/** Nothing for a song that was only begun, as on the page. */
internal fun ListenedSong.times() = if (plays > 0) "×$plays" else ""

/** The receipt itself: the paper's alone, C and D have a report ([reportPicture]). */
internal fun slipPicture(ctx: Context, ink: InkStyle, s: Slip): Bitmap {
    val p = ink.palette; val high = slipHeight(s.period.reach, s.songs.size, s.holes.rows); val bmp = Bitmap.createBitmap(SLIP_W, high, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
    c.drawColor(p.bg.toArgb())
    val fg = p.fg.toArgb(); val mu = p.mu.toArgb(); val l = 76f; val r = SLIP_W - 76f
    fun type(size: Float, weight: Int, colour: Int = fg) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = colour; typeface = cardSerif(ctx, weight); textSize = size }
    fun text(t: String, x: Float, y: Float, paint: TextPaint, side: Int = -1, room: Float = r - l) {
        val shown = TextUtils.ellipsize(t, paint, room, TextUtils.TruncateAt.END).toString(); val w = paint.measureText(shown)
        c.drawText(shown, if (side < 0) x else if (side == 0) x - w / 2 else x - w, y, paint)
    }
    val line = Paint().apply { color = fg }
    fun dashes(y: Float) { var x = l; while (x < r - 1) { c.drawRect(x, y, x + 14f, y + 2.5f, line); x += 24f } }
    fun pair(a: String, b: String, y: Float, pa: TextPaint, pb: TextPaint = pa) { val w = pb.measureText(b); text(b, r, y, pb, 1); text(a, l, y, pa, -1, r - l - w - 30) }

    text("Monaria", SLIP_W / 2f, 128f, type(66f, 700), 0)
    val of = type(34f, 400); fun title(year: Boolean) = periodText(s.period, year) + (if (Lang.en) " · " else " ") + tx("听歌小票")
    text(title(true).takeIf { of.measureText(it) <= r - l } ?: title(false), SLIP_W / 2f, 196f, of, 0)
    dashes(236f)
    val name = type(40f, 600); val time = type(34f, 400); val small = type(31f, 400, mu)
    var y = 306f
    for (h in s.songs) {
        pair(h.track.name, listenedText((h.ms / 60_000.0).roundToInt().coerceAtLeast(1)), y, name, time)
        pair(h.track.artistText, h.times(), y + 54, small)
        y += 126
    }
    y -= 32
    dashes(y); y += 66
    pair(tx("听歌天数"), txf("%d 天", s.days), y, time); y += 62
    pair(tx("最长的一天"), listenedText(s.longest), y, time); y += 78
    pair(tx("合计"), listenedText(s.total), y, type(48f, 700)); y += 40
    dashes(y); y += 40
    // the tracks, as on the page
    val some = type(31f, 500); val none = type(31f, 400, mu); val n = s.holes.days.size; val left = l + if (s.weeks.isEmpty()) 0f else 132f; val cell = (r - left) / maxOf(n, 7); val pitch = rowHigh(s.period.reach)
    fun mid(i: Int) = left + (r - left - cell * n) / 2 + cell * (i + .5f)
    s.heads.forEachIndexed { i, h -> val x = mid(i); text(h.label, x, y + 24, if (h.time == "–") none else some, 0); h.time?.let { text(it, x, y + 64, none, 0) } }
    val top = y + if (s.period.reach != Reach.WEEK) 52 else 92
    s.weeks.forEachIndexed { w, h -> val t = top + w * s.holes.block * pitch; text(h.label, l, t + 26, if (h.time == "–") none else some); h.time?.let { text(it, l, t + 66, none) } }
    val full = Paint(Paint.ANTI_ALIAS_FLAG)
    // between the tracks, as on the paper
    full.color = p.fg.copy(alpha = .4f).toArgb()
    for (i in 1 until n) { val x = mid(i) - cell / 2; var a = top; while (a < top + s.holes.rows * pitch) { c.drawRect(x - 1, a, x + 1, a + 9, full); a += 20 } }
    full.color = fg; val w = punch(cell, pitch.toFloat(), s.period.reach, 3f)
    for (i in 0 until n) for (h in s.holes.joined[i]) { val x = mid(i); val y0 = top + h.row * pitch + (pitch - w) / 2; c.drawRoundRect(x - w / 2, y0, x + w / 2, y0 + (h.rows - 1) * pitch + w, w / 2, w / 2, full) }
    // the edges of the paper, torn off at the foot
    val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; style = Paint.Style.STROKE; strokeWidth = 2.5f }
    val e = 34f; val bottom = high - 52f
    c.drawPath(Path().apply {
        moveTo(e, 0f); lineTo(e, bottom); var z = e; val teeth = 22; val step = (SLIP_W - 2 * e) / teeth
        for (i in 0 until teeth) { lineTo(z + step / 2, bottom + 26); z += step; lineTo(z, bottom) }
        lineTo(SLIP_W - e, 0f)
    }, edge)
    return bmp
}
