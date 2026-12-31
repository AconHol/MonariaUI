package ink.music.ui.theme

import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import ink.music.core.model.ThemeId
import ink.music.core.model.Transition
import kotlin.math.floor
import kotlinx.coroutines.flow.first
import kotlin.random.Random

/** Direction of a navigation step: forward slides in from the right, back from the left, tab switches have none. */
enum class NavDir { Forward, Back, Tab, None }

private val inOut = CubicBezierEasing(.42f, 0f, .58f, 1f)
private val ScanEase = CubicBezierEasing(.65f, 0f, .35f, 1f)
/** The 墨迹消散 change's length and curve, shared by text ([Refresh]) and pictures (their first appearance). */
const val MORPH_MS = 460
val MorphEase: androidx.compose.animation.core.Easing get() = inOut
/**
 * Pictures coming in or changing (a cover's first appearance, a cover changing, the mini player's cover flying to the
 * player): a little longer than text, starting gently and settling slowly, so a picture never pops or snaps into place.
 */
const val PICTURE_MS = 560
val PictureEase = CubicBezierEasing(.3f, 0f, .15f, 1f)
private val swift = CubicBezierEasing(.2f, .7f, .2f, 1f)
/** Apple's sheet curve (UIKit's critically damped presentation spring, as a bezier): quick start, long soft landing. */
const val SHEET_IN_MS = 460
const val SHEET_OUT_MS = 340
val AppleEase = CubicBezierEasing(.32f, .72f, 0f, 1f)
/**
 * D's segment-panel lag: the change lands in steps. Three times finer than it used to be, so on 90/120 Hz screens it
 * reads as a quick scan rather than a low frame rate.
 */
private fun stepped(n: Int) = Easing { x -> val m = n * 3; floor(x * m) / m }

/** Saved state of every page by route, held above the page hosts so it survives them (provide it once, app-wide). */
val LocalPageStates = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.saveable.SaveableStateHolder?> { null }

/**
 * What pages keep in memory while they stay in the back stack (a comment feed with the pages it has loaded, so going
 * back finds the list as long as it was and the scroll position can land in it). Dropped with the page's saved state
 * when the page leaves the stack. Keyed by the page's key (as [LocalPageKey]) and a name.
 */
class PageKeep {
    private val pages = HashMap<String, HashMap<String, Any?>>()
    internal fun of(page: String) = pages.getOrPut(page) { HashMap() }
    fun drop(page: String) { pages.remove(page) }
}
val LocalPageKeep = androidx.compose.runtime.staticCompositionLocalOf<PageKeep?> { null }
/** The key of the page this content belongs to (set by the page host). */
val LocalPageKey = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/** Like remember, but kept for as long as the page is in the back stack (see [PageKeep]); [name] tells values apart. */
@Composable
fun <T> rememberKept(name: String, init: () -> T): T {
    val keep = LocalPageKeep.current; val page = LocalPageKey.current
    return androidx.compose.runtime.remember(page, name) {
        if (keep == null || page == null) init()
        else { val m = keep.of(page); @Suppress("UNCHECKED_CAST") if (m.containsKey(name)) m[name] as T else init().also { m[name] = it } }
    }
}

/** Pull to refresh: bumping [tick] makes every load on the page fetch again (showing what it has meanwhile). */
class PageRefresh { var tick by androidx.compose.runtime.mutableIntStateOf(0) }
val LocalPageRefresh = androidx.compose.runtime.staticCompositionLocalOf<PageRefresh?> { null }

/** Loads still running on a page. [PageHost] waits for them (briefly) before it starts the change. */
class PageLoads {
    var pending by androidx.compose.runtime.mutableIntStateOf(0)
    /**
     * False while a newly opened page (not one gone back to) is still coming in. Content it already has (this session's
     * copy, the disk cache) waits for this, then makes the same entrance as content that had to be fetched: a page
     * opened the second time used to sweep in already filled, without the ink, cover and row entrances of the first.
     */
    var entered by androidx.compose.runtime.mutableStateOf(true)
}

/**
 * True when the page being opened was already in the back stack (going back, or a page moved up from below): it comes
 * back as it was, its content at once. Set by the app's navigation; without one, only going back counts.
 */
val LocalPageReturning = androidx.compose.runtime.staticCompositionLocalOf<(() -> Boolean)?> { null }

/** Waits until [PageLoads.entered] (at once outside pages). */
suspend fun PageLoads?.awaitEntered() {
    val p = this ?: return
    if (!p.entered) androidx.compose.runtime.snapshotFlow { p.entered }.first { it }
}
val LocalPageLoads = androidx.compose.runtime.staticCompositionLocalOf<PageLoads?> { null }

/**
 * Page area with the screen's own change physics (design-spec section 8).
 * Only this area changes on navigation; bars outside it stay put.
 *
 * Scan (A) and step (D) changes run in their own host: the new page is composed hidden, the old one stays fully
 * drawn until the new page's loads finish (cached data arrives in a frame or two; at most 180 ms), and only then the
 * edge sweeps. So content never pops in or shifts after the scan. Pages never animate their size.
 */
@Composable
fun <K> PageHost(key: K, dir: NavDir, modifier: Modifier = Modifier, onSettled: (K) -> Unit = {},
                 fadeOnlyBetween: (from: K, to: K) -> Boolean = { _, _ -> false }, content: @Composable (K) -> Unit) {
    val ink = LocalInk.current
    val mode = when {
        ink.instant -> Mode.None
        ink.theme == ThemeId.A && ink.transition == Transition.ANIM -> Mode.Slide
        ink.theme == ThemeId.A -> Mode.Scan
        ink.theme == ThemeId.C -> Mode.Lcd
        else -> Mode.Steps
    }
    // One host for every mode: switching themes keeps the pages (no reload, no flash), only the physics change.
    SweepHost(key, mode, dir, modifier, onSettled, fadeOnlyBetween, content)
}

/**
 * A partial refresh, the way an e-ink panel does it: the picture before the change is frozen, the content changes
 * underneath, the picture after is captured too and the two are compared, so only the band of rows that really
 * changed is refreshed (scanned, stepped, faded or flashed). Status bars, headers and anything else that stayed the
 * same are never touched. Interrupting freezes whatever is on screen (half old, half new) and starts a new refresh
 * over it.
 */
internal class Freeze {
    private var captureStyle by androidx.compose.runtime.mutableStateOf<FreezeStyle?>(null)
    var frozen by androidx.compose.runtime.mutableStateOf<ImageBitmap?>(null)
    var progress by androidx.compose.runtime.mutableFloatStateOf(1f)
    var top by androidx.compose.runtime.mutableFloatStateOf(0f)       // the changed band, as fractions of the height
    var bottom by androidx.compose.runtime.mutableFloatStateOf(1f)
    /** The boxes that really changed (fractions of the area); only they refresh, the rest of the band stays still. */
    var boxes by androidx.compose.runtime.mutableStateOf<List<androidx.compose.ui.geometry.Rect>>(listOf(androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 1f)))
    var flash by androidx.compose.runtime.mutableStateOf(false)
    /** Things that keep moving through a refresh (marquees, progress, time), in px of the area: never frozen. */
    var live by androidx.compose.runtime.mutableStateOf<List<androidx.compose.ui.geometry.Rect>>(emptyList())
    /** Where the area is in the window (to place [LiveRegions] in it). */
    var host = androidx.compose.ui.geometry.Rect.Zero
    val busy get() = frozen != null
    val activeStyle get() = captureStyle.takeIf { busy || flash }

    fun clear() {
        frozen = null
        progress = 1f
        Presses.drop(this)
    }

    /**
     * [screen]: what is shown (content + this overlay); [content]: the content alone. [change] runs in the same snapshot
     * that freezes the old picture, so no frame shows the new content uncovered. [settle] waits for the new content.
     */
    suspend fun run(screen: androidx.compose.ui.graphics.layer.GraphicsLayer, content: androidx.compose.ui.graphics.layer.GraphicsLayer,
                    style: FreezeStyle, change: () -> Unit, fine: Boolean = false, settle: suspend () -> Unit) {
        // press marks under the refresh are handed over before the picture is taken: frozen mid-fade they would hang
        // on the old picture for the whole scan. They play on over the frozen picture (drawFreeze) until the scan
        // covers them, so a tap that opens a page is always answered and nothing is cut short. Marks outside the area
        // (the tab bar) play on where they are. One frame for the keys to redraw without them.
        if (Presses.handOff(host, this)) androidx.compose.runtime.withFrameNanos { }
        val old = screen.snapshot()
        val movingBefore = LiveRegions.snapshot()
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { captureStyle = style; frozen = old; progress = 0f; top = 0f; bottom = 1f; live = emptyList(); boxes = listOf(androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 1f)); change() }
        if (old == null) { frozen = null; progress = 1f; Presses.drop(this); return }   // nothing to draw them on
        settle()
        androidx.compose.runtime.withFrameNanos { }
        // moving things that are still in the same place after the change stay live: only content freezes
        val after = LiveRegions.snapshot()
        val moving = movingBefore.mapNotNull { (k, r) -> after[k]?.takeIf { it.near(r) && it.overlaps(host) }?.translate(-host.left, -host.top) }
        live = moving
        // A page change refreshes the whole area as one block (separate boxes let a page that is still settling show
        // through between them as stripes), so it needs no second picture and no comparison: both were two full-screen
        // GPU read-backs and a pixel walk before the scan could start, felt as a lag on pages full of covers. A swap
        // inside a page compares, and refreshes only the boxes that changed.
        val found = if (!fine) listOf(androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 1f)) else {
            val new = content.snapshot()
            if (new == null) listOf(androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 1f))
            else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { changedBoxes(old, new, moving) }
        }
        if (found == null) { frozen = null; progress = 1f; return }                 // nothing visible changed (the ghosts play on over their keys)
        boxes = found
        top = found.minOf { it.top }; bottom = found.maxOf { it.bottom }
        val band = top to bottom
        if (style == FreezeStyle.Flash) {
            // e-ink device: the changed band flashes inverted once, then shows the new content
            flash = true
            try { kotlinx.coroutines.delay(90) } finally { flash = false }
            frozen = null; progress = 1f; Presses.drop(this); return
        }
        val h = (band.second - band.first).coerceIn(0f, 1f)
        val spec: androidx.compose.animation.core.AnimationSpec<Float> = when (style) {
            FreezeStyle.Scan -> tween((520 * (.35f + .65f * h)).toInt(), easing = ScanEase)    // a short band refreshes quicker
            FreezeStyle.Step -> tween((240 * (.4f + .6f * h)).toInt(), easing = stepped(8))
            else -> tween(300, easing = swift)
        }
        try { androidx.compose.animation.core.animate(0f, 1f, animationSpec = spec) { v, _ -> progress = v } }
        finally { if (progress >= 1f) frozen = null }
        frozen = null; progress = 1f
        // the scan has passed: the ghosts under the boxes it refreshed went under the new content with the old picture
        Presses.drop(this, found.map { androidx.compose.ui.geometry.Rect(host.left + it.left * host.width, host.top + it.top * host.height,
            host.left + it.right * host.width, host.top + it.bottom * host.height) })
    }
}

internal enum class FreezeStyle { Scan, Step, Fade, Flash }

/**
 * A scan or a step puts the old picture back pixel for pixel, clear ones included ([drawFreeze]). In a layer of its own that
 * clears only the new content under it. Straight onto the screen it cleared the paper behind the page too, down to the bare
 * window: a list without a paper of its own went black wherever it changed. Under a panel effect ([marked]) it has to go
 * straight on, or the pictures lose their marker; the effect shows what is clear as paper.
 */
private fun freezeStrategy(busy: Boolean, style: FreezeStyle?, marked: Boolean) =
    if (busy && !marked && (style == FreezeStyle.Scan || style == FreezeStyle.Step)) androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
    else androidx.compose.ui.graphics.layer.CompositingStrategy.Auto

/**
 * The first capture and the first comparison are slow (the renderer and the code warm up: ~0.8 s on a slow device),
 * so do both once while the app is idle, not on the first page change.
 */
internal suspend fun warmFreeze(layer: androidx.compose.ui.graphics.layer.GraphicsLayer) {
    if (warmed) return
    warmed = true
    kotlinx.coroutines.delay(1200)
    val img = layer.snapshot() ?: return
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { changedBoxes(img, img) } }
}
private var warmed = false

/** Draws the frozen part of a [Freeze] over the content. Work out [grainPx] outside a record block (see grainBand). */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFreeze(
    f: Freeze, style: FreezeStyle, grainPx: Float, flashColor: Color, bg: Color, panelFade: GraphicsLayer? = null,
    grains: Boolean = false,
) {
    val y0 = f.top * size.height; val y1 = f.bottom * size.height
    val p = f.progress
    val w = size.width; val h = size.height
    // one edge sweeps the whole band, but only the boxes that changed show it: text beside them stays perfectly still
    f.frozen?.let { img ->
        val edge = y0 + p * (y1 - y0)
        for (r in f.boxes) {
            val l = r.left * w; val t = r.top * h; val rr = r.right * w; val bt = r.bottom * h
            when (style) {
                FreezeStyle.Fade -> clipRect(l, t, rr, bt) {
                    exceptLive(f.live) {
                        if (panelFade != null) drawLayer(panelFade)
                        // before Android 13 with the true screen's marker (兼容渲染): the old goes grain by grain, its
                        // grains exactly as they were (an alpha fade turned its covers gray, as PanelFade fixes on 13+)
                        else if (grains) {
                            if (p < 1f) {
                                drawIntoCanvas { LegacyGrain.punch(it.nativeCanvas, l, t, rr, bt, 1f - p, false, .7f * density) }
                                drawImage(img, blendMode = androidx.compose.ui.graphics.BlendMode.DstOver)
                            }
                        }
                        else { drawRect(bg, alpha = 1f - p); drawImage(img, alpha = 1f - p) }
                    }
                }
                else -> {
                    // Src: the old pixels exactly as they were, alpha included, so pictures keep their marker and stay
                    // in colour under the e-ink / true-screen pass (drawing them over the new content lost it: gray covers)
                    if (edge < bt) clipRect(l, maxOf(t, edge), rr, bt) { exceptLive(f.live) { drawImage(img, blendMode = androidx.compose.ui.graphics.BlendMode.Src) } }
                    if (style == FreezeStyle.Scan && p > 0f && p < 1f && edge > t - grainPx && edge < bt + grainPx) clipRect(l, t, rr, bt) {
                        grainBand(edge, p, grainPx, edgeFade(edge - t, bt - edge, grainPx / 2))
                    }
                }
            }
        }
    }
    if (f.flash) for (r in f.boxes) drawRect(flashColor, Offset(r.left * w, r.top * h), Size(r.width * w, r.height * h))
}

