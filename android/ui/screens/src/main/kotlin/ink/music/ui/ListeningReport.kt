package ink.music.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ink.music.core.model.ListenedSong
import ink.music.ui.theme.*
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// ---------- 听歌报告: C and D have no paper to print on. Their player shows the week, the month or the year on its own screen ----------

/** The report comes up the way the panel does: C from the top, some lines at a time, D all of it, darker and darker. */
@Composable
internal fun ReportSheet(period: Period, onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val ctx = LocalContext.current
    val picture by produceState<Bitmap?>(null, period, ink.theme, p, ink.lcdColor, Lang.en) {
        val slip = Slip.of(period, b.record.moments(period.first, period.last).first(), b.record.songs(period.first, period.last).first())
        val cover = withTimeoutOrNull(3_000) { loadCardCover(ctx, slip.songs.firstOrNull()?.track?.album?.coverUrl) }
        value = withContext(Counting) { reportPicture(ctx, ink, slip, cover) }
    }
    val on = remember(period) { Animatable(if (ink.instant) 1f else 0f) }
    LaunchedEffect(picture != null) { if (picture != null) on.animateTo(1f, tween(if (ink.isC) 560 else 420, delayMillis = 160, easing = LinearEasing)) }
    Column(Modifier.fillMaxWidth().background(p.bg).still().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false), contentAlignment = Alignment.TopCenter) {
            val shape = picture?.let { it.height / it.width.toFloat() } ?: 1.9f; val w = minOf(maxHeight / shape, maxWidth, 420.dp)
            Box(Modifier.size(w, w * shape).border(1.dp, p.fg.copy(alpha = .5f))) {
                picture?.let { pic -> Image(pic.asImageBitmap(), null, Modifier.fillMaxSize().then(
                    if (ink.isC) Modifier.drawWithContent { clipRect(bottom = size.height * floor(on.value * 16) / 16) { this@drawWithContent.drawContent() } }
                    else Modifier.graphicsLayer { alpha = ceil(on.value * 5) / 5 }), contentScale = ContentScale.FillBounds, filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium) }
            }
        }
        PictureKeys(picture, "Monaria_report", "report_${period.from}.png", tx("听歌报告"), onClose)
    }
}

internal const val REPORT_W = 1080
/** A pixel of the panel. All type is of one size, or double. */
private const val U = 4f

/** What the player of C or D shows of [s]; [cover]: of the song heard most. */
internal fun reportPicture(ctx: Context, ink: InkStyle, s: Slip, cover: Bitmap?): Bitmap {
    // once over nothing, to know how high it is
    val high = Report(ctx, ink, s, cover, Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)), 0f).draw()
    return Bitmap.createBitmap(REPORT_W, high.toInt(), Bitmap.Config.ARGB_8888).also { Report(ctx, ink, s, cover, Canvas(it), high).draw() }
}

private class Report(ctx: Context, private val ink: InkStyle, private val s: Slip, private val cover: Bitmap?, private val c: Canvas, private val high: Float) {
    private val p = ink.palette; private val face = cardPixels(ctx)
    private val fg = Paint().apply { color = p.fg.toArgb() }; private val bg = Paint().apply { color = p.bg.toArgb() }
    private fun shade(k: Float) = Paint().apply { color = p.fg.copy(alpha = k).toArgb() }
    private val ghost = shade(if (ink.isC) .1f else .075f); private val faint = shade(.3f)
    private fun type(colour: Int = p.fg.toArgb(), big: Boolean = false) = TextPaint().apply { typeface = face; isAntiAlias = false; isFilterBitmap = false; textSize = if (big) 96f else 48f; color = colour }
    private val plain = type(); private val soft = type(p.mu.toArgb()); private val big = type(big = true); private val back = type(p.bg.toArgb())
    private val l = if (ink.isC) 72f else 56f; private val r = REPORT_W - l; private val pad = 28f
    private val top = s.songs.firstOrNull()

