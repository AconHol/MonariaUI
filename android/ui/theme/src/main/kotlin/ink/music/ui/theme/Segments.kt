package ink.music.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp

/** Seven-segment glyphs from the style samples: 20x36 units per digit, 6 units for a colon. */
private val SEG = mapOf(
    'a' to "M4.5 1h11l-2 3h-7z", 'b' to "M17.5 2.5v13.2l-2-1.6V5.3z", 'c' to "M17.5 20.3v13.2l-2-2.8V21.9z",
    'd' to "M4.5 35h11l-2-3h-7z", 'e' to "M2.5 20.3v13.2l2-2.8V21.9z", 'f' to "M2.5 2.5v13.2l2-1.6V5.3z", 'g' to "M4 18l2-1.6h8l2 1.6-2 1.6H6z",
).mapValues { PathParser().parsePathString(it.value).toPath() }

private val Z_DIAGONAL = PathParser().parsePathString("M13.9 5.5h3L6.1 30.5h-3z").toPath()

private val DIGITS = mapOf(
    '0' to "abcdef", '1' to "bc", '2' to "abged", '3' to "abgcd", '4' to "fgbc", '5' to "afgcd", '6' to "afgedc",
    'A' to "abcefg", 'Z' to "ad",
    '7' to "abc", '8' to "abcdefg", '9' to "abcdfg", '-' to "g", ' ' to "",
)

/** Power-on self test: every segment and legend lit (D entrance). */
val LocalSelfTest = androidx.compose.runtime.compositionLocalOf { false }

fun segWidthUnits(text: String) = text.sumOf { if (it == ':') 6.0 else 22.0 }.toFloat() + 2f

/**
 * Segment digits. Unlit segments stay faintly visible (7.5%), like a real LCD.
 * [colonOn] blinks the colon; [allOn] lights everything (power-on self test).
 */
@Composable
fun SegText(text: String, height: Dp, modifier: Modifier = Modifier, color: Color = LocalInk.current.palette.fg,
            colonOn: Boolean = true, allOn: Boolean = LocalSelfTest.current) {
    val wu = segWidthUnits(text)
    Canvas(modifier.height(height).width(height * (wu / 36f))) {
        val k = size.height / 36f
        scale(k, pivot = Offset.Zero) {
            var x = 0f
            for (ch in text) {
                if (ch == ':') {
                    val c = if (colonOn || allOn) color else color.copy(alpha = .075f)
                    drawRect(c, Offset(x, 10f), androidx.compose.ui.geometry.Size(3f, 3f))
                    drawRect(c, Offset(x - 1.2f, 23f), androidx.compose.ui.geometry.Size(3f, 3f))
                    x += 6f; continue
                }
                val on = DIGITS[ch] ?: ""
                withTransform({ translate(x, 0f); transform(skewX(-6f)) }) {
                    for ((k2, p) in SEG) drawPath(p, if (allOn || k2 in on) color else color.copy(alpha = .075f))
                    if (ch == 'Z') drawPath(Z_DIAGONAL, color)
                }
                x += 22f
            }
        }
    }
}

private fun skewX(deg: Float) = androidx.compose.ui.graphics.Matrix().apply {
    values[androidx.compose.ui.graphics.Matrix.SkewX] = kotlin.math.tan(Math.toRadians(deg.toDouble())).toFloat()
}
