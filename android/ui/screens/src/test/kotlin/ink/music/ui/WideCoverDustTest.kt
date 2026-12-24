package ink.music.ui

import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import ink.music.core.model.AppSettings
import ink.music.core.model.AudioPulse
import ink.music.core.model.EinkMode
import ink.music.core.testing.FakeBackend
import ink.music.ui.theme.InkTheme
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The actual wide player mounts the shared particle effect only when enabled. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WideCoverDustTest {
    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi")
    fun landscape() = checkCorona(WindowKind.Landscape)

    @Test @Config(sdk = [35], qualifiers = "w1032dp-h712dp-xhdpi")
    fun tablet() = checkCorona(WindowKind.Tablet)

    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi")
    fun classicBorderlessKeepsCorona() = checkCorona(WindowKind.Landscape, borderless = true)

    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi")
    fun fallingErosionDoesNotDrawClassicCoronaOnTop() =
        checkCorona(WindowKind.Landscape, borderless = true, erosion = true)

    private fun checkCorona(kind: WindowKind, borderless: Boolean = false, erosion: Boolean = false) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val looper = shadowOf(Looper.getMainLooper())
        for (enabled in listOf(false, true)) {
            val settings = AppSettings(eink = EinkMode.OFF, imageReveal = false, inkMorph = false, coverDust = enabled,
                coverDustBorderless = borderless, coverDustErosion = erosion)
            val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
            runBlocking { fake.settings.update { settings } }
            val b = Backend(
                fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
                fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources,
            )
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
                val activity = controller.get()
                activity.setContent {
                    val nav = remember { Nav(listOf(Route.Home, Route.Player)) }
                    CompositionLocalProvider(LocalBackend provides b, LocalNav provides nav, LocalWindow provides kind) {
                        InkTheme(settings) { WidePlayerA(nav, lyricsFocus = false) }
                    }
                }
                looper.idleFor(350, TimeUnit.MILLISECONDS)
                val view = activity.window.decorView
                assertTrue("The test window must be laid out", view.width > view.height && view.height > 0)
                // The corona (framed: CoverDust; borderless 经典日冕: the cover's own shader) holds the pulse while
                // mounted and drops it when disposed; 冲蚀下落 sheds its grains without it, as it always has.
                assertEquals("The wide player must honour the dust setting", enabled && !erosion, AudioPulse.wanted)
            }
            looper.idleFor(96, TimeUnit.MILLISECONDS)
            assertFalse("Leaving the wide player must release the pulse", AudioPulse.wanted)
        }
    }
}
