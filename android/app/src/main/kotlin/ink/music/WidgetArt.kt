package ink.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import ink.music.ui.theme.R as ThemeR
import ink.music.core.model.ThemeId
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The widgets' drawn parts, made to the widget's own size so nothing is stretched:
 * - the panel: A is grained paper inside a double rule (the app's masthead rule) with MONARIA set into the inner line;
 *   C is the LCD case with a bevelled glass and its pixel grid; D is the segment panel with an unlit dot field and
 *   an orange mark
 * - the progress bar of C (a dotted fill in an outline) and D (segment blocks), as in the player
 * Bitmaps are drawn at most at 2× (a widget is not worth more) and kept, so a song change does not redraw the panel.
 */
internal object WidgetArt {
    private val panels = LruCache<String, Bitmap>(8)
    private var grainTile: Bitmap? = null

    private fun scale(ctx: Context) = ctx.resources.displayMetrics.density.coerceIn(1f, 2f)

    private fun font(ctx: Context, id: Int): Typeface = runCatching { ResourcesCompat.getFont(ctx, id) }.getOrNull() ?: Typeface.MONOSPACE

    /** The panel of a [wDp]×[hDp] widget in [t]; [label] sets the maker's mark into the frame (not on the one-row widgets' tight frame). */
    fun panel(ctx: Context, t: ThemeId, wDp: Int, hDp: Int, radiusPx: Float, label: Boolean): Bitmap {
        val key = "$t|$wDp|$hDp|${radiusPx.roundToInt()}|$label"
        panels.get(key)?.let { return it }
        val s = scale(ctx)
        val dp = ctx.resources.displayMetrics.density
        val w = max(1, (wDp * s).roundToInt()); val h = max(1, (hDp * s).roundToInt())
        val r = radiusPx / dp * s          // the corner as the launcher clips it, in this bitmap's pixels
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        when (t) {
            ThemeId.A -> paper(ctx, c, w, h, r, s, label)
            ThemeId.C -> lcd(ctx, c, w, h, r, s, label)
            ThemeId.D -> segment(ctx, c, w, h, r, s, label)
        }
        panels.put(key, b)
        return b
    }

    private fun rounded(w: Int, h: Int, r: Float, inset: Float) = Path().apply {
        addRoundRect(RectF(inset, inset, w - inset, h - inset), max(0f, r - inset), max(0f, r - inset), Path.Direction.CW)
    }

    /** Paper fibres and toner specks, a tile repeated under the panel (seeded: the same paper every time). */
    private fun grain(): Bitmap = grainTile ?: run {
        val n = 96
        val rnd = java.util.Random(17)
        val px = IntArray(n * n) { i ->
            val v = rnd.nextFloat()
            val a = when {
                v > .992f -> 60 + rnd.nextInt(50)          // a toner speck
                v > .55f -> (rnd.nextFloat() * 16).toInt()  // fibre
                else -> 0
            }
            Color.argb(a, 0x19, 0x19, 0x19)
        }
        // a few short fibres, lighter than the paper
        for (k in 0 until 26) {
            val x0 = rnd.nextInt(n); val y0 = rnd.nextInt(n); val len = 3 + rnd.nextInt(6); val dx = if (rnd.nextBoolean()) 1 else 0
            for (j in 0 until len) { val x = (x0 + j * dx) % n; val y = (y0 + j * (1 - dx)) % n; px[y * n + x] = Color.argb(70, 255, 255, 255) }
        }
        Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).also { grainTile = it }
    }

    private fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = width; this.color = color }
    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    /** A line round the panel at [inset] ([draw] draws it) with a gap at the bottom middle holding [text]. */
    private fun ruleWithLabel(c: Canvas, w: Int, h: Int, inset: Float, text: String?, tp: Paint, draw: () -> Unit) {
        if (text == null) { draw(); return }
        val tw = tp.measureText(text)
        val bounds = android.graphics.Rect().also { tp.getTextBounds(text, 0, text.length, it) }
        val gap = tw / 2 + tp.textSize * .8f
        c.save()
        c.clipOutRectCompat(w / 2f - gap, h - inset - tp.textSize, w / 2f + gap, h.toFloat())
        draw()
        c.restore()
        // centred on the line by the letters' own height (capitals: the font's ascent would sit them low)
        c.drawText(text, w / 2f - tw / 2, h - inset - bounds.exactCenterY(), tp)
    }

    @Suppress("DEPRECATION")
    private fun Canvas.clipOutRectCompat(l: Float, t: Float, r: Float, b: Float) {
        if (android.os.Build.VERSION.SDK_INT >= 26) clipOutRect(l, t, r, b) else clipRect(l, t, r, b, android.graphics.Region.Op.DIFFERENCE)
    }

    private fun paper(ctx: Context, c: Canvas, w: Int, h: Int, r: Float, s: Float, label: Boolean) {
        val ink = 0xFF191919.toInt()
        val body = rounded(w, h, r, 0f)
        c.drawPath(body, fill(0xFFECEBE6.toInt()))
        c.drawPath(body, Paint().apply { shader = BitmapShader(grain(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) })
        // the double rule: a firm outer line and a hairline inside it
        c.drawPath(rounded(w, h, r, .7f * s), stroke(ink, 1.3f * s))
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font(ctx, ThemeR.font.noto_serif_latin); textSize = 6f * s; letterSpacing = .32f; color = 0xFF6E6D68.toInt()
        }
        val inner = 3.8f * s
        ruleWithLabel(c, w, h, inner, if (label) "MONARIA" else null, tp) { c.drawPath(rounded(w, h, r, inner), stroke(0xB3191919.toInt(), .6f * s)) }
    }

    private fun lcd(ctx: Context, c: Canvas, w: Int, h: Int, r: Float, s: Float, label: Boolean) {
        val fg = 0xFF1E2125.toInt()
        val body = rounded(w, h, r, 0f)
        c.drawPath(body, fill(0xFFC4C7BF.toInt()))
        c.drawPath(rounded(w, h, r, .75f * s), stroke(fg, 1.5f * s))
        // the glass: a shade darker, its pixel grid, light caught on the lower right edge and shade on the upper left
        val g = 4.5f * s
        val glass = rounded(w, h, r, g)
        c.drawPath(glass, fill(0x0A1E2125))
        c.save(); c.clipPath(glass)
        val grid = Paint().apply { color = 0x0F1E2125; strokeWidth = max(1f, .5f * s) }
        val pitch = 3f * s
        var x = g; while (x < w - g) { c.drawLine(x, 0f, x, h.toFloat(), grid); x += pitch }
        var y = g; while (y < h - g) { c.drawLine(0f, y, w.toFloat(), y, grid); y += pitch }
        c.restore()
        val gr = max(0f, r - g)
        val shade = stroke(0x661E2125, 1f * s); val light = stroke(0x8CFFFFFF.toInt(), 1f * s)
        val edge = RectF(g, g, w - g, h - g)
        c.save(); c.clipRect(0f, 0f, w.toFloat(), h / 2f); c.drawRoundRect(edge, gr, gr, shade); c.restore()
        val tp = Paint().apply { typeface = font(ctx, ThemeR.font.silkscreen); textSize = 5f * s; letterSpacing = .2f; color = 0xB81E2125.toInt() }
        // the lower edge catches the light; the maker's mark is set into it
        ruleWithLabel(c, w, h, g, if (label) "MONARIA LCD" else null, tp) {
            c.save(); c.clipRect(0f, h / 2f, w.toFloat(), h.toFloat()); c.drawRoundRect(edge, gr, gr, light); c.restore()
        }
    }

    private fun segment(ctx: Context, c: Canvas, w: Int, h: Int, r: Float, s: Float, label: Boolean) {
        val orange = 0xFFC2521D.toInt()
        val body = rounded(w, h, r, 0f)
        c.drawPath(body, fill(0xFFC3C7B8.toInt()))
        val f = 4f * s
        // the unlit dot field the segments sit on
        c.save(); c.clipPath(rounded(w, h, r, f))
        val dot = fill(0x10171A10); val pitch = 3f * s; val rad = .5f * s
        var y = f + pitch / 2; while (y < h - f) { var x = f + pitch / 2; while (x < w - f) { c.drawCircle(x, y, rad, dot); x += pitch }; y += pitch }
        c.restore()
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font(ctx, ThemeR.font.silkscreen); textSize = 5f * s; letterSpacing = .25f; color = 0x99171A10.toInt() }
        ruleWithLabel(c, w, h, f, if (label) "MONARIA  SEG" else null, tp) { c.drawPath(rounded(w, h, r, f), stroke(0x40171A10, .7f * s)) }
        // the orange mark on the top line, as the REC light of the player's faceplate
        c.drawRoundRect(RectF(w / 2f - 5f * s, f - 1.1f * s, w / 2f + 5f * s, f + 1.1f * s), 1f * s, 1f * s, fill(orange))
    }

    /** The progress of C and D, [p] in 0..1000, for a bar [wPx]×[hPx]. */
    fun bar(t: ThemeId, wPx: Int, hPx: Int, p: Int, s: Float): Bitmap {
        val b = Bitmap.createBitmap(max(1, wPx), max(1, hPx), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val frac = p.coerceIn(0, 1000) / 1000f
        if (t == ThemeId.D) {
            // segment blocks: lit to the position, the rest unlit
            val bw = 3.5f * s; val gap = 1.5f * s
            val n = ((wPx + gap) / (bw + gap)).toInt().coerceAtLeast(1)
            val step = (wPx + gap) / n
            val lit = (frac * n).roundToInt()
            for (k in 0 until n) c.drawRect(k * step, 0f, k * step + step - gap, hPx.toFloat(), fill(if (k < lit) 0xFF171A10.toInt() else 0x26171A10))
        } else {
            // the LCD bar: an outline with a dotted fill
            c.drawRect(.5f * s, .5f * s, wPx - .5f * s, hPx - .5f * s, stroke(0xFF1E2125.toInt(), 1f * s))
            val inner = 2f * s
            val end = inner + (wPx - inner * 2) * frac
            val d = fill(0xFF1E2125.toInt()); val pitch = 2f * s
            var x = inner; var odd = false
            while (x < end) {
                var y = inner; if (odd) y += pitch / 2
                while (y < hPx - inner) { c.drawRect(x, y, x + pitch / 2, y + pitch / 2, d); y += pitch }
                x += pitch / 2; odd = !odd
            }
        }
        return b
    }

    fun barScale(ctx: Context) = scale(ctx)
}
