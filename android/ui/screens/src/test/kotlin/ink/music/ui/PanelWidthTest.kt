package ink.music.ui

import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.EinkMode
import ink.music.core.model.LyricLine
import ink.music.core.model.LyricWord
import ink.music.core.model.ThemeId
import ink.music.core.testing.FakeBackend
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 播放侧栏宽度, and the lyric line on the pages that show the cover. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PanelWidthTest {
    private fun shot(theme: ThemeId, name: String, stack: List<Route>, scale: Float = 1f) {
        val fake = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() }, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(theme = theme, eink = EinkMode.OFF, sidePanelTablet = scale, sidePanelLandscape = scale) } }
        fake.playback.seekTo(13_600)
        if (fake.playback.state.value.isPlaying) fake.playback.toggle()      // (seeking plays on; a picture is taken once nothing moves)
        val b = Backend(
            fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources,
        )
        captureRoboImage(System.getProperty("shots.dir") + "/$name.png") { InkMusicApp(b, entrance = false, nav = androidx.compose.runtime.remember { Nav(stack) }) }
    }
    private fun widths(prefix: String, themes: List<ThemeId>) = themes.forEach { t -> for (v in listOf(.8f, 1f, 1.5f)) shot(t, "${prefix}_${t}_${(v * 100).toInt()}", listOf(Route.Home), v) }

    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi") fun landscape() = widths("panel_land", ThemeId.entries)
    @Test @Config(sdk = [35], qualifiers = "w1032dp-h712dp-xhdpi") fun tablet() {
        widths("panel_tab", listOf(ThemeId.A, ThemeId.C))
        for (t in ThemeId.entries) shot(t, "panel_page_tab_$t", listOf(Route.Settings, Route.PanelWidth), 1.2f)
    }
    @Test @Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi") fun phone() {
        for (t in ThemeId.entries) { shot(t, "panel_page_$t", listOf(Route.Settings, Route.PanelWidth), 1.2f); shot(t, "cover_line_$t", if (t == ThemeId.D) listOf(Route.Home) else listOf(Route.Home, Route.Player)) }
    }

    @Test fun thePagesKeepTheirRoom() {
        assertEquals(PANEL_MOST, panelMost(WindowKind.Tablet, false, 1200.dp), 0f)
        // a tablet held upright, 600 dp wide: the panel's own width is already all there is
        assertEquals(1f, panelMost(WindowKind.Tablet, false, 600.dp), 0f)
        val most = panelMost(WindowKind.Landscape, false, 640.dp)
        assertTrue(640.dp - railWidth(WindowKind.Landscape) - panelBase(WindowKind.Landscape, false) * most >= 239.9.dp)
    }

    @Test fun aWiderPanelHasALargerCoverWhereItFits() {
        val own = panelBase(WindowKind.Tablet, false)
        assertEquals(200.dp, panelCover(WindowKind.Tablet, own, 700.dp))
        assertEquals(200.dp, panelCover(WindowKind.Tablet, own * PANEL_LEAST, 700.dp))
        assertEquals(300.dp, panelCover(WindowKind.Tablet, own * PANEL_MOST, 900.dp))
        assertEquals(200.dp, panelCover(WindowKind.Tablet, own * PANEL_MOST, 540.dp))
        assertEquals(96.dp, panelCover(WindowKind.Landscape, panelBase(WindowKind.Landscape, false) * PANEL_MOST, 340.dp))
    }

    @Test fun aRepeatedLineStartsOver() {
        fun line(at: Long, words: Boolean) = LyricLine(at, 1000, "啦啦", if (words) listOf(LyricWord(at, 500, "啦"), LyricWord(at + 500, 500, "啦")) else null)
        LyricPrefs.wordByWord = true
        assertNotEquals(line(0, true).changeKey(), line(1000, true).changeKey())
        assertEquals(line(0, false).changeKey(), line(1000, false).changeKey())
        assertEquals("" , (null as LyricLine?).changeKey() ?: "")
    }
}
