package ink.music.ui.theme

import android.graphics.Bitmap
import android.text.Layout as TextLayout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** How one font pixel is drawn on the glass. */
enum class Cell {
    /** D: a round dot, the dot-matrix LCD. */
    Dot,
    /** C: a square LCD pixel with a hairline seam. */
    Grid,
    /** Printed labels (D keys): plain squares. */
    Solid,
}

/**
 * Text the way a pixel screen draws it (C and D, design-spec 4).
 *
 * The bundled 12 px pixel font (Fusion Pixel) is laid out at its native size, so every glyph pixel is a real pixel,
 * then each one becomes a cell of k x k device pixels, painted as a dot (D) or a seamed square (C). The texture is
 * exactly aligned with the strokes, so it never cuts a stroke in half: the screen keeps its character without the
 * moire that made the old masks tiring. k = round(size / 12 px), so sizes snap to the pixel grid like on a real panel.
 *
 * [ghost] fills the whole text box with faint unlit cells (the D faceplate windows).
 */
@Composable
fun PixelText(
    text: String,
    textSize: TextUnit,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    cell: Cell = Cell.Dot,
    bold: Boolean = false,
    align: TextAlign = TextAlign.Start,
    brush: Brush? = null,
    ghost: Boolean = false,
    /** Karaoke: the share of the text already sung (0..1), filled line by line; < 0 means none. */
    progress: Float = -1f,
    /** Colour of the sung characters, and an optional block behind them (C's reverse video). */
    sungColor: Color = color,
    sungBlock: Color? = null,
) {
    val density = LocalDensity.current
    val grid = LocalSimGrid.current
    val k0 = max(2, (with(density) { textSize.toPx() } / 12f).roundToInt())
    // under the true-screen panel, cells are whole multiples of the panel pitch and sit on its grid
    val k = if (grid == null) k0 else max(grid.cell, (k0.toFloat() / grid.cell).roundToInt() * grid.cell)
    val ctx = LocalContext.current
    val state = remember { PixelState() }
    val filter = remember(color) { ColorFilter.tint(color, BlendMode.SrcIn) }
    // only centre and end alignment take the full width; Unspecified / Start / Justify hug the text
    val fill = align == TextAlign.Center || align == TextAlign.End || align == TextAlign.Right
    Layout(
        modifier = modifier.semantics { this.text = androidx.compose.ui.text.AnnotatedString(text) }.then(if (grid != null) Modifier.onPlaced { state.pos = it.positionInWindow() } else Modifier).drawBehind {
            val r = state.result ?: return@drawBehind
            val img = r.image ?: return@drawBehind
            var x = when (align) {
                TextAlign.Center -> ((size.width - img.width) / 2f).roundToInt().toFloat()
                TextAlign.End, TextAlign.Right -> size.width - img.width
                else -> 0f
            }
            var y = 0f
            if (grid != null) {
                val g = grid.cell.toFloat(); val rx = state.pos.x - grid.origin.x + x; val ry = state.pos.y - grid.origin.y
                x += kotlin.math.ceil(rx / g) * g - rx; y = kotlin.math.ceil(ry / g) * g - ry
            }
            translate(0f, y) {
            if (ghost) r.ghost?.let { drawImage(it, Offset(x, 0f), alpha = .07f, colorFilter = filter) }
            if (progress >= 0f && r.layout != null) {
                drawImage(img, Offset(x, 0f), colorFilter = filter)
                // the sung part, line after line: a long lyric wraps and fills its first line before the second
                val lay = r.layout; val kk = r.k.toFloat(); val n = r.text.length
                val sung = progress.coerceIn(0f, 1f) * n
                val sungFilter = ColorFilter.tint(sungColor, BlendMode.SrcIn)
                for (ln in 0 until lay.lineCount) {
                    val ls = lay.getLineStart(ln); val le = lay.getLineEnd(ln)
                    if (sung <= ls) break
                    val left = lay.getLineLeft(ln); val right = lay.getLineRight(ln)
                    val xe = if (sung >= le) right else {
                        val i = sung.toInt().coerceIn(ls, le - 1)
                        val x0 = lay.getPrimaryHorizontal(i); val x1 = if (i + 1 < le) lay.getPrimaryHorizontal(i + 1) else right
                        x0 + (x1 - x0) * (sung - i)
                    }
                    val t = lay.getLineTop(ln) * kk; val bt = lay.getLineBottom(ln) * kk
                    clipRect(x + left * kk, t, x + xe * kk, bt) {
                        sungBlock?.let { drawRect(it, Offset(x + left * kk, t), androidx.compose.ui.geometry.Size((xe - left) * kk + kk, bt - t)) }
                        drawImage(img, Offset(x, 0f), colorFilter = sungFilter)
                    }
                }
            } else if (brush == null) drawImage(img, Offset(x, 0f), colorFilter = filter)
            else drawIntoCanvas { c ->
                // the bitmap is the mask, the brush is the ink (D karaoke fill)
                val bounds = androidx.compose.ui.geometry.Rect(x, 0f, x + img.width, img.height.toFloat())
                c.saveLayer(bounds, Paint())
                drawImage(img, Offset(x, 0f))
                drawRect(brush, Offset(x, 0f), androidx.compose.ui.geometry.Size(img.width.toFloat(), img.height.toFloat()), blendMode = BlendMode.SrcIn)
                c.restore()
            }
            }
        },
        content = {},
    ) { _, c ->
        val cols = if (c.hasBoundedWidth) c.maxWidth / k else 4096
        val r = render(ctx, text, k, cols, maxLines, cell, bold, ghost, center = align == TextAlign.Center)
        state.result = r
        val w = if (fill && c.hasBoundedWidth) c.maxWidth else r.width
        layout(w.coerceIn(c.minWidth, c.maxWidth), r.height.coerceIn(c.minHeight, c.maxHeight)) {}
    }
}

