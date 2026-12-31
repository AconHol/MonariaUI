package ink.music.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.AppSettings
import ink.music.ui.theme.*
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

// ---------- 播放侧栏宽度: how wide the always-visible now playing is beside the pages ----------

internal const val PANEL_LEAST = .8f
internal const val PANEL_MOST = 1.5f

/** What a window of this size gets (see InkMusicApp), in the app's dp. */
internal fun windowKind(w: Float, h: Float) = when {
    w < 600f -> WindowKind.Phone
    h < 520f -> WindowKind.Landscape
    else -> WindowKind.Tablet
}

/** The panel's own width (100 %). D's is its faceplate and keys on a phone on its side; on a tablet that lies across the top. */
internal fun panelBase(win: WindowKind, d: Boolean): Dp = if (win == WindowKind.Tablet) 320.dp else if (d) 330.dp else 250.dp
internal fun railWidth(win: WindowKind): Dp = if (win == WindowKind.Tablet) 76.dp else 64.dp

/** The widest it goes in a window [total] wide: the pages beside it keep a phone's narrow column. Never less than its own width. */
internal fun panelMost(win: WindowKind, d: Boolean, total: Dp): Float =
    ((total - (if (d) 0.dp else railWidth(win)) - 240.dp) / panelBase(win, d)).coerceIn(1f, PANEL_MOST)

internal fun AppSettings.panelScale(win: WindowKind) = if (win == WindowKind.Tablet) sidePanelTablet else sidePanelLandscape
internal fun AppSettings.withPanel(win: WindowKind, v: Float) = if (win == WindowKind.Tablet) copy(sidePanelTablet = v) else copy(sidePanelLandscape = v)

/** The window's size in the app's own dp (显示大小 counted in). */
@Composable
internal fun windowDp(): DpSize {
    val c = LocalConfiguration.current; val k = LocalContext.current.resources.displayMetrics.density / LocalDensity.current.density
    return DpSize((c.screenWidthDp * k).dp, (c.screenHeightDp * k).dp)
}

/**
 * The panel's width as it stands: [live] follows the finger on its edge, or glides to a width set in the settings;
 * [rest] is the one it last settled at, which its cover is laid out for (on the way it is only scaled).
 */
@Stable
internal class PanelWidth(val base: Dp, private val most: Float, start: Float, private val save: (Float) -> Unit) {
    private var scale by mutableFloatStateOf(start)
    private var at by mutableFloatStateOf(start)
    /** Where it is going: the saved width, or the one the finger left it at (saved a moment later). */
    var goal by mutableFloatStateOf(start)
    var dragging by mutableStateOf(false); private set
    val live: Dp get() = base * scale
    val rest: Dp get() = base * at
    fun drag(by: Dp) { dragging = true; scale = (scale + by / base).coerceIn(PANEL_LEAST, most) }
    fun drop() {
        // (its own width is easy to find again)
        goal = if (abs(scale - 1f) < .025f) 1f else (scale * 100).roundToInt() / 100f
        dragging = false
        save(goal)
    }
    suspend fun settle(still: Boolean) {
        val to = goal.coerceIn(PANEL_LEAST, most)
        if (!still && abs(to - scale) > .001f) animate(scale, to, animationSpec = tween(380, easing = CubicBezierEasing(.2f, .7f, .2f, 1f))) { v, _ -> scale = v }
        scale = to; at = to
    }
}

@Composable
internal fun rememberPanelWidth(): PanelWidth {
    val ink = LocalInk.current; val win = LocalWindow.current; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val saved = s.panelScale(win); val most = panelMost(win, ink.isD, windowDp().width)
    val w = remember(win, ink.isD, most) { PanelWidth(panelBase(win, ink.isD), most, saved.coerceIn(PANEL_LEAST, most)) { v -> scope.launch { b.settings.update { it.withPanel(win, v) } } } }
    LaunchedEffect(w, saved) { w.goal = saved }
    LaunchedEffect(w, w.goal, w.dragging) { if (!w.dragging) w.settle(ink.instant) }
    return w
}

