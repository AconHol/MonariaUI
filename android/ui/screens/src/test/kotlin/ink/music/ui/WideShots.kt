package ink.music.ui

import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.core.testing.FakeBackend
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Landscape phone and tablet screenshots in all three themes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WideShots {
    private fun shot(theme: ThemeId, name: String, stack: List<Route>) {
        val fake = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() }, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(theme = theme) } }
        fake.playback.toggle()
        val b = Backend(
            fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources,
        )
        captureRoboImage(System.getProperty("shots.dir") + "/$name.png") { InkMusicApp(b, entrance = false, nav = androidx.compose.runtime.remember { Nav(stack) }) }
    }
    private val pages = mapOf("home" to listOf(Route.Home), "player" to listOf(Route.Home, Route.Player), "lyrics" to listOf(Route.Home, Route.Player, Route.Lyrics))
    private fun all(prefix: String) = ThemeId.entries.forEach { t -> pages.forEach { (n, s) -> shot(t, "${prefix}_${t}_$n", s) } }

    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi") fun landscape() = all("land")
    @Test @Config(sdk = [35], qualifiers = "w1032dp-h712dp-xhdpi") fun tablet() = all("tab")
    @Test @Config(sdk = [35], qualifiers = "w820dp-h860dp-xhdpi")
    fun narrowTabletTerminal() {
        for (page in listOf("player", "lyrics")) shot(ThemeId.C, "narrow_C_$page", pages.getValue(page))
    }
}