/**
 * The presses [f] took over ([Presses.handOff]) play on everywhere except where the new content is already in: in the
 * part of a box the edge has not reached yet they sit on the old picture and go under the edge with it; outside the
 * boxes, or when the change turned out to touch nothing, they sit on their own keys, which are still there.
 * Drawn straight onto the screen after the recorded layers, never into them: the next refresh takes its picture of
 * the old screen from those layers, and a ghost in it would be frozen there (and drawn twice).
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFreezeGhosts(f: Freeze, style: FreezeStyle) {
    if (style == FreezeStyle.Flash || Presses.ghosts.isEmpty()) return
    val w = size.width; val h = size.height
    val y0 = f.top * h; val y1 = f.bottom * h
    val p = f.progress
    val frozen = f.frozen != null
    val done = if (style == FreezeStyle.Fade || !frozen) emptyList() else f.boxes.map { r ->
        val edge = y0 + p * (y1 - y0)
        androidx.compose.ui.geometry.Rect(r.left * w, r.top * h, r.right * w, minOf(edge, r.bottom * h))
    }.filter { it.height > 0f }
    exceptLive(done) { with(Presses) { drawGhosts(f, f.host, if (style == FreezeStyle.Fade && frozen) 1f - p else 1f) } }
}

/**
 * The boxes that differ between two pictures of the same area, each padded a little; null when nothing changed.
 * Rows with changes are grouped into runs (small gaps bridged); each run is cut to the columns that changed in it, so a
 * changed song title does not drag the unchanged numbers and icons on its row, or the rows next to it, into the refresh.
 */
private fun changedBoxes(a: ImageBitmap, b: ImageBitmap, ignore: List<androidx.compose.ui.geometry.Rect> = emptyList()): List<androidx.compose.ui.geometry.Rect>? {
    fun soft(x: android.graphics.Bitmap) = if (x.config == android.graphics.Bitmap.Config.HARDWARE) x.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else x
    val sa = soft(a.asAndroidBitmap()); val sb = soft(b.asAndroidBitmap())
    if (sa.width != sb.width || sa.height != sb.height) return listOf(androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 1f))
    val w = sa.width; val h = sa.height
    val ra = IntArray(w); val rb = IntArray(w)
    val minX = IntArray(h) { -1 }; val maxX = IntArray(h) { -1 }
    // every other row and column: a changed glyph or picture is always wider than two pixels
    for (y in 0 until h step 2) {
        sa.getPixels(ra, 0, w, 0, y, w, 1); sb.getPixels(rb, 0, w, 0, y, w, 1)
        var x = 0
        while (x < w) {
            val p = ra[x]; val q = rb[x]
            if (p != q && (ignore.isEmpty() || ignore.none { it.contains(Offset(x.toFloat(), y.toFloat())) })) {
                val d = kotlin.math.abs((p ushr 24) - (q ushr 24)) + kotlin.math.abs(((p ushr 16) and 255) - ((q ushr 16) and 255)) +
                    kotlin.math.abs(((p ushr 8) and 255) - ((q ushr 8) and 255)) + kotlin.math.abs((p and 255) - (q and 255))
                if (d > 36) { if (minX[y] < 0) minX[y] = x; maxX[y] = x }
            }
            x += 2
        }
    }
    val pad = (h / 160).coerceAtLeast(4)
    val gap = pad * 3
    val out = ArrayList<androidx.compose.ui.geometry.Rect>()
    var y = 0
    while (y < h) {
        if (minX[y] < 0) { y++; continue }
        var first = y; var last = y; var l = minX[y]; var r = maxX[y]
        var k = y + 1
        while (k < h && k - last <= gap) { if (minX[k] >= 0) { last = k; l = minOf(l, minX[k]); r = maxOf(r, maxX[k]) }; k++ }
        out += androidx.compose.ui.geometry.Rect((l - pad).coerceAtLeast(0) / w.toFloat(), (first - pad).coerceAtLeast(0) / h.toFloat(),
            (r + 2 + pad).coerceAtMost(w) / w.toFloat(), (last + 1 + pad).coerceAtMost(h) / h.toFloat())
        y = last + 1
    }
    return out.ifEmpty { null }
}

/**
 * The new page is composed hidden while the old one stays fully drawn; when the new page's loads finish (cached data
 * in a frame or two, at most 180 ms) the change runs: A scans, D steps, C fades with LCD lag, A-animated slides, and
 * e-ink / "no effect" switches in one go, so the panel refreshes once, with the content already there.
 *
 * Page list and progress are plain snapshot state changed together in one snapshot, so no frame can ever show a page
 * with the wrong progress (that was a whole-screen flash), also when the user goes back mid-change.
 */
@Composable
private fun <K> SweepHost(key: K, mode: Mode, dir: NavDir, modifier: Modifier, onSettled: (K) -> Unit,
                          fadeOnlyBetween: (K, K) -> Boolean, content: @Composable (K) -> Unit) {
    val pages = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateListOf(key) } // last one is current
    val loads = androidx.compose.runtime.remember { HashMap<Any?, PageLoads>() }
    val refreshes = androidx.compose.runtime.remember { HashMap<Any?, PageRefresh>() }
    var progress by androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    var animatingMode by remember { androidx.compose.runtime.mutableStateOf<Mode?>(null) }
    var sign by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var plain by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val inkNow = LocalInk.current
    val states = LocalPageStates.current ?: androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val flashOn = inkNow.eink && inkNow.einkFlash
    val flashColor = inkNow.palette.fg
    val settled by androidx.compose.runtime.rememberUpdatedState(onSettled)
    val returningNow = LocalPageReturning.current
    val returning by androidx.compose.runtime.rememberUpdatedState(returningNow ?: { dir == NavDir.Back })
    val currentMode by androidx.compose.runtime.rememberUpdatedState(mode)
    // the content alone, and what the host shows (content + frozen overlay): both recorded every frame
    val contentLayer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val shot = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val freeze = androidx.compose.runtime.remember { Freeze() }
    val freezeStyle = when (mode) { Mode.Scan -> FreezeStyle.Scan; Mode.Steps -> FreezeStyle.Step; Mode.None -> if (flashOn) FreezeStyle.Flash else null; else -> null }
    val currentFreeze by androidx.compose.runtime.rememberUpdatedState(freezeStyle)
    androidx.compose.runtime.LaunchedEffect(freezeStyle != null) { if (freezeStyle != null) warmFreeze(shot) }
    androidx.compose.runtime.LaunchedEffect(key) {
        if (pages.last() == key && !freeze.busy) { settled(key); return@LaunchedEffect }
        val from = pages.last()
        val runMode = currentMode
        val style = currentFreeze
        if (style != null) {
            // A scan, D steps, e-ink flash: only the band that changed is refreshed; an interrupted refresh is frozen
            // as it stands and a new one runs over it
            val opening = loads.getOrPut(key) { PageLoads() }
            try {
            freeze.run(shot, contentLayer, style, change = {
                pages.clear(); pages.add(key); progress = 1f; animatingMode = null
                sign = when (dir) { NavDir.Forward -> 1; NavDir.Back -> -1; else -> 0 }
                if (!returning()) opening.entered = false
            }) {
                val tracker = loads.getOrPut(key) { PageLoads() }
                androidx.compose.runtime.withFrameNanos { }
                kotlinx.coroutines.withTimeoutOrNull(180) { androidx.compose.runtime.snapshotFlow { tracker.pending }.first { it == 0 } }
            }
            } finally { opening.entered = true }
            loads.keys.retainAll(setOf(key))
            settled(key)
            return@LaunchedEffect
        }
        val opening = loads.getOrPut(key) { PageLoads() }
        try {
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            if (freeze.busy) freeze.clear()
            // going back to the page that is still leaving: reverse in place instead of restarting from a blank
            val reverse = pages.size > 1 && pages[0] == key
            val start = if (reverse) 1f - progress else 0f
            pages.remove(key); pages.add(key); while (pages.size > 2) pages.removeAt(0)
            sign = when (dir) { NavDir.Forward -> 1; NavDir.Back -> -1; else -> 0 }
            plain = fadeOnlyBetween(from, key)
            progress = start
            animatingMode = runMode
            if (!returning() && !reverse) opening.entered = false
        }
        val tracker = loads.getOrPut(key) { PageLoads() }
        androidx.compose.runtime.withFrameNanos { }                // the new page composes and starts its loads
        kotlinx.coroutines.withTimeoutOrNull(180) { androidx.compose.runtime.snapshotFlow { tracker.pending }.first { it == 0 } }
        val spec: androidx.compose.animation.core.AnimationSpec<Float> = when (runMode) {
            Mode.None -> androidx.compose.animation.core.snap()
            Mode.Scan -> tween(520, easing = ScanEase)
            Mode.Steps -> tween(240, easing = stepped(8))
            Mode.Lcd -> tween(if (plain) 380 else 340, easing = swift)
            Mode.Slide -> tween(360, easing = swift)
        }
        androidx.compose.animation.core.animate(progress, 1f, animationSpec = spec) { v, _ -> progress = v }
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { pages.retainAll(listOf(key)); progress = 1f; animatingMode = null }
        } finally { opening.entered = true }
        loads.keys.retainAll(setOf(key))
        settled(key)
    }
    val bg = inkNow.palette.bg
    val drawingMode = animatingMode ?: mode
    val marked = LocalMarkPictures.current && !inkNow.inkOnImages
    val sliding = drawingMode == Mode.Slide && pages.size > 1 && marked
    val screen = androidx.compose.ui.platform.LocalView.current
    val glFade = if (glFadeFits(screen.width, screen.height)) rememberGlLayer(GlUse.Page) else null
    val panelFade = sliding && (runtimeShaders || glFade != null)
    // without shaders but with the true screen's marker (兼容渲染): no PanelFade shader (it recorded nothing, the page
    // stood still through the change); the new page comes in grain by grain over the old one instead of by alpha, its
    // grains exactly as they are, so its covers keep their colours
    val grainSlide = sliding && !panelFade
    val hiddenCheck = androidx.compose.runtime.remember(freeze) { { freeze.busy && freeze.progress < 1f } }
    val shownAt by androidx.compose.runtime.rememberUpdatedState(if (drawingMode == Mode.Lcd) .35f else .5f)
    androidx.compose.foundation.layout.Box(modifier.clipToBounds().onGloballyPositioned { freeze.host = it.boundsInWindow() }.drawWithContent {
        val grain = 56.dp.toPx()   // outside record (see grainBand)
        if (panelFade && glFade == null) {
            recordPanelFade(contentLayer, progress, bg) { this@drawWithContent.drawContent() }
        } else {
            contentLayer.renderEffect = null
            contentLayer.blendMode = BlendMode.SrcOver
            if (panelFade && glFade != null) contentLayer.record {
                // (until there is a picture of both: the old page, the upper half)
                glPanelFade(glFade, progress, bg, before = { clipRect(bottom = size.height) { this@drawWithContent.drawContent() } }) { this@drawWithContent.drawContent() }
            } else {
                glFade?.off()
                contentLayer.record { this@drawWithContent.drawContent() }
            }
        }
        val style = freeze.activeStyle ?: freezeStyle
        shot.compositingStrategy = freezeStrategy(freeze.busy, style, marked)
        shot.record {
            drawLayer(contentLayer)
            style?.let { drawFreeze(freeze, it, grain, flashColor, bg, grains = !runtimeShaders && marked) }
        }
        drawLayer(shot)
        style?.let { drawFreezeGhosts(freeze, it) }
    }) {
        val current = pages.last()
        for (k in pages.toList()) androidx.compose.runtime.key(k) {
            val entering = k == current
            val m = when {
                pages.size < 2 -> Modifier
                drawingMode == Mode.None -> if (entering) Modifier.graphicsLayer { alpha = if (progress >= 1f) 1f else 0f } else Modifier
                drawingMode == Mode.Scan || drawingMode == Mode.Steps ->
                    if (entering) Modifier.scanClip({ progress }, entering = true, grain = drawingMode == Mode.Scan)
                    else Modifier.scanClip({ 1f - progress }, entering = false, grain = false)
                // Pages are opaque (their shell paints the screen colour), so the old page simply stays put underneath
                // while the new one comes in over it: nothing behind the pages ever shows through mid-change.
                // C: the new page fades up over the old one (LCD lag). No sideways slide: a page sliding inside a
                // window drags its edge across the window's border, which read as the frame moving.
                // C: an LCD clears, then draws. The old page fades out over the first 40% (the window behind is plain
                // screen colour), the new one fades in from 30%: the two never sit on top of each other half-visible,
                // which looked dirty.
                drawingMode == Mode.Lcd -> if (entering) Modifier.graphicsLayer { alpha = ((progress - .3f) / .7f).coerceIn(0f, 1f) }
                                    else Modifier.graphicsLayer { alpha = (1f - progress / .4f).coerceIn(0f, 1f) }
                panelFade -> Modifier.fillMaxSize().drawWithContent {
                    // Record the two pages in separate halves so the fade can see both alpha markers.
                    val y = if (entering) size.height else 0f
                    val x = if (entering) sign * size.width / 10f * (1f - progress) else -sign * size.width / 13f * progress
                    clipRect(top = y, bottom = y + size.height) {
                        // Paper under each page: the strip a sliding page uncovers must be drawn, or it stayed out of
                        // the panel pass and showed the raw paper as a bright band at the edge.
                        drawRect(bg, topLeft = androidx.compose.ui.geometry.Offset(0f, y), size = size)
                        translate(left = x, top = y) { this@drawWithContent.drawContent() }
                    }
                }
                grainSlide -> if (entering) Modifier.drawWithContent {
                        val p = progress
                        if (p < 1f) drawIntoCanvas { LegacyGrain.punch(it.nativeCanvas, 0f, 0f, size.width, size.height, p, false, .7f * density) }
                        drawContent()
                    }.graphicsLayer {
                        val p = progress
                        translationX = sign * size.width / 10f * (1f - p)
                        blendMode = if (p < 1f) BlendMode.DstOver else BlendMode.SrcOver
                    }
                    else Modifier.graphicsLayer { translationX = -sign * size.width / 13f * progress }
                else -> if (entering) Modifier.graphicsLayer { val p = progress; alpha = p; translationX = sign * size.width / 10f * (1f - p) }
                        else Modifier.graphicsLayer { translationX = -sign * size.width / 13f * progress }
            }
            // which of the two pages counts as shown mid-change (墨韵律动's holes for pictures): the new one once it is
            // mostly in (C: from about when it starts to fade up), the old one until then. One check per page, reading
            // the state when asked (a new one would recompose the whole page)
            val shown = androidx.compose.runtime.remember { { pages.size < 2 || (if (k == pages.last()) progress > shownAt else progress <= shownAt) } }
            androidx.compose.runtime.CompositionLocalProvider(LocalPageLoads provides loads.getOrPut(k) { PageLoads() }, LocalPageRefresh provides refreshes.getOrPut(k) { PageRefresh() },
                LocalPageHidden provides hiddenCheck, LocalPageShown provides shown) {
                // each page in its own layer: a change frame only re-clips / re-blends it instead of re-recording every row
                // each page keeps its saveable state (list scroll position...) by route, so going back finds it as it was
                androidx.compose.foundation.layout.Box(m.graphicsLayer()) { states.SaveableStateProvider(k.toString()) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalPageKey provides k.toString()) { content(k) } } }
            }
        }
    }
}

