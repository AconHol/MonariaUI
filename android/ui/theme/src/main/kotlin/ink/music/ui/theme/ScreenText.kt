package ink.music.ui.theme

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import ink.music.core.model.ThemeId
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Text that looks printed on the current screen (design-spec section 4):
 * A uneven toner, C an LCD pixel grid, D dot-matrix dots. C and D only on dense screens (>= 2x),
 * and the patterns are built in physical pixels so the gaps are exactly one device pixel.
 */
@Composable
fun InkText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = LocalInk.current.palette.fg,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    dotMatrix: Boolean = true,
) {
    // fresh data changing the words in place (the cached copy replaced): the old words leave and the new arrive the
    // screen's way, on the spot (they used to switch in one frame); other changes (a clock, a count) just change
    val ch = rememberChange(text)
    val prev = ch.prev
    if (prev == null) { InkTextBody(text, style, modifier, color, maxLines, overflow, dotMatrix); return }
    val ink = LocalInk.current
    androidx.compose.foundation.layout.Box(modifier, propagateMinConstraints = true) {
        InkTextBody(prev, style, Modifier.changeSide(ink, true) { ch.progress }, color, maxLines, overflow, dotMatrix)
        InkTextBody(text, style, Modifier.changeSide(ink, false) { ch.progress }, color, maxLines, overflow, dotMatrix)
    }
}

/**
 * The sung part of a lyric laid out in [l], painted over it in [color]: line after line, whole characters clipped to
 * their boxes, the next one soaking in by its alpha. The text is laid out once and never re-spanned, so the characters
 * beside the boundary keep their pixels as it moves.
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSung(l: androidx.compose.ui.text.TextLayoutResult, length: Int, progress: Float, color: Color, shadow: Shadow? = null) {
    val done = progress * length
    val full = done.toInt().coerceAtMost(length); val part = done - full
    if (full > 0) for (ln in 0 until l.lineCount) {
        val a = l.getLineStart(ln); val z = minOf(l.getLineEnd(ln, visibleEnd = true), full)
        if (z <= a) break
        val r0 = l.getBoundingBox(a); val r1 = l.getBoundingBox(z - 1)
        clipRect(minOf(r0.left, r1.left), l.getLineTop(ln), maxOf(r0.right, r1.right), l.getLineBottom(ln)) { drawText(l, color, shadow = shadow) }
    }
    if (part > 0f && full < length) {
        val r = l.getBoundingBox(full); val ln = l.getLineForOffset(full)
        clipRect(r.left, l.getLineTop(ln), r.right, l.getLineBottom(ln)) { drawText(l, color.copy(alpha = color.alpha * part), shadow = shadow) }
    }
}

/**
 * A lyric with its sung part filled in, in the hand of [InkText]: A inks the characters in over [color], C turns them
 * to reverse video, D lights them. [progress] is the share of the letters sung, read while drawing on A.
 */
