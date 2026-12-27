package ink.music.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font as PlatformFont
import android.graphics.fonts.FontFamily as PlatformFamily
import android.os.Build
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/**
 * Bundled fonts with a full fallback chain (design-spec 3), so no text falls through to the system font:
 *
 *   Noto Serif SC (all 20 992 basic CJK, Ext-A, kana) -> Noto Serif (Latin extended / Vietnamese, Greek, Cyrillic)
 *   -> Nanum Myeongjo (Hangul) -> Noto Serif Thai / Naskh Arabic / Serif Hebrew / Serif Devanagari
 *   -> Noto Emoji (monochrome, it suits these screens) -> Noto Sans Symbols 2 / Symbols.
 *
 * The files come from [BundledFonts]. The pixel chain starts with Fusion Pixel 12 px and then uses the same fallbacks.
 * Custom fallback chains need Android 10 (API 29); older versions get the first font plus the system fallback.
 */
internal object FontChains {
    private val cache = HashMap<String, Typeface>()
    private val buffers = HashMap<String, java.nio.ByteBuffer>()

    /** The font file mapped once and shared by every weight and chain. */
    private fun buffer(ctx: Context, name: String): java.nio.ByteBuffer? = buffers[name] ?: BundledFonts.map(ctx, name)?.also { buffers[name] = it }

    private fun font(ctx: Context, name: String, weight: Int, axes: String? = null): PlatformFont? = runCatching {
        if (Build.VERSION.SDK_INT < 29) return null
        val b = buffer(ctx, name) ?: return null
        PlatformFont.Builder(b.duplicate()).setWeight(weight.coerceIn(1, 1000)).apply { if (axes != null) setFontVariationSettings(axes) }.build()
    }.getOrNull()

    // (nothing at all before Android 10: a list is an array of platform fonts first, and Android 8 and 9, which have no such
    // class, ended the app at its first text)
    private fun fallbacks(ctx: Context, w: Int): List<PlatformFont?> = if (Build.VERSION.SDK_INT < 29) emptyList() else listOf(
        font(ctx, "noto_serif_latin.ttf", w, "'wght' $w"),
        font(ctx, if (w >= 600) "nanum_myeongjo_bold.ttf" else "nanum_myeongjo.ttf", w),
        font(ctx, "noto_serif_thai.ttf", w, "'wght' $w"),
        font(ctx, "noto_naskh_arabic.ttf", w, "'wght' ${w.coerceAtMost(700)}"),
        font(ctx, "noto_serif_hebrew.ttf", w, "'wght' $w"),
        font(ctx, "noto_serif_devanagari.ttf", w, "'wght' $w"),
        font(ctx, "noto_emoji.ttf", w, "'wght' ${w.coerceIn(300, 700)}"),
        font(ctx, "noto_symbols2.ttf", 400),
        font(ctx, "noto_symbols.ttf", w, "'wght' ${w.coerceIn(100, 900)}"),
    )

    private fun chain(ctx: Context, first: PlatformFont?, w: Int, rest: List<PlatformFont?>): Typeface? {
        if (Build.VERSION.SDK_INT < 29 || first == null) return null
        val b = Typeface.CustomFallbackBuilder(PlatformFamily.Builder(first).build())
        for (f in rest) if (f != null) b.addCustomFallback(PlatformFamily.Builder(f).build())
        return b.setSystemFallback("serif").setStyle(android.graphics.fonts.FontStyle(w, android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT)).build()
    }

    /** The serif (A) at [w], with every fallback. */
    fun serif(ctx: Context, w: Int): Typeface = synchronized(cache) {
        cache.getOrPut("serif$w") {
            chain(ctx, font(ctx, BundledFonts.SERIF, w, "'wght' $w"), w, fallbacks(ctx, w)) ?: legacy(ctx, BundledFonts.SERIF, w)
        }
    }

    /** The pixel font (C, D): Fusion Pixel first, then the serif chain for anything it lacks. */
    fun pixel(ctx: Context): Typeface = synchronized(cache) {
        cache.getOrPut("pixel") {
            chain(ctx, font(ctx, BundledFonts.PIXEL, 400), 400, listOf(font(ctx, BundledFonts.SERIF, 400, "'wght' 400")) + fallbacks(ctx, 400))
                ?: legacy(ctx, BundledFonts.PIXEL, 400)
        }
    }

    /** Android 8 and 9: the single bundled font (the serif at its weight), then the system's fonts. */
    private fun legacy(ctx: Context, name: String, w: Int): Typeface =
        if (name == BundledFonts.PIXEL) BundledFonts.typeface(ctx, name) ?: Typeface.MONOSPACE
        else BundledFonts.typeface(ctx, name, w) ?: Typeface.create(Typeface.SERIF, if (w >= 600) Typeface.BOLD else Typeface.NORMAL)
}

/** A Compose font whose typeface is one of the chains above. */
@OptIn(ExperimentalTextApi::class)
internal class ChainFont(override val weight: FontWeight, private val pixel: Boolean) :
    AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    override val style: FontStyle = FontStyle.Normal
    private object Loader : TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface? {
            val f = font as ChainFont
            return if (f.pixel) FontChains.pixel(context) else FontChains.serif(context, f.weight.weight)
        }
        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? = loadBlocking(context, font)
    }
    override fun equals(other: Any?) = other is ChainFont && other.weight == weight && other.pixel == pixel
    override fun hashCode() = weight.hashCode() * 31 + pixel.hashCode()
}

internal fun chainFamily(pixel: Boolean): FontFamily =
    if (pixel) FontFamily(ChainFont(FontWeight.Normal, true))
    else FontFamily(listOf(400, 500, 600, 700).map { ChainFont(FontWeight(it), false) })
