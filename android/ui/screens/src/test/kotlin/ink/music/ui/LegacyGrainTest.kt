package ink.music.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import ink.music.ui.theme.LegacyGrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Before Android 13 pictures and texts change grain by grain by blending alone (LegacyGrain): every pixel is all in or
 * all out (a marked picture's alpha 254 stays 254, never in between), the arriving one's grains come exactly where the
 * leaving one's go (no pixel both, none neither), and more of them as the change goes on.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LegacyGrainTest {
    private val n = 96
    private val marked = Color.argb(254, 200, 40, 30)

    private fun masked(keep: Float, inv: Boolean, punch: Boolean = false): Bitmap =
        Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            c.drawColor(marked, PorterDuff.Mode.SRC)
            if (punch) LegacyGrain.punch(c, 0f, 0f, n.toFloat(), n.toFloat(), keep, inv, 1.4f)
            else LegacyGrain.mask(c, 0f, 0f, n.toFloat(), n.toFloat(), keep, inv, 1.4f)
        }

    @Test fun grainsAreWholeAndComplementary() {
        var last = -1
        for (v in listOf(0f, .1f, .25f, .5f, .62f, .9f, 1f)) {
            val arriving = masked(v, inv = false)          // visible where the noise is under v
            val leaving = masked(1f - v, inv = true)       // visible where it is over v
            var shown = 0
            for (y in 0 until n) for (x in 0 until n) {
                val a = arriving.getPixel(x, y); val b = leaving.getPixel(x, y)
                for (c in listOf(a, b)) assertTrue("whole or gone at ($x,$y), v $v: ${Integer.toHexString(c)}", c == marked || Color.alpha(c) == 0)
                assertTrue("exactly one of the two at ($x,$y), v $v", (a == marked) != (b == marked))
                if (a == marked) shown++
            }
            assertTrue("more of the new one as it goes on ($shown after $last)", shown >= last)
            if (v == 0f) assertEquals("none of it at the start", 0, shown)
            if (v == 1f) assertEquals("all of it at the end", n * n, shown)
            last = shown
        }
    }

    /** The other way round (punch, then the old drawn DstOver): exactly the leaving grains of the old, the new elsewhere. */
    @Test fun punchedHolesTakeTheOldExactly() {
        val newer = Color.argb(255, 30, 60, 190)
        for (p in listOf(.2f, .7f)) {
            val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            c.drawColor(newer, PorterDuff.Mode.SRC)
            LegacyGrain.punch(c, 0f, 0f, n.toFloat(), n.toFloat(), 1f - p, false, 1.4f)
            c.drawRect(0f, 0f, n.toFloat(), n.toFloat(), Paint().apply { color = marked; xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OVER) })
            val leaving = masked(1f - p, inv = false)
            for (y in 0 until n) for (x in 0 until n) {
                val want = if (leaving.getPixel(x, y) == marked) marked else newer
                assertEquals("at ($x,$y), p $p", want, b.getPixel(x, y))
            }
        }
    }
}
