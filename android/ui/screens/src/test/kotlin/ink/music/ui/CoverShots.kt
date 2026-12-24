package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.LocalInk
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Cover surfaces (tint off / on) and the loading placeholder, per theme. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w600dp-h700dp-xhdpi")
class CoverShots {
    @Test fun covers() = captureRoboImage(System.getProperty("shots.dir") + "/covers.png") {
        Column(Modifier.background(androidx.compose.ui.graphics.Color.White).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in ThemeId.entries) for (lit in listOf(false, true).filter { t != ThemeId.A || !it }) InkTheme(AppSettings(theme = t, backlight = lit)) {
                Row(Modifier.background(LocalInk.current.palette.bg).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InkTheme(AppSettings(theme = t, backlight = lit, coverTint = false)) { Cover("sample://cover/4", 120.dp) }
                    Cover("sample://cover/4", 120.dp); Cover("sample://cover/0", 120.dp)
                    CoverPlaceholder(Modifier.size(120.dp))
                }
            }
        }
    }
}
