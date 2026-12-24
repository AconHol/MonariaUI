package ink.music.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer

/**
 * 真仿真 (settings): the screen shows at the pace and with the persistence of the real device type.
 *  - e-paper: about 8 updates a second, with a faint ghost of the previous picture (e-ink keeps a trace);
 *  - gray LCD (passive matrix): 24 updates a second and a slow response, the previous picture lingering at a third;
 *  - segment / dot-matrix LCD: 15 updates a second.
 * Everything still runs at full speed underneath; only what reaches the glass is sampled like the real panel.
 */
@Composable
fun Modifier.deviceSim(on: Boolean): Modifier {
    if (!on) return this
    val ink = LocalInk.current
    val live = rememberGraphicsLayer()
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var prev by remember { mutableStateOf<ImageBitmap?>(null) }
    val fps = when { ink.isA -> 8; ink.isC -> 24; else -> 15 }
    val ghost = when { ink.isA -> .1f; ink.isC -> .32f; else -> 0f }
    LaunchedEffect(fps) {
        while (true) {
            kotlinx.coroutines.delay(1000L / fps)
            val f = live.snapshot() ?: continue
            prev = frame; frame = f
        }
    }
    return this.drawWithContent {
        live.record { this@drawWithContent.drawContent() }
        val f = frame
        if (f == null) drawLayer(live)
        else {
            drawImage(f)
            val p = prev
            if (p != null && ghost > 0f && p.width == f.width && p.height == f.height) drawImage(p, alpha = ghost)
        }
    }
}
