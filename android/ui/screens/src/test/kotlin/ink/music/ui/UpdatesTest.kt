package ink.music.ui

import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import ink.music.core.contract.AppUpdates
import ink.music.core.contract.NewVersion
import ink.music.core.contract.UpdateStatus
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.ui.theme.InkTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 检查更新: when the drawer comes by itself, and that its rows open the links. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w450dp-h900dp-xhdpi")
class UpdatesTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val new = NewVersion("9.9.9", "https://github.com/x/releases/tag/v9.9.9", "https://github.com/x/releases/download/v9.9.9/a.apk")
    private val title = txf("发现新版本 %s", "9.9.9")

    private inner class Known(offer: Boolean) : AppUpdates {
        override val found = MutableStateFlow(if (offer) new else null)
        override val status = MutableStateFlow(UpdateStatus.NONE)
        override val auto = MutableStateFlow(true)
        var said: NewVersion? = null; var opens = 0
        override fun setAuto(on: Boolean) { auto.value = on }
        override fun opened() = found.value.takeIf { said == null }.also { opens++ }
        override fun shown(new: NewVersion) { said = new }
        override suspend fun check() { found.value = new }
    }

    private fun page(updates: Known, nav: Nav = Nav(), test: (ComponentActivity) -> Unit) {
        Updates.sheet = false
        compose.mainClock.autoAdvance = false
        val f = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
        val b = Backend(f.auth, f.user, f.discover, f.playlists, f.catalog, f.search, f.lyrics, f.playback, f.downloads, f.settings, f.comments, f.local, f.sources, updates)
        val settings = AppSettings(theme = ThemeId.A, eink = EinkMode.ON, einkFlash = false, imageReveal = false)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            controller.get().setContent {
                CompositionLocalProvider(LocalBackend provides b, LocalNav provides nav) {
                    InkTheme(settings) { Box(Modifier.fillMaxSize()) { Column { UpdateRows() }; UpdateHost(nav) } }
                }
            }
            test(controller.get())
        }
    }

    private fun run(ms: Long) = compose.mainClock.advanceTimeBy(ms)
    private fun has(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) { compose.onNodeWithText(text).performClick(); run(1_000) }

    @Test fun offeredOnOpeningAndTheDownloadOpensInTheBrowser() = Known(true).let { updates -> page(updates) { activity ->
        run(1_000); assertFalse("not while the app is still coming in", has(title))
        run(1_000); assertTrue(has(title)); assertEquals(new, updates.said)
        tap(tx("下载安装包"))
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action); assertEquals(new.file, intent.dataString)
        assertFalse(has(title))
    } }

    @Test fun notOverAPageInUse() = Known(true).let { updates -> page(updates, Nav(listOf(Route.Home, Route.Player))) {
        run(3_000); assertEquals(1, updates.opens); assertFalse(has(title)); assertNull("left for the next time", updates.said)
    } }

    @Test fun checkingByHandSaysWhatItFoundAndALinkNothingOpensIsCopied() = page(Known(false)) { activity ->
        run(3_000); assertFalse(has(title))
        tap(tx("检查更新")); assertTrue(has(title)); assertTrue(has("9.9.9"))
        shadowOf(activity.application).checkActivities(true)
        tap(tx("查看更新内容"))
        assertTrue(has(title)); assertTrue(has(tx("没有可以打开链接的应用，链接已复制")))
        assertEquals(new.page, activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString())
        tap(tx("取消")); assertFalse(has(title))
    }
}
