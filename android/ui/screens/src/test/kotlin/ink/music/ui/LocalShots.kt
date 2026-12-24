package ink.music.ui

import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppLanguage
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

/** What this branch shows differently: the catalog and source settings, importing, and the app before any plugin is in. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
class LocalShots {
    private fun shot(theme: ThemeId, name: String, stack: List<Route>, setup: suspend FakeBackend.() -> Unit = {}, nav: Nav.() -> Unit = {}) {
        clearMemo()
        val fake = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() }, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(theme = theme, language = AppLanguage.ZH) }; fake.setup() }
        fake.playback.toggle()
        val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources)
        captureRoboImage(System.getProperty("shots.dir") + "/local_${theme}_$name.png") {
            InkMusicApp(b, entrance = false, nav = androidx.compose.runtime.remember { Nav(stack).apply(nav) })
        }
    }

    private fun all(t: ThemeId) {
        shot(t, "settings_sources", listOf(Route.Settings, Route.SettingsSection("sources")))
        shot(t, "import", listOf(Route.Library, Route.ImportPlaylist))
        shot(t, "library", listOf(Route.Library))
        shot(t, "home", listOf(Route.Home))
        shot(t, "about", listOf(Route.Settings, Route.About))
        shot(t, "menu", listOf(Route.Home)) { menuTrack = SampleData.tracks[4] }
        val bare: suspend FakeBackend.() -> Unit = { sources.setEnabled("catalog", false) }
        shot(t, "bare_home", listOf(Route.Home), bare)
        shot(t, "bare_search", listOf(Route.Search), bare)
        shot(t, "bare_import", listOf(Route.Library, Route.ImportPlaylist), bare)
        shot(t, "bare_sources", listOf(Route.Settings, Route.SettingsSection("sources")), bare)
    }

    @Test fun a() = all(ThemeId.A)
    @Test fun c() = all(ThemeId.C)
    @Test fun d() = all(ThemeId.D)
}
