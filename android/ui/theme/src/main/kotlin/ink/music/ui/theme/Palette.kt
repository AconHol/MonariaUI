package ink.music.ui.theme

import androidx.compose.ui.graphics.Color
import ink.music.core.model.ThemeId

/** Screen colours from docs/design-spec.md section 2. */
data class Palette(val bg: Color, val fg: Color, val mu: Color, val mu2: Color, val ln: Color, val fa: Color)

fun paletteOf(theme: ThemeId, backlight: Boolean): Palette = when (theme) {
    ThemeId.A -> Palette(Color(0xFFECEBE6), Color(0xFF191919), Color(0xFF6E6D68), Color(0xFFA5A39D), Color(0xFFC4C2BB), Color(0xFFDCDAD3))
    ThemeId.C -> fgAlpha(if (backlight) Color(0xFFD8E6EC) else Color(0xFFC4C7BF), Color(0xFF1E2125), .72f, .44f, .30f, .13f)
    ThemeId.D -> if (backlight) fgAlpha(Color(0xFFD0E4E7), Color(0xFF0F171A), .70f, .42f, .28f, .12f)
                 else fgAlpha(Color(0xFFC3C7B8), Color(0xFF171A10), .70f, .42f, .28f, .12f)
}

private fun fgAlpha(bg: Color, fg: Color, mu: Float, mu2: Float, ln: Float, fa: Float) =
    Palette(bg, fg, fg.copy(alpha = mu), fg.copy(alpha = mu2), fg.copy(alpha = ln), fg.copy(alpha = fa))
