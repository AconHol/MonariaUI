package ink.music.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import ink.music.core.testing.FakeBackend
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 用户变量: what a plugin asks for is typed, kept when 保存 is tapped, and a password is not readable until asked. */
@RunWith(RobolectricTestRunner::class)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w360dp-h800dp-mdpi")
class SourceVariablesTest {
    private val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
    private val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics, fake.playback,
        fake.downloads, fake.settings, fake.comments, fake.local, fake.sources)

    @Test fun whatIsTypedIsKept() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent { CompositionLocalProvider(LocalBackend provides b) { SourceVariablesPage(Nav(), "catalog") } }
        val view = activity.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
        val canvas = Canvas(Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888))
        fun settle() = repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40)); Thread.sleep(2); if (it % 4 == 1) view.draw(canvas) }
        fun nodes(): List<SemanticsNode> {
            fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
            val root = generateSequence(view as android.view.View) { (it as? android.view.ViewGroup)?.getChildAt(0) }.first { it is RootForTest } as RootForTest
            return all(root.semanticsOwner.unmergedRootSemanticsNode)
        }
        fun fields() = nodes().filter { SemanticsActions.SetText in it.config }
        fun shown() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        fun type(field: Int, text: String) { fields()[field].config[SemanticsActions.SetText].action!!(AnnotatedString(text)); settle() }
        fun tap(text: String) {
            val at = nodes().last { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }.boundsInRoot.center
            val now = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, at.x, at.y, 0)); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
            view.dispatchTouchEvent(MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, at.x, at.y, 0)); settle()
        }
        fun password() = fields()[2].config[SemanticsProperties.EditableText].text
        settle()
        assertTrue(shown().toString(), shown().containsAll(listOf("示例曲库", "服务器地址", "用户名", "密码", "显示", "保存")))
        tap("保存"); assertEquals("nothing to keep yet", emptyMap<String, String>(), b.sources.variables("catalog"))

        type(0, " https://dav.invalid/music "); type(2, "pa ss ")
        assertEquals("••••••", password())
        tap("显示"); assertEquals("pa ss ", password())
        assertEquals("only 保存 keeps it", emptyMap<String, String>(), b.sources.variables("catalog"))
        tap("保存")
        assertEquals(mapOf("url" to "https://dav.invalid/music", "password" to "pa ss "), b.sources.variables("catalog"))
        assertTrue("已保存" in shown())

        type(0, ""); type(2, ""); tap("保存")
        assertEquals("taken back", emptyMap<String, String>(), b.sources.variables("catalog"))
        activity.pause().stop().destroy()
    }
}
