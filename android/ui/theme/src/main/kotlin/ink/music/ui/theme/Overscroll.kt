package ink.music.ui.theme

import androidx.compose.ui.node.currentValueOf
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Velocity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sin

/**
 * What happens at a list's end (design-spec 8.11), per screen, replacing Android's stretch. One page offset serves
 * every case, so they hand over smoothly:
 *  - pulled past the end, the page follows the finger with heavy damping; let go, it springs back from where it is,
 *    carrying the release speed;
 *  - a fling that reaches the end with speed left runs the page on past the edge and a spring brings it back;
 *  - a finger landing while the page is out (springing back or bouncing) takes it where it is: no jump, no fight
 *    between the animation and the finger.
 *  A also draws ink waves at that edge: a band of two-tone particles that builds with the offset and runs out as it
 *  settles. Nothing moves on e-ink. Vertical lists only (horizontal rows keep no effect).
 */
class InkOverscrollFactory(private val ink: InkStyle, private val scope: CoroutineScope) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = if (ink.isA) InkWaves(scope, ink.instant) else SpringEdge(scope, ink.instant)
    override fun equals(other: Any?) = other is InkOverscrollFactory && other.ink.theme == ink.theme && other.ink.instant == ink.instant
    override fun hashCode() = ink.theme.hashCode() * 31 + ink.instant.hashCode()
}

/**
 * The bounce at the end of a fling: the list stopped at its edge with [velocity] (px/s) left. The page runs on past the
 * edge from that speed and a spring brings it back (a soft, slightly underdamped ring, Apple-like), at most [maxPx] out.
 */
private suspend fun edgeBounce(velocity: Float, maxPx: Float, onValue: (Float) -> Unit) {
    if (abs(velocity) < 250f || maxPx <= 1f) return
    val stiffness = 180f; val w = kotlin.math.sqrt(stiffness)
    // how far a spring started at v0 runs out is about v0 / w: keep that within maxPx
    val v0 = (velocity * .5f).coerceIn(-maxPx * w, maxPx * w)
    // critically damped: out and back without swinging past the rest position. A swing past it left the page a few
    // pixels out on the other side, and a quick swipe that way was then taken for a push past that edge (the list
    // stopped dead and bounced where there was no end)
    androidx.compose.animation.core.animate(0f, 0f, initialVelocity = v0, animationSpec = spring(dampingRatio = 1f, stiffness = stiffness)) { x, _ -> onValue(if (sign(x) == sign(v0)) x else 0f) }
    onValue(0f)
}

/**
 * The speed a fling hits the end with, measured from its own frames: the velocity the fling hands back when it is
 * stopped at the edge is unreliable (often near zero), so the bounce takes the travel of the frames just before.
 */
private class ImpactMeter {
    private var lastT = 0L; private var lastV = 0f
    var hit = 0f; private set
    fun reset() { lastT = 0L; lastV = 0f; hit = 0f }
    fun frame(delta: Float, left: Float) {
        val now = System.nanoTime()
        val dt = if (lastT == 0L) 1f / 60f else ((now - lastT) / 1e9f).coerceIn(1f / 240f, .1f)
        lastT = now
        val v = delta / dt
        // the frame that hits the end: its whole step over its own frame time (the step before can be a tiny first one)
        if (left != 0f && hit == 0f) hit = if (abs(lastV) > abs(v) && sign(lastV) == sign(left)) lastV else v
        lastV = v
    }
}

/** The page offset at the end of a list: drag, spring back, fling bounce (C / D draw just this; A adds waves). */
private open class SpringEdge(private val scope: CoroutineScope, private val instant: Boolean) : OverscrollEffect {
    /** >0 the page is pushed down from the top edge, <0 pushed up from the bottom edge. */
    protected var offset by androidx.compose.runtime.mutableFloatStateOf(0f)
    protected var maxPx = 1f                        // furthest a pull may take the page
    private var anim: kotlinx.coroutines.Job? = null
    private val impact = ImpactMeter()
    protected open val drawNode: Modifier.Node = object : Modifier.Node(), DrawModifierNode, androidx.compose.ui.node.CompositionLocalConsumerModifierNode {
        override fun ContentDrawScope.draw() {
            maxPx = size.height * .18f
            // on the simulated LCD (true screen) the page moves by whole panel pixels: pixel text sits on the panel
            // grid, and a shift of part of a cell put every stroke across two cells, both lit (bold, blurred text)
            val cell = currentValueOf(LocalSimGrid)?.cell ?: 1
            val o = whole(offset / cell) * cell
            if (o != 0f) translate(top = o) { this@draw.drawContent() } else drawContent()
        }
    }
    override val isInProgress get() = offset != 0f || anim?.isActive == true
    override val node: DelegatableNode get() = drawNode
    protected fun redraw() = (drawNode as DrawModifierNode).invalidateDraw()

    /** The offset moved by an animation (for A's waves). [peak] is the furthest it has gone in this movement. */
    protected open fun animating(started: Boolean) {}

    override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset {
        if (instant) return performScroll(delta)
        val user = source == NestedScrollSource.UserInput
        // the finger takes the page where it is: whatever animation was moving it stops right here
        if (user && anim?.isActive == true) { anim?.cancel(); anim = null }
        var d = delta.y
        // the finger moving back first takes the page back to its edge, then scrolls the list
        if (user && offset != 0f && sign(d) != sign(offset)) {
            val relax = if (abs(d) > abs(offset)) -offset else d
            offset += relax; d -= relax
        }
        val consumed = performScroll(Offset(delta.x, d))
        // the list moved: it is not held at an edge, so no page offset belongs here any more (an offset left on the
        // wrong side made the next fling spring back instead of scrolling, which felt stuck)
        if (user && offset != 0f && consumed.y != 0f && anim?.isActive != true) offset = 0f
        val left = d - consumed.y
        if (user && left != 0f) {
            val k = (1f - abs(offset) / maxPx).coerceIn(0f, 1f) * .45f      // heavier the further it goes
            offset = (offset + left * k).coerceIn(-maxPx, maxPx)
            pulled(left)
        }
        if (!user) impact.frame(d, left)
        redraw()
        // a fling reaching the end must see that it was stopped (the rest is not consumed), so it ends there and hands
        // its speed to the bounce; claiming it all kept the fling running on the spot until it died out
        return Offset(delta.x, if (user) delta.y else delta.y - left)
    }