/**
 * The panel's edge towards the pages, [grow] = 1 when the panel lies left of it, −1 when right: two short lines to hold
 * it by, and a strip as wide as the panel's margin that takes a drag along it.
 */
@Composable
internal fun PanelEdge(w: PanelWidth, grow: Int, modifier: Modifier = Modifier, line: Boolean = true) {
    if (LocalTv.current) return          // nothing there to drag it with
    val ink = LocalInk.current; val p = ink.palette
    val held by animateFloatAsState(if (w.dragging) 1f else 0f, if (ink.instant) snap() else tween(160), label = "edge")
    // (a panel at the right is caught a little outside its edge too: a finger aims at the line itself)
    Canvas((if (grow > 0) modifier.width(16.dp) else modifier.offset(x = -OUT).width(16.dp + OUT)).fillMaxHeight().pointerInput(w, grow) {
        detectHorizontalDragGestures(onDragEnd = { w.drop() }, onDragCancel = { w.drop() }) { ch, dx -> ch.consume(); w.drag((dx * grow).toDp()) }
    }) {
        val x0 = if (grow > 0) size.width / 2 else OUT.toPx()
        if (line && held > 0f) drawRect(p.fg.copy(alpha = held), Offset(x0, 0f), Size(1.5.dp.toPx(), size.height))
        val t = if (ink.isA) 1.dp.toPx() else 1.5.dp.toPx(); val h = 18.dp.toPx() + 8.dp.toPx() * held
        val c = lerpColor(if (ink.isD) ink.faceLine else p.mu2, p.fg, held)
        for (i in 0..1) drawRect(c, Offset(x0 + (if (grow > 0) -3 else 4).dp.toPx() + i * 3.dp.toPx(), (size.height - h) / 2), Size(t, h))
    }
}

/** How far outside a right-hand panel its edge can be caught. */
private val OUT = 8.dp

/** The kinds of window this screen can give the app that have a panel at the side. */
@Composable
internal fun panelKinds(): List<WindowKind> {
    val size = windowDp(); val d = LocalInk.current.isD
    val kinds = listOf(size.width to size.height, size.height to size.width).map { (w, h) -> windowKind(w.value, h.value) }
    return listOf(WindowKind.Tablet, WindowKind.Landscape).filter { it in kinds && !(d && it == WindowKind.Tablet) }
}

