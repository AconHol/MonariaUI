package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.InkText
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.LocalInk
import androidx.compose.runtime.Composable
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h200dp-xhdpi")
class SmokeShot {
    @Composable private fun Sample() {
        val ink = LocalInk.current
        Column(Modifier.background(ink.palette.bg).padding(16.dp)) {
            InkText("下午好，晚风", TextStyle(fontSize = 23.sp, fontWeight = FontWeight.Bold, fontFamily = ink.headFont))
            InkText("海边的无线电 · 北方信号", TextStyle(fontSize = 13.sp), color = ink.palette.mu)
            InkText("ALL ONE SHUF 1:07", TextStyle(fontSize = 12.sp, fontFamily = InkFonts.pixel))
            InkText("[空格] 暂停  3:46", TextStyle(fontSize = 16.sp, fontFamily = InkFonts.term))
        }
    }
    @Test fun themes() {
        for (t in ThemeId.entries) captureRoboImage(System.getProperty("shots.dir") + "/smoke_$t.png") { InkTheme(AppSettings(theme = t)) { Sample() } }
    }
}
