package ink.music.ui

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The names under the icons of 我的 in English, on narrow phones: two lines at most, and no word broken in the middle. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(InternalComposeUiApi::class)
class EntryNameTest {
    private val names = listOf("Local music", "Downloads", "Recently played", "Listening time", "Listening ranking", "My cloud")

    @Test @Config(sdk = [35], qualifiers = "en-w360dp-h640dp-xhdpi", instrumentedPackages = ["ink.music.own.entry"]) fun narrow() = check("360")
    @Test @Config(sdk = [35], qualifiers = "en-w392dp-h700dp-xhdpi", instrumentedPackages = ["ink.music.own.entry"]) fun usual() = check("392")

    private fun check(name: String) {
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(32))
        for (theme in ThemeId.entries) {
            val fake = FakeBackend(clock = android.os.SystemClock::elapsedRealtime, latencyMs = 0)
            runBlocking { fake.settings.update { AppSettings(theme = theme, language = AppLanguage.EN) } }
            val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics, fake.playback, fake.downloads,
                fake.settings, fake.comments, local = fake.local, sources = fake.sources)
            val held = Robolectric.buildActivity(ComponentActivity::class.java)
                .also { it.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }.setup().visible()
            val activity = held.get()
            activity.setContent { InkMusicApp(b, entrance = false, nav = androidx.compose.runtime.remember { Nav(listOf(Route.Library)) }) }
            val window = activity.window.decorView
            val picture = android.graphics.Bitmap.createBitmap(window.resources.displayMetrics.widthPixels, window.resources.displayMetrics.heightPixels, android.graphics.Bitmap.Config.ARGB_8888)
            repeat(30) { Thread.sleep(2); shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); if (it % 4 == 1) window.draw(android.graphics.Canvas(picture)) }
            java.io.File(System.getProperty("shots.dir"), "entry_${name}_$theme.png").apply { parentFile!!.mkdirs() }.outputStream()
                .use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            val root = find(window)!!.semanticsOwner.unmergedRootSemanticsNode
            val seen = mutableListOf<String>()
            val places = mutableListOf<androidx.compose.ui.geometry.Rect>()
            val heights = mutableMapOf<String, Float>()
            fun look(node: SemanticsNode) {
                node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text?.takeIf { it in names }?.let { heights[it] = node.boundsInRoot.height; seen += it }
                val laid = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid)
                laid.firstOrNull()?.let { l ->
                    val text = l.layoutInput.text.text
                    if (text in names) {
                        assertFalse("$theme $text is cut", l.multiParagraph.didExceedMaxLines || (0 until l.lineCount).any(l::isLineEllipsized))
                        val x = node.positionInRoot.x; val lines = 0 until l.lineCount
                        places += androidx.compose.ui.geometry.Rect(x + lines.minOf(l::getLineLeft), node.positionInRoot.y, x + lines.maxOf(l::getLineRight), node.positionInRoot.y + l.size.height)
                        for (line in 0 until l.lineCount - 1) assertTrue("$theme $text", text[l.getLineEnd(line) - 1] == ' ')
                    }
                }
                node.children.forEach(::look)
            }
            look(root)
            // (the pixel font of C and D says nothing of its lines: two would be over 24 dp high)
            assertTrue("$theme $heights", heights.getValue("Downloads") < 48f)
            assertTrue("$theme: $seen", seen.containsAll(names.take(4)))
            // each name is clear of the next
            places.sortedBy { it.left }.zipWithNext { a, b -> assertTrue("$theme $a $b", b.left - a.right >= 4f) }
            held.pause().stop().destroy(); shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }
    private fun find(view: View): ViewRootForTest? = view as? ViewRootForTest ?: (view as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
}
