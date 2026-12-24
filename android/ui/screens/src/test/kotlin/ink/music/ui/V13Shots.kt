package ink.music.ui

import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.core.testing.FakeBackend
import ink.music.core.testing.SampleData
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** v13 screens: music memories, sleep timer, library, the home sections (tall window). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
class V13Shots {
    private fun shot(theme: ThemeId, name: String, stack: List<Route>, setup: suspend FakeBackend.() -> Unit = {}, nav: Nav.() -> Unit = {}) {
        val fake = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() }, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(theme = theme, language = ink.music.core.model.AppLanguage.ZH) }; fake.setup() }
        fake.playback.toggle()
        val b = Backend(
            fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources,
        )
        captureRoboImage(System.getProperty("shots.dir") + "/v13_${theme}_$name.png") {
            InkMusicApp(b, entrance = false, nav = androidx.compose.runtime.remember { Nav(stack).apply(nav) })
        }
    }

    private fun all(t: ThemeId) {
        shot(t, "memory", listOf(Route.Home, Route.Player)) { memoryTrack = SampleData.tracks[4] }
        shot(t, "sleep", listOf(Route.Home, Route.Player)) { sheetSleep = true }
        shot(t, "library", listOf(Route.Library))
    }

    @Test fun a() = all(ThemeId.A)
    @Test fun c() = all(ThemeId.C)
    @Test fun d() = all(ThemeId.D)

    @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    @Test fun tallHome() { for (t in ThemeId.entries) shot(t, "home_tall", listOf(Route.Home)) }
}
