package ink.music.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.ExperimentalTextApi
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.core.model.Transition

/**
 * Fonts (design-spec section 3). Everything is bundled; no system font is used for app text.
 * A prints in Noto Serif SC; C and D draw with the Fusion Pixel 12 px font through [PixelText].
 */
object InkFonts {
    /** Noto Serif SC with the full fallback chain (Fonts.kt), weights 400 to 700. */
    val serif: FontFamily = chainFamily(pixel = false)
    /**
     * "The theme's body font". A separate instance (compared by identity) that InkText resolves per theme:
     * serif on A, the pixel font on C and D. Used directly (text fields), it renders the serif.
     */
    val sans: FontFamily = chainFamily(pixel = false)
    /** Fusion Pixel 12 px (with fallbacks) as a normal font, for text fields; [PixelText] draws it cell by cell. */
    val pixelCjk: FontFamily = chainFamily(pixel = true)
    val pixel: FontFamily = FontFamily(Font(R.font.silkscreen))
    val term: FontFamily = FontFamily(Font(R.font.vt323))
}

/** Everything a screen needs to know about the glass it is drawn on. */
@Immutable
data class InkStyle(
    val theme: ThemeId,
    val palette: Palette,
    val backlight: Boolean,
    val coverTint: Boolean,
    val transition: Transition,
    val partialRefresh: Boolean,
    /** E-ink optimisation in effect: no animation, slow ticks, periodic full refresh. */
    val eink: Boolean = false,
    /** "True screen" simulation (settings, Android 13+). */
    val trueScreen: Boolean = false,
    /** A: the toner texture also covers pictures (settings: 图片墨色). */
    val inkOnImages: Boolean = false,
    /** C and D draw icons on their pixel grid (settings: 图标风格). */
    val pixelIcons: Boolean = false,
    /** v7 settings: e-ink invert flash on changes, two-tone shadows and blurs, pictures revealing as they load. */
    val einkFlash: Boolean = true,
    val dither: Boolean = true,
    val imageReveal: Boolean = true,
    /** v10: A swaps elements by letting the ink scatter and gather into the new one (settings: 墨迹消散). */
    val inkMorph: Boolean = true,
    /** v12: A content dissolves at the bar edges instead of being cut; a little motion blur; real-device simulation. */
    val edgeDissolve: Boolean = true,
    val motionBlur: Boolean = false,
    val deviceSim: Boolean = false,
    /** v14: C's panel shows colour pixels (pictures in colour under true screen) instead of gray levels only. */
    val lcdColor: Boolean = false,
) {
    val isA get() = theme == ThemeId.A
    val isC get() = theme == ThemeId.C
    val isD get() = theme == ThemeId.D
    /** C title-bar background and D faceplate line colour. */
    val titleBar: Color get() = if (backlight) Color(0xFFE3EEF2) else Color(0xFFC9CCC4)
    val faceLine: Color get() = if (backlight) Color(0xFF4E5D61) else Color(0xFF5E6155)
    val accent: Color get() = Color(0xFFC2521D)
    val headFont: FontFamily get() = if (isA) InkFonts.serif else InkFonts.sans
    /** A real font for places that cannot use InkText (text fields, rich text). */
    val textFamily: FontFamily get() = if (isA) InkFonts.serif else InkFonts.pixelCjk
    /** How a font pixel looks on this glass (C, D). */
    val cell: Cell get() = if (isD) Cell.Dot else Cell.Grid
    /** Animations off entirely: the A "no effect" option. */
    val instant: Boolean get() = eink || (isA && transition == Transition.NONE)

    companion object {
        fun of(s: AppSettings, einkDetected: Boolean = false) = InkStyle(
            theme = s.theme,
            palette = paletteOf(s.theme, s.backlight && s.theme != ThemeId.A),
            backlight = s.backlight && s.theme != ThemeId.A,
            coverTint = s.coverTint,
            transition = s.transition,
            partialRefresh = s.partialRefresh,
            eink = s.eink == ink.music.core.model.EinkMode.ON || (s.eink == ink.music.core.model.EinkMode.AUTO && einkDetected),
            trueScreen = s.trueScreen && trueScreenSupported,
            inkOnImages = s.inkOnImages,
            pixelIcons = s.theme != ThemeId.A && s.iconStyle == ink.music.core.model.IconStyle.THEME,
            einkFlash = s.einkFlash, dither = s.ditherEffects, imageReveal = s.imageReveal, inkMorph = s.inkMorph, edgeDissolve = s.edgeDissolve, motionBlur = s.motionBlur, deviceSim = s.deviceSim, lcdColor = s.lcdColor,
        )
    }
}

val LocalInk = staticCompositionLocalOf { InkStyle.of(AppSettings()) }

@Composable
fun InkTheme(settings: AppSettings, einkDetected: Boolean = false, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalInk provides InkStyle.of(settings, einkDetected), content = content)
}