    private fun at(v: Float) = (v / U).roundToInt() * U
    private fun cut(t: String, paint: TextPaint, room: Float) = TextUtils.ellipsize(t.replace('\n', ' '), paint, max(0f, room), TextUtils.TruncateAt.END).toString()
    /** [side]: from [x] (-1), about it (0), or up to it (1). */
    private fun text(t: String, x: Float, y: Float, paint: TextPaint = plain, side: Int = -1, room: Float = r - l) {
        val shown = cut(t, paint, room); val w = paint.measureText(shown); c.drawText(shown, at(if (side < 0) x else if (side == 0) x - w / 2 else x - w), at(y), paint)
    }
    private fun pair(a: String, b: String, x0: Float, x1: Float, y: Float, pa: TextPaint = plain, pb: TextPaint = pa) { text(b, x1, y, pb, 1); text(a, x0, y, pa, -1, x1 - x0 - pb.measureText(b) - 32) }
    private fun frame(x0: Float, y0: Float, x1: Float, y1: Float, paint: Paint = fg) {
        c.drawRect(x0, y0, x1, y0 + U, paint); c.drawRect(x0, y1 - U, x1, y1, paint); c.drawRect(x0, y0, x0 + U, y1, paint); c.drawRect(x1 - U, y0, x1, y1, paint)
    }
    private fun picture(x: Float, y: Float, side: Float) {
        frame(x, y, x + side, y + side, if (ink.isC) fg else faint); val n = ((side - 4 * U) / U).toInt()
        if (cover != null) c.drawBitmap(ditherCover(cover, n, p, ink.lcdColor), null, RectF(x + 2 * U, y + 2 * U, x + side - 2 * U, y + side - 2 * U), Paint())
        else { c.drawRect(x + 2 * U, y + 2 * U, x + side - 2 * U, y + side - 2 * U, ghost); text("♪", x + side / 2, y + side / 2 + 32, big, 0) }
    }
    private fun lasted(h: ListenedSong) = listenedText((h.ms / 60_000.0).roundToInt().coerceAtLeast(1))

    fun draw(): Float {
        val end = if (ink.isC) lcd() else segments()
        // the gaps between the panel's pixels
        val seam = Paint().apply { color = p.bg.copy(alpha = if (ink.isD) .4f else .28f).toArgb() }
        val x0 = if (ink.isC) 40f else 0f; val y1 = if (ink.isC) high - 92 else high
        var g = x0 + U - 1; while (g < REPORT_W - x0) { c.drawRect(g, x0, g + 1, y1, seam); g += U }
        g = x0 + U - 1; while (g < y1) { c.drawRect(x0, g, REPORT_W - x0, g + 1, seam); g += U }
        return end
    }

    // ---------- C: windows on a screen, set in the case of the player ----------

    private fun lcd(): Float {
        c.drawColor(mixArgb(p.bg, p.fg, .14f))
        val sl = 40f; val sr = REPORT_W - 40f; val sb = high - 92
        val lit = Paint().apply { color = mixArgb(p.bg, Color.White, .45f) }
        c.drawRect(sl - 6, sl - 6, sr + 6, sb + 6, Paint().apply { color = mixArgb(p.bg, p.fg, .45f) }); c.drawRect(sr, sl - 6, sr + 6, sb + 6, lit); c.drawRect(sl - 6, sb, sr + 6, sb + 6, lit)
        c.drawRect(sl, sl, sr, sb, bg)
        // the bar over the windows, ruled between its two ends
        var y = 68f; frame(l, y, r, y + 80)
        val name = tx("听歌报告"); val from = l + 24 + plain.measureText(name) + 24; val room = r - from - 24
        val days = periodText(s.period, true).takeIf { plain.measureText(it) <= room } ?: periodText(s.period)
        text(name, l + 24, y + 56); text(days, r - 24, y + 56, side = 1, room = room)
        val to = r - 24 - plain.measureText(cut(days, plain, room)) - 24
        if (to - from > 40) for (k in 0 until 4) c.drawRect(at(from), y + 24 + k * 12, at(to), y + 28 + k * 12, fg)
        y += 100
        top?.let { h -> y = window(y, tx("听得最多")) { t ->
            picture(l + pad, t, 272f); val x = l + pad + 272 + 28; val w = r - pad - x
            val name = h.track.name; val at = if (big.measureText(name) <= w) { text(name, x, t + 84, big); 148f } else {
                val lines = cardTextLayout(name, plain, w.toInt(), maxLines = 99); val first = lines.getLineEnd(0)
                text(name.take(first).trim(), x, t + 44, room = w); if (first < name.length) text(name.drop(first).trim(), x, t + 96, room = w)
                if (first < name.length) 152f else 100f
            }
            text(h.track.artistText, x, t + at, soft, room = w)
            text(lasted(h), x, t + 208, room = w); if (h.plays > 0) text(txf("%d 次", h.plays), x, t + 264, room = w)
            t + 272
        } }
        y = window(y, tx("听歌时长")) { t ->
            text(listenedText(s.total), l + pad, t + 84, big, room = r - l - 2 * pad)
            pair(tx("听歌天数"), "${s.days} / ${s.period.days}", l + pad, r - pad, t + 160)
            frame(l + pad, t + 184, r - pad, t + 224); cells(l + pad + 8, r - pad - 8, t + 192, 24f)
            pair(tx("最长的一天"), listenedText(s.longest), l + pad, r - pad, t + 280)
            t + 288
        }
        if (s.songs.size > 1) y = window(y, tx("歌曲")) { t -> songs(t) }
        y = window(y, tx("时段")) { t -> hours(l + pad, r - pad, t, 8); t + 184 }
        y = window(y, tx("每天")) { t -> tracks(t) }
        text("MONARIA  LCD", 40f, y + 88, type(mixArgb(p.bg, p.fg, .55f)))
        return y + 120
    }

