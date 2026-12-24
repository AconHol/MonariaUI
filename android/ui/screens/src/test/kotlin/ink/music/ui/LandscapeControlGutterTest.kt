package ink.music.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeControlGutterTest {
    @Test fun typicalPhoneLandscapeMakesRoomBelowTheWholeControlRow() {
        assertEquals(20.dp, landscapeControlGutter(320.dp))
        assertEquals(20.dp, landscapeControlGutter(380.dp))
    }

    @Test fun shortSafeViewportKeepsAGutterWithoutSpendingTheWholeLyricArea() {
        assertEquals(8.dp, landscapeControlGutter(210.dp))
        assertTrue(landscapeControlGutter(300.dp) in 8.dp..20.dp)
    }
}
