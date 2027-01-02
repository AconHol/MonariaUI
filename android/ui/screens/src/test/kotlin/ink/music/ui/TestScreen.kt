package ink.music.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.time.Duration
import org.junit.Assert.*
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer

/** A page on a screen of 360 x 900 that is drawn, read and touched. For tests with [WakingApplication]. */
internal class TestScreen(val view: android.view.ViewGroup) {
    private val canvas = Canvas(Bitmap.createBitmap(360, 900, Bitmap.Config.ARGB_8888))
    fun pass(ms: Int) = repeat(ms / 20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)); Thread.sleep(1); view.draw(canvas) }
    fun nodes(): List<SemanticsNode> {
        fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
        val root = generateSequence(view as android.view.View) { (it as? android.view.ViewGroup)?.getChildAt(0) }.first { it is RootForTest } as RootForTest
        return all(root.semanticsOwner.unmergedRootSemanticsNode)
    }
    fun shown() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    fun until(what: String, ready: () -> Boolean) {
        // (the demo backend takes real time to answer)
        val end = System.nanoTime() + 15_000_000_000
        while (!ready()) { if (System.nanoTime() > end) fail("$what: ${shown()}"); pass(40); Thread.sleep(4) }
    }
    fun press(name: String, held: () -> Boolean = { true }) {
        val at = nodes().last { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } || name in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.boundsInRoot.center
        val now = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, at.x, at.y, 0)); pass(60); until("held") { held() }
        view.dispatchTouchEvent(MotionEvent.obtain(now, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, at.x, at.y, 0)); pass(60)
    }
}

internal fun onScreen(b: Backend, content: @Composable () -> Unit, test: TestScreen.() -> Unit) {
    ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    try {
        activity.get().setContent { CompositionLocalProvider(LocalBackend provides b) { content() } }
        TestScreen(activity.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).apply { pass(200); test() }
    } finally { activity.pause().stop().destroy() }
}
