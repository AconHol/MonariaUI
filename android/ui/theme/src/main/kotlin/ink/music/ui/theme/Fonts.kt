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
 * The pixel chain starts with Fusion Pixel 12 px and then uses the same fallbacks.
 * Custom fallback chains need Android 10 (API 29); older versions get the first font plus the system fallback.
 */
internal object FontChains {
    private val cache = HashMap<String, Typeface>()
    private val buffers = HashMap<Int, java.nio.ByteBuffer>()

    /** The font file mapped once (it is stored uncompressed) and shared by every weight and chain. */
    private fun buffer(ctx: Context, res: Int): java.nio.ByteBuffer? = buffers[res] ?: runCatching {
        ctx.resources.openRawResourceFd(res).use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).channel.use { ch -> ch.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
    }.getOrNull()?.also { buffers[res] = it }

    private fun font(ctx: Context, res: Int, weight: Int, axes: String? = null): PlatformFont? = runCatching {
        if (Build.VERSION.SDK_INT < 29) return null
        val b = buffer(ctx, res)
        (if (b != null) PlatformFont.Builder(b.duplicate()) else PlatformFont.Builder(ctx.resources, res))
            .setWeight(weight.coerceIn(1, 1000)).apply { if (axes != null) setFontVariationSettings(axes) }.build()
    }.getOrNull()

    private fun fallbacks(ctx: Context, w: Int): List<PlatformFont?> = listOf(
        font(ctx, R.font.noto_serif_latin, w, "'wght' $w"),
        font(ctx, if (w >= 600) R.font.nanum_myeongjo_bold else R.font.nanum_myeongjo, w),
        font(ctx, R.font.noto_serif_thai, w, "'wght' $w"),
        font(ctx, R.font.noto_naskh_arabic, w, "'wght' ${w.coerceAtMost(700)}"),
        font(ctx, R.font.noto_serif_hebrew, w, "'wght' $w"),
        font(ctx, R.font.noto_serif_devanagari, w, "'wght' $w"),
        font(ctx, R.font.noto_emoji, w, "'wght' ${w.coerceIn(300, 700)}"),
        font(ctx, R.font.noto_symbols2, 400),
        font(ctx, R.font.noto_symbols, w, "'wght' ${w.coerceIn(100, 900)}"),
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
            chain(ctx, font(ctx, R.font.noto_serif_sc_vf, w, "'wght' $w"), w, fallbacks(ctx, w)) ?: legacy(ctx, R.font.noto_serif_sc_vf, w)
        }
    }

    /** The pixel font (C, D): Fusion Pixel first, then the serif chain for anything it lacks. */
    fun pixel(ctx: Context): Typeface = synchronized(cache) {
        cache.getOrPut("pixel") {
            chain(ctx, font(ctx, R.font.fusion_pixel_12, 400), 400, listOf(font(ctx, R.font.noto_serif_sc_vf, 400, "'wght' 400")) + fallbacks(ctx, 400))
                ?: legacy(ctx, R.font.fusion_pixel_12, 400)
        }
    }

    /** Android 8 and 9: the single bundled font, weight applied by the platform. */
    private fun legacy(ctx: Context, res: Int, w: Int): Typeface {
        val base = ctx.resources.getFont(res)
        return if (Build.VERSION.SDK_INT >= 28) Typeface.create(base, w, false) else Typeface.create(base, if (w >= 600) Typeface.BOLD else Typeface.NORMAL)
    }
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
