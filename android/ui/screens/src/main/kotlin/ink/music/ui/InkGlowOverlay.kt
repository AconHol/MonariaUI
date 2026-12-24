package ink.music.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.SettingsRepository
import ink.music.ui.theme.InkGlow
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.LocalInk
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 墨韵律动 over other apps and the home screen (设置 → 墨韵律动 → 在其他应用上显示): the same wash round the screen's
 * edges, in the current screen's ink, in a window that takes no touches. The window itself is a little translucent
 * (see the app's InkGlowWindow), so the wash is drawn stronger by just that much: through the window it is the same
 * ink as in the app, its deepest edge included (measured on the device against the app's own wash).
 */

@Composable
fun InkGlowOverlayView(playback: PlaybackController, settings: SettingsRepository, windowAlpha: Float) {
    val s by settings.settings.collectAsState()
    val playing by remember(playback) { playback.state.map { it.isPlaying }.distinctUntilChanged() }.collectAsState(false)
    InkTheme(s) {
        val ink = LocalInk.current
        if (s.inkGlow && (ink.isA || ink.isC)) {
            InkGlow(playing, s.inkGlowLevel, Modifier.fillMaxSize(), holes = false, gain = 1f / windowAlpha.coerceIn(.5f, 1f))
        }
    }
}
