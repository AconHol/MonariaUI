package ink.music.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class QualityChoiceTest {
    private fun playing(platform: Platform, quality: Quality? = Quality.LOSSLESS, fromFile: Boolean = false) = PlaybackState(
        queue = listOf(Track(if (platform == Platform.LOCAL) -5 else 5, "a", emptyList(), AlbumRef(0, "", null), 0, Fee.FREE, Quality.LOSSLESS, true, null)), index = 0, context = null,
        isPlaying = true, isBuffering = false, positionMs = 0, positionAtElapsedMs = 0, speed = 1f, durationMs = 0, bufferedMs = 0,
        repeat = RepeatMode.ALL, sleepTimerEndsAtElapsedMs = null, quality = quality, error = null, fromFile = fromFile).canChooseQuality

    @Test fun aSongPlayingItsOwnFileHasNothingToChoose() {
        assertEquals(false, playing(Platform.LOCAL, fromFile = true))
        assertEquals(false, playing(Platform.LOCAL, quality = null))      // not known yet: no key that goes away again
        assertEquals(true, playing(Platform.LOCAL))                       // the local account plays an online recording of it
    }

    @Test fun onlineSongsKeepTheChoice() {
        assertEquals(true, playing(Platform.NETEASE))
        assertEquals(true, playing(Platform.NETEASE, quality = null))
        assertEquals(true, playing(Platform.NETEASE, fromFile = true))    // downloaded
    }
}