    /** A window with its name set into the edge; [body] draws from where it is told to, and says where it ended. */
    private fun window(y: Float, tag: String, body: (Float) -> Float): Float {
        val end = at(body(y + 84) + 28); frame(l, y, r, end)
        c.drawRect(l + 20, y, at(l + 20 + plain.measureText(tag) + 24), y + 60, fg); text(tag, l + 32, y + 48, back)
        return end + 20
    }

    // ---------- D: a panel of segments, the unlit ones faintly there ----------

    private fun segments(): Float {
        c.drawColor(p.bg.toArgb())
        var y = 44f
        for (k in 0 until 6) c.drawRect(l + k * U, y + 4 + k * U, l + (k + 1) * U, y + 48 - k * U, fg)
        var x = l + 48; val dim = type(p.fg.copy(alpha = .13f).toArgb())
        listOf("WEEK", "MONTH", "YEAR").forEachIndexed { i, t -> text(t, x, y + 44, if (i == s.period.reach.ordinal) plain else dim); x += plain.measureText(t) + 28 }
        text("MONARIA", r, y + 44, soft, 1)
        y += 76
        // what was heard most, where the player has what is playing
        picture(l, y, 248f); frame(l + 264, y, r, y + 248, faint)
        val x1 = l + 264 + pad; val w = r - pad - x1; val days = periodText(s.period, true).takeIf { plain.measureText(it) <= w } ?: periodText(s.period)
        text(days, x1, y + 60, soft, room = w)
        top?.let { h -> text("01 " + h.track.name, x1, y + 116, room = w); text(h.track.artistText, x1, y + 168, soft, room = w); pair(lasted(h), h.times(), x1, r - pad, y + 224) }
        y += 264
        clock(y); y += 340
        frame(l, y, r, y + 152, faint); pair(tx("听歌天数"), txf("%d 天", s.days), l + pad, r - pad, y + 64); pair(tx("最长的一天"), listenedText(s.longest), l + pad, r - pad, y + 124)
        y += 168
        if (s.songs.size > 1) { val end = songs(y + 28) + 24; frame(l, y, r, end, faint); y = end + 16 }
        val end = at(tracks(y + 28) + 24); frame(l, y, r, end, faint)
        return end + 48
    }

    /** The whole time in digits, the hours of the day where the spectrum is, and the days under both. */
    private fun clock(y: Float) {
        frame(l, y, r, y + 324, faint)
        val hours = s.total / 60; val n = max(3, hours.toString().length); val wide = if (n > 3) 64f else 76f; val step = wide + if (n > 3) 12 else 16
        val on = Paint(fg).apply { isAntiAlias = true }; val off = Paint(ghost).apply { isAntiAlias = true }
        fun digits(t: String, x: Float, y: Float, w: Float, h: Float, gap: Float, lit: Paint = on) {
            c.save(); c.translate(x, y + h); c.skew(-.09f, 0f)
            t.forEachIndexed { i, d -> if (d == ' ') sevenSeg(c, i * gap, -h, w, h, 8, off, off) else sevenSeg(c, i * gap, -h, w, h, d - '0', lit, off) }
            c.restore()
        }
        val x = l + pad; val t = y + 32
        digits("$hours".padStart(n), x, t, wide, 148f, step); text("H", x + n * step + 4, t + 148)
        val x2 = x + n * step + 48; digits("%02d".format(s.total % 60), x2, t, wide, 148f, step); text("M", x2 + 2 * step + 4, t + 148)
        hours(r - pad - 288, r - pad, t, 9)
        val small = "%02d".format(s.days); val all = "${s.period.days}"; val end = r - pad - (small.length + all.length) * 32 - 24
        cells(l + pad, end - 32, y + 260, 28f)
        digits(small, end, y + 250, 24f, 44f, 32f); digits(all, end + small.length * 32 + 24, y + 250, 24f, 44f, 32f, shade(.45f))
    }

    // ---------- both ----------

    /** The days with something in them out of all, as the player shows how far a song is. */
    private fun cells(x0: Float, x1: Float, y: Float, tall: Float) {
        val n = if (s.period.days <= 31) s.period.days else 48
        fun edge(i: Int) = at(x0 + i * (x1 + U - x0) / n)
        val on = if (s.days == 0) 0 else (s.days * n / s.period.days.toFloat()).roundToInt().coerceAtLeast(1)
        for (i in 0 until n) c.drawRect(edge(i), y, edge(i + 1) - U, y + tall, if (i < on) fg else ghost)
    }

