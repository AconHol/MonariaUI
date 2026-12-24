package ink.music.playback

import ink.music.core.model.AlbumRef
import ink.music.core.model.Fee
import ink.music.core.model.Quality
import ink.music.core.model.Track
import ink.music.core.model.Unavailable
import org.junit.Assert.assertEquals
import org.junit.Test

class FmTracksTest {
    @Test fun appendsFirstPlayableOccurrenceInServerOrder() {
        val batch = listOf(track(4), track(3), track(9, false), track(2), track(3), track(9))
        assertEquals(listOf(3L, 2L, 9L), freshFmTracks(batch, setOf(4L)).map { it.id })
    }

    @Test fun noNewPlayableTracksDoesNotGrowQueue() {
        assertEquals(emptyList<Track>(), freshFmTracks(listOf(track(1), track(2, false)), setOf(1L)))
    }

    private fun track(id: Long, playable: Boolean = true) = Track(
        id, "track $id", emptyList(), AlbumRef(0, "", null), 180_000, Fee.FREE, Quality.STANDARD,
        playable, if (playable) null else Unavailable.NO_COPYRIGHT,
    )
}