private class PixelState { var result by mutableStateOf<Rendered?>(null); var pos by mutableStateOf(Offset.Zero) }

private class Rendered(val image: ImageBitmap?, val ghost: ImageBitmap?, val width: Int, val height: Int, val bytes: Int,
                       val layout: StaticLayout? = null, val k: Int = 1, val text: String = "")

/** Native line: 13 px ascent + 3 px descent; multi-line text gets 3 px more air. */
private const val NATIVE = 12f
private const val EXTRA_LEADING = 3f

private fun paint(ctx: android.content.Context) = TextPaint().apply {
    typeface = FontChains.pixel(ctx)
    textSize = NATIVE
    isAntiAlias = false
    isSubpixelText = false
    isLinearText = false
    color = android.graphics.Color.BLACK
}

/** Rendered bitmaps by content; sized by bytes so long lists do not hold more than ~16 MB. */
private val cache = object : LruCache<String, Rendered>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Rendered) = max(1, value.bytes)
}

/** Characters the pixel font lacks but has a stand-in for: odd spaces become plain spaces (a thin space fell back to a
 *  vector font and broke the spacing), and two marks get their nearest pixel glyph. */
private fun pixelSafe(s: String): String {
    if (s.none { it == '\u2009' || it == '\u202F' || it == '\u2002' || it == '\u2003' || it == '\u2007' || it == '\u2008' || it == '\u200A' || it == '\u205F' || it == '›' || it == '✓' }) return s
    val b = StringBuilder(s.length)
    for (c in s) b.append(when (c) { '\u2009', '\u202F', '\u2002', '\u2003', '\u2007', '\u2008', '\u200A', '\u205F' -> ' '; '›' -> '>'; '✓' -> '√'; else -> c })
    return b.toString()
}

private fun render(ctx: android.content.Context, text0: String, k: Int, cols: Int, maxLines: Int, cell: Cell, bold: Boolean, ghost: Boolean, center: Boolean = false): Rendered {
    val text = pixelSafe(text0)
    val key = "$k|$cols|$maxLines|$cell|$bold|$ghost|$center|$text"
    cache.get(key)?.let { return it }
    val p = paint(ctx)
    val avail = max(1, cols - if (bold) 1 else 0)
    fun build(width: Int, align: TextLayout.Alignment) = StaticLayout.Builder.obtain(text, 0, text.length, p, width)
        .setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END)
        .setIncludePad(false).setLineSpacing(if (maxLines > 1) EXTRA_LEADING else 0f, 1f)
        .setAlignment(align).build()
    var layout = build(avail, TextLayout.Alignment.ALIGN_NORMAL)
    var lw = 0f
    for (i in 0 until layout.lineCount) lw = max(lw, layout.getLineWidth(i))
    // centred text that wraps: every line centred on the widest one (a short second line used to sit at the left)
    if (center && layout.lineCount > 1) layout = build(ceil(lw).toInt().coerceAtMost(avail), TextLayout.Alignment.ALIGN_CENTER)
    val nw = max(1, ceil(lw).toInt() + if (bold) 1 else 0)
    val nh = max(1, layout.height)
    val native = Bitmap.createBitmap(nw, nh, Bitmap.Config.ALPHA_8)
    val cv = android.graphics.Canvas(native)
    layout.draw(cv)
    val src = ByteArray(nw * nh); native.copyPixelsToBuffer(ByteBuffer.wrap(src)); native.recycle()
    // pixel bold: each stroke one pixel wider to the right, except where that would close a one-pixel gap (the inside
    // of 0, 8, B, 口 …): doubling the whole glyph filled those counters and the digits went solid
    if (bold) {
        val on = BooleanArray(src.size) { (src[it].toInt() and 0xff) >= 128 }
        for (y in 0 until nh) for (x in 1 until nw) {
            val i = y * nw + x
            if (!on[i] && on[i - 1] && (x + 1 >= nw || !on[i + 1])) src[i] = 0xff.toByte()
        }
    }
    val ow = nw * k; val oh = nh * k
    val img = cells(nw, nh, k, cell) { (src[it].toInt() and 0xff) >= 128 }
    val gh = if (ghost) cells(nw, nh, k, cell) { true } else null
    return Rendered(img, gh, ow, oh, ow * oh * (if (ghost) 2 else 1), layout, k, text).also { cache.put(key, it) }
}

