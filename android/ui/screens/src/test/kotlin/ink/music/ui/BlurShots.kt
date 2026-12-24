package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.InkText
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.LocalInk
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A's two-tone lyric blur at in-between distances, as a line dissolves during the 0.6 s change (design-spec 7.1). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w420dp-h900dp-xxhdpi")
class BlurShots {
    @Test fun steps() = captureRoboImage(System.getProperty("shots.dir") + "/a_blur_steps.png") {
        InkTheme(AppSettings()) {
            val p = LocalInk.current.palette
            Column(Modifier.background(p.bg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (d in listOf(0f, .25f, .5f, .75f, 1f, 1.5f, 2f, 3f)) Row {
                    Txt("%.2f".format(d), 10.sp, color = p.mu, modifier = Modifier.width(40.dp))
                    InkText("信号慢慢变清楚", ts(23.sp, FontWeight.Bold, InkFonts.serif), Modifier.lyricBlurAt({ d }, past = false), color = p.mu)
                }
            }
        }
    }
}
