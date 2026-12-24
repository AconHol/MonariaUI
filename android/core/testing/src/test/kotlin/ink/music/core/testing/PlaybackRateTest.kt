package ink.music.core.testing

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackRateTest {
    @Test fun changingTempoPreservesElapsedMediaPositionAndPause() = runTest {
        var now = 1_000L
        val player = FakePlayback({ now }, backgroundScope)
        val start = player.state.value.positionMs
        now += 500
        player.setPlaybackRate(2f)
        assertEquals(start + 500L, player.state.value.positionMs)
        assertEquals(2f, player.state.value.speed, 0f)
        now += 1_000
        player.toggle()
        val paused = player.state.value.positionMs
        assertEquals(start + 2_500L, paused)
        now += 500
        player.setPlaybackRate(0.25f)
        assertEquals(paused, player.state.value.positionMs)
        assertEquals(0.25f, player.playbackRate.value, 0f)
    }

    @Test fun rateSurvivesSeekAndTrackChangeAndRejectsNonfiniteInput() = runTest {
        val player = FakePlayback({ 1_000L }, backgroundScope)
        player.setPlaybackRate(9f)
        player.seekTo(42_000L)
        assertEquals(42_000L, player.state.value.positionMs)
        player.next()
        assertEquals(0f, player.state.value.speed, 0f)
        assertEquals(4f, player.playbackRate.value, 0f)
        player.setPlaybackRate(Float.NaN)
        assertEquals(4f, player.playbackRate.value, 0f)
    }
}
