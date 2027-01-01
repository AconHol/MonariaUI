package ink.music.ui

import android.app.Activity
import android.view.View
import ink.music.ui.theme.WindowKeeper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindowKeeperTest {
    private var asked = 0
    private val root: View = Robolectric.buildActivity(Activity::class.java).setup().visible().get().window.decorView
    private var shown = true
    private val keeper = WindowKeeper(root, { shown }) { asked++ }
    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    @Test fun `a window that draws is left alone`() {
        repeat(40) { keeper.onPreDraw(); keeper.onDraw(); pass(16) }
        pass(2000)
        assertEquals(0, asked)
    }

    @Test fun `one picture not drawn, and nothing after it, is enough`() {
        keeper.onPreDraw(); keeper.onDraw(); pass(300)
        keeper.onPreDraw(); pass(WindowKeeper.LOOK_MS + 1)
        assertEquals(1, asked)
        keeper.onPreDraw(); keeper.onDraw(); pass(3000)
        assertEquals(1, asked)
    }

    @Test fun `it asks again while nothing is drawn, not at every picture`() {
        repeat(125) { keeper.onPreDraw(); pass(16) }  // 2 s
        assertEquals(4, asked)
    }

    @Test fun `out of sight it waits until it is seen again`() {
        shown = false
        keeper.onPreDraw(); pass(2000)
        assertEquals(0, asked)
        shown = true
        keeper.onPreDraw(); pass(WindowKeeper.LOOK_MS + 1)
        assertEquals(1, asked)
    }

    @Test fun `a window that is gone is not asked for`() {
        val away = WindowKeeper(View(root.context), { shown }) { asked++ }
        away.onPreDraw(); pass(2000)
        assertEquals(0, asked)
    }
}