private enum class Mode { Scan, Slide, Lcd, Steps, None }

private fun <K> AnimatedContentTransitionScope<K>.spec(mode: Mode, dir: NavDir, ms: Int): ContentTransform {
    val sign = when (dir) { NavDir.Forward -> 1; NavDir.Back -> -1; else -> 0 }
    return when (mode) {
        // The clip does the work; both pages stay drawn until the scan finishes.
        Mode.Scan -> EnterTransition.None togetherWith ExitTransition.KeepUntilTransitionsFinished
        Mode.Steps -> EnterTransition.None togetherWith fadeOut(tween(150))
        Mode.None -> EnterTransition.None togetherWith ExitTransition.None
        Mode.Slide -> (fadeIn(tween(360, easing = swift)) + slideInHorizontally(tween(360, easing = swift)) { sign * it / 10 }) togetherWith
            (fadeOut(tween(240, easing = swift)) + slideOutHorizontally(tween(240, easing = swift)) { -sign * it / 13 })
        Mode.Lcd -> (fadeIn(tween(340, easing = swift)) + slideInHorizontally(tween(340, easing = swift)) { sign * it / 9 }) togetherWith
            fadeOut(tween(320, easing = swift))
    }
}

/**
 * The new page shows above the edge, the old one below it. With [grain] a band of paper grain rides on the edge
 * so it never reads as a hard line.
 */
fun Modifier.scanClip(progress: () -> Float, entering: Boolean, grain: Boolean): Modifier = drawWithContent {
    val p = progress()
    val edge = if (entering) p * size.height else (1f - p) * size.height
    if (entering) clipRect(bottom = edge) { this@drawWithContent.drawContent() }
    else clipRect(top = edge) { this@drawWithContent.drawContent() }
    if (grain && entering && p > 0f && p < 1f) {
        val band = 56.dp.toPx()
        grainBand(edge, p, band, edgeFade(edge, size.height - edge, band / 2))
    }
}

/**
 * How much of the grain band shows while its edge is within [half] of the box's top ([fromTop]) or bottom
 * ([toBottom]). The box clips the band, so at its ends half the band used to be cut off flat along an invisible
 * line (a panel's edge): it now grows in as it leaves the top and thins out as it reaches the bottom.
 */
private fun edgeFade(fromTop: Float, toBottom: Float, half: Float): Float {
    if (half <= 0f) return 1f
    fun smooth(x: Float): Float { val t = (x / half).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
    return smooth(fromTop) * smooth(toBottom)
}

private val GRAIN_ALPHAS = floatArrayOf(.25f, .6f, 1f, .6f, .25f)
private val grainBandBrushes = arrayOfNulls<ShaderBrush>(10)

/**
 * The band of paper grain riding on a scan edge, so the edge never reads as a hard line. [band] is in px, worked out by
 * the caller: inside a GraphicsLayer.record block reading the density recurses forever (the scope asks itself).
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.grainBand(edge: Float, p: Float, band: Float, fade: Float = 1f) {
    if (fade <= 0f) return
    val idx = (p * 9f).toInt().coerceIn(0, 9)
    val brush = grainBandBrushes[idx] ?: run {
        val tile = grainTile()
        val jitter = Random(idx)
        ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated).also {
            val m = android.graphics.Matrix(); m.setTranslate(jitter.nextInt(48).toFloat(), jitter.nextInt(48).toFloat()); it.setLocalMatrix(m)
        }).also { grainBandBrushes[idx] = it }
    }
    // five strips with an alpha ramp: dense at the edge, fading out above and below
    val h = band / GRAIN_ALPHAS.size
    for (i in GRAIN_ALPHAS.indices) {
        drawRect(brush, topLeft = Offset(0f, edge - band / 2 + i * h), size = Size(size.width, h), alpha = GRAIN_ALPHAS[i] * fade)
    }
}

/**
 * A swap inside a page (a tab, a sort order): the picture is frozen first, the content changes at once underneath,
 * then the screen's own change takes the frozen picture away: A scans it off with the grain edge (e-ink refresh),
 * e-ink mode flashes once, C lets it fade with LCD lag, D steps it off in 8 rows. Interrupting freezes the half-done
 * picture and starts a new change over it.
 *
 * Use with [PageSwapBox]: `swap.run { sort = k }`.
 */
@androidx.compose.runtime.Stable
class PageSwap internal constructor(internal val layer: GraphicsLayer,
                                    internal val content: GraphicsLayer,
                                    internal val fade: GraphicsLayer,
                                    private val scope: kotlinx.coroutines.CoroutineScope) {
    internal val freeze = Freeze()
    internal var ink: InkStyle? = null
    internal var markedPictures = false
    internal var glFade: GlLayer? = null
    private var job: kotlinx.coroutines.Job? = null

    internal val style: FreezeStyle? get() {
        val st = ink ?: return null
        return when {
            st.instant -> if (st.eink && st.einkFlash) FreezeStyle.Flash else null
            st.isC || (st.isA && st.transition == Transition.ANIM) -> FreezeStyle.Fade
            st.isA -> FreezeStyle.Scan
            else -> FreezeStyle.Step
        }
    }

    /** [ready]: the new content is there (checked after the change composes; waits at most 400 ms). */
    fun run(ready: (() -> Boolean)? = null, change: () -> Unit) {
        val st = style
        job?.cancel()
        if (st == null) { if (freeze.busy) freeze.clear(); change(); return }
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            freeze.run(layer, content, st, change, fine = true) {
                androidx.compose.runtime.withFrameNanos { }
                if (ready != null) {
                    androidx.compose.runtime.withFrameNanos { }
                    kotlinx.coroutines.withTimeoutOrNull(400) { androidx.compose.runtime.snapshotFlow { ready() }.first { it } }
                }
            }
        }
    }
}

@Composable
fun rememberPageSwap(): PageSwap {
    val layer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val content = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val fade = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val s = remember(layer, content, fade, scope) { PageSwap(layer, content, fade, scope) }
    val ink = LocalInk.current
    s.ink = ink
    s.markedPictures = LocalMarkPictures.current && !ink.inkOnImages
    val screen = androidx.compose.ui.platform.LocalView.current
    s.glFade = if (glFadeFits(screen.width, screen.height)) rememberGlLayer(GlUse.Page) else null
    return s
}

/** The area a [PageSwap] refreshes (put it on the list or box that changes). */
fun Modifier.pageSwap(swap: PageSwap): Modifier = onGloballyPositioned { swap.freeze.host = it.boundsInWindow() }.drawWithContent {
    val ink = swap.ink
    val grain = 56.dp.toPx()   // outside record (see grainBand)
    swap.content.record { this@drawWithContent.drawContent() }
    val st = swap.freeze.activeStyle ?: swap.style
    val old = swap.freeze.frozen
    val fading = st == FreezeStyle.Fade && old != null && ink != null && swap.markedPictures
    val gl = swap.glFade
    if (!fading) gl?.off()
    val fade = if (gl != null && fading && old != null && ink != null) {
        swap.fade.renderEffect = null
        swap.fade.blendMode = BlendMode.Src
        swap.fade.record {
            val h = size.height
            glPanelFade(gl, swap.freeze.progress, ink.palette.bg, frozen = true, before = { drawImage(old, blendMode = BlendMode.Src) }) {
                clipRect(bottom = h) { drawImage(old, blendMode = BlendMode.Src) }
                translate(top = h) { drawLayer(swap.content) }
            }
        }
        swap.fade
    } else if (runtimeShaders && fading && old != null && ink != null) {
        val h = size.height
        recordPanelFade(swap.fade, swap.freeze.progress, ink.palette.bg, frozen = true) {
            clipRect(bottom = h) { drawImage(old, blendMode = BlendMode.Src) }
            translate(top = h) { drawLayer(swap.content) }
        }
        swap.fade
    } else {
        swap.fade.renderEffect = null
        null
    }
    swap.layer.compositingStrategy = freezeStrategy(old != null, st, swap.markedPictures)
    swap.layer.record {
        drawLayer(swap.content)
        if (st != null && ink != null) drawFreeze(swap.freeze, st, grain, ink.palette.fg, ink.palette.bg, fade, grains = !runtimeShaders && swap.markedPictures)
    }
    drawLayer(swap.layer)
    if (st != null && ink != null) drawFreezeGhosts(swap.freeze, st)
}

@androidx.annotation.VisibleForTesting
object MorphShaders {
    enum class Variant(val hasParts: Boolean, val hasMotion: Boolean) {
        SINGLE_STATIC(false, false),
        MULTI_STATIC(true, false),
        SINGLE_MOTION(false, true),
        MULTI_MOTION(true, true),
    }

