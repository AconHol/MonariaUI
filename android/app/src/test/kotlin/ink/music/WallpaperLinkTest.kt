package ink.music

import android.graphics.Color
import ink.music.core.model.LyricLine
import ink.music.core.model.Lyrics
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WallpaperLinkTest {
    private val red = Color.rgb(200, 40, 40)
    private val blue = Color.rgb(40, 60, 190)
    private val white = Color.rgb(250, 250, 250)

    private fun cover(vararg parts: Pair<Int, Int>) = parts.flatMap { (c, n) -> List(n) { c } }.toIntArray()

    @Test fun aColourOnAWhiteCoverComesFirst() =
        assertEquals(red, WallpaperLink.mainColors(cover(white to 900, red to 300))!![0])

    @Test fun theSecondColourIsClearlyDifferent() =
        assertArrayEquals(intArrayOf(red, blue), WallpaperLink.mainColors(cover(red to 600, Color.rgb(180, 40, 40) to 500, blue to 300)))

    @Test fun aGreyCoverStaysGrey() {
        val grey = Color.rgb(120, 120, 120)
        assertArrayEquals(intArrayOf(grey, grey), WallpaperLink.mainColors(cover(grey to 1600)))
    }

    @Test fun lyricsCarryTheTranslationOfTheirOwnLine() {
        val p = WallpaperLink.pack(Lyrics(listOf(LyricLine(9000, 1000, "two", null), LyricLine(1000, 1000, " one ", null), LyricLine(12000, 0, "", null)),
            listOf(LyricLine(9180, 0, "二", null)), emptyList(), false)) // sources differ a little in time
        assertArrayEquals(intArrayOf(1000, 9000, 12000), p.starts)
        assertArrayEquals(arrayOf("one", "two", ""), p.lines)
        assertArrayEquals(arrayOf("", "二", ""), p.translations)
    }

    @Test fun pureMusicHasNoLines() =
        assertEquals(0, WallpaperLink.pack(Lyrics(listOf(LyricLine(0, 0, "纯音乐，请欣赏", null)), null, emptyList(), true)).lines.size)

    @Test fun nothingToSeeGivesNoColours() {
        assertNull(WallpaperLink.mainColors(IntArray(0)))
        assertNull(WallpaperLink.mainColors(cover(Color.TRANSPARENT to 100)))
    }
}
