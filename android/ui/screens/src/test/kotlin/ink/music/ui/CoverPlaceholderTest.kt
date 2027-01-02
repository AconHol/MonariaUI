package ink.music.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.LocalInk
import java.io.File
import java.net.ServerSocket
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What a cover shows without a picture: it moves only while one is on its way, and can be seen on a dark bar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w100dp-h100dp-xhdpi")
class CoverPlaceholderTest {
    private val address = mutableStateOf<String?>(null)

    private fun on(theme: ThemeId, test: (see: () -> List<Int>, pass: (Int) -> Unit) -> Unit) {
        address.value = null
        // (left alone, Robolectric plays a whole animation at once)
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activity.get().setContent { InkTheme(AppSettings(theme = theme)) { Box(Modifier.background(LocalInk.current.palette.fg)) { Cover(address.value, 100.dp) } } }
            val view = activity.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
            val picture = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
            fun see(): List<Int> { view.draw(Canvas(picture)); return IntArray(200 * 200).also { picture.getPixels(it, 0, 200, 0, 0, 200, 200) }.toList() }
            fun pass(ms: Int) = repeat(ms / 20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)); Thread.sleep(1); see() }
            pass(400); test(::see, ::pass)
        } finally { activity.pause().stop().destroy() }
    }

    private fun light(color: Int) = (Color.red(color) + Color.green(color) + Color.blue(color)) / 3
    private fun file(color: Int?): String {
        val file = File.createTempFile("cover", ".png").apply { deleteOnExit() }
        if (color == null) file.delete() else file.outputStream().use { out ->
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return "file://" + file.path
    }

    @Test fun itLiesStillWithoutAPictureAndShowsOnADarkBar() {
        for (theme in ThemeId.entries) on(theme) { see, pass ->
            val first = see(); pass(600)
            assertEquals("$theme moves", first, see())
            assertTrue("$theme: as dark as the bar", light(first[3 * 200 + 3]) > 120)
            assertTrue("$theme: no disc", first.map(::light).let { all -> all.max() - all.min() } > 25)
        }
    }

    @Test fun aPictureThatIsTakenAwayOrCannotBeReadLeavesTheSamePlaceholder() {
        for (theme in ThemeId.entries) on(theme) { see, pass ->
            val none = see()
            fun same(a: List<Int>) = a.indices.none { kotlin.math.abs(light(a[it]) - light(none[it])) > 3 }
            fun Int.near(color: Int) = if (color == Color.RED) Color.red(this) > Color.green(this) + 60 else Color.red(this) < 50 && Color.blue(this) > 100
            /** Lets frames pass until the whole cover is [done]; whether it was seen on the way there (neither this nor that). */
            fun change(what: String, from: (List<Int>) -> Boolean, done: (List<Int>) -> Boolean): Boolean {
                var onTheWay = false
                repeat(400) {
                    val now = see(); if (done(now)) return onTheWay
                    if (!from(now)) onTheWay = true
                    pass(20); Thread.sleep(3)   // (loading, and the beat of D, go by the real clock)
                }
                throw AssertionError("$theme: $what")
            }
            fun whole(color: Int): (List<Int>) -> Boolean = { all -> listOf(20, 60, 100, 140, 196).all { all[it * 200 + 60].near(color) } }
            // (A changes in ink grains, a shader this way of drawing leaves out)
            fun check(what: String, seen: Boolean) = assertTrue("$theme: $what in one frame", seen || theme == ThemeId.A)

            for (next in listOf(null, file(null))) {
                address.value = file(Color.RED)
                change("the picture never came", ::same, whole(Color.RED)); pass(600)
                val red = see(); address.value = next
                check("left for $next", change("$next: not the placeholder", { it == red }, ::same))
                pass(600); assertTrue("$theme: it does not stay", same(see()))
            }
            // a picture seen before, in memory by now: it takes the placeholder's place in its own time as well
            val seenBefore = file(Color.BLUE)
            for (way in 1..3) {
                address.value = seenBefore
                check("came", change("the picture never came", ::same, whole(Color.BLUE))); pass(600)
                val blue = see(); address.value = null
                check("left", change("not the placeholder", { it == blue }, ::same)); pass(600)
            }
            // on its way, from an address that never answers: the placeholder shows, and moves (its beat is the real clock's)
            val silent = ServerSocket(0)
            address.value = "http://127.0.0.1:${silent.localPort}/none.png"; pass(600)
            val seen = List(8) { see().also { Thread.sleep(70); pass(40) } }.toSet()
            if (theme == ThemeId.A) assertEquals(setOf(none), seen) else assertTrue("$theme: stands still", seen.size > 1 && none !in seen)
            silent.close()
        }
    }
}