    fun buildSksl(hasParts: Boolean, hasMotion: Boolean): String = buildString {
        append(
            """
uniform shader content;   // already blurred by the effect chained under this one
uniform float4 frame;     // the layer's size (px); the room round the element inside it (bleed, px); px per dp
uniform float4 morph;     // t (0: the element is whole; 1: it has gone); 1 for the element leaving (its grain is the
                          // complement of the arriving one's); how far the rim scatters (px); the elements registered
                          // inside this layer (pictures, lines of text), at most 16
uniform float4 pre0;      // tt, tk, gain, endFade
uniform float4 pre1;      // pace-noise scale, coverage-noise scale, 3.0*dens, rateScale
uniform float2 pic;       // how much faster the rim thins; how much of its depth fades a grain (a picture: less of both)
uniform float4 layerBox;  // mid0.x, mid0.y, hs0.x, hs0.y
uniform float4 layerRect; // lo0.x, lo0.y, hi0.x, hi0.y
"""
        )
        if (hasMotion) {
            append(
                """
uniform float4 motion;    // 墨迹随方位: where things fall (screen x right, y down); the phone's own jolt, as a shift in
                          // px (the ink lags behind the hand)
uniform float4 depth;     // how far a grain travels across the screen by the end (px); how deep the deepest grains
                          // go by the end, in viewing distances (lying back > 0, into the paper; face down < 0);
                          // the highest the new ink comes from; how far a grain is thrown out of focus per viewing
                          // distance of depth (px)
uniform float4 motPre;    // downslope shift scaled for arriving/leaving (xy), direction (z), unused (w)
uniform float4 depthPre;  // zBase, -lift, max(lift, 0.01), t^0.85
"""
            )
        }
        if (hasParts) {
            append(
                """
uniform float4 partBounds; // the registered boxes together (the smallest box round them all), px
uniform float maxPartMargin; // the largest candidate margin plus one pixel for rounding, px
uniform float4 parts[16]; // their boxes in the layer, px (left, top, right, bottom)
uniform float partSpread[16]; // how far each one's rim scatters, px
uniform float partMargin[16]; // each part's search margin for this frame, px
"""
            )
        }
        append(
            """
float hash(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1, 0)), f.x), mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
}
// how deep inside its element a point is: 0 at the rim (and outside), 1 in the middle
float depthAt(float2 q, float2 lo, float2 hi, float2 hs) {
    float2 e = min(q - lo, hi - q);
    return clamp(min(e.x / hs.x, e.y / hs.y), 0.0, 1.0);
}
"""
        )
        if (hasMotion) {
            append(
                """
// Where the ink seen at p comes from (xy) and how deep that grain is (z: + into the paper, - above it, in viewing
// distances), for an element in the box lo..hi with rim scatter spr. [own]: the element goes down about its own middle
// (a layer holding several elements leaves what is not one of them where it is: never one point for a whole block).
// What belongs to the grain at p alone (the same for every element: worked out once in main()): [r24] its pace
// (r^2.4), [hh] its sideways lean, [z] its depth, [jit] its throw out of focus, [tt] the curve, [mot] its drift down
// the glass.
float3 travel(float2 p, float2 lo, float2 hi, float2 mid, float2 hs, float spr, bool own, float r24, float hh, float z, float2 jit, float tt, float2 mot) {
    // 1. Depth: each grain to its own depth, seen in perspective about its element's own middle: the old ink falls into
    //    the paper and draws together as it goes, the new comes down from above it and settles. Face down, the other
    //    way round. (q: where on the paper.)
    float2 q = own ? mid + (p - mid) * (1.0 + z) : p;
    // 2. Scatter: every grain at once, the rim the most, out across the element's nearest edge (the nearest edge
    //    in px: a line of text goes out above and below, only its ends sideways), so the ink keeps the element's
    //    shape as it opens out; most grains go a little way, a few further
    float2 rel = q - mid;
    float2 ed = max(hs - abs(rel), float2(0.0)) + pre1.z;
    float2 ed2 = ed * ed;
    float2 e = sign(rel) / (ed2 * ed2);
    float2 n = e / max(length(e), 1e-30);
    float rim = 1.0 - depthAt(q, lo, hi, hs);
    float rimPow = pow(rim, 1.5);
    float go = spr * (0.12 + 0.88 * rimPow) * 1.9 * r24;
    float2 D = (n + float2(-n.y, n.x) * hh * 0.6) * go * tt;
    // 3. Across the glass: downhill (see main())
    if (depth.x > 0.0) D += mot;
    // 4. Off the paper's plane the grains are out of focus (see main())
    return float3(q - D + jit, z);
}
"""
            )
        } else {
            append(
                """
// The same rim scatter on the plane of the paper, with no depth, blur drift or motion.
float2 travelStatic(float2 p, float2 lo, float2 hi, float2 mid, float2 hs, float spr, float r24, float hh, float tt) {
    float2 rel = p - mid;
    float2 ed = max(hs - abs(rel), float2(0.0)) + pre1.z;
    float2 ed2 = ed * ed;
    float2 e = sign(rel) / (ed2 * ed2);
    float2 n = e / max(length(e), 1e-30);
    float rim = 1.0 - depthAt(p, lo, hi, hs);
    float rimPow = pow(rim, 1.5);
    float go = spr * (0.12 + 0.88 * rimPow) * 1.9 * r24;
    float2 D = (n + float2(-n.y, n.x) * hh * 0.6) * go * tt;
    return p - D;
}
"""
            )
        }
        append(
            """
// The grain at p, read from sxy (where travel traced it back to) for lo..hi: its premultiplied colour, or nothing.
// [nn]: when this pixel's grain goes (the same for every element: < 0 until worked out, the first time it is needed).
half4 grain(float2 p, float2 sxy, float z, float2 lo, float2 hi, float2 hs, inout float nn) {
    half4 col = content.eval(sxy);
    float a = float(col.a);
    if (a < 0.004) return half4(0);
    // The order the grains go in: each single pixel at its own moment, evenly all over (blots of ink a dp or two
    // across going together read as patches coming away), with only a faint leaning to go with its neighbours, so a
    // few grains go in specks of two or three, like ink, not a pixel dither. The same field both ways, inverted
    // for the leaving element, so the old and the new never sit in the same place.
    if (nn < 0.0) {
        nn = 0.74 * hash(floor(p) + 71.3) + 0.26 * vn(p / pre1.y + float2(3.0, 9.0));
        if (morph.y > 0.5) nn = 1.0 - nn;
    }
    // Thinning: everywhere from the first moment, the rim faster (gone about two thirds of the way through). With
    // depth, slower, and the depth itself fades the grains (into the paper, or out of focus above it), so they are
    // seen on their way. The new ink starts after the old (the old comes apart, then the new comes down).
    // A little gain keeps blurred strokes whole.
    float rate = mix(pic.x, 1.0, smoothstep(0.0, 0.6, depthAt(sxy, lo, hi, hs))) * pre1.w;
    // pre0.w takes every grain to zero by the end, however deep. Slowed by depth, the last of the old ink used to
    // hang over the new until the change ended and then go all at once.
    float tk = pre0.y;
"""
        )
        if (hasMotion) {
            append(
                """
    float fog = z >= 0.0 ? 1.0 - 0.7 * clamp(z / 0.45, 0.0, 1.0) : 1.0 - 0.8 * clamp(-z / depthPre.z, 0.0, 1.0);
    float keep = clamp(a * pre0.z, 0.0, 1.0) * clamp(1.0 - tk * rate, 0.0, 1.0) * mix(1.0, fog, pic.y) * pre0.w;
"""
            )
        } else {
            append(
                """
    float keep = clamp(a * pre0.z, 0.0, 1.0) * clamp(1.0 - tk * rate, 0.0, 1.0) * pre0.w;
"""
            )
        }
        append(
            """
    // a picture's "leave my colours alone" marker (alpha 254/255, Modifier.noToner) must come through whole: such a
    // grain is there or not (forcing alpha to 1 turned covers gray under the true-screen pass; anything in between
    // loses the marker). (a band: the blur under this shader moves the marker a step or two; it goes out exact again)
    if (a > 0.9863 && a < 0.9984) {
        if (keep <= nn) return half4(0);
        return half4(col.rgb / col.a * 0.996078, 0.996078);
    }
    // everything else: a grain's edge is soft, like ink taken up by the paper, not a square switched off
    // (the edge starts at zero, never below it: a grain whose threshold sat near 0 stayed faintly on to the last frame)
    float k = smoothstep(max(nn - 0.05, 0.0), nn + 0.05, keep);
    if (k <= 0.0) return half4(0);
    return half4(col.rgb / col.a, 1.0) * half(k);
}
bool inside(float2 q, float4 b) { return q.x >= b.x && q.x <= b.z && q.y >= b.y && q.y <= b.w; }
half4 main(float2 p) {
    // The grain at p, the same for every element (worked out once here: it was worked out again for each element the
    // pixel is near, and once more for the rest of the layer). One device pixel, pictures and text alike (a coarser
    // grain read as pixels, not ink).
    float inv = morph.y;
    float2 g = floor(p);
    // each grain's pace: mostly its own, a little shared with the grains round it (a faint grain of wisps through it,
    // not loose sand; shared much more, the ink went in patches); its depth its own: the element comes apart into
    // grains, each falling on its own (depth shared by patches of grains read as a sheet of cloth going down)
    float r = 0.25 * vn(p / pre1.x + float2(inv * 17.0, 3.0)) + 0.75 * hash(g);
    float r24 = pow(r, 2.4);
    float hh = hash(g + 5.3) - 0.5;
    // the same curve both ways: the old ink gathers speed as it goes, the new loses it as it lands
    float tt = pow(morph.x, 1.3);
    float nn = -1.0;
"""
        )
        if (hasMotion) {
            append(
                """
    // its depth, and off the paper's plane thrown out of focus, more the further it is (on the plane: neither)
    float z = 0.0;
    float2 jit = float2(0.0);
    if (depth.y != 0.0) {
        z = max(depth.y * (morph.y > 0.5 ? 1.0 : -1.0) * pow(morph.x, 0.85) * (0.25 + 1.5 * hash(g + 31.7)), depthPre.y);
        jit = (float2(hash(g + 11.1), hash(g + 23.9)) - 0.5) * 2.0 * depth.w * abs(z);
    }
    // across the glass: downhill. The old ink drifts off downhill; the new falls in from uphill, the other side, and
    // comes down to its place.
    float2 mot = depth.x > 0.0 ? (motPre.xy * (0.4 + 0.9 * r) + motion.zw) * motPre.z * tt : float2(0.0);
"""
            )
        }
        if (hasParts) {
            append(
                """
    // Each element in the layer (a picture, a line of text) goes down about its own middle with its own scatter (a
    // row's cover used to go down towards the middle of the row).
    // On a tall list the first 16 registered boxes can all be near the top. A point outside their union plus the
    // largest candidate margin fails every individual test below. The union check gets one extra pixel for rounding.
    float nparts = morph.w;
    if (inside(p, partBounds + float4(-maxPartMargin, -maxPartMargin, maxPartMargin, maxPartMargin))) {
        for (int i = 0; i < 16; i++) {
            if (float(i) >= nparts) break;
            float4 b = parts[i];
            float m = partMargin[i];
            if (p.x > b.x - m && p.x < b.z + m && p.y > b.y - m && p.y < b.w + m) {
                float2 midP = (b.xy + b.zw) * 0.5;
                float2 hsP = max((b.zw - b.xy) * 0.5, float2(1.0));
"""
            )
            if (hasMotion) {
                append(
                    """
                float3 sp = travel(p, b.xy, b.zw, midP, hsP, partSpread[i], true, r24, hh, z, jit, tt, mot);
                // Nothing of this element here (between its strokes): the next one may have a grain here.
                if (inside(sp.xy, b)) { half4 c = grain(p, sp.xy, sp.z, b.xy, b.zw, hsP, nn); if (c.a > 0.0) return c; }
"""
                )
            } else {
                append(
                    """
                float2 sp = travelStatic(p, b.xy, b.zw, midP, hsP, partSpread[i], r24, hh, tt);
                // Nothing of this element here (between its strokes): the next one may have a grain here.
                if (inside(sp, b)) { half4 c = grain(p, sp, 0.0, b.xy, b.zw, hsP, nn); if (c.a > 0.0) return c; }
"""
                )
            }
            append(
                """
            }
        }
    }
"""
            )
        }
        if (hasMotion) {
            if (hasParts) {
                append(
                    """
    // The rest of the layer's ink dissolves in place. Registered elements were handled above.
    float3 s = travel(p, layerRect.xy, layerRect.zw, layerBox.xy, layerBox.zw, morph.z, false, r24, hh, z, jit, tt, mot);
    if (inside(s.xy, partBounds)) {
        for (int i = 0; i < 16; i++) {
            if (float(i) >= nparts) break;
            if (inside(s.xy, parts[i])) return half4(0);
        }
    }
    return grain(p, s.xy, s.z, layerRect.xy, layerRect.zw, layerBox.zw, nn);
"""
                )
            } else {
                append(
                    """
    // With no parts registered, the layer is one element and the ink moves about its middle.
    float3 s = travel(p, layerRect.xy, layerRect.zw, layerBox.xy, layerBox.zw, morph.z, true, r24, hh, z, jit, tt, mot);
    return grain(p, s.xy, s.z, layerRect.xy, layerRect.zw, layerBox.zw, nn);
"""
                )
            }
        } else {
            if (hasParts) {
                append(
                    """
    // The rest of the layer's ink dissolves in place. Registered elements were handled above.
    float2 sxy = travelStatic(p, layerRect.xy, layerRect.zw, layerBox.xy, layerBox.zw, morph.z, r24, hh, tt);
    if (inside(sxy, partBounds)) {
        for (int i = 0; i < 16; i++) {
            if (float(i) >= nparts) break;
            if (inside(sxy, parts[i])) return half4(0);
        }
    }
    return grain(p, sxy, 0.0, layerRect.xy, layerRect.zw, layerBox.zw, nn);
"""
                )
            } else {
                append(
                    """
    // With no parts registered, the layer is one element and the ink moves about its middle.
    float2 sxy = travelStatic(p, layerRect.xy, layerRect.zw, layerBox.xy, layerBox.zw, morph.z, r24, hh, tt);
    return grain(p, sxy, 0.0, layerRect.xy, layerRect.zw, layerBox.zw, nn);
"""
                )
            }
        }
        append("}\n")
    }
}

private fun smoothstepCpu(e0: Float, e1: Float, x: Float): Float {
    val u = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}

/** A plain grain dissolve, no blur, no travel: for marked pictures (they may not change by alpha, see noToner). */
private const val GRAIN = """
uniform shader content;
uniform float keep;
uniform float d07;
uniform float inv;
float hash(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1, 0)), f.x), mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
}
half4 main(float2 p) {
    half4 c = content.eval(p);
    if (c.a < 0.004) return half4(0);
    // single device pixels, evenly, a few in specks (the morph's own order, see MorphShaders)
    float n = 0.74 * hash(floor(p) + 71.3) + 0.26 * vn(p / d07 + float2(3.0, 9.0));
    if (inv > 0.5) n = 1.0 - n;
    if (keep <= n) return half4(0);
    return c;
}
"""

@androidx.annotation.VisibleForTesting
const val GRAIN_SKSL_FOR_TEST = GRAIN

/**
 * [GRAIN] without a runtime shader (before Android 13): the same noise (a device pixel each, a few in specks), made once
 * as a tile, is cut by a colour matrix into whole pixels in or out at [keep] and laid over the content with DstIn, in
 * the content's own layer. So an older device's pictures and texts change grain by grain too, their alpha never in
 * between (a marked picture keeps its marker: an alpha fade turned it gray under the true screen), instead of fading.
 * Visible where the noise is under keep ([inv]: over 1 - keep), so the arriving one's grains come where the leaving
 * one's go.
 */
object LegacyGrain {
    private const val N = 256
    private val tiles = HashMap<Int, android.graphics.BitmapShader>()
    private val paint = android.graphics.Paint().apply {
        isFilterBitmap = false
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    }
    private val punch = android.graphics.Paint().apply {
        isFilterBitmap = false
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
    }
    private fun hash(x: Float, y: Float): Float {
        fun fr(v: Float) = v - kotlin.math.floor(v)
        var a = fr(x * .1031f); var b = fr(y * .1031f); var c = fr(x * .1031f)
        val d = a * (b + 33.33f) + b * (c + 33.33f) + c * (a + 33.33f)
        a += d; b += d; c += d
        return fr((a + b) * c)
    }
    /** The noise, [N] px square and seamless: its specks' lattice wraps (about [d07] px a cell). */
    private fun shader(d07: Float): android.graphics.BitmapShader = tiles.getOrPut((d07 * 20f).toInt()) {
        val cells = kotlin.math.max(4, kotlin.math.round(N / d07.coerceAtLeast(.5f)).toInt())
        fun lat(i: Int, j: Int) = hash(Math.floorMod(i, cells).toFloat() + 3f, Math.floorMod(j, cells).toFloat() + 9f)
        val px = IntArray(N * N)
        for (y in 0 until N) for (x in 0 until N) {
            val u = (x + .5f) * cells / N; val v = (y + .5f) * cells / N
            val i = kotlin.math.floor(u).toInt(); val j = kotlin.math.floor(v).toInt()
            var fx = u - i; var fy = v - j; fx = fx * fx * (3f - 2f * fx); fy = fy * fy * (3f - 2f * fy)
            val top = lat(i, j) + (lat(i + 1, j) - lat(i, j)) * fx
            val bottom = lat(i, j + 1) + (lat(i + 1, j + 1) - lat(i, j + 1)) * fx
            val n = .74f * hash(x + 71.3f, y + 71.3f) + .26f * (top + (bottom - top) * fy)
            px[y * N + x] = (kotlin.math.round(n.coerceIn(0f, 1f) * 255f).toInt()) shl 24
        }
        val b = android.graphics.Bitmap.createBitmap(px, N, N, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
    }
    /**
     * Keeps the grains of what [canvas] holds (left, top, right, bottom) where the noise is under [keep] ([inv]: over
     * 1 - keep); the rest goes. (The noise is laid from the canvas's origin.)
     */
    fun mask(canvas: android.graphics.Canvas, w: Float, h: Float, keep: Float, inv: Boolean, d07: Float) =
        mask(canvas, 0f, 0f, w, h, keep, inv, d07)
    /**
     * The other way round: takes away what [canvas] holds where those grains are (DstOut), leaving holes the next
     * thing drawn DstOver fills, exactly as it is, alpha included (so a marked picture keeps its marker: laid over
     * opaque paper in its own layer, it would come out unmarked).
     */
    fun punch(canvas: android.graphics.Canvas, l: Float, t: Float, r: Float, b: Float, keep: Float, inv: Boolean, d07: Float) =
        draw(canvas, l, t, r, b, keep, inv, d07, punch)
    fun mask(canvas: android.graphics.Canvas, l: Float, t: Float, r: Float, b: Float, keep: Float, inv: Boolean, d07: Float) =
        draw(canvas, l, t, r, b, keep, inv, d07, paint)
    private fun draw(canvas: android.graphics.Canvas, l: Float, t: Float, r: Float, b: Float, keep: Float, inv: Boolean, d07: Float,
                     paint: android.graphics.Paint) {
        // whole levels of the noise's 256, so each pixel is all in or all out (and the two sides meet exactly)
        val cut = kotlin.math.ceil((if (inv) 1f - keep else keep) * 255f - 1e-3f)
        val m = if (inv) floatArrayOf(0f, 0f, 0f, 256f, -256f * cut + 256f) else floatArrayOf(0f, 0f, 0f, -256f, 256f * cut)
        paint.shader = shader(d07)
        paint.colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f) + m)
        canvas.drawRect(l, t, r, b, paint)
    }
}

/**
 * What this draws, as far as it is there at [t] (1: not at all), cut by [LegacyGrain]. The mask takes away whatever is under
 * it, so the layer it works in is opened and closed right here: left to a graphicsLayer that is only there during the change,
 * a mask drawn once too often cut through the page, and through the window's own paper: a black block (Android 8 to 12).
 */
private fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.inGrains(t: Float, leaving: Boolean, grainScale: Float) {
    if (t <= 0f || t >= 1f) { drawContent(); return }   // (gone: its layer's alpha is 0)
    drawIntoCanvas { c ->
        c.saveLayer(androidx.compose.ui.geometry.Rect(Offset.Zero, size), PLAIN_LAYER)
        drawContent()
        LegacyGrain.mask(c.nativeCanvas, size.width, size.height, 1f - t, leaving, 0.7f * density * grainScale.coerceIn(.35f, 2f))
        c.restore()
    }
}
private val PLAIN_LAYER by lazy(LazyThreadSafetyMode.NONE) { androidx.compose.ui.graphics.Paint() }

// One shader per morph variant: a RenderEffect takes a copy of the uniforms when it is made (Skia's runtime image
// filter copies the builder), so each layer sets its own values and makes its own effect every frame. Made ahead, off
// the main thread ([warmInkMorph]); null when a shader cannot be built (the morph falls back to a fade).
// (in an object of its own: the array's type is a class of Android 13, made with this file's other values it ends the app
// at once before that)
private object MorphApi33 { val shaders = arrayOfNulls<android.graphics.RuntimeShader>(4) }
private var morphFailed = false
private fun sharedMorph(hasParts: Boolean, hasMotion: Boolean): android.graphics.RuntimeShader? {
    val idx = (if (hasParts) 1 else 0) + (if (hasMotion) 2 else 0)
    MorphApi33.shaders[idx]?.let { return it }
    if (morphFailed) return null
    val v = MorphShaders.Variant.entries[idx]
    val made = runCatching { android.graphics.RuntimeShader(MorphShaders.buildSksl(v.hasParts, v.hasMotion)) }.getOrNull()
    if (made == null) morphFailed = true else MorphApi33.shaders[idx] = made
    return made
}

