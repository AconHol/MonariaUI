package ink.music.ui

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import ink.music.ui.theme.markArtworkInk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkTransitionColorTest {
    private val paper = 0xffeeeea0.toInt()
    private val old = Color(0xffec3018)
    private val next = Color(0xff13bde8)
    private val toner = Color.Black.copy(alpha = 254f / 255f)
    private val bounds = Rect(2f, 2f, 22f, 18f)

    @Test fun replayAfterOldAndNewCompositeKeepsBothColorsAndDoesNotMarkHoles() {
        val legacy = transition(markLast = false)
        assertEquals("Source-side alpha markers are flattened when composited", 255, legacy.getPixel(7, 6) ushr 24)
        assertEquals("The second moving layer also flattens the marker", 255, legacy.getPixel(13, 6) ushr 24)

        val final = transition(markLast = true)
        val red = final.getPixel(7, 6)
        val cyan = final.getPixel(13, 6)
        assertEquals(254, red ushr 24)
        assertEquals(254, cyan ushr 24)
        assertTrue(((red ushr 16) and 255) > 4 * (red and 255))
        // This pixel contains 80% cyan over red. Preserve its actual mixed RGB,
        // not an arbitrarily large blue/red ratio that assumes fully opaque cyan.
        assertTrue((cyan and 255) > 2 * ((cyan ushr 16) and 255))
        for (shift in listOf(0, 8, 16)) {
            val before = (legacy.getPixel(13, 6) ushr shift) and 255
            val after = (cyan ushr shift) and 255
            assertTrue("Marking alpha must not bleach either artwork", kotlin.math.abs(before - after) <= 2)
        }
        assertEquals("A clipped opening in the rim is still paper", paper, final.getPixel(19, 6))
        assertEquals("No mark in the frame around the artwork", paper, final.getPixel(1, 6))
        assertEquals("Do not mark nearby controls outside the artwork", 0xff282828.toInt(), final.getPixel(25, 6))
    }

    private fun transition(markLast: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(28, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(paper) }
        val canvas = Canvas(android.graphics.Canvas(bmp))
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(28f, 20f)) {
            drawRect(Color(0xff282828), Offset(24f, 4f), Size(3f, 5f))
            val art: DrawScope.() -> Unit = {
                drawRect(old, Offset(4f, 3f), Size(10f, 12f))
                drawRect(next, Offset(9f, 3f), Size(9f, 12f), alpha = .8f)
            }
            if (markLast) {
                art()
                markArtworkInk(bounds) { art() }
            } else {
                val androidCanvas = canvas.nativeCanvas
                val checkpoint = androidCanvas.saveLayer(2f, 2f, 22f, 18f, null)
                art()
                drawRect(toner, Offset(2f, 2f), Size(20f, 16f), blendMode = BlendMode.DstIn)
                androidCanvas.restoreToCount(checkpoint)
            }
        }
        return bmp
    }
}
