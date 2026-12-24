package ink.music.ui

import ink.music.core.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRowsTest {
    @Test fun switchingSourcesRejectsOldResultsEvenForTheSameKeywordAndCategory() {
        val request = SearchRequest("rain", SearchType.TRACK, 1, "QQ")
        val rows = SearchRows(request, emptyList())
        assertFalse(rows.belongsTo(request.copy(source = "KUGOU"), "rain"))
    }

    @Test fun aPreviousResultCannotReceiveTouchesAfterSwitchingBack() {
        val original = SearchRequest("rain", SearchType.TRACK, 1)
        val result = SearchRows(original, emptyList())
        assertTrue(result.belongsTo(original, "rain"))
        assertFalse(result.belongsTo(original.copy(type = SearchType.ARTIST, generation = 2), "rain"))
        assertFalse(result.belongsTo(original.copy(generation = 3), "rain"))
    }

    @Test fun editingTheQueryDisablesOutgoingResultTouchesImmediately() {
        val request = SearchRequest("rain", SearchType.TRACK, 1)
        val result = SearchRows(request, emptyList())
        assertFalse(result.belongsTo(request, "rains"))
        assertFalse(result.belongsTo(request, ""))
    }

    @Test fun continuationAppendsDeduplicatesAndKeepsPlaybackOrder() {
        val request = SearchRequest("rain", SearchType.TRACK, 1)
        val first = SearchRows(request, listOf(song(1), song(2)), "2")
        val second = first.append("2", Page(listOf(song(2), song(3), song(4)), "5"))
        assertEquals(listOf(1L, 2L, 3L, 4L), second.tracks.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), second.trackIndices)
        assertEquals(2, second.recentStart)
        assertEquals("5", second.next)
        assertSame(second, second.append("2", Page(listOf(song(9)), "3")))
        val end = second.append("5", Page(listOf(song(5)), null))
        assertNull(end.next)
        assertSame(end, end.append("5", Page(listOf(song(9)), null)))
    }

    @Test fun cursorCyclesTerminateWithoutRepeatingRequests() {
        val request = SearchRequest("rain", SearchType.TRACK, 1)
        val first = SearchRows(request, listOf(song(1)), "1")
        val second = first.append("1", Page(listOf(song(2)), "2"))
        val end = second.append("2", Page(listOf(song(3)), "1"))
        assertNull(end.next)
        assertEquals(listOf(1L, 2L, 3L), end.tracks.map { it.id })
    }

    private fun song(id: Long) = SearchHit.T(
        Track(id, "song $id", emptyList(), AlbumRef(10L, "album", null), 1_000,
            Fee.FREE, Quality.STANDARD, true, null),
    )
}