@Composable
fun SungText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color, sungColor: Color, sungBlock: Color? = null, maxLines: Int = 1, progress: () -> Float) {
    val ink = LocalInk.current
    if (!ink.isA) {
        PixelText(text, style.fontSize, color, modifier, maxLines = maxLines, cell = ink.cell, bold = (style.fontWeight?.weight ?: 400) >= 600,
            align = style.textAlign, progress = progress(), sungColor = sungColor, sungBlock = sungBlock)
        return
    }
    val layout = remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val edge = Shadow(sungColor.copy(alpha = .55f), Offset.Zero, 1.2f)
    BasicText(text, (if (ink.inkMorph) modifier.morphPart(false) else modifier).screenGlyphs(ink.theme).drawWithContent {
        drawContent()
        layout.value?.let { drawSung(it, text.length, progress(), sungColor, edge) }
    }, style.copy(color = color, shadow = Shadow(color.copy(alpha = .55f), Offset.Zero, 1.2f)), onTextLayout = { layout.value = it }, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun InkTextBody(text: String, style: TextStyle, modifier: Modifier, color: Color, maxLines: Int, overflow: TextOverflow, dotMatrix: Boolean) {
    val ink = LocalInk.current
    // C and D: body and title text goes through the pixel font, cell by cell. Display fonts (Silkscreen, VT323)
    // passed explicitly stay vector text, snapped to their pixel grid; they only have Latin, so text with anything
    // else in it (a "空格" key label, a song name) goes through the pixel font instead of falling back to a
    // non-pixel system font.
    val latinOnly = style.fontFamily === InkFonts.term || style.fontFamily === InkFonts.pixel
    // VT323's zero carries a dot inside; at reading size it runs into the sides and the 0 looks filled in, so text
    // with digits in it (times, counts) goes through the pixel font too, whose digits stay open
    // with digits in it (times, counts) goes through the pixel font too, whose digits stay open. All of them, not only
    // those with a 0: "4:00" in the pixel font beside "3:58" in VT323 read as two sizes in one column. VT323 draws
    // small for its size, so digits-only text shrinks to match it.
    val cjk = text.any { it.code > 0x7E }
    val termDigits = style.fontFamily === InkFonts.term && !cjk && text.any { it.isDigit() }
    val fam = if (latinOnly && (cjk || termDigits)) InkFonts.pixelCjk else style.fontFamily
    if (!ink.isA && (fam == null || fam === InkFonts.sans || fam === InkFonts.serif || fam === InkFonts.pixelCjk)) {
        val bold = (style.fontWeight?.weight ?: 400) >= 600
        PixelText(text, if (termDigits) style.fontSize * TERM_DIGIT_SCALE else style.fontSize, color, modifier, maxLines = if (maxLines == Int.MAX_VALUE) 40 else maxLines,
            cell = if (dotMatrix) ink.cell else Cell.Solid, bold = bold, align = style.textAlign)
        return
    }
    val dens = LocalDensity.current
    val density = dens.density
    // C's pixel grid and D's dots only on large text (titles, lyrics). On body text they cut every stroke
    // and tire the eyes; real LCD text at reading size looks solid anyway.
    val big = style.fontSize.isSp && style.fontSize.value >= TEXTURE_MIN_SP
    // A: the whole screen carries the toner texture when LocalInkGlass is on; text keeps only its edge bleed then
    val textured = (ink.isA && !LocalInkGlass.current) || big
    // The screen texture is painted into the glyphs with a shader brush: no offscreen layer per text,
    // which matters on long lists (hundreds of texts on screen).
    val brush = remember(ink.theme, density, dotMatrix, color, textured) { if (!textured) null else maskTile(ink.theme, density, dotMatrix)?.let { tintedBrush(it, color) } }
    var s = if (ink.isA) style.copy(shadow = Shadow(color.copy(alpha = .55f), Offset.Zero, 1.2f)) else style
    s = pixelSnapped(s, dens)
    s = if (brush != null) s.copy(brush = brush) else s.copy(color = color)
    // under the true-screen panel the display fonts are drawn like the pixel font: every one of their pixels a whole
    // number of panel pixels, standing on its grid (a stroke over the edge of two panel pixels came out twice as wide)
    val grid = LocalSimGrid.current
    val em = when { ink.isA -> 0; style.fontFamily === InkFonts.pixel -> 8; style.fontFamily === InkFonts.term -> 16; else -> 0 }
    if (grid != null && em > 0 && style.fontSize.isSp) {
        val unit = em * grid.cell
        val px = with(dens) { style.fontSize.toPx() }
        val size = with(dens) { ((px / unit).roundToInt().coerceAtLeast(1) * unit).toSp() }
        val place = rememberPanelPlace()
        val lay = remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
        BasicText(text, modifier.panelPlace(place).drawWithContent {
            val l = lay.value ?: return@drawWithContent
            val x = if (l.lineCount > 0) l.getLineLeft(0) else 0f; val y = l.firstBaseline
            val o = place.snap(x, y)
            translate(o.x - x, o.y - y) { this@drawWithContent.drawContent() }
        }, style.copy(color = color, fontSize = size), onTextLayout = { lay.value = it }, maxLines = maxLines, overflow = overflow)
        return
    }
    // inside an ink change, each line of text goes down about its own middle (see morphPart)
    BasicText(text, if (ink.inkMorph) modifier.morphPart(false) else modifier, s, maxLines = maxLines, overflow = overflow)
}

/** The pixel font's size that matches VT323's digits at the same nominal size (VT323 draws small). */
const val TERM_DIGIT_SCALE = .74f

/** Below this size C and D draw text plainly. */
const val TEXTURE_MIN_SP = 17f

/**
 * Silkscreen is drawn on an 8-pixel em. At sizes that are not a multiple of 8 device pixels its "pixels" land between
 * screen pixels and blur; snapping keeps every stroke crisp (a big part of what made the C and D labels tiring).
 */
fun pixelSnapped(style: TextStyle, d: androidx.compose.ui.unit.Density): TextStyle {
    val grid = when { style.fontFamily === InkFonts.pixel -> 8f; style.fontFamily === InkFonts.pixelCjk -> 12f; else -> return style }
    if (!style.fontSize.isSp) return style
    with(d) {
        val px = style.fontSize.toPx()
        val snapped = (kotlin.math.round(px / grid) * grid).coerceAtLeast(grid * 2)
        return style.copy(fontSize = snapped.toSp())
    }
}

private val brushCache = HashMap<Pair<ImageBitmap, Int>, ShaderBrush>()

/** The alpha tile recoloured in [color], repeated: text drawn with it shows the screen's grain or grid. */
internal fun tintedBrush(tile: ImageBitmap, color: Color): ShaderBrush = synchronized(brushCache) {
    brushCache.getOrPut(tile to color.toArgb()) {
        val w = tile.width; val h = tile.height
        val src = IntArray(w * h); tile.readPixels(src, 0, 0, w, h)
        val c = color.toArgb(); val ca = (c ushr 24) and 0xff
        val px = IntArray(w * h) { i -> val a = ((src[i] ushr 24) and 0xff) * ca / 255; (a shl 24) or (c and 0xffffff) }
        val bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
        ShaderBrush(ImageShader(bmp, TileMode.Repeated, TileMode.Repeated))
    }
}

/** The mask on its own, for any composable that draws glyphs or icons. */
@Composable
fun Modifier.screenGlyphs(theme: ThemeId, dotMatrix: Boolean = true): Modifier {
    val density = LocalDensity.current.density
    if (theme == ThemeId.A && LocalInkGlass.current) return this.graphicsLayer()
    val tile = remember(theme, density, dotMatrix) { maskTile(theme, density, dotMatrix) } ?: return this
    // own layer either way: the glyphs inside change often (sung characters) and must not re-record the page
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val brush = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
            onDrawWithContent { drawContent(); drawRect(brush, blendMode = BlendMode.DstIn) }
        }
}

/** Alpha tiles, sized in device pixels. Null means "draw the text plainly". */
private val tileCache = HashMap<String, ImageBitmap?>()
internal fun maskTile(theme: ThemeId, density: Float, dotMatrix: Boolean): ImageBitmap? = synchronized(tileCache) { tileCache.getOrPut("$theme/$density/$dotMatrix") { makeTile(theme, density, dotMatrix) } }
private fun makeTile(theme: ThemeId, density: Float, dotMatrix: Boolean): ImageBitmap? = when (theme) {
    ThemeId.A -> inkTile()
    ThemeId.C -> if (density < 2f) null else gridTile(density)
    ThemeId.D -> if (density < 2f || !dotMatrix) null else dotTile(density)
}

private fun bitmap(w: Int, h: Int, alpha: (Int, Int) -> Float): ImageBitmap {
    val px = IntArray(w * h) { i -> Color.Black.copy(alpha = alpha(i % w, i / w).coerceIn(0f, 1f)).toArgb() }
    return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** A fresh toner tile (the effect layer keeps its own; cached bitmaps must not outlive their owner). */
internal fun freshInkTile(): ImageBitmap = inkTile()

/** Low-frequency density changes (0.7..1) plus a few pin holes, like toner on paper. */
private fun inkTile(): ImageBitmap {
    val r = Random(7); val n = 24; val lo = FloatArray(n * n) { .7f + r.nextFloat() * .3f }
    val size = 96
    return bitmap(size, size) { x, y ->
        val fx = x * n / size.toFloat(); val fy = y * n / size.toFloat()
        val x0 = fx.toInt() % n; val y0 = fy.toInt() % n; val x1 = (x0 + 1) % n; val y1 = (y0 + 1) % n
        val tx = fx - fx.toInt(); val ty = fy - fy.toInt()
        val v = (lo[y0 * n + x0] * (1 - tx) + lo[y0 * n + x1] * tx) * (1 - ty) + (lo[y1 * n + x0] * (1 - tx) + lo[y1 * n + x1] * tx) * ty
        if (r.nextFloat() < .04f) v * .4f else v
    }
}

/** 2dp cells with a one-device-pixel seam at 70% alpha: visible up close, calm at reading distance. */
private fun gridTile(density: Float): ImageBitmap {
    val cell = (2 * density).roundToInt().coerceAtLeast(3)
    return bitmap(cell, cell) { x, y -> (if (x == cell - 1) .7f else 1f) * (if (y == cell - 1) .7f else 1f) }
}

/** Round dots on a 2dp pitch, 50% alpha between dots (was 16%: too busy for long reading). */
private fun dotTile(density: Float): ImageBitmap {
    val cell = (2 * density).roundToInt().coerceAtLeast(3)
    val c = (cell - 1) / 2f; val rIn = .45f * cell; val rOut = .6f * cell
    return bitmap(cell, cell) { x, y ->
        val d = kotlin.math.hypot(x - c, y - c)
        when { d <= rIn -> 1f; d >= rOut -> .5f; else -> 1f - (d - rIn) / (rOut - rIn) * .5f }
    }
}

/** The faint dot field behind D's matrix screen, as one repeated tile instead of thousands of circles per frame. */
private val fieldCache = HashMap<Float, ImageBitmap>()
fun dotFieldBrush(density: Float, color: Color): ShaderBrush {
    val tile = synchronized(fieldCache) {
        fieldCache.getOrPut(density) {
            val cell = (2 * density).roundToInt().coerceAtLeast(3); val c = cell / 2f; val r = .62f * density
            bitmap(cell, cell) { x, y -> val d = kotlin.math.hypot(x + .5f - c, y + .5f - c); (r + .5f - d).coerceIn(0f, 1f) }
        }
    }
    return tintedBrush(tile, color)
}
