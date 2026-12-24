package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.core.testing.FakeBackend
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.LocalInk
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The "true screen" setting per theme, and the font chain on every script we expect in song titles. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class TrueScreenShots {
    private fun shot(theme: ThemeId, name: String, stack: List<Route>) {
        val fake = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() }, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(theme = theme, trueScreen = true, language = ink.music.core.model.AppLanguage.ZH) } }
        fake.playback.toggle()
        val b = Backend(
            fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources,
        )
        captureRoboImage(System.getProperty("shots.dir") + "/true_${theme}_$name.png") { InkMusicApp(b, entrance = false, nav = androidx.compose.runtime.remember { Nav(stack) }) }
    }
    @Test fun panels() {
        for (t in ThemeId.entries) { shot(t, "home", listOf(Route.Home)); shot(t, "player", listOf(Route.Home, Route.Player)) }
        shot(ThemeId.D, "search", listOf(Route.Search)); shot(ThemeId.D, "lyrics", listOf(Route.Home, Route.Player, Route.Lyrics))
    }

    @Test fun scripts() = captureRoboImage(System.getProperty("shots.dir") + "/font_scripts.png") {
        val lines = listOf("简体中文 繁體中文 龘𠀀", "日本語 ひらがな カタカナ", "한국어 노래 제목", "Tiếng Việt · Français · Español",
            "Русский · Ελληνικά", "ภาษาไทย · العربية · עברית · हिन्दी", "😀🎵🌙 ★ ♪ ♫ ▶ ✓ ☂")
        Column(Modifier.background(androidx.compose.ui.graphics.Color.White).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in ThemeId.entries) InkTheme(AppSettings(theme = t)) {
                Column(Modifier.fillMaxWidth().background(LocalInk.current.palette.bg).padding(10.dp)) {
                    lines.forEach { Txt(it, 15.sp, weight = if (it.startsWith("简")) FontWeight.Bold else FontWeight.Normal, maxLines = 2) }
                }
            }
        }
    }
}
