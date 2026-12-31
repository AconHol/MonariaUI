package ink.music.ui.theme

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Press feedback for everything tappable (design-spec 8.11), in the screen's own way: on A ink soaks out from the
 * finger as a dot screen, on C the key's LCD pixels switch on (inner frame + half-tone), on D its segment lights in the
 * accent colour. It appears at once on press (e-ink: no fade at all) and eases off on release,
 * so a tap is always acknowledged without a ripple, which none of these screens could draw.
 *
 * With a remote or a keyboard it also marks the key that is chosen ([FocusMark]); a finger never chooses one.
 */
object InkPress : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 0x1C0
}

internal class PressNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode,
    androidx.compose.ui.node.GlobalPositionAwareModifierNode {
    private var level = 0f          // how strong the mark is (1 while held, easing off after)
    private var grow = 0f           // A: how far the ink has spread from the finger
    private var origin = androidx.compose.ui.geometry.Offset.Unspecified
    private var fade: Job? = null
    private var spread: Job? = null
    private var pressedAt = 0L
    private var released = false
    /** Where the key is in the window (so a refresh can hand its mark over, see [Presses.handOff]). */
    var bounds = androidx.compose.ui.geometry.Rect.Zero; private set
    val showing get() = level > 0f
    val pressedAtMs get() = pressedAt
    override fun onGloballyPositioned(coordinates: androidx.compose.ui.layout.LayoutCoordinates) {
        if (coordinates.isAttached) bounds = coordinates.boundsInWindow()
        mark?.moved(this)
    }
    private var mark: FocusMark? = null
    /** Where the key is right now, as much of it as shows. */
    internal fun place(): androidx.compose.ui.geometry.Rect? = if (!isAttached) null else requireLayoutCoordinates().takeIf { it.isAttached }?.boundsInWindow()
    override fun onDetach() { Presses.nodes.remove(this); mark?.off(this); mark = null }
    /**
     * Takes the mark off this key and returns it as a [PressGhost] that plays on by itself (a refresh is about to
     * freeze the screen: frozen in the picture, a half-faded press would hang there for the whole scan).
     */
    fun handOff(): PressGhost? {
        if (level <= 0f) return null
        val ink = currentValueOf(LocalInk)
        val g = PressGhost(bounds, if (origin.isSpecified) origin else androidx.compose.ui.geometry.Offset(bounds.width / 2f, bounds.height / 2f),
            level, grow, android.os.SystemClock.uptimeMillis(), pressedAt, ink, requireDensity().density)
        fade?.cancel(); spread?.cancel(); level = 0f; invalidateDraw()
        return g
    }
    override fun onAttach() {
        Presses.nodes.add(this)
        // subscribed at once, in onAttach itself: a clickable without its own interaction source creates this node on
        // the first press and emits right after, so a dispatched start missed a quick tap altogether (no mark at all)
        coroutineScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            source.interactions.collect { i ->
                val ink = currentValueOf(LocalInk)
                when (i) {
                    is FocusInteraction.Focus -> { mark = currentValueOf(LocalFocusMark); mark?.on(this@PressNode) }
                    is FocusInteraction.Unfocus -> mark?.off(this@PressNode)
                    is PressInteraction.Press -> {
                        fade?.cancel(); spread?.cancel(); level = 1f; origin = i.pressPosition; pressedAt = android.os.SystemClock.uptimeMillis(); released = false
                        if (ink.instant) grow = 1f
                        else { grow = 0f; spread = coroutineScope.launch { animate(0f, 1f, animationSpec = tween(if (ink.isA) 450 else 260, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { v, _ -> grow = v; invalidateDraw() } } }
                        invalidateDraw()
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        fade?.cancel(); released = true
                        // a quick tap still shows its mark: it stays at full strength for a moment before fading (a tap
                        // shorter than a frame or two used to start fading at once, and on e-ink vanish unseen)
                        val hold = (if (ink.isA) 160L else 110L) - (android.os.SystemClock.uptimeMillis() - pressedAt)
                        fade = coroutineScope.launch {
                            if (hold > 0) kotlinx.coroutines.delay(hold)
                            if (ink.instant) { level = 0f; invalidateDraw() }
                            else animate(level, 0f, animationSpec = tween(if (ink.isA) 320 else 240)) { v, _ -> level = v; invalidateDraw() }
                        }
                    }
                }
            }
        }
    }
    override fun ContentDrawScope.draw() {
        drawContent()
        if (level <= 0f) return
        drawPressMark(currentValueOf(LocalInk), level, grow, if (origin.isSpecified) origin else center, size, density)
    }
}

/**
 * One press mark in a box of [box] at the top left of this scope: A's ink grains spreading from [o], C's lit LCD
 * pixels, D's lit segment. [level] its strength, [grow] how far A's ink has spread.
 * [dens] is passed in, never read from the scope: inside a refresh's recorded layer (drawFreeze) the scope's own
 * density refers back to itself, and reading it never returns (a stack overflow: C and D crashed opening a page).
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPressMark(ink: InkStyle, level: Float, grow: Float, o: androidx.compose.ui.geometry.Offset,
                                                                         box: androidx.compose.ui.geometry.Size, dens: Float) {
    val fg = ink.palette.fg
    val w = box.width; val h = box.height
    when {
        // A: like Android 12's ripple, but in ink: no fill underneath, a field of fine ink grains spreads from the
        // finger, densest at the soft wavefront and thinning towards the middle, then the whole of it fades out.
        // All of it stays inside the key.
        // One continuous profile (no rings: drawn in bands, the steps between them showed as layers): the grain's
        // density rises smoothly from the middle to just inside the front and falls off softly at the front itself,
        // over a faint even wash so a press reads at a glance.
        ink.isA -> clipRect(0f, 0f, w, h) {
            fun d(x: Float, y: Float) = kotlin.math.hypot(x - o.x, y - o.y)
            val far = kotlin.math.max(kotlin.math.max(d(0f, 0f), d(w, 0f)), kotlin.math.max(d(0f, h), d(w, h)))
            val r = far * (.15f + .85f * grow)
            if (r < 1f) return@clipRect
            drawCircle(fg.copy(alpha = .07f * level), r, o)
            val c = drawContext.canvas
            c.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, w, h), androidx.compose.ui.graphics.Paint())
            drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(
                0f to fg.copy(alpha = .16f * level), .55f to fg.copy(alpha = .34f * level), .86f to fg.copy(alpha = .62f * level),
                1f to fg.copy(alpha = 0f), center = o, radius = r), r, o)
            drawRect(pressGrain(), size = box, blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            c.restore()
        }
        // C: the LCD pixels under the key switch on: a lit inner frame and a half-tone of dark pixels
        ink.isC -> {
            drawRect(pressDots(fg), size = box, alpha = level * .6f)
            val sw = 1.5f * dens
            drawRect(fg.copy(alpha = level * .8f), topLeft = androidx.compose.ui.geometry.Offset(sw, sw),
                size = androidx.compose.ui.geometry.Size(w - 2 * sw, h - 2 * sw), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
        }
        // D: the key's segment lights up: an accent frame and faint dots
        else -> {
            drawRect(pressDots(ink.accent), size = box, alpha = level * .45f)
            val sw = 1.5f * dens
            drawRect(ink.accent.copy(alpha = level), topLeft = androidx.compose.ui.geometry.Offset(sw, sw),
                size = androidx.compose.ui.geometry.Size(w - 2 * sw, h - 2 * sw), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
        }
    }
}

/**
 * A press mark handed over by a key that a refresh is about to freeze ([PressNode.handOff]): it goes on as the key
 * would have drawn it (A's ink spreading, then the whole mark easing off) over the frozen picture, until the refresh
 * covers it. [rect] in window px; [origin] in the key's own px.
 */
internal class PressGhost(val rect: androidx.compose.ui.geometry.Rect, val origin: androidx.compose.ui.geometry.Offset, private val level0: Float,
                          private val grow0: Float, private val at: Long, private val pressedAt: Long, val ink: InkStyle, val dens: Float) {
    /** The refresh that took it over (its Freeze): only that one draws it, and drops it. */
    var owner: Any? = null
    private val holdMs = (if (ink.isA) 160L else 110L) - (at - pressedAt)
    private val fadeMs = if (ink.isA) 320f else 240f
    private val spreadMs = if (ink.isA) 450f else 260f
    fun level(now: Long): Float {
        val e = now - at - kotlin.math.max(0L, holdMs)
        return if (e <= 0) level0 else level0 * (1f - e / fadeMs).coerceIn(0f, 1f)
    }
    fun grow(now: Long): Float {
        val k = ((now - at) / spreadMs).coerceIn(0f, 1f)
        val eased = 1f - (1f - k) * (1f - k)
        return grow0 + (1f - grow0) * eased
    }
    fun gone(now: Long) = level(now) <= 0f
}

private val pressCache = HashMap<Int, androidx.compose.ui.graphics.ShaderBrush>()
/** A fine dot screen in [c]: every other device pixel on alternate rows (a 25% half-tone). */
private fun pressDots(c: androidx.compose.ui.graphics.Color): androidx.compose.ui.graphics.ShaderBrush = pressCache.getOrPut(c.hashCode()) {
    val px = IntArray(4) { if (it == 0) c.copy(alpha = 1f).toArgb() else 0 }
    val bmp = android.graphics.Bitmap.createBitmap(px, 2, 2, android.graphics.Bitmap.Config.ARGB_8888)
    androidx.compose.ui.graphics.ShaderBrush(androidx.compose.ui.graphics.ImageShader(bmp.asImageBitmap(), androidx.compose.ui.graphics.TileMode.Repeated, androidx.compose.ui.graphics.TileMode.Repeated))
}

private var pressGrainBrush: androidx.compose.ui.graphics.ShaderBrush? = null
/** A mask of fine ink grains (about half the device pixels, at random): the press's wash is seen through it. */
private fun pressGrain(): androidx.compose.ui.graphics.ShaderBrush = pressGrainBrush ?: run {
    val r = java.util.Random(7); val n = 64
    val px = IntArray(n * n) { if (r.nextFloat() < .52f) -0x1000000 else 0 }
    val bmp = android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888)
    androidx.compose.ui.graphics.ShaderBrush(androidx.compose.ui.graphics.ImageShader(bmp.asImageBitmap(), androidx.compose.ui.graphics.TileMode.Repeated, androidx.compose.ui.graphics.TileMode.Repeated)).also { pressGrainBrush = it }
}

