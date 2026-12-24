package ink.music.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ErosionFallCoverTest {
    private val red = 0xffdd2020.toInt()
    private val blue = 0xff2044dd.toInt()
    private val paper = 0xff989382.toInt()

    private fun art(key: String, color: Int) = FallInk(key, Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
        eraseColor(color)
        setHasAlpha(false)
    })

    private fun frame(from: FallInk?, to: FallInk?, progress: Float, time: Float = 0f, grains: Boolean = false, mark: Boolean = false,
                      gravity: Offset = Offset(0f, 1f)): Bitmap {
        val dst = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        dst.eraseColor(paper)
        val painter = CoverErosionPainter()
        val canvas = android.graphics.Canvas(dst)
        canvas.save()
        canvas.translate(24f, 24f)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(canvas), Size(192f, 192f)) {
            with(painter) { paint(from, to, progress, time, grains, 1f, null, mark, gravity = gravity) }
        }
        canvas.restore()
        return dst
    }

    @Test fun cornersRevealPageAndNoNewColourAppearsUntilItArrives() {
        val old = art("cover/A", red)
        val next = art("cover/B", blue)
        val first = frame(old, next, 0f)
        val mid = frame(old, next, .5f)
        val end = frame(old, next, 1f)
        for (b in listOf(first, mid, end)) {
            for (x in listOf(24, 215)) for (y in listOf(24, 215)) assertEquals(paper, b.getPixel(x, y))
        }
        assertEquals(red, first.getPixel(120, 90))
        assertEquals(blue, mid.getPixel(120, 80))
        assertEquals(red, mid.getPixel(120, 170))
        assertEquals(blue, end.getPixel(120, 170))
        for (y in 0 until end.height) for (x in 0 until end.width) assertNotEquals(red, end.getPixel(x, y))
    }

    @Test fun rimMovesWithoutAmbientParticlesAndParticlesAreColouredLikeArtwork() {
        val cover = art("cover/A", red)
        val still = frame(null, cover, 1f)
        val movingRim = frame(null, cover, 1f, .55f)
        val shedding = frame(null, cover, 1f, .55f, grains = true)
        assertFalse(still.sameAs(movingRim))
        assertEquals(red, movingRim.getPixel(120, 120))
        var extended = 0
        for (y in 0 until shedding.height) for (x in 0 until shedding.width) {
            if ((x < 24 || y < 24 || x > 215 || y > 215) && shedding.getPixel(x, y) == red) extended++
        }
        assertTrue("Ink should actually fall outside the original art", extended > 0)
    }

    @Test fun tonerMarkerNeverMarksThePaperOrATransparentImage() {
        val full = frame(null, art("opaque", red), 1f, mark = true)
        assertEquals(paper, full.getPixel(24, 24))
        assertEquals(254, full.getPixel(120, 120) ushr 24)
        val opaquePng = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(red) }
        assertTrue(opaquePng.hasAlpha())
        val flagged = frame(null, FallInk("opaque-png", opaquePng), 1f, mark = true)
        assertEquals(254, flagged.getPixel(120, 120) ushr 24)
        val alpha = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val clear = frame(null, FallInk("transparent", alpha), 1f, mark = true)
        assertEquals(paper, clear.getPixel(120, 120))
    }

    @Test fun lowerSilhouetteAndFallingFrontChangeShapeAtFrameScale() {
        val first = List(31) { erosionDepth(21, 2, (it + 1) / 32f, .410f) }
        val next = List(31) { erosionDepth(21, 2, (it + 1) / 32f, .426f) }
        val delta = next.zip(first) { b, a -> b - a }
        assertTrue(delta.any { it > .003f } && delta.any { it < -.003f })
        assertTrue(delta.all { kotlin.math.abs(it) < .028f })
        for (i in 0..32) {
            val x = i / 32f
            assertTrue(erosionFront(0f, x, 21, .4f) < 0f)
            assertTrue(erosionFront(1f, x, 21, .4f) > 1f)
        }
        val cover = art("cover/A", red)
        assertFalse(frame(null, cover, 1f, .410f).sameAs(frame(null, cover, 1f, .426f)))
    }

    @Test fun coverSwitchFollowsScreenGravityAndPreservesBothColours() {
        val old = art("warm", red)
        val next = art("cold", blue)
        val right = frame(old, next, .5f, gravity = coverGravity(1f, 0f))
        assertEquals(blue, right.getPixel(75, 120))
        assertEquals(red, right.getPixel(165, 120))
        val left = frame(old, next, .5f, gravity = coverGravity(-1f, 0f))
        assertEquals(red, left.getPixel(75, 120))
        assertEquals(blue, left.getPixel(165, 120))
        val up = frame(old, next, .5f, gravity = coverGravity(0f, -1f))
        assertEquals(red, up.getPixel(120, 75))
        assertEquals(blue, up.getPixel(120, 165))
        assertTrue(coverGravity(0f, 0f).y > 0f)
        val p = Offset(79f, 133f)
        val oblique = ErosionAxes(coverGravity(.5f, -.85f))
        val uv = oblique.coordinates(p, 192f, 192f)
        val recovered = oblique.point(uv.x, uv.y, 192f, 192f)
        assertTrue((recovered - p).getDistance() < .001f)
    }

    @Test fun detachedGrainMovesOffPaperOnlyWhenNeeded() {
        val light = Color(0xffeee9df)
        val dark = Color(0xff222324)
        assertEquals(light, separateDetachedInk(light, light, 0f))
        assertEquals(dark, separateDetachedInk(dark, light, 1f))
        val escapedLight = separateDetachedInk(light, light, 1f)
        val escapedDark = separateDetachedInk(dark, dark, 1f)
        assertTrue(escapedLight.red < light.red && escapedLight.red > light.red - .16f)
        assertTrue(escapedDark.red > dark.red && escapedDark.red < dark.red + .16f)
        assertEquals(light.alpha, escapedLight.alpha)
        assertEquals(dark.alpha, escapedDark.alpha)
    }


    @Test fun profileIsBoundedAndHasGravityNotConstantVelocity() {
        for (edge in 0..3) for (i in 0..32) {
            assertTrue(erosionDepth(21, edge, i / 32f, .2f) in .11f..1.4f)
        }
        assertTrue(erosionDepth(21, 0, .55f, .2f) != erosionDepth(21, 0, .55f, .7f))
        assertTrue(erosionDepth(21, 0, .55f, .2f) != erosionDepth(22, 0, .55f, .2f))
        assertEquals(0f, coverFallOffset(0f, 30f), 0f)
        assertEquals(7.5f, coverFallOffset(.5f, 30f), .001f)
        assertEquals(30f, coverFallOffset(1f, 30f), 0f)
        assertEquals(144, coverInkCrop(512, 224).first.x)
    }
}
