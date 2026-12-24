package ink.music.ui

import android.graphics.Typeface
import android.text.TextPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricCardLayoutTest {
    private val paint = TextPaint().apply { textSize = 30f; typeface = Typeface.MONOSPACE }

    @Test fun lyricWrapsAcrossTwoLinesWithoutOverflow() {
        val layout = cardTextLayout("The first line turns into a second line", paint, 400)
        assertEquals(2, layout.lineCount)
        for (row in 0 until layout.lineCount) assertTrue(layout.getLineWidth(row) <= 400f)
        assertEquals(0, layout.getEllipsisCount(1))
    }

    @Test fun oversizeTitleEllipsizesOnOneLine() {
        val layout = cardTextLayout("Very long song title with a lot more words than will fit", paint, 210, maxLines = 1)
        assertEquals(1, layout.lineCount)
        assertTrue(layout.getEllipsisCount(0) > 0)
    }
}