/** Press marks on screen, so a refresh can hand them over before it freezes the picture. */
internal object Presses {
    val nodes = HashSet<PressNode>()
    /** Marks handed over by keys under a refresh, playing on over the frozen picture. */
    val ghosts = ArrayList<PressGhost>()
    /** Moves every frame while [ghosts] play (a refresh drawing them reads it). */
    val tick = androidx.compose.runtime.mutableLongStateOf(0L)
    private var running = false

    /**
     * The marks of keys inside [area] (window px) are taken off them and go on as [ghosts]; marks outside it (a tab
     * bar the refresh does not touch) are left to play on their keys. True when something was taken off (the screen
     * needs a frame to redraw without it).
     */
    fun handOff(area: androidx.compose.ui.geometry.Rect, owner: Any): Boolean {
        var any = false
        for (n in nodes.toList()) {
            if (!n.showing || (!area.isEmpty && !n.bounds.overlaps(area))) continue
            n.handOff()?.let { it.owner = owner; ghosts += it; any = true }
        }
        if (any) run()
        return any
    }

    private fun run() {
        if (running) return
        running = true
        kotlinx.coroutines.CoroutineScope(androidx.compose.ui.platform.AndroidUiDispatcher.Main).launch {
            try {
                while (ghosts.isNotEmpty()) androidx.compose.runtime.withFrameNanos {
                    val now = android.os.SystemClock.uptimeMillis()
                    ghosts.removeAll { g -> g.gone(now) }
                    tick.longValue = now
                }
            } finally { running = false; tick.longValue++ }
        }
    }

    /**
     * The refresh [owner] has put new content where its ghosts were (window px [covered]; null: everywhere): they are
     * gone with the old picture.
     */
    fun drop(owner: Any, covered: List<androidx.compose.ui.geometry.Rect>? = null) {
        ghosts.removeAll { g -> g.owner === owner && (covered == null || covered.any { it.overlaps(g.rect) }) }
        tick.longValue++
    }

    /** Draws the ghosts [owner] took over, in this scope's px (its top left at [host]'s, window px). */
    fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGhosts(owner: Any, host: androidx.compose.ui.geometry.Rect, alpha: Float = 1f) {
        tick.longValue
        if (ghosts.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        for (g in ghosts) {
            if (g.owner !== owner) continue
            val l = g.level(now) * alpha
            if (l <= 0f) continue
            translate(g.rect.left - host.left, g.rect.top - host.top) {
                drawPressMark(g.ink, l, g.grow(now), g.origin, g.rect.size, g.dens)
            }
        }
    }
}
