package ink.music.ui

import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.SongSort
import ink.music.core.model.ThemeId
import ink.music.core.testing.FakeBackend
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phone screenshots of every main page in all three themes, rendered on the JVM (no device needed). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
class AppShots {
    private fun shot(theme: ThemeId, name: String, stack: List<Route>, menu: Boolean = false, english: Boolean = false, sort: SongSort? = null) {
        val fake = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() }, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(theme = theme, language = if (english) ink.music.core.model.AppLanguage.EN else ink.music.core.model.AppLanguage.ZH,
            songSorts = sort?.let { mapOf(11L to it) }.orEmpty()) } }
        fake.playback.toggle() // paused: keeps the frame clock idle so the test can settle
        val b = Backend(
            fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources,
        )
        captureRoboImage(System.getProperty("shots.dir") + "/${theme}_$name.png") { InkMusicApp(b, entrance = false, nav = androidx.compose.runtime.remember { Nav(stack).apply { if (sort != null) sortList = 11; if (menu) menuTrack = ink.music.core.testing.SampleData.tracks[4] } }) }
    }

    private val song = ink.music.core.testing.SampleData.tracks[4]
    private val pages = mapOf(
        "home" to listOf(Route.Home), "player" to listOf(Route.Home, Route.Player), "lyrics" to listOf(Route.Home, Route.Player, Route.Lyrics),
        "library" to listOf(Route.Library), "search" to listOf(Route.Search), "playlist" to listOf(Route.Home, Route.Playlist(-101, "通勤路上")),
        "settings" to listOf(Route.Library, Route.Settings), "about" to listOf(Route.Library, Route.Settings, Route.About),
        "artist" to listOf(Route.Home, song.artists.first().let { Route.Artist(it.id, it.name) }), "album" to listOf(Route.Home, song.album.let { Route.Album(it.id, it.name) }),
        "downloads" to listOf(Route.Library, Route.Downloads),
        "comments" to listOf(Route.Home, Route.Player, Route.Comments(song.id, song.name)),
    )
    @Test fun english() {
        for (t in ThemeId.entries) listOf("home" to listOf(Route.Home), "player" to listOf(Route.Home, Route.Player), "settings" to listOf(Route.Library, Route.Settings))
            .forEach { (n, st) -> shot(t, "en_$n", st, english = true) }
    }
    @Test fun orders() { for (t in ThemeId.entries) shot(t, "playlist_order", listOf(Route.Home, Route.Playlist(-101, "通勤路上")), sort = SongSort.TITLE) }
    @Test fun a() { pages.forEach { (n, s) -> shot(ThemeId.A, n, s) }; shot(ThemeId.A, "menu", listOf(Route.Home, Route.Playlist(-101, "通勤路上")), menu = true) }
    @Test fun c() { pages.forEach { (n, s) -> shot(ThemeId.C, n, s) }; shot(ThemeId.C, "menu", listOf(Route.Home, Route.Playlist(-101, "通勤路上")), menu = true) }
    @Test fun d() { pages.forEach { (n, s) -> shot(ThemeId.D, n, s) }; shot(ThemeId.D, "menu", listOf(Route.Home, Route.Playlist(-101, "通勤路上")), menu = true) }
}