/** The same shaders for OpenGL (Android 10 to 12, see GlEffects). */
private val glMorphs = java.util.concurrent.atomic.AtomicReferenceArray<String>(4)
private fun glMorph(hasParts: Boolean, hasMotion: Boolean): String {
    val i = (if (hasParts) 1 else 0) + (if (hasMotion) 2 else 0)
    return glMorphs.get(i) ?: MorphShaders.buildSksl(hasParts, hasMotion).also { glMorphs.set(i, it) }
}

private val grainFadeCache = HashMap<String, androidx.compose.ui.graphics.RenderEffect>()

/** Compiles the ink morph's shaders ahead, off the main thread (the first morph would otherwise stutter). */
suspend fun warmInkMorph() {
    if (glEffects) { kotlinx.coroutines.delay(300); for (v in MorphShaders.Variant.entries) warmGl(glMorph(v.hasParts, v.hasMotion)); return }
    if (!runtimeShaders || morphFailed) return
    val shaders = MorphApi33.shaders
    if (shaders.all { it != null }) return
    val made = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        MorphShaders.Variant.entries.map { v -> runCatching { android.graphics.RuntimeShader(MorphShaders.buildSksl(v.hasParts, v.hasMotion)) }.getOrNull() }
    }
    if (made.any { it == null }) morphFailed = true
    else for (i in shaders.indices) if (shaders[i] == null) shaders[i] = made[i]
}

/** 墨迹消散's own settings, read by every morph (set from the app's settings). */
object InkMorphTuning {
    /** 扩散范围: how far the rim's grains scatter, 0..2 (1: the default). State: a morph's room round its element
     *  depends on it, so the elements showing are laid out again when it changes. */
    var spread by androidx.compose.runtime.mutableFloatStateOf(1f)
}

/**
 * A morph layer, as the elements inside it see it: each picture and line of text in it registers itself
 * ([morphPart]), so the layer can send every one of them down about its own middle (a whole row or block going down
 * towards one point was against the rule: every element its own). [t] and [leaving] say how the layer's change
 * stands, for a picture that arrives in the middle of it (see [MorphPart]).
 */
internal class MorphHost {
    val parts = ArrayList<MorphPartNode>()
    // Only a picture joining, leaving or changing kind can make the outer draw start/stop marking.
    var hasPictures by androidx.compose.runtime.mutableStateOf(false)
        private set

    fun register(part: MorphPartNode) {
        parts.add(part)
        if (part.picture) hasPictures = true
    }

    fun unregister(part: MorphPartNode) {
        parts.remove(part)
        if (part.picture) updatePicturePresence()
    }

    fun updatePicturePresence() { hasPictures = parts.any { it.picture } }

    @Volatile var t = 0f
    @Volatile var leaving = false
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
    val boxes = FloatArray(MAX_PARTS * 4)
    val spreads = FloatArray(MAX_PARTS)
    val margins = FloatArray(MAX_PARTS)
    /** Changing now: arriving (not all there yet) or leaving. */
    val busy: Boolean get() = t > 0f
}

private const val MAX_PARTS = 16

/** A rectangle round a layer, in its own px (may reach past it): the outline a morph layer's effect is worked out within. */
class OutsetRect(val l: Float, val t: Float, val r: Float, val b: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        androidx.compose.ui.graphics.Outline.Rectangle(androidx.compose.ui.geometry.Rect(l, t, r, b))
}

/** How far a blur of [radius] px reaches past what it blurs (3.5 sigma; Skia's sigma is .57735 × radius + .5), px. */
fun blurReach(radius: Float): Float = if (radius < .3f) 0f else 3.5f * (.57735f * radius + .5f)

/** The rim's scatter of an element ew x eh in a morph layer, px (inkMorph's spreadOf). */
private fun spreadOf0(pic: Boolean, ew: Float, eh: Float, sp: Float, far: Boolean, flat: Float, lvl: Float, padPx: Float, density: Float): Float {
    val base = if (pic) kotlin.math.min(ew, eh) * .08f else 2f * density + kotlin.math.min(ew, eh) * .25f
    return (base * sp * (if (far) 1.8f else 1f) * (1f - .5f * flat * lvl.coerceAtMost(1f))).coerceAtMost(padPx * .45f)
}

private val MorphHostLocal = androidx.compose.ui.modifier.modifierLocalOf<MorphHost?> { null }

private class MorphHostElement(val host: MorphHost) : androidx.compose.ui.node.ModifierNodeElement<MorphHostNode>() {
    override fun create() = MorphHostNode(host)
    override fun update(node: MorphHostNode) { if (node.host !== host) { node.host = host; node.provide(MorphHostLocal, host) } }
    override fun hashCode() = System.identityHashCode(host)
    override fun equals(other: Any?) = other is MorphHostElement && other.host === host
}

private class MorphHostNode(var host: MorphHost) : Modifier.Node(), androidx.compose.ui.modifier.ModifierLocalModifierNode {
    override val providedValues = androidx.compose.ui.modifier.modifierLocalMapOf(MorphHostLocal to host)
}

/** What a picture knows of the morph layer it sits in (null: none), filled in by [morphPart]. */
class MorphPart internal constructor() {
    internal var host: MorphHost? = null
    /** The layer it sits in is changing and the picture should simply be there (its change carries it): arriving and
     *  not yet half there, or leaving. */
    val carried: Boolean get() = host?.let { it.busy && (it.leaving || it.t >= .5f) } == true
    /** The layer it sits in is changing at all. */
    val changing: Boolean get() = host?.busy == true
    /** How far the picture's own entrance stands (0 or 1: not playing), read by the layer it sits in: while it plays,
     *  the picture's own grains are out round its box. */
    var inner: (() -> Float)? = null
    internal val innerBusy: Boolean get() = inner?.invoke()?.let { it > 0f && it < 1f } == true
}

@androidx.compose.runtime.Composable
fun rememberMorphPart(): MorphPart = androidx.compose.runtime.remember { MorphPart() }

/**
 * Registers a picture ([picture]) or a line of text with the morph layer it sits in, if any, so that layer sends it
 * down about its own middle with its own scatter. [handle] tells a picture how that layer's change stands.
 */
fun Modifier.morphPart(picture: Boolean, handle: MorphPart? = null): Modifier = this then MorphPartElement(picture, handle)

private class MorphPartElement(val picture: Boolean, val handle: MorphPart?) : androidx.compose.ui.node.ModifierNodeElement<MorphPartNode>() {
    override fun create() = MorphPartNode(picture, handle)
    override fun update(node: MorphPartNode) { node.picture = picture; if (node.handle !== handle) { node.handle?.host = null; node.handle = handle; handle?.host = node.host } }
    override fun hashCode() = picture.hashCode() * 31 + System.identityHashCode(handle)
    override fun equals(other: Any?) = other is MorphPartElement && other.picture == picture && other.handle === handle
}

internal class MorphPartNode(picture: Boolean, var handle: MorphPart?) : Modifier.Node(),
    androidx.compose.ui.modifier.ModifierLocalModifierNode, androidx.compose.ui.node.LayoutAwareModifierNode,
    androidx.compose.ui.node.ObserverModifierNode {
    var picture = picture
        set(value) {
            if (field == value) return
            field = value
            host?.updatePicturePresence()
        }
    var host: MorphHost? = null
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
    override fun onAttach() = bind()
    // the layer round it can come and go while it stays (墨迹消散 turned on or off): follow it, not only on attach
    override fun onObservedReadsChanged() = bind()
    private fun bind() {
        var h: MorphHost? = null
        observeReads { h = MorphHostLocal.current }
        if (h === host) return
        host?.unregister(this)
        host = h; h?.register(this); handle?.host = h
        if (h == null) coords = null
    }
    override fun onDetach() { host?.unregister(this); host = null; handle?.host = null; coords = null }
    override fun onPlaced(coordinates: androidx.compose.ui.layout.LayoutCoordinates) { if (host != null) coords = coordinates }
}

/**
 * The lyric blur used as a transition: the old element blurs and thins away while the new one comes into focus from
 * the same blur, at the same time. Their grains are complementary (where one shows, the other does not), so there is
 * never a gap between them and never a doubled picture. Colour is kept. [t] 0 is whole, 1 is gone; [leaving] for the
 * old element. All of an element changes at once, its rim the most (it scatters furthest, out across its nearest
 * edge, and thins fastest; how far: [InkMorphTuning.spread]). With 墨迹随方位 the grains travel the way the phone is
 * held, worked out afresh every frame from the sensors (no steps); lying back they sink into the paper in
 * perspective, each grain to its own depth about its own element's middle, fading and losing focus with it, and the
 * new ink comes down from above the paper once the old has begun to go. (Android 10 to 12: the same shader by OpenGL,
 * see [GlLayer]; older: grain by grain where it stands.)
 */
