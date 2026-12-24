package ink.music.ui

import ink.music.ui.theme.AppleEase
import ink.music.ui.theme.snapshot
import ink.music.ui.theme.SHEET_IN_MS
import ink.music.ui.theme.SHEET_OUT_MS
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import ink.music.core.model.ThemeId
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.PICTURE_MS
import ink.music.ui.theme.PictureEase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val smooth = CubicBezierEasing(.2f, .7f, .2f, 1f)

/**
 * C: the cover you tapped in the mini player flies to the player's big cover, so entering the player reads as one
 * motion (design-spec 8.9). Source and destination report their bounds; an overlay draws the flight.
 */
object CoverFlight {
    internal var miniRect: Rect? = null
    var url by mutableStateOf<String?>(null); private set
    var from by mutableStateOf<Rect?>(null); private set
    var to by mutableStateOf<Rect?>(null)
    val active: Boolean get() = url != null
    fun launch(cover: String?) { val m = miniRect; if (m != null && cover != null) { from = m; to = null; url = cover } }
    fun end() { url = null; to = null; from = null }
}

@Composable
fun CoverFlightLayer() {
    val u = CoverFlight.url ?: return
    val f = CoverFlight.from ?: return
    val target = CoverFlight.to
    val t = remember(u) { Animatable(0f) }
    LaunchedEffect(target) { if (target != null) { t.animateTo(1f, tween(PICTURE_MS - 80, easing = PictureEase)); CoverFlight.end() } }
    LaunchedEffect(u) { kotlinx.coroutines.delay(1500); CoverFlight.end() }   // the destination never showed up
    val dest = target ?: f
    val d = LocalDensity.current
    // drawn at the destination size and scaled down to the source, so the image is requested once, at full size
    Box(Modifier.offset { IntOffset(dest.left.roundToInt(), dest.top.roundToInt()) }.graphicsLayer {
        val p = t.value
        val k = (f.width + (dest.width - f.width) * p) / dest.width
        transformOrigin = TransformOrigin(0f, 0f); scaleX = k; scaleY = k
        translationX = (f.left - dest.left) * (1 - p); translationY = (f.top - dest.top) * (1 - p)
    }) { Cover(u, with(d) { dest.width.toDp() }) }
}

/**
 * Theme switches (design-spec 8.9): the old screen is captured and laid over the new one, then taken away with the NEW
 * screen's physics: A scans it off, C fades it with LCD lag, D wipes it in 8 steps. The new theme is fully drawn
 * underneath the whole time, so nothing behind the pages ever shows.
 */
object ThemeSwitch {
    internal var layer: GraphicsLayer? = null
    var shot by mutableStateOf<ImageBitmap?>(null); private set
    internal var from: ThemeId? = null
    suspend fun capture(current: ThemeId) { from = current; shot = layer?.snapshot() }
    internal fun done() { shot = null; from = null }
}

@Composable
fun ThemeShotLayer() {
    val img = ThemeSwitch.shot ?: return
    val ink = LocalInk.current
    var p by remember(img) { mutableFloatStateOf(0f) }
    val theme by rememberUpdatedState(ink.theme)
    LaunchedEffect(img) {
        // wait until the new theme is on screen (two frames after it composes), at most a second
        kotlinx.coroutines.withTimeoutOrNull(1000) { snapshotFlow { theme }.first { it != ThemeSwitch.from } }
        androidx.compose.runtime.withFrameNanos { }; androidx.compose.runtime.withFrameNanos { }
        when (theme) {
            ThemeId.A -> androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(560, easing = CubicBezierEasing(.42f, 0f, .58f, 1f))) { v, _ -> p = v }
            ThemeId.C -> androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(420, easing = smooth)) { v, _ -> p = v }
            ThemeId.D -> androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(300, easing = AppleEase)) { v, _ -> p = v }
        }
        ThemeSwitch.done()
    }
    Canvas(Modifier.fillMaxSize()) {
        when (theme) {
            ThemeId.C -> drawImage(img, alpha = 1f - p)
            // A and D: the old picture stays below an edge moving down (the new screen is above it)
            else -> clipRect(top = size.height * p) { drawImage(img) }
        }
    }
}

/**
 * Turning "true screen" on or off (design-spec 8.9): the panel is swapped. The screen goes blank at once, the new panel
 * sits empty for a moment, then the content comes up on it the new panel's way (A develops, C fades in, D scans in).
 */
object PanelSwitch {
    var veil by mutableFloatStateOf(0f); private set     // 1 = blank panel over everything
    var wipe by mutableFloatStateOf(1f); private set     // D: how much of the veil is still there (from the bottom)
    /** Runs in its own app-wide scope: the page that started it may be rebuilt halfway, the swap must still finish. */
    // AndroidUiDispatcher.Main carries Compose's frame clock (animate() needs one; a plain MainScope crashed)
    private val scope = kotlinx.coroutines.CoroutineScope(androidx.compose.ui.platform.AndroidUiDispatcher.Main + kotlinx.coroutines.SupervisorJob())
    private var job: kotlinx.coroutines.Job? = null
    fun start(theme: ThemeId, instant: Boolean, apply: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch { try { swap(theme, instant, apply) } finally { veil = 0f; wipe = 1f } }
    }
    private suspend fun swap(theme: ThemeId, instant: Boolean, apply: suspend () -> Unit) {
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { veil = 1f; wipe = 1f }
        apply()
        if (instant) { veil = 0f; return }
        kotlinx.coroutines.delay(260)
        when (theme) {
            ThemeId.A -> androidx.compose.animation.core.animate(1f, 0f, animationSpec = tween(400, easing = AppleEase)) { v, _ -> veil = v }
            ThemeId.C -> androidx.compose.animation.core.animate(1f, 0f, animationSpec = tween(360, easing = smooth)) { v, _ -> veil = v }
            ThemeId.D -> { androidx.compose.animation.core.animate(1f, 0f, animationSpec = tween(300, easing = AppleEase)) { v, _ -> wipe = v }; veil = 0f; wipe = 1f }
        }
    }
}

/** The blank panel, drawn inside the screen effect so it already shows the new panel's texture. */
@Composable
fun PanelVeil() {
    val v = PanelSwitch.veil
    if (v <= 0f) return
    val ink = LocalInk.current
    Canvas(Modifier.fillMaxSize()) {
        clipRect(top = size.height * (1f - PanelSwitch.wipe)) { drawRect(ink.palette.bg, alpha = if (ink.isD) 1f else v) }
    }
}