/** 播放侧栏宽度: the width under the finger shows in a small picture of the screen at once; the panel itself follows when it lifts. */
@Composable
fun PanelWidthPage(nav: Nav) {
    val ink = LocalInk.current; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val kinds = panelKinds(); val size = windowDp()
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item { PageHeader(nav, tx("播放侧栏宽度")) }
        items(kinds.size) { n ->
            val win = kinds[n]
            // the window as it is now, or this screen turned
            val now = windowKind(size.width.value, size.height.value) == win
            val frame = if (now) size else DpSize(size.height, size.width)
            val saved = s.panelScale(win); val most = panelMost(win, ink.isD, frame.width)
            var pick by remember(win, saved) { mutableFloatStateOf(saved.coerceIn(PANEL_LEAST, most)) }
            var held by remember { mutableStateOf(false) }
            // (while the finger is down the panel keeps still: this page narrows as the panel widens, and the scale
            // would move away under the finger)
            LaunchedEffect(pick, held) { if (!held && abs(pick - saved) > .001f && abs(pick - saved.coerceIn(PANEL_LEAST, most)) > .001f) scope.launch { b.settings.update { it.withPanel(win, pick) } } }
            Column(Modifier.padding(top = 4.dp).pointerInput(Unit) {
                awaitPointerEventScope { while (true) { val e = awaitPointerEvent(PointerEventPass.Final); held = e.changes.any { it.pressed } } }
            }) {
                if (kinds.size > 1) Group(if (win == WindowKind.Tablet) tx("平板") else tx("横屏"))
                val shown by animateFloatAsState(pick, if (ink.instant) snap() else tween(180), label = "width")
                BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                    val k = minOf(maxWidth / frame.width, 210.dp / frame.height, .62f)
                    PanelSketch(win, frame, k) { shown }
                }
                LevelRow(tx("宽度"), pick, PANEL_LEAST, most) { pick = it }
            }
        }
        item {
            ScreenVisibility(kinds.any { s.panelScale(it) != 1f }) { SettingRow(tx("恢复默认宽度")) { scope.launch { b.settings.update { v -> kinds.fold(v) { a, k -> a.withPanel(k, 1f) } } } } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The app in a window of [size], drawn [k] times as large, the panel [scale] of its own width. */
@Composable
private fun PanelSketch(win: WindowKind, size: DpSize, k: Float, scale: () -> Float) {
    val ink = LocalInk.current; val p = ink.palette
    Canvas(Modifier.size(size.width * k, size.height * k)) {
        fun d(v: Dp) = (v * k).toPx()
        val w = this.size.width; val h = this.size.height; val one = 1.dp.toPx()
        val tablet = win == WindowKind.Tablet
        val panel = d(panelBase(win, ink.isD) * scale())
        fun box(x: Float, y: Float, bw: Float, bh: Float, c: Color) { if (bw > 0 && bh > 0) drawRect(c, Offset(x, y), Size(bw, bh)) }
        fun frame(x: Float, y: Float, bw: Float, bh: Float, c: Color) { if (bw > one && bh > one) drawRect(c, Offset(x + one / 2, y + one / 2), Size(bw - one, bh - one), style = Stroke(one)) }
        /** The page: a heading, a row of covers as many as fit, songs under them. */
        fun page(x: Float, y: Float, pw: Float, ph: Float) {
            val m = d(22.dp); val iw = pw - 2 * m
            box(x + m, y + d(18.dp), min2(iw * .4f, d(110.dp)), d(18.dp), p.mu)
            val n = ((iw + d(12.dp)) / d(110.dp)).toInt().coerceAtLeast(2); val g = d(12.dp); val cs = (iw - g * (n - 1)) / n
            val cy = y + d(56.dp)
            for (i in 0 until n) if (cs > 0) box(x + m + i * (cs + g), cy, cs, min2(cs, y + ph - cy), p.fa)
            var ry = cy + cs + d(22.dp)
            while (ry + d(34.dp) < y + ph) {
                box(x + m, ry, d(34.dp), d(34.dp), p.fa); box(x + m + d(46.dp), ry + d(5.dp), (iw - d(46.dp)) * .5f, d(9.dp), p.mu2); box(x + m + d(46.dp), ry + d(20.dp), (iw - d(46.dp)) * .32f, d(7.dp), p.fa)
                ry += d(52.dp)
            }
        }
        /** Five keys, play the big one. */
        fun keys(x: Float, y: Float, kw: Float) { for (i in 0..4) { val s = d(if (i == 2) 44.dp else 18.dp); val cx = x + d(19.dp) + (kw - d(38.dp)) * i / 4f; box(cx - s / 2, y + d(22.dp) - s / 2, s, s, if (i == 2) p.fg else p.mu2) } }
        if (ink.isD) {
            val m = d(18.dp)
            // the faceplate and its keys, the dot-matrix screen beside them
            frame(m, d(30.dp), d(70.dp), d(70.dp), p.fg); frame(m + d(78.dp), d(30.dp), panel - m - d(90.dp), d(70.dp), p.mu2)
            box(m + d(88.dp), d(46.dp), (panel - m - d(120.dp)) * .7f, d(10.dp), p.fg); box(m + d(88.dp), d(66.dp), (panel - m - d(120.dp)) * .5f, d(8.dp), p.mu2)
            frame(m, d(112.dp), panel - m - d(12.dp), d(80.dp), p.mu2); box(m + d(12.dp), d(126.dp), d(72.dp), d(26.dp), p.fg); box(m + d(12.dp), d(170.dp), (panel - m - d(36.dp)) * .45f, d(6.dp), p.fg)
            for (i in 0..3) { val kw = (panel - m - d(12.dp) - 3 * d(6.dp)) / 4; frame(m + i * (kw + d(6.dp)), h - d(60.dp), kw, d(44.dp), p.fg) }
            frame(panel + d(10.dp), d(10.dp), w - panel - d(20.dp), h - d(20.dp), p.mu2)
            page(panel + d(10.dp), d(10.dp), w - panel - d(20.dp), h - d(20.dp))
        } else {
            val rail = d(railWidth(win)); val top = d(24.dp)
            box(d(14.dp), d(9.dp), d(40.dp), d(7.dp), p.mu2)
            for (i in 0..2) box(rail / 2 - d(11.dp), top + d(26.dp) + i * d(48.dp), d(22.dp), d(12.dp), if (i == 0) p.fg else p.mu2)
            box(rail, top, one, h - top, p.ln)
            val x = w - panel; val m = d(if (tablet) 22.dp else 16.dp); val iw = panel - 2 * m
            page(rail, top, x - rail, h - top)
            box(x, top, one, h - top, p.fg)
            val cs = d(panelCover(win, panelBase(win, false) * scale(), size.height - 24.dp)); var y = top + d(if (tablet) 24.dp else 14.dp)
            val cx = if (tablet) x + (panel - cs) / 2 else x + m
            box(cx, y, cs, cs, p.fa); frame(cx, y, cs, cs, p.fg); y += cs + d(if (tablet) 24.dp else 12.dp)
            box(x + m, y, iw * .55f, d(12.dp), p.fg); box(x + m, y + d(20.dp), iw * .38f, d(8.dp), p.mu2); y += d(if (tablet) 50.dp else 38.dp)
            box(x + m, y, iw, one, p.ln); box(x + m, y - one / 2, iw * .4f, one * 2, p.fg); y += d(if (tablet) 34.dp else 18.dp)
            keys(x + m, y, iw); y += d(64.dp)
            val end = h - d(52.dp)
            while (y + d(38.dp) < end) { box(x + m, y, d(38.dp), d(38.dp), p.fa); box(x + m + d(48.dp), y + d(6.dp), (iw - d(48.dp)) * .6f, d(9.dp), p.mu2); box(x + m + d(48.dp), y + d(23.dp), (iw - d(48.dp)) * .4f, d(7.dp), p.fa); y += d(50.dp) }
            box(x + (panel - iw * .7f) / 2, h - d(42.dp), iw * .7f, d(10.dp), p.fg); box(x + (panel - iw * .5f) / 2, h - d(22.dp), iw * .5f, d(8.dp), p.mu2)
        }
        drawRect(p.fg, style = Stroke(one * 1.5f))
    }
}

private fun min2(a: Float, b: Float) = if (a < b) a else b

/**
 * The cover in a panel [width] wide in a window [height] high: its own size up to the panel's own width, and with a
 * wider panel larger in proportion as long as the title, keys and lyric lines under it keep their room.
 */
internal fun panelCover(win: WindowKind, width: Dp, height: Dp): Dp {
    val tablet = win == WindowKind.Tablet
    // (a television has less height than a tablet: smaller there, so that both lyric lines stay)
    val own = if (tablet) (height - 312.dp).coerceIn(150.dp, 200.dp) else 96.dp
    val room = (height - (if (tablet) 360.dp else 270.dp)).coerceAtLeast(own)
    return min(own * (width / panelBase(win, false)).coerceAtLeast(1f), room).coerceAtMost(width - (if (tablet) 48.dp else 32.dp))
}
