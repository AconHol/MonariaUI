package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.ui.theme.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * A lyric line's blur mixed from the worked out levels (right) against the one blurred afresh (left), step by step: the
 * same picture where lines rest, and on the way nearer to it than the next moment of the change is. (Here small blurs are
 * box filters of whole pixels; for the look between 0 and 1 compare on a device, design-spec 歌词模糊的计算.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// (where the second row begins is only known once the first is laid out: one more frame, which must come)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w420dp-h1500dp-xxhdpi")
class LyricBlurLevelsTest {
    private val steps = listOf(0, 3, 6, 10, 15, 20, 25, 30, 35, 40, 47, 55, 65, 80, 90, 100, 110, 120)

    @Composable private fun line(q: Int, past: Boolean, ahead: Boolean) {
        val p = LocalInk.current.palette
        val own = if (past) p.mu2.copy(alpha = .7f) else p.mu2
        var split by remember { mutableStateOf(0) }
        Column(Modifier.lyricBlurAt({ q / 40f }, past, if (ahead) LyricInks(own.copy(alpha = 1f), p.mu.copy(alpha = 1f), split) else null)) {
            BasicText("让信号slowly变清楚", Modifier.screenGlyphs(ThemeId.A), ts(20.sp, FontWeight.Bold, InkFonts.serif).copy(color = own), onTextLayout = { split = it.size.height })
            InkText("The signal slowly gets clear", ts(12.sp, FontWeight.Medium, InkFonts.serif), Modifier.padding(top = 4.dp), color = p.mu)
        }
    }

    private fun check(name: String, past: Boolean) {
        val out = File(System.getProperty("shots.dir"), "$name.png")
        captureRoboImage(out.path) {
            InkTheme(AppSettings()) {
                Box(Modifier.background(Color.White).size(420.dp, 1500.dp)) {
                    steps.forEachIndexed { i, q ->
                        Box(Modifier.offset(10.dp, (10 + 80 * i).dp)) { line(q, past, false) }
                        Box(Modifier.offset(220.dp, (10 + 80 * i).dp)) { line(q, past, true) }
                    }
                }
            }
        }
        val img = javax.imageio.ImageIO.read(out)
        val w = 600; val h = 220
        // what is seen of the dots: brightness averaged over 5 px
        fun seen(i: Int, x0: Int): FloatArray {
            val y0 = (10 + 80 * i) * 3 - 24
            val px = FloatArray(w * h) { k -> (img.getRGB(x0 * 3 - 24 + k % w, y0 + k / w) shr 8 and 255).toFloat() }
            return FloatArray(w * h) { k ->
                val x = k % w; val y = k / w; var s = 0f; var n = 0
                for (yy in maxOf(0, y - 2)..minOf(h - 1, y + 2)) for (xx in maxOf(0, x - 2)..minOf(w - 1, x + 2)) { s += px[yy * w + xx]; n++ }
                s / n
            }
        }
        fun apart(a: FloatArray, b: FloatArray): Double { var s = 0.0; for (k in a.indices) s += abs(a[k] - b[k]); return s / a.size }
        val fresh = steps.indices.map { seen(it, 10) }; val mixed = steps.indices.map { seen(it, 220) }
        steps.forEachIndexed { i, q ->
            val off = apart(fresh[i], mixed[i])
            if (q % 40 == 0) assertTrue("$name q=$q differs by $off at rest", off < .1)
            else {
                val next = apart(fresh[i], fresh[i + 1])
                assertTrue("$name q=$q differs by $off (the next step by $next)", off < maxOf(.6, .6 * next))
            }
            assertEquals("$name q=$q ink", 255 - fresh[i].average(), 255 - mixed[i].average(), .25)
        }
    }

    @Test fun linesToCome() = check("lyric_levels_ahead", false)
    @Test fun sungLines() = check("lyric_levels_past", true)

    @Test fun weights() {
        for (density in listOf(1.5f, 2f, 2.75f, 3.5f)) for (q in 0..120) {
            val d = q / 40f; val l = lyricLevels(d, density)
            assertEquals("density $density, $d: the line keeps its weight", 1f, l.sum(), 1e-4f)
            assertTrue("density $density, $d: ${l.toList()}", l.all { abs(it) < 1.6f })
            if (q % 40 == 0) { assertEquals(1f, l[q / 40], 0f); assertEquals(1f, lyricMost(d, density)[q / 40], 1e-6f) }
        }
    }

    @Test fun onlyLinesInOneInk() {
        for (s in listOf("让信号慢慢变清楚", "I don't know why — “set me free”…", "君の名は。", "𠮷野家", "사랑해", "")) assertTrue(s, oneInk(s))
        for (s in listOf("爱你❤️", "晚安🌙", "☀ sunny", "1️⃣", "🇨🇳")) assertFalse(s, oneInk(s))
    }
}