    /** How the listening lies in the day: a bar for each hour. */
    private fun hours(x0: Float, x1: Float, y: Float, rows: Int) {
        val wide = floor((x1 - x0) / 24 / U) * U; val from = at(x0 + (x1 - x0 - 24 * wide) / 2); val most = s.hours.max().coerceAtLeast(1)
        s.hours.forEachIndexed { i, v -> val lit = ceil(v * rows / most.toFloat()).toInt()
            for (k in 0 until rows) c.drawRect(from + i * wide, y + (rows - 1 - k) * 16, from + (i + 1) * wide - U, y + (rows - 1 - k) * 16 + 12, if (k < lit) fg else ghost) }
        val foot = y + rows * 16 + 48; val marks = if (wide > 20) listOf(0, 6, 12, 18, 24) else listOf(0, 12, 24)
        for (h in marks) text("$h", from + h * wide - if (h == 24) U else 0f, foot, soft, if (h == 0) -1 else if (h == 24) 1 else 0)
    }

    /** The second to the fifth. */
    private fun songs(y: Float): Float {
        s.songs.drop(1).forEachIndexed { i, h -> val t = y + i * 120; val x = l + pad
            if (ink.isC) { c.drawRect(x, t, x + 48, t + 52, fg); text("${i + 2}", x + 24, t + 44, back, 0) } else text("%02d".format(i + 2), x, t + 44)
            pair(h.track.name, lasted(h), x + 72, r - pad, t + 44); pair(h.track.artistText, h.times(), x + 72, r - pad, t + 96, soft)
        }
        return y + (s.songs.size - 1) * 120 - 16
    }

    /** The tracks of the page: C's steps under their names, D's meters over them. */
    private fun tracks(y: Float): Float {
        val reach = s.period.reach; val sheet = Sheet(s.period, s.holes); val n = s.holes.days.size; val left = l + pad + if (s.weeks.isEmpty()) 0f else 148f; val right = r - pad
        val pitch = when (reach) { Reach.WEEK -> 28f; Reach.MONTH -> 20f; Reach.YEAR -> 24f }; val cell = floor((right - left) / max(n, 7) / U) * U; val from = at((left + right - cell * n) / 2)
        val block = floor(minOf(cell - 3 * U, 88f) / U).let { if (it % 2 == 0f) it - 1 else it } * U; val names = if (reach == Reach.WEEK) 108f else 56f
        val rows = if (reach == Reach.WEEK) sheet.rows else s.holes.rows; val t = if (ink.isC) y + names else y; val foot = t + rows * pitch
        fun mid(i: Int) = at(from + cell * (i + .5f) - U / 2)
        s.heads.forEachIndexed { i, h -> val a = if (ink.isC) y else foot + 12
            text(h.label, mid(i) + U / 2, a + 40, if (h.time == "–") soft else plain, 0); h.time?.let { text(it, mid(i) + U / 2, a + 92, soft, 0) } }
        s.weeks.forEachIndexed { w, h -> val a = t + w * s.holes.block * pitch; text(h.label, l + pad, a + 40, if (h.time == "–") soft else plain); h.time?.let { text(it, l + pad, a + 88, soft) } }
        for (i in 0 until n) { val x = mid(i) - (block - U) / 2; val lit = IntArray(rows)
            for (h in s.holes.days[i]) for (k in h.row until minOf(rows, h.row + h.rows)) lit[k] = s.holes.size(i, h)
            if (ink.isC) {
                for (k in 0 until rows) if (lit[k] == 0 && !sheet.none(i, k)) c.drawRect(mid(i), at(t + k * pitch + pitch / 2) - U, mid(i) + U, at(t + k * pitch + pitch / 2), faint)
                for (h in s.holes.days[i]) c.drawRect(x, t + h.row * pitch, x + block, t + (h.row + h.rows) * pitch - U, shade(GREY[s.holes.size(i, h) - 1]))
            } else for (k in 0 until rows) if (!sheet.none(i, k)) {
                val a = (if (s.holes.block > 0) t + s.holes.stand(k) * pitch else foot - (k + 1) * pitch) + 2 * U; val high = pitch - 2 * U
                c.drawRect(x, a, x + block, a + high, ghost); if (lit[k] > 0) c.drawRect(x, a + high - max(U, at(high * lit[k] / 4f)), x + block, a + high, fg)
            }
        }
        if (ink.isC) return foot
        c.drawRect(l + pad, foot + U, right, foot + 2 * U, fg); return foot + 12 + names
    }
}