internal fun Modifier.inkMorph(leaving: Boolean, picture: Boolean = false, far: Boolean = false, boxed: Boolean = false, reMarkPictures: Boolean = true, grainScale: Float = 1f, t: () -> Float): Modifier = composed {
    val host = androidx.compose.runtime.remember { MorphHost() }
    val gl = if (glEffects) rememberGlLayer() else null
    val shaded = gl != null || runtimeShaders && !morphFailed
    // (state of its own, so that a step of the change is not a reason to draw the content again)
    val asked = if (gl != null) androidx.compose.runtime.rememberUpdatedState(t) else null
    val changing = if (asked == null) null else remember(leaving, picture) { androidx.compose.runtime.derivedStateOf { asked.value().let { it > 0f && !morphGone(leaving, it, picture) } } }
    // the pictures in the layer keep their colours while it changes: a picture marks itself (noToner), but while the
    // layer is drawn through its effect that mark stays in the layer, and the layer laid over opaque paper (a page
    // coming in, a list on its own paper) came out at full alpha, unmarked: the cover went gray for the length of the
    // change (a playlist's cover as its page filled in). So the pictures' boxes are marked again here, outside the
    // layer, as a picture change marks its own box (Refresh with picture). Not where a region round it marks already.
    val ink = LocalInk.current
    val markPictures = reMarkPictures && ink.isA && !ink.inkOnImages && LocalMarkPictures.current && !LocalPictureMarked.current
    val mo = DeviceMotion.inkFollows
    // room for the ink to travel past the element's box (grains past it are cut off): a picture's rim flies out, and
    // with 墨迹随方位 the tilt carries grains a long way
    // and as far as 扩散范围 sends the rim
    val sp = InkMorphTuning.spread
    // [far]: a row taken out of a list drifts away for good (out wider, and downhill about twice as far), so it has
    // the room of a picture
    val pad = when { picture || far -> if (mo) 120.dp else 40.dp + 40.dp * sp; mo -> 48.dp + 8.dp * sp; else -> MORPH_BLEED + 12.dp * sp }
    bleed(pad).then(MorphHostElement(host)).onPlaced { host.coords = it }
        .then(if (markPictures) Modifier.drawWithContent {
            drawContent()
            if (host.hasPictures) {
                val v = t()
                if (v > 0f && v < 1f && (!morphGone(leaving, v, picture) || !shaded)) {
                    markPictureParts(host) { this@drawWithContent.drawContent() }
                }
            }
        } else Modifier)
        .graphicsLayer {
        val v = t()
        host.t = v; host.leaving = leaving
        val motion = DeviceMotion.inkFollows
        if (shaded) {
            if (v <= 0f) { if (gl != null) gl.off() else renderEffect = null; alpha = 1f; return@graphicsLayer }
            if (morphGone(leaving, v, picture)) { if (gl != null) gl.off() else renderEffect = null; alpha = 0f; return@graphicsLayer }
            alpha = 1f
            val padPx = pad.toPx()
            val w = (size.width - 2 * padPx).coerceAtLeast(1f); val h = (size.height - 2 * padPx).coerceAtLeast(1f)
            val lvl = if (motion) DeviceMotion.inkLevel else 0f
            // lying back (or face down): how far the phone is from upright, 0..1
            val flat = if (motion) kotlin.math.abs(DeviceMotion.fallZ) else 0f
            val sink = if (motion) -DeviceMotion.fallZ * .42f * lvl.coerceAtMost(1.6f) else 0f
            // the rim's scatter: a tenth of a picture's size, a few dp for text, times 扩散范围; lying back the ink
            // goes down more than out (and all of it within the room round the element: grains past it are cut off)
            val spread = spreadOf0(picture, w, h, sp, far, flat, lvl, padPx, density)
            val tt = Math.pow(v.toDouble(), 1.3).toFloat()
            val t085 = if (motion && sink != 0f) Math.pow(v.toDouble(), 0.85).toFloat() else 0f
            val dir = if (leaving) 1f else -1f
            val fallX = if (motion) DeviceMotion.fallX else 0f
            val fallY = if (motion) DeviceMotion.fallY else 0f
            val accX = if (motion) DeviceMotion.accX else 0f
            val accY = if (motion) DeviceMotion.accY else 0f
            val jolt = if (motion) minOf(2f, 1f + .07f * kotlin.math.hypot(accX, accY)) else 1f
            val pushX = if (motion) (-accX * 2.4f * density * lvl).coerceIn(-80f * density, 80f * density) else 0f
            val pushY = if (motion) (-accY * 2.4f * density * lvl).coerceIn(-80f * density, 80f * density) else 0f
            // the travel scales with the element: a cover goes a good part of its own size, a line of text a few lines
            val travel = if (motion) lvl * jolt * (14f * density + .22f * kotlin.math.sqrt(w * h)) else 0f
            val amp = if (motion) (travel * (if (far) 2.2f else 1f)).coerceAtMost(padPx * (if (far) .85f else .75f)) else 0f
            val defocus = if (motion) (if (picture) 18f else 10f) * density else 0f
            // coming down from above, the new ink is seen larger: no larger than the room round it
            // (and gently: from higher, a dark cover came down as a haze over half the screen)
            val lift = minOf(.12f, padPx / (padPx + maxOf(w, h) / 2f))
            // the elements in the layer, each down about its own middle: pictures first (if there are too many), then
            // text, in registration order; from their current coordinates (a graphicsLayer between can move a part
            // without placing it again)
            var parts = 0
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var maxPartMargin = 0f
            val lc = host.coords
            val deep = kotlin.math.abs(sink) * 1.75f
            val maxZ = if (motion) deep * t085 else 0f
            val zMin = if (motion && sink * dir < 0f) maxOf(sink * dir * t085 * 1.75f, -lift) else 0f
            val maxPushDrift = if (motion) (amp * 1.3f * maxOf(kotlin.math.abs(fallX), kotlin.math.abs(fallY)) + maxOf(kotlin.math.abs(pushX), kotlin.math.abs(pushY))) * tt else 0f
            if (lc != null && lc.isAttached && host.parts.isNotEmpty()) {
                val firstKind = if (host.hasPictures) 0 else 1
                for (kind in firstKind..1) for (part in host.parts) {
                    if (parts >= MAX_PARTS) break
                    if (part.picture != (kind == 0)) continue
                    val c = part.coords ?: continue
                    if (!c.isAttached) continue
                    val r = runCatching { lc.localBoundingBoxOf(c, false) }.getOrNull() ?: continue
                    if (r.width < 1f || r.height < 1f) continue
                    val k = parts * 4
                    host.boxes[k] = r.left; host.boxes[k + 1] = r.top
                    host.boxes[k + 2] = r.right; host.boxes[k + 3] = r.bottom
                    val spr = spreadOf0(kind == 0, r.width, r.height, sp, far, flat, lvl, padPx, density)
                    host.spreads[parts] = spr
                    val mOld = spr * 1.9f + defocus * .5f + amp + 2f
                    val mTight = if (!motion) spr * 1.99f * tt + 1f
                    else {
                        val dBound = spr * 1.99f * tt + maxPushDrift + defocus * minOf(maxZ, if (sink * dir < 0f) maxOf(lift, maxZ) else maxZ)
                        val zShift = if (zMin < 0f) maxOf(r.width, r.height) * .5f * (-zMin) else 0f
                        (if (zMin < 0f) (zShift + dBound) / (1f + zMin).coerceAtLeast(.01f) else dBound) + 2f
                    }
                    // Tighten the per-frame search without ever extending main's candidate region.
                    val pm = minOf(mOld, mTight)
                    host.margins[parts] = pm
                    parts++
                    minX = minOf(minX, r.left); minY = minOf(minY, r.top)
                    maxX = maxOf(maxX, r.right); maxY = maxOf(maxY, r.bottom)
                    maxPartMargin = maxOf(maxPartMargin, pm)
                }
            }
            val sh33 = if (gl == null) sharedMorph(parts > 0, motion) else null
            if (gl == null && sh33 == null) {
                // (grain by grain all the same, see LegacyGrain below)
                alpha = 1f
                val r = (4.2f * v * v + 1.8f * v) * density
                renderEffect = androidx.compose.ui.graphics.BlurEffect(r, r, androidx.compose.ui.graphics.TileMode.Decal)
                return@graphicsLayer
            }
            // Each effect snapshots its shared shader's uniforms. A variant with no parts has no arrays to upload.
            fun setUp(sh: ShaderInputs) = applyMorphUniforms(
                sh, size.width, size.height, padPx, density, v, leaving, spread, parts,
                tt, t085, sink, lift, amp, defocus, fallX, fallY, pushX, pushY,
                host.boxes, host.spreads, host.margins, minX, minY, maxX, maxY, maxPartMargin + 1f,
                hasMotion = motion, grainScale = grainScale, picture = picture,
            )
            val drift = if (motion) amp * 1.3f * kotlin.math.hypot(fallX, fallY) + kotlin.math.hypot(pushX, pushY) else 0f
            // text through the lyric blur; a picture only lightly (a strong blur over a large area reads as a fade),
            // more as it sinks into the paper lying back (out of focus with depth)
            val textRadius = (4.2f * v * v + 1.8f * v) * density
            val radius = if (picture) {
                minOf(textRadius, (1.6f + 2.6f * maxOf(0f, flat - .15f) * lvl.coerceAtMost(1.5f)) * density)
            } else textRadius
            val blurReach = blurReach(radius)
            if (sh33 != null) {
                setUp(AgslInputs(sh33))
                val fx = android.graphics.RenderEffect.createRuntimeShaderEffect(sh33, "content")
                renderEffect = (if (radius < .3f) fx else android.graphics.RenderEffect.createChainEffect(fx,
                    android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.DECAL))).asComposeRenderEffect()
            }
            // Drawn over only as much round the layer as its ink can reach: a runtime shader can draw where its content
            // has nothing, so its effect was worked out over the whole page (the canvas's clip) every frame, for every
            // layer changing at once. The layer itself is as it always was; only where its effect is worked out ends.
            // How far anything can get (bounds of travel()'s terms, px), from wherever the layer holds ink: through the
            // blur, then out by its scatter, its drift down the glass and the jolt, out of focus with depth, and seen
            // larger coming down from above about its middle (a layer that is one element); each registered element's
            // grains the same way about its own.
            val zUp = kotlin.math.min(lift, deep)                // the most a grain is seen larger by: 1 / (1 - zUp)
            fun reach(spr: Float) = (1.99f * spr + drift) * tt + 1.415f * defocus * deep
            // where the ink is: anywhere in the layer, or only in the picture's box (a picture's own gather or
            // scatter, [boxed]; a picture's change, unless the cover in it is in the middle of its own entrance, its
            // grains out round its box)
            val inset = if (boxed || picture && host.parts.none { it.handle?.innerBusy == true }) padPx else 0f
            val hx = size.width / 2f - inset + blurReach; val hy = size.height / 2f - inset + blurReach
            val r0 = reach(spread)
            val ox = if (parts == 0) (hx + r0) / (1f - zUp) else hx + r0
            val oy = if (parts == 0) (hy + r0) / (1f - zUp) else hy + r0
            val cx = size.width / 2f; val cy = size.height / 2f
            var l = cx - ox; var tp = cy - oy; var r = cx + ox; var b = cy + oy
            for (k in 0 until parts) {
                val bl = host.boxes[k * 4]; val bt = host.boxes[k * 4 + 1]; val br = host.boxes[k * 4 + 2]; val bb = host.boxes[k * 4 + 3]
                val e = (reach(host.spreads[k]) + kotlin.math.max(br - bl, bb - bt) / 2f * zUp) / (1f - zUp)
                l = kotlin.math.min(l, bl - e); tp = kotlin.math.min(tp, bt - e); r = kotlin.math.max(r, br + e); b = kotlin.math.max(b, bb + e)
            }
            val m = 2f * density
            if (gl != null) {
                // (a picture of its own: no larger than what is on the screen, with room for it to have moved meanwhile)
                val room = 48f * density
                val seen = lc?.takeIf { it.isAttached }?.let { c -> runCatching { c.localBoundingBoxOf(c.findRootCoordinates(), false) }.getOrNull() }
                if (seen != null) { l = maxOf(l, seen.left - room); tp = maxOf(tp, seen.top - room); r = minOf(r, seen.right + room); b = minOf(b, seen.bottom + room) }
                gl.through(glMorph(parts > 0, motion), if (radius < .3f) 0f else radius, wholeBox(l - m, tp - m, maxOf(l, r) + m, maxOf(tp, b) + m), lively = true, fill = ::setUp)
                return@graphicsLayer
            }
            shape = OutsetRect(l - m, tp - m, r + m, b + m)
            clip = true
        } else {
            // Older devices (or a failed morph shader): the same grain by grain (LegacyGrain, below), through the
            // lyric blur where there is one (Android 12), without the travel. It used to be an alpha fade, which no
            // other part of the screen does and which turned marked covers gray under 兼容渲染's true screen.
            alpha = if (v >= 1f) 0f else 1f
            if (android.os.Build.VERSION.SDK_INT >= 31 && v > 0f) { val r = (4.2f * v * v + 1.8f * v) * density; renderEffect = androidx.compose.ui.graphics.BlurEffect(r, r, androidx.compose.ui.graphics.TileMode.Decal) }
            else if (android.os.Build.VERSION.SDK_INT >= 31) renderEffect = null
        }
    }.drawWithContent {
        // [t] itself is asked, so every step of the change is drawn (host.t is no state: the grains stood still, and
        // whatever drew this again half-way left that moment's mask in place after the change)
        if (gl != null) {
            if (changing?.value != true) drawContent()
            else with(gl) {
                take { this@drawWithContent.drawContent() }
                // Its first picture takes a moment: until then the older way, grain by grain, as is what has no room for one;
                // what comes in is still nothing in that moment (its grains there already would go out again).
                if (has) show()
                else { val v = asked?.value?.invoke() ?: 0f; if (leaving || v < .5f || !coming) inGrains(v, leaving, grainScale) }
            }
        } else if (runtimeShaders && !morphFailed) drawContent() else inGrains(t(), leaving, grainScale)
    }.padding(pad)
}

@androidx.annotation.VisibleForTesting
fun applyMorphUniforms(
    sh: ShaderInputs,
    width: Float,
    height: Float,
    padPx: Float,
    density: Float,
    t: Float,
    leaving: Boolean,
    spread: Float,
    parts: Int,
    tt: Float,
    t085: Float,
    sink: Float,
    lift: Float,
    amp: Float,
    defocus: Float,
    fallX: Float,
    fallY: Float,
    pushX: Float,
    pushY: Float,
    boxes: FloatArray,
    spreads: FloatArray,
    margins: FloatArray,
    minX: Float,
    minY: Float,
    maxX: Float,
    maxY: Float,
    maxPartMargin: Float,
    hasMotion: Boolean,
    grainScale: Float = 1f,
    picture: Boolean = false,
) {
    val tk = if (leaving) t else minOf(1f, t * arriveLag(picture))
    val gain = 1f + 1.6f * tk
    val endFade = 1f - smoothstepCpu(0.78f, 1f, tk)
    val deep = (kotlin.math.abs(sink) / 0.3f).coerceIn(0f, 1f)
    val rateScale = 1f - (if (picture) .12f else .3f) * deep
    val loX = padPx; val loY = padPx
    val hiX = width - padPx; val hiY = height - padPx
    val midX = (loX + hiX) * 0.5f; val midY = (loY + hiY) * 0.5f
    val hsX = maxOf((hiX - loX) * 0.5f, 1f); val hsY = maxOf((hiY - loY) * 0.5f, 1f)
    sh.setFloatUniform("frame", width, height, padPx, density)
    sh.setFloatUniform("morph", t, if (leaving) 1f else 0f, spread, parts.toFloat())
    sh.setFloatUniform("pre0", tt, tk, gain, endFade)
    // Scale only the noise that groups neighbouring device pixels. Preserve the
    // single-pixel lattice, travel, depth weighting and optical blur.
    val cluster = grainScale.coerceIn(.35f, 2f)
    sh.setFloatUniform("pre1", 2.5f * density * cluster, 0.7f * density * cluster, 3.0f * density, rateScale)
    // One picture taking another's place: every grain of its box is the old one's or the new one's, all the way through
    // (its rim hardly ahead of its middle, the new one hardly behind the old). Thinned as text is, half of the box was
    // bare paper in the middle of the change: the cover seemed to blow away, then another to come out of the dust.
    sh.setFloatUniform("pic", if (picture) 1.08f else 1.45f, if (picture) .35f else 1f)
    sh.setFloatUniform("layerBox", midX, midY, hsX, hsY)
    sh.setFloatUniform("layerRect", loX, loY, hiX, hiY)
    if (hasMotion) {
        val dir = if (leaving) 1f else -1f
        val zBase = sink * dir * t085
        val motScale = if (amp > 0f) amp * (if (leaving) 1f else 0.85f) else 0f
        sh.setFloatUniform("motion", fallX, fallY, pushX, pushY)
        sh.setFloatUniform("depth", amp, sink, lift, defocus)
        sh.setFloatUniform("motPre", fallX * motScale, fallY * motScale, dir, 0f)
        sh.setFloatUniform("depthPre", zBase, -lift, maxOf(lift, 0.01f), t085)
    }
    if (parts > 0) {
        sh.setFloatUniform("parts", boxes)
        sh.setFloatUniform("partSpread", spreads)
        sh.setFloatUniform("partMargin", margins)
        sh.setFloatUniform("partBounds", minX, minY, maxX, maxY)
        sh.setFloatUniform("maxPartMargin", maxPartMargin)
    }
}

// grain() multiplies keep by (1 - smoothstep(.78, 1, tk)). At tk == 1 both the
// binary picture threshold and the soft edge produce transparent black, even at nn == 0.
// The host still publishes the real t for covers deciding when to enter.
private fun morphGone(leaving: Boolean, t: Float, picture: Boolean) = t >= 1f || (!leaving && t * arriveLag(picture) >= 1f)

/** How far the new ink starts behind the old (it is nothing until t is below 1 / this). */
private fun arriveLag(picture: Boolean) = if (picture) 1.04f else 1.25f

/**
 * The noToner marker on each picture registered in [host]'s layer, after the layer is drawn, while it changes and
 * shows (only then is it drawn through an effect, apart from the page; whole or gone it draws straight onto the page,
 * or not at all, and each picture's own mark holds).
 *
 * Only where the layer has ink: over the picture's box the layer ([layer]) is drawn once more, at 1/255 of its alpha,
 * taking that much away (DstOut), so a pixel the picture's grains cover goes from 255 to 254 and the paper between them
 * stays as it was. (Marking the whole box marked that paper too, which then skipped the toner and showed as a white
 * square as the picture began to come in.) Within the picture's own box only: round it the layer also holds the
 * text, rules and icons beside it, and the mask can't tell their ink from the picture's, so marked they would skip the
 * toner (blacker, without the panel's grain) while the change lasts. The few grains scattered past the edge take the
 * toner instead, a thin rim going out of focus. (Tried both ways, v0.24.0: the box keeps the colours where they show.)
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.markPictureParts(host: MorphHost, layer: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    val lc = host.coords ?: return
    if (!lc.isAttached) return
    for (part in host.parts) {
        if (!part.picture) continue
        val c = part.coords ?: continue
        if (!c.isAttached) continue
        val r = runCatching { lc.localBoundingBoxOf(c, false) }.getOrNull() ?: continue
        if (r.width < 1f || r.height < 1f) continue
        drawIntoCanvas { canvas ->
            canvas.saveLayer(r, MARK_PAINT)
            canvas.clipRect(r)
            layer()
            canvas.restore()
        }
    }
}

// (made on first use: an Android Paint made as the file loads broke the plain JVM tests of this file's other functions)
private val MARK_PAINT by lazy(LazyThreadSafetyMode.NONE) { androidx.compose.ui.graphics.Paint().apply { blendMode = androidx.compose.ui.graphics.BlendMode.DstOut; alpha = 1f / 255f } }

/**
 * A marked picture's change, grain by grain (no blur, no travel, alpha never in between): the arriving one's grains
 * come where the leaving one's go. [t] 1 is not there / gone. Android 13+, else a fade.
 */
