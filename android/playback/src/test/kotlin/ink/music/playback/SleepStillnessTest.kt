package ink.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepStillnessTest {
    @Test fun stillnessPublishesDeadlineThenStops() {
        val detector = SleepStillness(0, detectMs = 15_000, confirmMs = 30_000, moveThreshold = 1f)
        assertFalse(detector.sample(0, 0f, 0f, 9f))
        assertFalse(detector.advance(14_999))
        assertNull(detector.stopAtElapsedMs)

        assertFalse(detector.advance(15_000))
        assertEquals(45_000L, detector.stopAtElapsedMs)
        assertFalse(detector.sample(25_000, 0f, .8f, 9f))
        assertFalse(detector.advance(44_999))
        assertTrue(detector.advance(45_000))
    }

    @Test fun movementAfterVerdictClearsDeadlineAndStartsDetectionOver() {
        val detector = SleepStillness(0, detectMs = 15_000, confirmMs = 30_000, moveThreshold = 1f)
        detector.sample(0, 0f, 0f, 9f)
        assertTrue(detector.sample(12_000, 0f, 0f, 8f))
        assertFalse(detector.advance(15_000))
        assertNull(detector.stopAtElapsedMs)

        assertFalse(detector.advance(27_000))
        assertEquals(57_000L, detector.stopAtElapsedMs)
        assertTrue(detector.sample(54_000, -2f, 0f, 8f))
        assertNull(detector.stopAtElapsedMs)
        assertFalse(detector.advance(57_000))
        assertNull(detector.stopAtElapsedMs)

        assertFalse(detector.advance(69_000))
        assertEquals(99_000L, detector.stopAtElapsedMs)
        assertTrue(detector.advance(99_000))
    }

    @Test fun samplesInsideThrottleWindowDoNotMoveTheBaseline() {
        val detector = SleepStillness(0, detectMs = 15_000, confirmMs = 30_000, moveThreshold = 1f)
        detector.sample(0, 0f, 0f, 9f)
        assertFalse(detector.sample(999, 0f, 0f, 7f))
        assertTrue(detector.sample(1_000, 0f, 0f, 7f))
        assertEquals(16_000L, detector.nextCheckMs)
    }
}
