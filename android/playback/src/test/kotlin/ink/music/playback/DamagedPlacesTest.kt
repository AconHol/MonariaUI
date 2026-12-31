package ink.music.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class DamagedPlacesTest {
    private val places = DamagedPlaces()

    @Test fun eachFailureGoesFurtherUntilTheSongIsGivenUp() {
        var at = 60_000L
        val went = generateSequence { places.after("a", at, 200_000)?.also { at = it } }.take(9).toList()
        assertEquals(listOf(60_500L, 61_500L, 63_500L, 67_500L, 75_500L), went)
    }

    @Test fun aPlaceFurtherOnStartsAgain() {
        assertEquals(10_500L, places.after("a", 10_000, 200_000))
        assertEquals(11_500L, places.after("a", 10_500, 200_000))
        assertEquals(90_500L, places.after("a", 90_000, 200_000))     // played on for a while
        assertEquals(5_500L, places.after("a", 5_000, 200_000))       // gone back
        assertEquals(500L, places.after("b", 0, 0))                   // another song, its length not known
    }

    @Test fun nothingIsLeftAtTheEnd() = assertEquals(null, places.after("a", 199_000, 200_000))
}
