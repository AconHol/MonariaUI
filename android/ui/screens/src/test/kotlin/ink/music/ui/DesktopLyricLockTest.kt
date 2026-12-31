package ink.music.ui

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import ink.music.core.model.AppSettings
import ink.music.core.model.EinkMode
import ink.music.core.testing.FakeBackend
import java.time.Duration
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

/** 桌面歌词锁定: the key in the strip's own menu keeps it where it is; the same key lets it go. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// its own sandbox: Compose has one dispatcher for all tests in one, and what this leaves in it would hold up the others
@Config(sdk = [35], instrumentedPackages = ["ink.music.lyric.sandbox"])
@OptIn(InternalComposeUiApi::class)
class DesktopLyricLockTest {
    private fun root(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) root(view.getChildAt(i))?.let { return it }
        return null
    }
    private fun find(node: SemanticsNode, label: String): SemanticsNode? =
        if (node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true) node
        else node.children.firstNotNullOfOrNull { find(it, label) }

    @Test fun theMenusKeyLocksAndUnlocks() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(eink = EinkMode.ON, einkFlash = false, partialRefresh = false) } }
        Lang.en = false
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { check(it.get(), fake) }
    }

    private fun passFrames(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun check(activity: ComponentActivity, fake: FakeBackend) {
        var moved = 0
        activity.setContent { DesktopLyricView(fake.playback, fake.lyrics, fake.settings, onMove = { _, dy -> moved += dy }, onClose = {}) }
        passFrames(600)
        val view = root(activity.window.decorView) as View
        var at = 0L
        fun touch(action: Int, x: Float, y: Float) {
            if (action == MotionEvent.ACTION_DOWN) at = SystemClock.uptimeMillis()
            MotionEvent.obtain(at, SystemClock.uptimeMillis(), action, x, y, 0).also { view.dispatchTouchEvent(it); it.recycle() }
            passFrames(16)
        }
        fun tap(x: Float, y: Float) { touch(MotionEvent.ACTION_DOWN, x, y); touch(MotionEvent.ACTION_UP, x, y); passFrames(400) }
        val x = view.width / 2f; val y = 20f
        fun drag(): Int { moved = 0; touch(MotionEvent.ACTION_DOWN, x, y); for (i in 1..10) touch(MotionEvent.ACTION_MOVE, x, y + i * 20); touch(MotionEvent.ACTION_UP, x, y + 200); passFrames(100); return moved }
        fun key(label: String) = find((view as ViewRootForTest).semanticsOwner.rootSemanticsNode, label)
        fun press(label: String) { val b = key(label)!!.boundsInRoot; tap(b.center.x, b.center.y) }

        assertTrue("free to move at first", drag() > 100)
        assertNull(key("锁定位置"))
        tap(x, y)
        assertNotNull("a tap opens the menu", key("锁定位置"))
        press("锁定位置")
        assertTrue(fake.settings.settings.value.desktopLyricsLocked)
        assertNotNull(key("解除锁定"))
        passFrames(4_500)                                       // the menu goes by itself
        assertEquals("locked: it stays", 0, drag())
        if (key("解除锁定") == null) tap(x, y)                    // (a finger that ends on the strip opens the menu by itself)
        press("解除锁定")
        assertEquals(false, fake.settings.settings.value.desktopLyricsLocked)
        passFrames(4_500)
        assertTrue("free again", drag() > 100)
    }
}