fun Modifier.grainFade(leaving: Boolean, grainScale: Float = 1f, t: () -> Float): Modifier = if (!runtimeShaders) graphicsLayer {
    val v = t()
    // (older devices: grain by grain all the same, by blending; see LegacyGrain)
    alpha = if (v >= 1f) 0f else 1f
}.drawWithContent { inGrains(t(), leaving, grainScale) } else graphicsLayer {
    val v = t()
    if (runtimeShaders) {
        val q = (v * 24f).roundToIntSafe()
        if (grainFadeCache.size > 120) grainFadeCache.clear()
        val cluster = grainScale.coerceIn(.35f, 2f)
        val fx = if (q <= 0) null else grainFadeCache.getOrPut("$q/$leaving/$density/$cluster") {
            runCatching {
                val sh = android.graphics.RuntimeShader(GRAIN)
                sh.setFloatUniform("keep", 1f - q / 24f); sh.setFloatUniform("inv", if (leaving) 1f else 0f); sh.setFloatUniform("d07", 0.7f * density * cluster)
                android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content").asComposeRenderEffect()
            }.getOrNull() ?: return@graphicsLayer run { alpha = 1f - v }
        }
        renderEffect = fx
        // its effect worked out over the layer alone: it draws only where the picture is, at the same pixel (the
        // layer's own image ends at its box anyway); see inkMorph
        clip = fx != null
        alpha = if (q >= 24) 0f else 1f
    } else alpha = 1f - v
}

/** How far the blur and the scatter may spread past the element's own box (no motion). */
private val MORPH_BLEED = 16.dp

/**
 * Gives what follows [pad] more room on every side while the element keeps its own size and place in the layout;
 * follow it with the layer, then padding(pad), so the layer is larger than the element and the blur can spread past
 * the element's box instead of being cut at its edge.
 */
internal fun Modifier.bleed(pad: androidx.compose.ui.unit.Dp): Modifier = this.layout { m, c ->
    val px = pad.roundToPx()
    val inner = m.measure(androidx.compose.ui.unit.Constraints(
        minWidth = c.minWidth + 2 * px, minHeight = c.minHeight + 2 * px,
        maxWidth = if (c.hasBoundedWidth) c.maxWidth + 2 * px else androidx.compose.ui.unit.Constraints.Infinity,
        maxHeight = if (c.hasBoundedHeight) c.maxHeight + 2 * px else androidx.compose.ui.unit.Constraints.Infinity))
    layout((inner.width - 2 * px).coerceAtLeast(0), (inner.height - 2 * px).coerceAtLeast(0)) { inner.place(-px, -px) }
}

private fun Float.roundToIntSafe() = kotlin.math.round(this).toInt()

private var grainCache: ImageBitmap? = null
private fun grainTile(): ImageBitmap = grainCache ?: run {
    val r = Random(11); val n = 96
    val ink = Color(0xE1191919).toArgb(); val paper = Color(0xEBECEBE6).toArgb()
    val px = IntArray(n * n) { val v = r.nextFloat(); if (v < .24f) ink else if (v < .42f) paper else 0 }
    android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap().also { grainCache = it }
}

/**
 * A small region that redraws in place when [key] changes (likes, play state, the current lyric line):
 * A lifts the old ink and settles the new, C fades with LCD lag, D scans the block in 8 steps.
 *
 * [content] must draw from the value it is given, not from the caller's current data: while a change runs, the
 * leaving side is drawn with its own (old) value. Pass the data itself as [key] and say what counts as a change with
 * [contentKey] (a track by its id, a load by loading / failed / done); a new value with the same content key updates
 * in place without a change.
 */
@Composable
fun <K> Refresh(key: K, modifier: Modifier = Modifier, picture: Boolean = false, contentKey: (K) -> Any? = { it },
               contentAlignment: androidx.compose.ui.Alignment = androidx.compose.ui.Alignment.TopStart, animateSize: Boolean = true,
               content: @Composable (K) -> Unit) {
    val ink = LocalInk.current
    if (!ink.partialRefresh || ink.instant) {
        // e-ink: the block flashes inverted for a moment when it changes (local refresh), then shows the new content
        var flash by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        val ck = contentKey(key)
        var last by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(ck) }
        if (ink.eink && ink.einkFlash && last != ck) androidx.compose.runtime.LaunchedEffect(ck) { flash = true; kotlinx.coroutines.delay(70); flash = false; last = ck }
        androidx.compose.foundation.layout.Box(modifier) {
            content(key)
            if (flash) androidx.compose.foundation.Canvas(Modifier.matchParentSize()) { drawRect(ink.palette.fg) }
        }
        return
    }
    val morph = ink.isA && ink.inkMorph
    // a picture keeps its "leave me alone" marker while it morphs or changes: whole pixels only (see noToner)
    val mark = picture && ink.isA && LocalMarkPictures.current && !ink.inkOnImages && !LocalPictureMarked.current
    // without the morph a marked picture changes grain by grain instead of by a fade
    val grain = mark && !morph
    // The transition follows the content key alone, and each key shows the newest value given for it: a value that
    // changes without changing its key (the playing track published again with details filled in) used to re-target
    // the transition mid-change, which cut the morph short and rebuilt the arriving content (the cover jumped whole)
    val ck = contentKey(key)
    // the current key shows the newest value (read as state, so it updates in place); a key on its way out keeps the
    // last value it showed, remembered once each composition is committed (a few at most: older ones are dropped)
    val current = androidx.compose.runtime.rememberUpdatedState(key)
    val shown = androidx.compose.runtime.remember { LinkedHashMap<Any?, K>() }
    androidx.compose.runtime.SideEffect {
        shown.remove(ck); shown[ck] = key
        while (shown.size > 4) shown.remove(shown.keys.first())
    }
    val state = remember { SeekableTransitionState(ck) }
    val tr = rememberTransition(state, label = "refresh")
    val firstDraw = remember(ck) { CompletableDeferred<Unit>() }
    LaunchedEffect(ck) {
        if (ck == state.targetState) return@LaunchedEffect
        val frames = coroutineContext[MonotonicFrameClock]
        if (frames == null || ck == state.currentState || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            state.animateTo(ck)
        } else {
            // Let AnimatedContent compose the target at time zero, then start its clock after the first draw.
            withContext(object : MonotonicFrameClock {
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    firstDraw.await()
                    return frames.withFrameNanos(onFrame)
                }
            }) { state.animateTo(ck) }
        }
    }
    val drawGate = if (ck == state.targetState && ck != state.currentState) Modifier.signalDraw(firstDraw) else Modifier
    // Mark the combined old/new output, not each layer (which would be marked and then
    // become opaque again when composited over the previous cover or page).
    tr.AnimatedContent(modifier.animatedArtworkColor(mark).then(drawGate), contentAlignment = contentAlignment, transitionSpec = {
        // [animateSize] off: as large as the larger of the two while they change, then the new one's size at once
        // (for a caller that draws its own frame round it, see the desktop lyric: every step of an animated size
        // re-centred the words by a rounded pixel, back and forth, and they shivered)
        val ct = when (ink.theme) {
            ThemeId.A -> if (morph || grain) (EnterTransition.None togetherWith ExitTransition.KeepUntilTransitionsFinished) using androidx.compose.animation.SizeTransform(clip = false)
                         else if (picture) fadeIn(tween(440, easing = PictureEase)) togetherWith fadeOut(tween(260, easing = PictureEase))
                         else if (ink.transition == Transition.ANIM) fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                         else fadeIn(tween(360, easing = LinearEasing)) togetherWith fadeOut(tween(170))
            ThemeId.C -> if (picture) fadeIn(tween(200, easing = PictureEase)) togetherWith fadeOut(tween(400, easing = PictureEase))
                         else fadeIn(tween(120)) togetherWith fadeOut(tween(320, easing = swift))
            ThemeId.D -> EnterTransition.None togetherWith fadeOut(tween(150))
        }
        if (animateSize) ct else ct using null
    }) { c ->
        val now = current.value
        @Suppress("UNCHECKED_CAST") val k = (if (contentKey(now) == c || !shown.containsKey(c)) now else shown[c]) as K
        if (ink.theme == ThemeId.D) {
            val p = transition.animateFloat({ tween(200, easing = stepped(8)) }, label = "d") { if (it == EnterExitState.Visible) 1f else 0f }
            androidx.compose.foundation.layout.Box(Modifier.scanClip({ p.value }, transition.targetState == EnterExitState.Visible, grain = false).graphicsLayer()) { content(k) }
        } else if (grain) {
            val v = transition.animateFloat({ tween(PICTURE_MS - 120, easing = PictureEase) }, label = "grain") { if (it == EnterExitState.Visible) 0f else 1f }
            androidx.compose.foundation.layout.Box(Modifier.grainFade(transition.targetState != EnterExitState.Visible) { v.value }) {
                CompositionLocalProvider(LocalPictureMarked provides true) { content(k) }
            }
        } else if (morph) {
            // both at once: the old one blurs away while the new one comes into focus, grains complementary (no gap)
            // (a picture: its own, gentler curve; text keeps the morph's)
            val v = transition.animateFloat({ if (picture) tween(PICTURE_MS, easing = PictureEase) else tween(MORPH_MS, easing = inOut) }, label = "ink") { if (it == EnterExitState.Visible) 0f else 1f }
            val leaving = transition.targetState != EnterExitState.Visible
            androidx.compose.foundation.layout.Box(Modifier.inkMorph(leaving, picture, reMarkPictures = !mark) { v.value }) {
                CompositionLocalProvider(LocalPictureMarked provides (mark || LocalPictureMarked.current)) { content(k) }
            }
        } else CompositionLocalProvider(LocalPictureMarked provides (mark || LocalPictureMarked.current)) { content(k) }
    }
}

/**
 * True while the page is still hidden under the refresh that brings it in (A's scan, D's steps): a picture arriving
 * meanwhile waits to make its entrance until it can be seen (it used to play it unseen under the frozen old page).
 */
val LocalPageHidden = androidx.compose.runtime.staticCompositionLocalOf<() -> Boolean> { { false } }

/** True inside a region that already carries the picture marker, so a picture there does not mark itself again. */
val LocalPictureMarked = androidx.compose.runtime.staticCompositionLocalOf { false }


/**
 * Something that appears or goes away (sheets, bars, guides, rows), with the screen's own physics, so nothing pops:
 * A develops in four gray steps (e-ink), C slides a little with LCD lag, D steps open from the top in 8 rows.
 * [sheet] slides a C panel all the way in from the bottom (a window moving, so it moves smoothly);
 * [fadeOnly] is for scrims.
 */
@Composable
fun ScreenVisibility(visible: Boolean, modifier: Modifier = Modifier, sheet: Boolean = false, fadeOnly: Boolean = false, morph: Boolean = true,
                     content: @Composable androidx.compose.animation.AnimatedVisibilityScope.() -> Unit) {
    val ink = LocalInk.current
    // A with 墨迹消散: things come and go with the lyric-blur transition too (they used to blink in and out)
    if (ink.isA && ink.inkMorph && !ink.instant && !sheet && morph) {
        androidx.compose.animation.AnimatedVisibility(visible, modifier, EnterTransition.None, ExitTransition.None) {
            val v = transition.animateFloat({ tween(380, easing = inOut) }, label = "inkVis") { if (it == EnterExitState.Visible) 0f else 1f }
            androidx.compose.foundation.layout.Box(Modifier.inkMorph(transition.targetState != EnterExitState.Visible) { v.value }) { content() }
        }
        return
    }
    val enter: EnterTransition; val exit: ExitTransition
    when {
        ink.instant -> { enter = EnterTransition.None; exit = ExitTransition.None }
        // sheets, every screen: the whole panel rises from below the edge in one movement, fully drawn from the first
        // frame (no fade on top of the slide), on Apple's curve, and goes back down the same way
        sheet -> {
            enter = androidx.compose.animation.slideInVertically(tween(SHEET_IN_MS, easing = AppleEase)) { it }
            exit = androidx.compose.animation.slideOutVertically(tween(SHEET_OUT_MS, easing = AppleEase)) { it }
        }
        ink.theme == ThemeId.A || fadeOnly -> { enter = fadeIn(tween(260, easing = swift)); exit = fadeOut(tween(200, easing = swift)) }
        ink.theme == ThemeId.C -> {
            enter = fadeIn(tween(160)) + androidx.compose.animation.slideInVertically(tween(300, easing = swift)) { if (sheet) it else it / 8 }
            exit = fadeOut(tween(320, easing = swift)) + androidx.compose.animation.slideOutVertically(tween(300, easing = swift)) { if (sheet) it else it / 8 }
        }
        else -> {
            enter = androidx.compose.animation.expandVertically(tween(240, easing = stepped(8)), expandFrom = if (sheet) androidx.compose.ui.Alignment.Bottom else androidx.compose.ui.Alignment.Top)
            exit = androidx.compose.animation.shrinkVertically(tween(200, easing = stepped(8)), shrinkTowards = if (sheet) androidx.compose.ui.Alignment.Bottom else androidx.compose.ui.Alignment.Top)
        }
    }
    androidx.compose.animation.AnimatedVisibility(visible, modifier, enter, exit, content = content)
}


/**
 * Something that appears when it is composed (a note, a "nothing found" line, a find box): it comes in the screen's
 * way (A: out of the lyric blur; C: a short fade; D: stepped) instead of popping up.
 */
@Composable
fun Appear(modifier: Modifier = Modifier, enabled: Boolean = true, stagger: Boolean = false, content: @Composable () -> Unit) {
    val ink = LocalInk.current
    val run = enabled && !ink.instant
    val t = remember { androidx.compose.animation.core.Animatable(if (run) 1f else 0f) }
    var done by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(!run) }
    val firstDraw = remember { if (run) CompletableDeferred<Unit>() else null }
    val list = if (stagger && run && !done) LocalListEntranceStagger.current else null
    val position = if (list != null) remember { EntrancePosition() } else null
    LaunchedEffect(Unit) {
        if (run) try {
            if (coroutineContext[MotionDurationScale]?.scaleFactor != 0f) {
                firstDraw?.await()
                if (list != null) {
                    val delayMs = list.nextFrameDelay(position?.bounds)
                    if (delayMs > 0) delay(delayMs)
                }
            }
            t.animateTo(0f, tween(if (ink.isD) 200 else 340, easing = if (ink.isD) stepped(6) else inOut))
        } finally { done = true }
    }
    val m = when {
        !run || done -> Modifier      // no layer at all once settled or on scrolled-in rows
        ink.isA && ink.inkMorph -> Modifier.inkMorph(false) { t.value }
        else -> Modifier.graphicsLayer { alpha = 1f - t.value }
    }
    val entrance = if (run && !done && firstDraw != null) Modifier.signalDraw(firstDraw).then(position?.modifier ?: Modifier) else Modifier
    androidx.compose.foundation.layout.Box(modifier.then(entrance).then(m)) { content() }
}

private fun Modifier.signalDraw(done: CompletableDeferred<Unit>): Modifier = drawWithContent {
    drawContent()
    if (!done.isCompleted) done.complete(Unit)
}

val LocalListEntranceStagger = staticCompositionLocalOf<ListEntranceStagger?> { null }

class EntrancePosition {
    private var coordinates: LayoutCoordinates? = null
    val bounds: Rect? get() = coordinates?.takeIf { it.isAttached }?.boundsInWindow()
    val modifier: Modifier = Modifier.onGloballyPositioned { coordinates = it }
}

/** Orders the ink effects ready on the same frame by their visible positions, including covers side by side. */
class ListEntranceStagger {
    private class Entrance(val bounds: Rect) { var delayMs = 0L }
    private val pending = ArrayList<Entrance>()

