package ink.music.ui

import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import ink.music.core.model.AppSettings
import ink.music.core.model.EinkMode
import ink.music.core.model.ThemeId
import ink.music.core.testing.FakeBackend
import ink.music.ui.theme.InkTheme
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(InternalComposeUiApi::class)
class WideQueueTest {
    private fun composeRoot(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) composeRoot(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun find(node: SemanticsNode, description: String): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true) return node
        return node.children.firstNotNullOfOrNull { find(it, description) }
    }

    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi")
    fun landscapeRemovesOnlyTheSelectedQueueItem() = checkQueue(WindowKind.Landscape)

    @Test @Config(sdk = [35], qualifiers = "w820dp-h860dp-xhdpi")
    fun narrowTabletShowsQueueOnlyOnPlayer() {
        checkQueue(WindowKind.Tablet)
        checkQueue(WindowKind.Tablet, lyrics = true)
    }

    private fun checkQueue(kind: WindowKind, lyrics: Boolean = false) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
        // Exercise the pane endpoints without depending on a continuous native frame clock in Robolectric.
        val settings = AppSettings(theme = ThemeId.C, eink = EinkMode.ON, einkFlash = false, partialRefresh = false, imageReveal = false)
        runBlocking { fake.settings.update { settings } }
        fake.playback.toggle()
        val b = Backend(
            fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources,
        )
        val nav = Nav(listOf(Route.Home, Route.Player) + if (lyrics) listOf(Route.Lyrics) else emptyList())
        val before = fake.playback.state.value
        val other = before.queue[1]
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setContent {
                CompositionLocalProvider(LocalBackend provides b, LocalNav provides nav, LocalWindow provides kind) {
                    InkTheme(settings) { TuiPlayer(nav, lyricsFocus = nav.top == Route.Lyrics) }
                }
            }
            fun settle() = shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
            settle()
            val root = checkNotNull(composeRoot(activity.window.decorView))
            val label = tx("移除") + " " + other.name
            fun remove() = find(root.semanticsOwner.unmergedRootSemanticsNode, label)
            if (lyrics) {
                assertNull("Lyrics mode should remove the queue from the wide layout", remove())
                return@use
            }
            assertNotNull(remove())
            val action = checkNotNull(remove()?.config?.getOrNull(SemanticsActions.OnClick)?.action)
            assertTrue(action())
            val after = fake.playback.state.value
            assertEquals(before.queue.filterIndexed { index, _ -> index != 1 }, after.queue)
            assertEquals(before.current?.id, after.current?.id)
        }
    }
}