    /** The finger pulled the page further out by [left]. */
    protected open fun pulled(left: Float) {}

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        if (instant) { performFling(velocity); return }
        impact.reset()
        if (abs(offset) < 1f) { offset = 0f; redraw() }      // a hair's breadth out is not "pulled"
        if (offset != 0f) {
            // let go with the page out: it springs back from here, carrying the finger's speed (damped like the pull);
            // a throw back into the list also flings the list meanwhile
            val v = velocity.y * .35f
            run { settle(v) }
            if (sign(velocity.y) != sign(offset)) performFling(velocity)
            anim?.join()
            return
        }
        performFling(velocity)
        // the fling hit the end with speed to spare: on past the edge and back
        val hit = impact.hit
        if (hit != 0f && abs(hit) >= 250f) {
            run { anim = scope.launch { animating(true); try { edgeBounce(hit, maxPx * .45f) { offset = it; redraw() } } finally { animating(false) } } }
            anim?.join()
        }
    }

    private fun settle(v: Float) {
        val from = offset
        anim = scope.launch {
            animating(true)
            try {
                // critically damped and never past the rest position (see edgeBounce)
                androidx.compose.animation.core.animate(from, 0f, initialVelocity = v,
                    animationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)) { x, _ -> offset = if (sign(x) == sign(from)) x else 0f; redraw() }
                offset = 0f; redraw()
            } finally { animating(false) }
        }
    }
}

/**
 * The page is only ever drawn at whole pixels: a page left at 13.4 px (a spring ending between pixels, or stopped
 * mid-way) smeared the LCD's pixel type and hairlines, which read as blur.
 */
private fun whole(v: Float): Float = kotlin.math.round(v)

/** A: the same page spring, with ink waves at the edge the page is pushed from. */
private class InkWaves(private val scope: CoroutineScope, instant: Boolean) : SpringEdge(scope, instant) {
    private var travelNow by androidx.compose.runtime.mutableFloatStateOf(0f)  // 0..1 how far the wave has run out
    private var peak = 0f                                                       // furthest offset of this movement
    private var top = true
    private var phase = 0f
    private var run: kotlinx.coroutines.Job? = null
    private val waveShader = ImageShader(waveTile(), TileMode.Repeated, TileMode.Repeated)
    private val waveMatrix = android.graphics.Matrix()
    private val waveBrush = ShaderBrush(waveShader)
    override val drawNode: Modifier.Node = object : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            maxPx = size.height * .2f
            val o = whole(offset)
            if (o != 0f) translate(top = o) { this@draw.drawContent() } else drawContent()
            val out = maxPx * .45f
            if (abs(o) > abs(peak)) peak = o
            if (o != 0f) top = o > 0f
            val t = travelNow
            val strength = maxOf(abs(o) / out, abs(peak) / out * (1f - t)).coerceIn(0f, 1f)
            if (strength <= .01f) return
            val band = 44.dp(this) * (.5f + strength)
            // the wave front moves away from the edge as it runs out
            val shift = band * (.15f + t * 1.6f)
            waveMatrix.setTranslate(phase, (if (top) shift else -shift))
            waveShader.setLocalMatrix(waveMatrix)
            val rows = 6
            for (i in 0 until rows) {
                val f = i / rows.toFloat()
                val y0 = if (top) shift * .3f + f * band else size.height - shift * .3f - (f + 1f / rows) * band
                // density falls off away from the edge, with a gentle sine ripple across the width
                val a = strength * (1f - f) * (.55f + .45f * sin(phase * .02f + f * 6f))
                clipRect(top = y0, bottom = y0 + band / rows) { drawRect(waveBrush, alpha = a.coerceIn(0f, .85f)) }
            }
        }
    }
    override val isInProgress get() = super.isInProgress || travelNow in 0.0001f..0.9999f

    override fun pulled(left: Float) { run?.cancel(); travelNow = 0f; peak = offset; phase += left * .6f }

    override fun animating(started: Boolean) {
        if (!started) return
        // the wave runs out over the movement (spring back or bounce), building with it first if it bounces
        run?.cancel(); travelNow = 0f; peak = offset
        run = scope.launch {
            androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(520)) { v, _ -> travelNow = v; phase += 2.5f; redraw() }
            travelNow = 0f; peak = 0f; redraw()
        }
    }
}

private fun Float.dp(s: ContentDrawScope) = this * s.density
private fun Int.dp(s: ContentDrawScope) = this * s.density

private var waveCache: androidx.compose.ui.graphics.ImageBitmap? = null
/** Two-tone ink particles: ink dots on transparent, nothing in between. */
private fun waveTile(): androidx.compose.ui.graphics.ImageBitmap = waveCache ?: run {
    val r = kotlin.random.Random(31); val n = 64
    val ink = androidx.compose.ui.graphics.Color(0xFF191919).let { android.graphics.Color.argb(255, (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) }
    val px = IntArray(n * n) { if (r.nextFloat() < .42f) ink else 0 }
    android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap().also { waveCache = it }
}