    suspend fun nextFrameDelay(bounds: Rect?): Long {
        val entrance = bounds?.takeUnless { it.isEmpty || coroutineContext[MotionDurationScale]?.scaleFactor == 0f }
            ?.let { Entrance(it).also(pending::add) }
        try {
            return withFrameNanos {
                if (pending.isNotEmpty()) {
                    pending.sortWith(compareBy({ it.bounds.top }, { it.bounds.left }))
                    pending.forEachIndexed { index, item -> item.delayMs = index.coerceAtMost(8) * 25L }
                    pending.clear()
                }
                entrance?.delayMs ?: 0L
            }
        } finally {
            if (entrance != null) pending.remove(entrance)
        }
    }
}

/**
 * One row of a list as it is shown: an item of the list, or one just taken out of it that is still going where it
 * stood ([leaving]; [index] is then where it was). Made by [rememberLeaving], drawn through [LeavingRow].
 */
class ShownRow<out T> internal constructor(val item: T, val key: Any, val index: Int, internal val gone: GoneRow?) {
    val leaving: Boolean get() = gone != null
}

/** A row taken out of its list, going: its ink first ([out], 0 whole .. 1 gone), then its space closing ([shut]). */
class GoneRow internal constructor(internal val key: Any, internal val item: Any?, internal val at: Int, internal val after: Any?, internal val seq: Long) {
    internal val out = androidx.compose.animation.core.Animatable(0f)
    internal val shut = androidx.compose.animation.core.Animatable(0f)
}

private class LeavingMemo {
    var items: List<Any?>? = null
    var keys: List<Any> = emptyList()
    var bases: List<Any> = emptyList()   // the items' own keys, copies not numbered
    var keySet: Set<Any> = emptySet()
    var group: Any? = null
    val gone = ArrayList<GoneRow>()
    var seq = 0L
    // the rows last handed out, and the leaving ones they were made with: the same list while nothing changed, so
    // every row of a long list can skip (a new list each time recomposed all of them)
    var rows: List<ShownRow<*>>? = null
    var rowsGone: List<GoneRow> = emptyList()
}

/**
 * The rows' keys for [rememberLeaving], from their own keys [bases] and the list before ([beforeBases] null: none).
 * A plain removal (what is left is the old list in order, less some rows): every row left keeps its key, so of two
 * copies of a song the one taken out is the one that goes (numbering copies afresh, taking the first A out of A B A
 * left the last A going). Anything else: copies numbered in order.
 */
internal fun leavingKeys(beforeBases: List<Any>?, beforeKeys: List<Any>, bases: List<Any>): List<Any> {
    if (beforeBases != null && bases.size <= beforeBases.size) {
        val m = IntArray(bases.size); var i = 0; var all = true
        for (j in bases.indices) {
            while (i < beforeBases.size && beforeBases[i] != bases[j]) i++
            if (i == beforeBases.size) { all = false; break }
            m[j] = i++
        }
        if (all) return m.map { beforeKeys[it] }
    }
    val seen = HashMap<Any, Int>()
    return bases.map { k -> val n = (seen[k] ?: 0) + 1; seen[k] = n; if (n == 1) k else Pair(k, n) }
}

// more than this many rows going at once is a different list, not rows taken out of it
private const val MAX_LEAVING = 40

/**
 * [items] as a list's rows, with the rows just taken out of it kept where they stood while they go the screen's way
 * (A: the ink scatters, downhill when 墨迹随方位 is on; C: fades; D: scans out), then their space closes; rows after
 * them move up with it instead of jumping (design-spec 8.19). [key] is an item's own identity (a song's id: one shown
 * twice is told apart by its count); a list replaced as a whole (another search, a new queue) or a change of [group]
 * (another tab, a filter) just shows the new rows.
 */
@Composable
fun <T> rememberLeaving(items: List<T>, group: Any? = null, key: (T) -> Any): List<ShownRow<T>> {
    val ink = LocalInk.current
    val on = ink.partialRefresh && !ink.instant
    val memo = androidx.compose.runtime.remember { LeavingMemo() }
    val tick = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    tick.intValue   // a row that has finished going recomposes this
    if (memo.items !== items) {
        val before = memo.items; val beforeKeys = memo.keys
        val bases = items.map(key)
        val keys = leavingKeys(if (before != null) memo.bases else null, beforeKeys, bases)
        val keySet = keys.toHashSet()
        if (memo.group != group || !on) memo.gone.clear()
        else if (before != null) {
            val removed = beforeKeys.indices.filter { beforeKeys[it] !in keySet }
            if (removed.isNotEmpty() && removed.size <= MAX_LEAVING && (removed.size < beforeKeys.size || keys.isEmpty())) {
                val out = removed.toHashSet()
                for (i in removed) {
                    // drawn after the nearest row before it that stays (or at the top)
                    var j = i - 1; while (j >= 0 && j in out) j--
                    memo.gone += GoneRow(beforeKeys[i], before[i], i, if (j >= 0) beforeKeys[j] else null, memo.seq++)
                }
            }
        }
        memo.items = items; memo.keys = keys; memo.bases = bases; memo.keySet = keySet; memo.group = group
        memo.rows = null
    }
    val keys = memo.keys
    // one that comes back while it is still going is simply back
    memo.gone.removeAll { it.key in memo.keySet }
    for (g in memo.gone.toList()) androidx.compose.runtime.key(g) {
        androidx.compose.runtime.LaunchedEffect(g) {
            when {
                ink.isA && ink.inkMorph -> { g.out.animateTo(1f, tween(MORPH_MS, easing = inOut)); g.shut.animateTo(1f, tween(220, easing = swift)) }
                ink.isD -> { g.out.animateTo(1f, tween(200, easing = stepped(8))); g.shut.animateTo(1f, tween(160, easing = stepped(6))) }
                ink.isC -> { g.out.animateTo(1f, tween(320, easing = swift)); g.shut.animateTo(1f, tween(240, easing = swift)) }
                else -> { g.out.animateTo(1f, tween(300, easing = inOut)); g.shut.animateTo(1f, tween(220, easing = swift)) }
            }
            memo.gone.remove(g); tick.intValue++
        }
    }
    @Suppress("UNCHECKED_CAST")
    memo.rows?.let { cached -> if (memo.rowsGone == memo.gone) return cached as List<ShownRow<T>> }
    val rows = ArrayList<ShownRow<T>>(items.size + memo.gone.size)
    items.forEachIndexed { i, t -> rows += ShownRow(t, keys[i], i, null) }
    for (g in memo.gone.sortedBy { it.seq }) {
        var at = if (g.after == null) 0 else rows.indexOfFirst { it.key == g.after }.let { if (it < 0) g.at.coerceIn(0, rows.size) else it + 1 }
        // after the ones already going from the same place (taken out before it, or above it in the same change)
        while (at < rows.size && rows[at].gone != null) at++
        @Suppress("UNCHECKED_CAST") rows.add(at, ShownRow(g.item as T, g.key, g.at, g))
    }
    memo.rows = rows; memo.rowsGone = memo.gone.toList()
    return rows
}

/**
 * Draws a row of [rememberLeaving]: as it is, or going. Always the same frame round [content], so a row's own state
 * (its cover, its entrance) stays as it was when it starts to go. Its taps are the caller's to switch off.
 */
@Composable
fun LeavingRow(row: ShownRow<*>, content: @Composable () -> Unit) {
    val ink = LocalInk.current
    val g = row.gone
    val shut = if (g == null) Modifier else Modifier.layout { m, c ->
        val pl = m.measure(c)
        layout(pl.width, kotlin.math.round(pl.height * (1f - g.shut.value)).toInt()) { pl.place(0, 0) }
    }
    androidx.compose.foundation.layout.Box(shut) {
        // A: the morph's leaving half, drifting further than a change in place (the row is gone for good)
        androidx.compose.foundation.layout.Box(when {
            g == null -> Modifier
            ink.isA && ink.inkMorph -> Modifier.inkMorph(leaving = true, far = true) { g.out.value }
            else -> Modifier.changeSide(ink, leaving = true) { g.out.value }
        }) { content() }
    }
}

/** A picture gathering out of the ink blur as it first appears (the morph's arriving half); [t] 1 is not there yet. */
fun Modifier.inkGather(grainScale: Float = 1f, t: () -> Float): Modifier =
    inkMorph(false, true, boxed = true, grainScale = grainScale, t = t)

/** What a picture replaces (its placeholder) going away in the complementary grain while the picture gathers; [t] 1 is gone. */
fun Modifier.inkScatter(grainScale: Float = 1f, t: () -> Float): Modifier =
    inkMorph(true, true, boxed = true, grainScale = grainScale, t = t)

/** The paper grain of the scan edge as a brush (press feedback uses it for the rim of its ink wash). */
internal fun grainBrush(): ShaderBrush = sharedGrain ?: ShaderBrush(ImageShader(grainTile(), TileMode.Repeated, TileMode.Repeated)).also { sharedGrain = it }
private var sharedGrain: ShaderBrush? = null

/**
 * Things that keep moving (a scrolling title, a progress bar, the time) register where they are, so a refresh around
 * them freezes only the content: they go on moving instead of stopping for the length of the scan. A thing counts only
 * if it is in the same place before and after the change (the same element, not a new page's).
 */
object LiveRegions {
    private val map = HashMap<Any, androidx.compose.ui.geometry.Rect>()
    internal fun put(k: Any, r: androidx.compose.ui.geometry.Rect) { map[k] = r }
    internal fun remove(k: Any) { map.remove(k) }
    internal fun snapshot(): Map<Any, androidx.compose.ui.geometry.Rect> = HashMap(map)
}

/** Marks this element as moving content (see [LiveRegions]). */
@Composable
fun Modifier.live(): Modifier {
    val key = androidx.compose.runtime.remember { Any() }
    androidx.compose.runtime.DisposableEffect(key) { onDispose { LiveRegions.remove(key) } }
    return this.onGloballyPositioned { LiveRegions.put(key, it.boundsInWindow()) }
}

private fun androidx.compose.ui.geometry.Rect.near(o: androidx.compose.ui.geometry.Rect) =
    kotlin.math.abs(left - o.left) < 2f && kotlin.math.abs(top - o.top) < 2f && kotlin.math.abs(right - o.right) < 2f && kotlin.math.abs(bottom - o.bottom) < 2f

/** Runs [block] with every rectangle in [holes] cut out of the clip. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.exceptLive(holes: List<androidx.compose.ui.geometry.Rect>, i: Int = 0, block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    if (i >= holes.size) { block(); return }
    val r = holes[i]
    clipRect(r.left, r.top, r.right, r.bottom, clipOp = androidx.compose.ui.graphics.ClipOp.Difference) { exceptLive(holes, i + 1, block) }
}

/**
 * When fresh data last replaced what a page was already showing (a cached or remembered copy). Elements whose value
 * changes in place right then (a title, a count, a cover) make that change the screen's way instead of switching in
 * one frame (design-spec 8.19); a value that changes at other times (a clock, a slider) just changes.
 */
object DataRefresh {
    // each page's own moment (two pages both getting fresh data during a page change: one slot let the second mark
    // take the first page's away, and that page's changes switched in one frame). Pages are dropped with their loads.
    private val at = java.util.WeakHashMap<Any, Long>()
    private val outside = Any()   // the key for "not on a page"
    /** Fresh data has just replaced what was shown on [page] (its [LocalPageLoads]; null outside pages): call it as
     *  the new value is handed over. */
    fun mark(page: Any?) { synchronized(at) { at[page ?: outside] = android.os.SystemClock.uptimeMillis() } }
    /** Within a moment of [mark] for this [page] (another page's refresh is not this one's): long enough for every
     *  element showing the new data to have recomposed. */
    fun recent(page: Any?): Boolean =
        synchronized(at) { at[page ?: outside] }?.let { android.os.SystemClock.uptimeMillis() - it < 900L } == true
}

/** An element's value changing in place: the value it is leaving ([prev], null when it is not changing) and how far. */
class Change<T> internal constructor(internal var shown: T) {
    var prev: T? = null; internal set
    internal var gen = 0
    // made on the first change only (every text on screen holds one of these)
    internal var p: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>? = null
    // the change under way (its number and animation), once started. State, so a layer drawing from [progress]
    // follows it: read as plain fields, a layer's first pass (before the start) read no state at all, was never run
    // again, and the old value stayed whole to the end and then gave way at once (a hard cut after a still pause)
    internal val run = androidx.compose.runtime.mutableStateOf<Pair<Int, androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>>?>(null)
    /** 0 as the change starts (the old value whole), 1 at its end. */
    val progress: Float get() = run.value?.let { (g, a) -> if (g == gen) a.value else 0f } ?: 0f
}

/**
 * Follows [value]; when it changes and [animate] says so (by default: fresh data has just come in for this page, see
 * [DataRefresh]), keeps the old one as [Change.prev] for the screen's change
 * (A: the ink morph, or a fade; C: a fade with the LCD's lag; D: the new one scans in over the old, 8 steps).
 * Decided in the frame the value changes, so the new value never shows whole for a frame first.
 */
@androidx.compose.runtime.Composable
fun <T> rememberChange(value: T, animate: (() -> Boolean)? = null): Change<T> {
    val ink = LocalInk.current
    val page = LocalPageLoads.current
    val ch = androidx.compose.runtime.remember { Change(value) }
    val tick = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    if (ch.shown != value) {
        if (ink.partialRefresh && !ink.instant && (animate?.invoke() ?: DataRefresh.recent(page))) { ch.prev = ch.shown; ch.gen++ } else ch.prev = null
        ch.shown = value
    }
    tick.intValue
    if (ch.prev != null) androidx.compose.runtime.LaunchedEffect(ch.gen) {
        val a = ch.p ?: androidx.compose.animation.core.Animatable(0f).also { ch.p = it }
        a.snapTo(0f); ch.run.value = ch.gen to a
        val spec: androidx.compose.animation.core.AnimationSpec<Float> = when {
            ink.isA && ink.inkMorph -> tween(MORPH_MS, easing = inOut)
            ink.isD -> tween(200, easing = stepped(8))
            ink.isC -> tween(320, easing = swift)
            else -> tween(300, easing = inOut)
        }
        a.animateTo(1f, spec)
        ch.prev = null; ch.run.value = null; tick.intValue++
    }
    return ch
}

/**
 * One side of an in-place change ([rememberChange]): the old value leaving ([leaving]) or the new one arriving, [p]
 * the change's progress. A text's or a block's look; pictures have their own (Cover).
 */
fun Modifier.changeSide(ink: InkStyle, leaving: Boolean, p: () -> Float): Modifier = when {
    ink.isA && ink.inkMorph -> inkMorph(leaving) { if (leaving) p() else 1f - p() }
    // D: the new one scans in from the top over the old, which is covered row by row
    ink.isD -> drawWithContent {
        val v = p(); val y = size.height * v
        if (leaving) { if (v < 1f) clipRect(top = y) { this@drawWithContent.drawContent() } }
        else if (v > 0f) clipRect(bottom = y) { this@drawWithContent.drawContent() }
    }
    else -> graphicsLayer { alpha = if (leaving) 1f - p() else p() }
}
