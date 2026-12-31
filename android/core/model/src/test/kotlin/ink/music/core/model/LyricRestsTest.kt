package ink.music.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LyricRestsTest {
    private fun line(from: Long, lasts: Long, text: String = "一二三四五六", words: List<LyricWord>? = null) = LyricLine(from, lasts, text, words)
    private fun lyrics(vararg lines: LyricLine) = Lyrics(lines.toList(), null, emptyList(), false)

    @Test fun dotsLightThreeTwoAndOneSecondBeforeTheFirstLine() {
        val ly = lyrics(line(20_000, 4_000), line(24_000, 4_000))
        fun lit(ms: Long) = ly.restAt(ms)?.step(ms)
        assertEquals(0, lit(0)); assertEquals(0, lit(16_999))
        assertEquals(1, lit(17_000)); assertEquals(1, lit(17_999))
        assertEquals(2, lit(18_000)); assertEquals(3, lit(19_000)); assertEquals(3, lit(19_999))
        assertNull(lit(20_000))
    }

    @Test fun aShortIntroCountsFasterButStillEndsWithTheLine() {
        val rest = lyrics(line(2_000, 3_000)).restAt(0)!!
        assertEquals(listOf(0, 1, 2, 3), listOf(0L, 500L, 1_000L, 1_999L).map(rest::step))
    }

    @Test fun nothingIsCountedWhenTheFirstLineStartsAtOnce() = assertNull(lyrics(line(0, 3_000), line(3_000, 3_000)).restAt(0))

    @Test fun anInterludeWaitsAMomentAfterTheLastWordAndEndsWithTheNextLine() {
        val words = listOf(LyricWord(10_000, 1_000, "一"), LyricWord(11_000, 1_500, "二"))
        val ly = lyrics(line(10_000, 20_000, "一二", words), line(30_000, 4_000))
        assertNull(ly.restAt(12_600)); assertNull(ly.restAt(13_900))
        val rest = ly.restAt(14_000)!!
        assertEquals(1, rest.next); assertEquals(30_000, rest.toMs)
        assertEquals(0, rest.step(26_000)); assertEquals(3, rest.step(29_500))
    }

    @Test fun theShortestInterludeStillWaitsBeforeItsFirstDot() {
        val rest = lyrics(line(0, 4_000), line(10_000, 3_000)).interludeAfter(0)!!
        assertEquals(5_500, rest.fromMs); assertEquals(0, rest.step(6_000)); assertEquals(1, rest.step(7_000))
    }

    @Test fun aLineWithItsOwnEndIsTakenAtItsWord() {
        assertNotNull(lyrics(line(0, 4_000), line(12_000, 3_000)).interludeAfter(0))
        assertNull(lyrics(line(0, 4_000), line(8_000, 3_000)).interludeAfter(0))
    }

    @Test fun withoutAnEndOnlyAGapNoLineCouldFillCounts() {
        // the length of a line in most plain LRC files: up to the next one
        assertNull(lyrics(line(0, 9_000), line(9_000, 9_000)).interludeAfter(0))
        assertNull(lyrics(line(0, 16_000, "一二三四五六七八九十一二三四五六"), line(16_000, 4_000)).interludeAfter(0))
        assertNotNull(lyrics(line(0, 25_000), line(25_000, 4_000)).interludeAfter(0))
    }

    @Test fun anotherVoiceStillSingingHoldsTheInterludeBack() {
        val held = line(0, 20_000, "啊", listOf(LyricWord(0, 20_000, "啊")))
        val ly = lyrics(held, line(1_000, 2_000), line(24_000, 4_000))
        assertNull(ly.interludeAfter(1))
    }

    @Test fun nothingComesAfterTheLastLine() = assertNull(lyrics(line(0, 3_000)).restAt(60_000))
}
