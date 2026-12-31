package ink.music.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlinx.coroutines.launch

/**
 * The key a remote or a keyboard has chosen (a finger never chooses one). One frame for the whole screen, drawn over
 * everything ([FocusFrame]) and going from key to key, so no list cuts it off at its edge.
 */
class FocusMark {
    internal var node by mutableStateOf<PressNode?>(null); private set
    /** Counts the times the key was put somewhere (a list that scrolls). */
    internal var placed by mutableIntStateOf(0); private set
    internal fun on(n: PressNode) { node = n }
    internal fun off(n: PressNode) { if (node === n) node = null }
    internal fun moved(n: PressNode) { if (node === n) placed++ }
}

val LocalFocusMark = staticCompositionLocalOf<FocusMark?> { null }

@Composable
fun FocusFrame(mark: FocusMark) {
    val ink = LocalInk.current; val grid = LocalSimGrid.current
    val at = remember { mutableStateOf<Rect?>(null) }          // the key's place now, in the window
    val from = remember { mutableStateOf<Rect?>(null) }        // where the frame set out from
    val way = remember { Animatable(1f) }; val strength = remember { Animatable(0f) }
    val origin = remember { mutableStateOf(Offset.Zero) }
    val node = mark.node
    LaunchedEffect(node) {
        if (node == null) {
            withFrameNanos { }                                  // (the next key may be chosen at once)
            if (ink.instant) strength.snapTo(0f) else strength.animateTo(0f, tween(160))
            return@LaunchedEffect
        }
        val old = at.value?.takeIf { strength.value > .05f }?.let { r -> from.value?.let { lerp(it, r, way.value) } ?: r }
        node.place()?.let { at.value = it }
        if (ink.instant) { from.value = null; way.snapTo(1f); strength.snapTo(1f); return@LaunchedEffect }
        from.value = old; way.snapTo(if (old == null) 1f else 0f)
        launch { strength.animateTo(1f, tween(160)) }
        way.animateTo(1f, tween(170, easing = FastOutSlowInEasing))
        from.value = null
    }
    // a sheet coming up carries its keys along without placing them anew: looked at for a while after each change
    LaunchedEffect(node, mark.placed) { if (node != null) repeat(60) { withFrameNanos { }; node.place()?.let { if (it != at.value) at.value = it } } }
    Canvas(Modifier.fillMaxSize().onGloballyPositioned { origin.value = it.positionInWindow() }) {
        val k = strength.value; val to = at.value
        if (k <= 0f || to == null || to.width < 2f || to.height < 2f) return@Canvas
        val a = from.value?.let { lerp(room(it, density), room(to, density), way.value) } ?: room(to, density)
        val g = grid?.cell?.toFloat()?.let { max(1f, round(1.5f * density / it)) * it } ?: round(1.5f * density).coerceAtLeast(1f)
        // C and D go by whole pixels of their panels
        val o = grid?.origin ?: Offset.Zero
        fun cut(v: Float, z: Float) = if (ink.isA) round(v) else round((v - z) / g) * g + z
        drawFocusFrame(ink, k, Rect(cut(a.left, o.x), cut(a.top, o.y), cut(a.right, o.x), cut(a.bottom, o.y)).translate(-origin.value), g)
    }
}

/** A little room round what is framed; the rows of a list lie close, so theirs only goes out at the sides. */
private fun room(r: Rect, d: Float): Rect {
    val row = r.height < 72 * d && r.width > 3 * r.height
    val x = (if (row) 7 else 5) * d; val y = if (row) 0f else x
    return Rect(r.left - x, r.top - y, r.right + x, r.bottom + y)
}

/**
 * Seen from across a room: a frame with the paper's own line inside it, so it shows on dark keys and pictures too. A: it
 * is drawn from the corners until the sides meet, as with a pen; C: whole pixels with solid corner blocks; D: the
 * accent colour with corner brackets. [u] a pixel of C and D.
 */
private fun DrawScope.drawFocusFrame(ink: InkStyle, k: Float, r: Rect, u: Float) {
    val line = if (ink.isD) ink.accent else ink.palette.fg
    val t = if (ink.isC) 2 * u else round(2 * density).coerceAtLeast(2f); val gap = if (ink.isA) round(1.5f * density).coerceAtLeast(1f) else u
    fun box(x: Float, y: Float, w: Float, h: Float, c: Color) = drawRect(c, Offset(x, y), Size(w, h))
    // [part]: how much of each side is there, growing from the corners towards the middle
    fun frame(i: Float, s: Float, part: Float, c: Color) {
        val b = r.deflate(i); if (b.width <= 2 * s || b.height <= 2 * s) return
        val lx = b.width / 2 * part; val ly = b.height / 2 * part
        for (y in floatArrayOf(b.top, b.bottom - s)) { box(b.left, y, lx, s, c); box(b.right - lx, y, lx, s, c) }
        for (x in floatArrayOf(b.left, b.right - s)) { box(x, b.top, s, ly, c); box(x, b.bottom - ly, s, ly, c) }
    }
    if (ink.isA) { frame(0f, t, k, line); frame(t, gap, k, ink.palette.bg); return }
    val a = if (ink.isC) ceil(k * 3) / 3 else k                  // C: its pixels switch on in three steps
    frame(0f, t, 1f, line.copy(alpha = a)); frame(t, gap, 1f, ink.palette.bg.copy(alpha = a))
    if (ink.isC) { val b = 4 * u; for (x in floatArrayOf(r.left - u, r.right - b + u)) for (y in floatArrayOf(r.top - u, r.bottom - b + u)) box(x, y, b, b, line.copy(alpha = a)) }
    else for (x in 0..1) for (y in 0..1) {
        val l = min(t * 5, min(r.width, r.height) / 2); val th = t + u
        box(if (x == 0) r.left else r.right - l, if (y == 0) r.top else r.bottom - th, l, th, line.copy(alpha = a))
        box(if (x == 0) r.left else r.right - th, if (y == 0) r.top else r.bottom - l, th, l, line.copy(alpha = a))
    }
}
