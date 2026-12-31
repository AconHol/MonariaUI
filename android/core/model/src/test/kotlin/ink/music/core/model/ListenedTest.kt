package ink.music.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ListenedTest {
    private val song = Track(5, "a", emptyList(), AlbumRef(0, "", null), 0, Fee.FREE, Quality.LOSSLESS, true, null)

    @Test fun aStretchIsCutAtTheHour() {
        val from = 100 * HOUR_MS + 50 * 60_000L
        val parts = ListenedStretch(from, 80 * 60_000L, song, counts = true).byHour()
        assertEquals(listOf(10L, 60L, 10L), parts.map { it.ms / 60_000 })
        assertEquals(listOf(from, 101 * HOUR_MS, 102 * HOUR_MS), parts.map { it.at })
        assertEquals(listOf(true, false, false), parts.map { it.counts })   // one listen, counted once
        assertEquals(1, ListenedStretch(100 * HOUR_MS, HOUR_MS, song, false).byHour().size)
        // each part has its own piece of the song, and all are of the same play
        val fast = ListenedStretch(from, 20 * 60_000L, song, true, offset = 8 * HOUR_MS, from = 60_000, to = 41 * 60_000L).byHour()
        assertEquals(listOf(1L to 21L, 21L to 41L), fast.map { it.from / 60_000 to it.to / 60_000 })
        assertEquals(setOf(from - 8 * HOUR_MS), fast.map { it.play }.toSet())
    }

    @Test fun anHourKnowsItsDay() {
        val h = ListenedHour(20_000L * 24 + 23, 1)
        assertEquals(20_000L, h.day); assertEquals(23, h.hourOfDay)
    }
}