/** Native pixels -> one k x k cell each (dot, seamed square or solid). */
private fun cells(nw: Int, nh: Int, k: Int, cell: Cell, lit: (Int) -> Boolean): ImageBitmap {
    val stamp = stamp(cell, k); val ow = nw * k; val oh = nh * k
    val out = ByteArray(ow * oh)
    for (y in 0 until nh) for (x in 0 until nw) {
        if (!lit(y * nw + x)) continue
        for (sy in 0 until k) { val row = (y * k + sy) * ow + x * k; val srow = sy * k; for (sx in 0 until k) out[row + sx] = stamp[srow + sx] }
    }
    val b = Bitmap.createBitmap(ow, oh, Bitmap.Config.ALPHA_8); b.copyPixelsFromBuffer(ByteBuffer.wrap(out)); b.prepareToDraw()
    return b.asImageBitmap()
}

private val iconCache = LruCache<String, ImageBitmap>(160)

/**
 * A 24-unit icon drawn the pixel way (settings: 图标风格): the path is rasterised without anti-aliasing onto a grid of
 * [sizePx] / k cells, strokes one cell wide (or more for heavy ones), then every lit cell becomes a dot (D) or a seamed
 * square (C), exactly like the pixel font, so icons and text read as one screen.
 */
fun pixelIcon(pathData: String, fill: Boolean, stroke: Boolean, weight: Float, sizePx: Int, k: Int, cell: Cell): ImageBitmap {
    val n = max(8, sizePx / k)
    val key = "$pathData|$fill|$stroke|$weight|$n|$k|$cell"
    iconCache.get(key)?.let { return it }
    val native = Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8)
    val cv = android.graphics.Canvas(native)
    val sc = n / 24f
    cv.scale(sc, sc)
    val path = androidx.compose.ui.graphics.vector.PathParser().parsePathString(pathData).toPath().asAndroidPath()
    val paint = android.graphics.Paint().apply { isAntiAlias = false; color = android.graphics.Color.BLACK }
    if (fill) { paint.style = android.graphics.Paint.Style.FILL; cv.drawPath(path, paint) }
    if (stroke) {
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = max(1f, kotlin.math.round(weight * sc * .8f)) / sc
        paint.strokeCap = android.graphics.Paint.Cap.SQUARE; paint.strokeJoin = android.graphics.Paint.Join.MITER
        cv.drawPath(path, paint)
    }
    val src = ByteArray(n * n); native.copyPixelsToBuffer(ByteBuffer.wrap(src)); native.recycle()
    return cells(n, n, k, cell) { (src[it].toInt() and 0xff) >= 128 }.also { iconCache.put(key, it) }
}

private val stamps = HashMap<String, ByteArray>()
/** One k x k cell. */
private fun stamp(cell: Cell, k: Int): ByteArray = synchronized(stamps) {
    stamps.getOrPut("$cell$k") {
        ByteArray(k * k) { i ->
            val x = i % k; val y = i / k
            val a = when (cell) {
                Cell.Solid -> 1f
                // seam on the right and bottom: one device pixel at 55% (none when cells are only 2 px)
                Cell.Grid -> if (k < 3) 1f else (if (x == k - 1) .55f else 1f) * (if (y == k - 1) .55f else 1f)
                // dot of 0.46 k radius with a half-pixel soft edge
                Cell.Dot -> { val c = (k - 1) / 2f; val r = if (k < 3) k * .6f else k * .46f; (r + .5f - hypot(x - c, y - c)).coerceIn(0f, 1f) }
            }
            (a * 255).roundToInt().toByte()
        }
    }
}
