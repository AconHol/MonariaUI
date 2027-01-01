package ink.music.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.currentValueOf
import androidx.compose.foundation.background
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import ink.music.core.model.AudioPulse
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

// ---------- 墨韵律动: an ink wash round the screen's edges, breathing with the music ----------

/**
 * Where pictures (covers) are on screen, in window px:
 * the ink wash leaves them alone (drawn over the finished screen, it would otherwise darken them).
 */
object PictureRects {
    @Volatile var active = false
    private val map = HashMap<Any, Pair<Rect, () -> Boolean>>()
    /** Bumped on every change, so a still glow redraws its holes when the pictures move (a scroll). */
    val version = androidx.compose.runtime.mutableIntStateOf(0)
    /** [shown]: whether the page the picture is on is the one shown now (see [LocalPageShown]). */
    fun put(k: Any, r: Rect, shown: () -> Boolean = AlwaysShown) {
        val was = map[k]
        if (was == null || was.first != r || was.second !== shown) { map[k] = r to shown; version.intValue++ }
    }
    fun remove(k: Any) { if (map.remove(k) != null) version.intValue++ }
    fun all(): Collection<Pair<Rect, () -> Boolean>> = map.values
}

private val AlwaysShown: () -> Boolean = { true }

/**
 * Whether the page this is on is the one being shown: during a change of pages the leaving one is on its way out and
 * the new one not in yet, and a picture on the page that is not shown must not leave a hole in the ink wash (it did:
 * pale notches at the screen's edge where the hidden page's covers were). Provided per page by the page host.
 */
val LocalPageShown = androidx.compose.runtime.staticCompositionLocalOf<() -> Boolean> { AlwaysShown }

/**
 * Registers this picture with [PictureRects] for as long as its node is in the layout: put when it is placed, taken
 * out when the node leaves (detached), which is the surest sign that a picture is gone (a rect kept by its
 * composition alone once outlived the player's cover and left a hole in the ink on every page).
 */
fun Modifier.pictureRect(): Modifier = this then PictureRectElement

private object PictureRectElement : androidx.compose.ui.node.ModifierNodeElement<PictureRectNode>() {
    override fun create() = PictureRectNode()
    override fun update(node: PictureRectNode) {}
    override fun hashCode() = 7
    override fun equals(other: Any?) = other === this
}

private class PictureRectNode : Modifier.Node(), androidx.compose.ui.node.GlobalPositionAwareModifierNode,
    androidx.compose.ui.node.CompositionLocalConsumerModifierNode {
    override fun onGloballyPositioned(coordinates: androidx.compose.ui.layout.LayoutCoordinates) {
        if (isAttached && coordinates.isAttached) PictureRects.put(this, coordinates.boundsInWindow(), currentValueOf(LocalPageShown))
    }
    override fun onDetach() { PictureRects.remove(this) }
}

private const val WASH_BODY = """
uniform float2 size;      // the screen, px
uniform float k9;         // 9.0 * dens
uniform float cell;       // C: one LCD pixel (the wash is quantised to it); 0 elsewhere
uniform float2 flow;      // how far the wash has drifted, px
uniform float depth;      // how far in it reaches, px (it breathes with the music)
uniform float most;       // depth * 1.6
uniform float d95;        // 95.0 * dens
uniform float2 veinFlow;  // flow / (260.0 * dens)
uniform float aScale;     // level * (0.1 + 0.11 * env) * gain
uniform float cap;        // the most ink: 0.34 * gain
uniform float levels;     // the e-ink pass shows 16 grays: the wash is dithered to whole steps of them (else smooth)
layout(color) uniform half4 tint;
float h(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
// the 4x4 Bayer matrix, 0..1 (two nested 2x2 ones)
float bayer2(float2 a) { a = floor(a); return fract(dot(a, float2(0.5, a.y * 0.75))); }
float bayer4(float2 a) { return bayer2(0.5 * a) * 0.25 + bayer2(a) + 1.0 / 32.0; }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(h(i), h(i + float2(1, 0)), f.x), mix(h(i + float2(0, 1)), h(i + float2(1, 1)), f.x), f.y);
}
float fbm(float2 x) { return 0.55 * vn(x) + 0.3 * vn(x * 2.07 + float2(5.2, 1.3)) + 0.15 * vn(x * 4.31 + float2(1.7, 9.2)); }
// how much ink the wash puts here, 0..cap
float washAt(float2 p) {
    float2 q = cell > 0.5 ? (floor(p / cell) + 0.5) * cell : p;
    // (the rounded distance below is never less than the plain one less k9 ln 4: far in, nothing to work out)
    if (min(min(q.x, q.y), min(size.x - q.x, size.y - q.y)) - k9 * 1.3863 >= most) return 0.0;
    // the distance to the screen's edge, rounded off at the corners (a plain minimum creased along the diagonals)
    float e = -k9 * log(exp(-q.x / k9) + exp(-q.y / k9) + exp(-(size.x - q.x) / k9) + exp(-(size.y - q.y) / k9));
    if (e >= most) return 0.0;
    // the inner boundary wanders, like ink soaking into paper unevenly from the edge, and drifts slowly
    float2 x = (q + flow) / d95;
    float w = fbm(x + 0.7 * float2(vn(x * 0.6 + 3.1), vn(x * 0.6 - 2.3)));
    float reach = depth * (0.4 + 1.2 * w);
    if (e >= reach) return 0.0;
    float f = 1.0 - e / reach;
    float tone = f * f * (3.0 - 2.0 * f);
    // uneven inside too: darker veins drifting the other way; a beat darkens it a little all along
    float vein = 0.7 + 0.6 * fbm(x * 2.4 - veinFlow);
    float a = clamp(tone * vein * aScale, 0.0, cap);
    // on the e-ink screen: whole gray steps, ordered-dithered between them (the panel pass would otherwise round the
    // soft gradient to its 16 levels and draw contour lines)
    if (levels > 0.5) a = floor(a * levels + bayer4(p)) / levels;
    return a;
}
"""

private const val WASH = WASH_BODY + """
half4 main(float2 p) { return tint * half(washAt(p)); }
"""

/**
 * The same wash as a pass over the pages (A, with True Screen's picture marker): applied to what the pages drew, it
 * leaves every marked picture pixel alone, exactly, wherever it is (a page frozen mid-change, a cover in flight), so it
 * needs no holes. Multiplied in exactly as drawing it over the pages did.
 */
private const val WASH_FX = """
uniform shader content;
""" + WASH_BODY + """
half4 main(float2 p) {
    half4 c = content.eval(p);
    float ca = float(c.a);
    // a picture (the True Screen marker, 254/255): left as it is
    if (ca > 0.9863 && ca < 0.9984) return c;
    float a = washAt(p);
    if (a <= 0.0) return c;
    // Multiply (premultiplied), on the values as they are: the working space is the window's sRGB, as for the drawing
    float3 d = float3(c.rgb);
    float3 s = float3(tint.rgb) * a;
    return half4(half3(s * d + s * (1.0 - ca) + d * (1.0 - a)), half(a + ca - a * ca));
}
"""

/**
 * Where the pages show the ink wash as a pass of their own ([inkWashed]): [InkGlow] in the app hands it each frame's
 * wash instead of drawing over the pages.
 */
class WashHost {
    /** This frame's wash for pages of a size (null: none now), from the [InkGlow] that hands it here. */
    internal var build by androidx.compose.runtime.mutableStateOf<((Float, Float) -> androidx.compose.ui.graphics.RenderEffect?)?>(null)
}

val LocalWashHost = androidx.compose.runtime.staticCompositionLocalOf<WashHost?> { null }

/**
 * The pages, with the ink wash applied to them as a pass of their own while [host] has one. Replaces what is under them
 * ([BlendMode.Src]) so their pictures' marker carries on into True Screen's pass. [content] sits in a layer of its
 * own, so a new frame of the wash only re-runs the pass.
 */
@Composable
fun InkWashed(host: WashHost, modifier: Modifier = Modifier, background: Color, content: @Composable () -> Unit) {
    val layer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    // (the screen's colour inside the pass: it replaces what is under it)
    androidx.compose.foundation.layout.Box(modifier.drawWithContent {
        val fx = host.build?.invoke(size.width, size.height)
        if (fx == null) { drawContent(); return@drawWithContent }
        layer.record { this@drawWithContent.drawContent() }
        layer.renderEffect = fx
        layer.blendMode = BlendMode.Src
        drawLayer(layer)
    }.background(background)) {
        androidx.compose.foundation.layout.Box(Modifier.graphicsLayer()) { content() }
    }
}

private class WashHoleCache {
    var ver = -1
    var b = -1f
    var w = -1f
    var h = -1f
    var ox = Float.NaN
    var oy = Float.NaN
    var hasHoles = false
    var shown = 0
}

private class Pulse {
    var flowX = 0f; var flowY = 0f   // the wash's drift, px
    var env = 0f        // the beat's envelope
    var lev = 0f        // loudness, slowly
    var avgBass = 0f
    var on = 0f         // fades in when the music plays, out when it stops
    var last = 0L

    /** Advances to [now]; false when nothing moves any more (paused and faded out). */
    fun step(now: Long, playing: Boolean, dens: Float): Boolean {
        val dt = if (last == 0L) 0f else min(.1f, (now - last) / 1e9f)
        last = now
        val pulse = if (playing) AudioPulse.read(System.nanoTime()) else null
        val loud = pulse?.first ?: 0f; val bass = pulse?.second ?: 0f
        avgBass += (bass - avgBass) * min(1f, dt / 1.2f)
        val onset = max(0f, bass - avgBass * 1.1f)
        val target = min(1f, bass * .6f + onset * 3.2f)
        // blooms at once on a beat, ebbs over most of a second
        env += (target - env) * min(1f, dt / (if (target > env) .05f else .7f))
        lev += (loud - lev) * min(1f, dt / 1.2f)
        // drifts all the time, faster with louder music
        val sp = (9f + 22f * lev + 26f * env) * dens * dt
        flowX += sp * .8f; flowY -= sp * .5f
        if (kotlin.math.abs(flowX) > 1e5f) { flowX = 0f; flowY = 0f }
        on += ((if (playing) 1f else 0f) - on) * min(1f, dt / .8f)
        return playing || on > .01f
    }
}

/**
 * 墨韵律动: a faint wash of ink round the screen's edges breathes with the music, as if soaking into the paper from
 * its edge: it reaches further in with louder music and blooms inwards on every beat, its boundary wandering and
 * drifting slowly. Smooth (no grain), multiplied in (text stays as it was), never over pictures, and the middle of the
 * screen stays clean. Fades in when the music plays and out when it stops. A and C (on C quantised to LCD pixels);
 * still on an e-ink panel. Android 13+.
 *
 * [holes] false: over other apps (the floating window), where the app's own pictures are nowhere: no holes for them.
 * In the app on A ([LocalWashHost], True Screen marking the pictures) the wash is handed to the pages as a pass of their
 * own ([InkWashed]), which leaves the pictures out pixel by pixel; elsewhere (C) it is drawn over the pages, with holes
 * for the pictures on the page shown. [gain]: the ink's strength, more for a window that is itself a little see-through.
 */
@Composable
fun InkGlow(playing: Boolean, level: Float = 1f, modifier: Modifier = Modifier, holes: Boolean = true, gain: Float = 1f) {
    val ink = LocalInk.current
    // a shader (Android 13+): without one there is nothing to draw, so nothing is held either (not even the audio tap)
    val shader = if (runtimeShaders) remember { runCatching { android.graphics.RuntimeShader(WASH) }.getOrNull() } else null
    // (Android 10 to 12: the same, by OpenGL)
    val gl = if (glEffects) rememberGlPicture() else null
    val clock = remember(gl) { GlClock() }
    if (shader == null && gl == null) return
    val host = LocalWashHost.current.takeIf { shader != null && holes && LocalMarkPictures.current }
    val pass = if (host != null) remember { runCatching { android.graphics.RuntimeShader(WASH_FX) }.getOrNull() } else null
    val handed = host != null && pass != null
    DisposableEffect(holes, handed) {
        AudioPulse.hold(); if (holes && !handed) PictureRects.active = true
        onDispose {
            AudioPulse.drop(); if (holes && !handed) PictureRects.active = false
            if (handed) host!!.build = null
        }
    }
    val pulse = remember { Pulse() }
    val tick = remember { mutableLongStateOf(0L) }
    val brush = if (shader != null) remember(shader) { ShaderBrush(shader) } else null
    // where this canvas is in the window: the pictures' rects are in window coordinates
    val origin = remember { floatArrayOf(0f, 0f) }
    val holePath = remember { androidx.compose.ui.graphics.Path() }
    val holeCache = remember { WashHoleCache() }
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    val k9 = 9.0f * dens
    val d95 = 95.0f * dens
    val cell = if (ink.isC) simCell().toFloat() else 0f
    val glass = LocalInkGlass.current
    LaunchedEffect(playing, ink.eink, clock) {
        if (ink.eink) return@LaunchedEffect
        pulse.last = 0L
        while (true) {
            val more = withFrameNanos { now -> pulse.step(now, playing, dens).also { if (!clock.ask()) tick.longValue = now } }
            if (!more) { tick.longValue++; break }
        }
    }
    /** How far in it reaches now (0: no wash). */
    fun depthNow() = if (level.coerceAtMost(2f) * pulse.on <= .01f) 0f else (18f + 22f * pulse.lev + 46f * pulse.env) * dens * (.6f + .4f * level.coerceIn(.25f, 2f))
    /** This frame's wash into [sh], for a screen [w] x [h]: how far in it reaches. */
    fun setUp(sh: ShaderInputs, w: Float, h: Float): Float {
        val lv = level.coerceAtMost(2f) * pulse.on
        val depth = depthNow()
        if (depth <= 0f) return 0f
        sh.setFloatUniform("size", w, h)
        sh.setFloatUniform("k9", k9)
        sh.setFloatUniform("cell", cell)
        sh.setFloatUniform("flow", pulse.flowX, pulse.flowY)
        sh.setFloatUniform("depth", depth); sh.setFloatUniform("most", depth * 1.6f)
        sh.setFloatUniform("d95", d95)
        sh.setFloatUniform("veinFlow", pulse.flowX / (260.0f * dens), pulse.flowY / (260.0f * dens))
        sh.setFloatUniform("aScale", lv.coerceAtMost(1.6f) * (0.1f + 0.11f * pulse.env) * gain)
        sh.setFloatUniform("cap", .34f * gain)
        sh.setFloatUniform("levels", if (glass) 15f else 0f)
        sh.setColorUniform("tint", ink.palette.fg.toArgb())
        return depth
    }
    if (handed) {
        // handed to the pages: their pass asks for each frame's wash (a new effect each time: an effect keeps the
        // values it was made with); reading the tick there redraws them as the wash moves
        val build: (Float, Float) -> androidx.compose.ui.graphics.RenderEffect? = { w, h ->
            tick.longValue
            if (setUp(AgslInputs(pass!!), w, h) > 0f) android.graphics.RenderEffect.createRuntimeShaderEffect(pass, "content").asComposeRenderEffect() else null
        }
        androidx.compose.runtime.SideEffect { host!!.build = build }
        return
    }
    Canvas(modifier.onGloballyPositioned { val o = it.positionInWindow(); origin[0] = o.x; origin[1] = o.y }.glPlace(gl)) {
        tick.longValue
        val ver = PictureRects.version.intValue
        val w = size.width; val h = size.height
        val depth = depthNow()
        if (shader != null) setUp(AgslInputs(shader), w, h)
        else if (gl != null) {
            val ask = {
                if (depthNow() <= 0f) gl.clear()
                else gl.draw(WASH, wholeBox(0f, 0f, w, h), if (glass || cell > 0f) 1 else 2, hole = { (depthNow() * 1.6f + 2f).let { insideBox(it, it, w - it, h - it) } }) { setUp(it, w, h) }
            }
            clock.now = ask; ask()
        }
        // (OpenGL's pictures come by themselves, this is not drawn again for them: room for the deepest there can be)
        if (if (gl != null) !gl.has else depth <= 0f) return@Canvas
        val b = if (gl != null) min(w, h) / 2f else min(depth * 1.6f + 2f, min(w, h) / 2f)
        val ox = origin[0]; val oy = origin[1]
        // which pictures are on the page shown changes as a change of pages goes on, not only when they move
        var shownSig = 0
        if (holes) for ((_, shown) in PictureRects.all()) shownSig = shownSig * 31 + (if (shown()) 1 else 2)
        if (holeCache.ver != ver || holeCache.b != b || holeCache.w != w || holeCache.h != h || holeCache.ox != ox || holeCache.oy != oy ||
            holeCache.shown != shownSig) {
            // The wash only draws in the edge bands. Their depth can change with the music.
            holePath.rewind()
            var hasHoles = false
            if (holes) for ((wr, shown) in PictureRects.all()) {
                if (wr.isEmpty || !shown()) continue
                val l = wr.left - ox; val t = wr.top - oy; val r = wr.right - ox; val bt = wr.bottom - oy
                if (r > 0f && l < w && bt > 0f && t < h && (t < b || bt > h - b || l < b || r > w - b)) {
                    holePath.addRect(Rect(l, t, r, bt))
                    hasHoles = true
                }
            }
            holeCache.ver = ver; holeCache.b = b; holeCache.w = w; holeCache.h = h
            holeCache.ox = ox; holeCache.oy = oy; holeCache.hasHoles = hasHoles; holeCache.shown = shownSig
        }
        // only the bands along the edges are drawn (the shader never reaches further in than 1.6 depths)
        fun drawBands() {
            // (OpenGL's picture is these four bands)
            if (brush == null) { if (gl != null) with(gl) { show(blend = multiplyBlend) }; return }
            drawRect(brush, Offset.Zero, androidx.compose.ui.geometry.Size(w, b), blendMode = multiplyBlend)
            drawRect(brush, Offset(0f, h - b), androidx.compose.ui.geometry.Size(w, b), blendMode = multiplyBlend)
            drawRect(brush, Offset(0f, b), androidx.compose.ui.geometry.Size(b, h - 2 * b), blendMode = multiplyBlend)
            drawRect(brush, Offset(w - b, b), androidx.compose.ui.geometry.Size(b, h - 2 * b), blendMode = multiplyBlend)
        }
        if (holeCache.hasHoles) clipPath(holePath, ClipOp.Difference) { drawBands() }
        else drawBands()
    }
}

// ---------- 封面粒子: ink grains coming off the cover ----------

private const val CORONA = """
uniform float4 frame;     // the cover's box, px (left, top, right, bottom)
uniform float4 boxGeo;    // c0.x, c0.y, hs.x, hs.y
uniform float4 pre;       // gk, pitch, twoPiOverLanes, baseDens
uniform float cell;       // grain: the size of the ink morph's grain
uniform float time;       // seconds
uniform float reach;      // how far the grains get, px
uniform float bloom;      // how far out the corona is spread now (1: all of it; 0: drawn into the cover)
uniform float lanes;      // lanes round the cover: a whole number, so the pattern closes on itself
uniform float2 lean;      // the tilt: where the outer grains have drifted to, px at the far end
uniform float2 push;      // inertia: the grains lag behind the hand, px at the far end
uniform float hasCover;   // 1: the grains take the colour of the cover's edge
uniform float mixAB;      // from the last cover's colours (0) to the new one's (1)
uniform shader coverA;
uniform shader coverB;
uniform float mark;       // 1: the pictures keep their colours on this screen: so do the grains (see noToner)
uniform float pass;       // 0: SrcOver pass, 1: DstIn marker pass, 2: single-pass Src over bg
uniform float seamless;   // 1: the cover has no frame (无边框): grains by its edge keep the edge's own colour
layout(color) uniform half4 tint;
layout(color) uniform half4 paper;
layout(color) uniform half4 bg;
float h(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
// DstIn with alpha 1 leaves the page as it is.
half4 none() { return pass > 1.5 ? bg : (pass > 0.5 ? half4(1.0) : half4(0.0)); }
// the further out, the more the grains have drifted the way the phone leans and lagged behind its movement
float2 shiftAt(float k) { return lean * pow(k, 1.3) + push * k; }
// Where q sits among the lanes: rays out from the cover's middle (straight out from the middle of each side, slanting
// out at the corners, one pattern all the way round, no seams). x: the lane (a whole number), y: how far across it
// (0..1), z: the distance from the middle, w: the distance from the middle to the cover's edge along the same ray
float4 laneAt(float2 q) {
    float2 c0 = boxGeo.xy;
    float2 hs = boxGeo.zw;
    float2 rel = q - c0;
    float rho = max(length(rel), 1e-3);
    float2 u = rel / rho;
    float te = min(hs.x / max(abs(u.x), 1e-4), hs.y / max(abs(u.y), 1e-4));
    float a0 = (atan(rel.y, rel.x) / 6.2831853 + 0.5) * lanes;
    return float4(mod(floor(a0), lanes), fract(a0), rho, te);
}
float speedOf(float lane) { return (0.5 + 0.9 * h(float2(lane, 3.0))) * reach * 0.3; }
// The grain in [lane] at place [slot] (gk: the perspective): where its middle is on the screen (xy, after its drift
// with the tilt: it drifts as one piece, by the shift of its own middle) and how far past the cover's edge it is (z)
float3 grainAt(float lane, float slot, float gk, float pitch) {
    float2 c0 = boxGeo.xy;
    float2 hs = boxGeo.zw;
    float ang = ((lane + 0.5) / lanes - 0.5) * 6.2831853;
    float2 u = float2(cos(ang), sin(ang));
    float te = min(hs.x / max(abs(u.x), 1e-4), hs.y / max(abs(u.y), 1e-4));
    float dm = (exp(gk * ((slot + 0.5) * pitch + speedOf(lane) * time)) - 1.0) / gk;
    // a little off the lattice, each its own way (in a regular lattice the grains lined up in rows)
    float2 jit = (float2(h(float2(lane, slot) + 7.0), h(float2(lane, slot) + 13.0)) - 0.5) * 0.9;
    return float3(c0 + u * (te + dm) + jit + shiftAt(clamp(dm / reach, 0.0, 1.6)), dm);
}
half4 main(float2 p) {
    float2 v = p - clamp(p, frame.xy, frame.zw);
    float d0 = length(v);
    if (d0 <= 0.0) return none();            // never over the cover
    // Rising off the cover towards the viewer, seen in perspective: the further out a grain is, the nearer it has
    // come, so the larger, the faster and the softer (out of focus) it is. Along its lane it keeps an even pace on
    // the cover's own plane. Grains sit on a lattice of lanes and places a little roomier than a grain, so they never
    // touch (touching grains ran together into dashes along the edge)
    float gk = pre.x;
    float pitch = pre.y;
    // 1. A first guess at the grain seen here: read the pattern back from where it came from
    float2 q = p - shiftAt(clamp(d0 / reach, 0.0, 1.6));
    float4 L = laneAt(q);
    if (L.z - L.w <= 0.0) return none();
    float slot = floor((log(1.0 + gk * (L.z - L.w)) / gk - speedOf(L.x) * time) / pitch);
    float3 G = grainAt(L.x, slot, gk, pitch);
    // 2. Read again from where that grain's own drift puts it (a drift that changed across a grain drew it out into a
    //    streak the way the phone leans)
    q = p - shiftAt(clamp(G.z / reach, 0.0, 1.6));
    L = laneAt(q);
    float d = L.z - L.w;
    if (d <= 0.0) return none();
    float lane = L.x;
    float dl = log(1.0 + gk * d) / gk - speedOf(lane) * time;
    slot = floor(dl / pitch);
    G = grainAt(lane, slot, gk, pitch);
    float2 g = float2(lane, slot);
    // how far out it is, straight from the cover: round at the corners (measured along the rays the ring ran out in
    // points past each corner)
    float dq = length(q - clamp(q, frame.xy, frame.zw));
    float grow = 1.0 + gk * dq;
    // its size: seen nearer, larger, but always a pixel short of its room in the lattice
    float room = min(L.z * pre.z, pitch * (1.0 + gk * d));
    float cz = max(1.0, min(cell * grow, room - 1.0));
    float rr = length(p - G.xy) / (0.5 * cz);
    if (cz < 3.5) {
        // a small grain is a square of whole pixels about its middle, as wide as it is tall (tested as a round dot
        // against pixel centres it came out one pixel by two)
        float k = floor(cz + 0.5);
        float2 f = floor(p) - floor(G.xy - k * 0.5 + 0.5);
        if (f.x < 0.0 || f.y < 0.0 || f.x >= k || f.y >= k) return none();
    } else if (rr > 1.0) return none();
    // out of focus: a near grain is soft, stippled (whole pixels, so it can carry the pictures' marker)
    float soft = clamp((grow - 1.0) * 1.4, 0.0, 1.0);
    if (h(floor(p) + 0.37) > mix(1.0, 1.0 - smoothstep(0.24, 1.0, rr), soft)) return none();
    float life = fract(h(g + 9.0) + time * (0.35 + 0.4 * h(g + 4.0)));
    // thick where it clings to the cover, thinning fast outwards
    // (as many grains, seen larger, cover no more paper: fewer per cell as they grow, or the ring filled in as a haze)
    // (the lattice is roomier than the grains, so more of its places carry one; never all of them, or the lattice showed)
    float dens = min(0.72, pre.w * (0.9 * exp(-dq / (reach * 0.1)) + 0.28 * exp(-dq / (reach * 0.35))) / (grow * grow));
    if (h(g) >= dens) return none();
    float a = (0.6 + 0.35 * h(g + 2.0)) * smoothstep(0.0, 0.12, life) * (1.0 - smoothstep(0.7, 1.0, life));
    a *= (1.0 - smoothstep(reach * 0.5, reach, dq)) / sqrt(grow);
    // drawn in (paused) or spreading out: its outer edge closes in on the cover (all of it out: nothing of this). It
    // starts in quickly over the last sparse grains (past half a reach hardly any show) and then closes in at an even
    // pace over the part that shows, its grains fading out softly just inside it
    if (bloom < 1.0) {
        float e = reach * mix(0.55 * bloom, 1.3, smoothstep(0.85, 1.0, bloom));
        a *= 1.0 - smoothstep(e * 0.6 - 1.0, e, dq);
    }
    half4 col = tint;
    if (hasCover > 0.5) {
        // the colour of the cover where the grain left it (its edge), a touch of ink in it
        float2 c0 = boxGeo.xy;
        float2 e = clamp(c0 + (q - c0) / L.z * L.w, frame.xy + 1.0, frame.zw - 1.0);
        half3 cc = mix(coverA.eval(e).rgb, coverB.eval(e).rgb, half(mixAB));
        col = half4(mix(cc, tint.rgb, 0.18), 1.0);
        // an edge of the paper's own tone (a white border on light paper) gave grains that could not be seen: such a
        // colour is moved off the paper's lightness, darker on light paper and lighter on dark, keeping its hue
        // (scaled, not mixed with gray); colours already clear of the paper stay as they are
        half3 Y = half3(0.299, 0.587, 0.114);
        float lp = float(dot(paper.rgb, Y));
        float lc = float(dot(col.rgb, Y));
        const float GAP = 0.3;
        if (abs(lc - lp) < GAP) {
            if (lp > 0.5) col.rgb = col.rgb * half(max(lp - GAP, 0.0) / max(lc, 1e-3));
            else { float to = min(lp + GAP, 1.0); col.rgb = mix(col.rgb, half3(1.0), half(clamp((to - lc) / max(1.0 - lc, 1e-3), 0.0, 1.0))); }
        }
        // no frame between them: the first grains are the picture's own colour (its edge thins into them grain by
        // grain), taking on the ink and the contrast with the paper only further out, so the colour runs on unbroken
        if (seamless > 0.5) col.rgb = mix(cc, col.rgb, half(smoothstep(0.0, reach * 0.4, dq)));
        // carrying the pictures' marker: each grain is a whole pixel of its colour over the paper, then (the second
        // pass) its alpha alone is taken to 254/255. The page under it is opaque paper, so a grain could not simply be
        // drawn with that alpha (over paper it came out 255, and the toner pass turned it gray)
        // (faint ones are left to the toner pass: mixed into the paper they read lighter than the panel's own paper)
        if (mark > 0.5 && a > 0.3) {
            if (pass > 1.5) return half4(mix(paper.rgb, col.rgb, half(a)) * half(0.996078), half(0.996078));
            return pass > 0.5 ? half4(0.996078) : half4(mix(paper.rgb, col.rgb, half(a)), 1.0);
        }
    }
    if (pass > 1.5) return col * half(a) + bg * half(1.0 - a);
    if (pass > 0.5) return half4(1.0);
    return col * half(a);
}
"""

@androidx.annotation.VisibleForTesting
object AmbientShaders {
    const val washSksl = WASH
    const val washPassSksl = WASH_FX
    const val coronaSksl = CORONA
    const val sweepSksl = SWEEP
}

/**
 * 封面粒子 (A, while the music plays): the cover sheds a corona of fine ink grains, in the colours of its own edge: a
 * thick layer clinging to it, grains rising off it and drifting outwards a short way, thinning as they go, like the
 * surface of a sun. Each grain is the size of the ink morph's grain. The cover itself is never drawn over.
 * The phone's angle carries the outer grains the way it leans ([DeviceMotion]), and moving the phone makes them lag
 * behind the hand and swing back (inertia). Louder music thickens it a little. [level]: strength (settings);
 * [cover]: a small copy of the cover (its edge colours), null for ink. A shader (Android 13+), every frame, stopped
 * when the music is; before 13, the same grains worked out on the CPU ([LegacyCorona]).
 */
@Composable
fun CoverDust(frame: Rect, playing: Boolean, level: Float = 1f, modifier: Modifier = Modifier, cover: android.graphics.Bitmap? = null,
              seamless: Boolean = false) {
    val ink = LocalInk.current
    DisposableEffect(Unit) { AudioPulse.hold(); onDispose { AudioPulse.drop() } }
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    // the sensors only while the grains move (playing), at the rate inertia needs
    DeviceMotion.Track(playing && !ink.eink, fast = true)
    val shader = if (runtimeShaders) remember { runCatching { android.graphics.RuntimeShader(CORONA) }.getOrNull() } else null
    val brush = remember(shader) { shader?.let { ShaderBrush(it) } }
    // the marker pass (see the shader's pass): a second instance, its uniforms set alike
    val markShader = if (runtimeShaders) remember { runCatching { android.graphics.RuntimeShader(CORONA) }.getOrNull() } else null
    // (Android 10 to 12: the same shader, by OpenGL)
    val gl = if (glEffects) rememberGlPicture() else null
    val clock = remember(gl) { GlClock() }
    val legacy = remember(gl != null) { if (shader == null && gl == null) LegacyCorona() else null }
    val laneColours = remember { LaneColours() }
    val markBrush = remember(markShader) { markShader?.let { ShaderBrush(it) } }
    val st = remember { CoverCoronaMotion() }
    val tick = remember { mutableLongStateOf(0L) }
    // the cover's colours: the new cover's blend in over a moment
    // the toner pass leaves marked pictures their colours: the grains, taking theirs from the cover, are marked too
    val mark = LocalMarkPictures.current && !ink.inkOnImages
    val covers = remember { arrayOfNulls<android.graphics.Bitmap>(2) }
    val inputs = remember { CoverInputs() }
    val mix = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(cover) {
        if (cover === covers[1]) return@LaunchedEffect
        // no artwork (or it failed to load): back to the ink's own colour, not the last cover's
        if (cover == null) { covers[0] = null; covers[1] = null; mix.snapTo(1f); return@LaunchedEffect }
        if (covers[1] == null) { covers[0] = cover; covers[1] = cover; mix.snapTo(1f); return@LaunchedEffect }
        // from wherever the blend is now: freeze it as the "from" side
        covers[0] = if (mix.value >= .5f) covers[1] else covers[0]
        covers[1] = cover
        mix.snapTo(0f); mix.animateTo(1f, androidx.compose.animation.core.tween(700))
    }
    LaunchedEffect(playing, frame, ink.eink, clock) {
        if (ink.eink || frame.isEmpty) return@LaunchedEffect
        st.last = 0L
        while (true) {
            val more = withFrameNanos { now -> st.step(now, playing, dens).also { if (!clock.ask()) tick.longValue = now } }
            if (!more) { tick.longValue++; break }
        }
    }
    /** This moment's grains, [lv] strong. */
    fun now(lv: Float): CoronaFrame {
        val reach = (28f + 18f * level.coerceAtMost(2f)) * dens
        val cell = max(1f, kotlin.math.round(dens * .75f))
        val lanes = max(8f, kotlin.math.round(6.2831853f * (frame.width / 2f) / (cell * 1.6f)))
        // drawn past the cover's own box only as far as the grains get (every pixel of it runs the shader), and further
        // on the side the tilt and the jolt carry them to (the shader's shift at its far end, k = 1.6).
        val m = reach * 1.05f
        val dx = st.leanX * reach * 1.84f + st.pushX * dens * 1.6f
        val dy = st.leanY * reach * 1.84f + st.pushY * dens * 1.6f
        return CoronaFrame(
            reach, cell, lanes,
            // The grains rise toward the viewer, most when the phone lies back. Their spacing starts on the cover plane.
            gk = max(st.rise, 0.01f) / reach,
            baseDens = 1.5f * lv.coerceAtMost(1.6f) * (0.85f + 0.3f * st.loud),
            a = covers[0], b = covers[1],
            box = Rect(frame.left - m - max(0f, -dx), frame.top - m - max(0f, -dy), frame.right + m + max(0f, dx), frame.bottom + m + max(0f, dy)),
        )
    }
    fun marking() = mark && covers[0] != null && covers[1] != null && (gl != null || markShader != null && markBrush != null)
    val bg = ink.palette.bg
    fun setUp(sh: ShaderInputs, f: CoronaFrame, pass: Float) {
        sh.setFloatUniform("frame", frame.left, frame.top, frame.right, frame.bottom)
        sh.setFloatUniform("boxGeo", (frame.left + frame.right) * 0.5f, (frame.top + frame.bottom) * 0.5f, (frame.right - frame.left) * 0.5f, (frame.bottom - frame.top) * 0.5f)
        sh.setFloatUniform("pre", f.gk, f.cell * 1.6f, 6.2831853f / f.lanes, f.baseDens)
        sh.setFloatUniform("cell", f.cell)
        sh.setFloatUniform("time", st.time)
        sh.setFloatUniform("reach", f.reach)
        sh.setFloatUniform("bloom", st.bloom)
        // (one lane per 1.6 grains round the middle of a side: the shader's lattice pitch)
        sh.setFloatUniform("lanes", f.lanes)
        sh.setFloatUniform("lean", st.leanX * f.reach, st.leanY * f.reach)
        sh.setFloatUniform("push", st.pushX * dens, st.pushY * dens)
        sh.setColorUniform("tint", ink.palette.fg.toArgb())
        // the paper as the panel shows it (the toner pass's white: a touch darker, a hint cooler), for the grains to
        // sit in without a halo
        sh.setColorUniform("paper", androidx.compose.ui.graphics.Color(bg.red * .93f + .012f, bg.green * .93f + .012f, bg.blue * .93f + .02f).toArgb())
        sh.setColorUniform("bg", bg.copy(alpha = 1f).toArgb())
        sh.setFloatUniform("mark", if (marking()) 1f else 0f)
        if (f.a != null && f.b != null) {
            sh.setPicture("coverA", inputs.get(0, f.a, frame)); sh.setPicture("coverB", inputs.get(1, f.b, frame))
            sh.setFloatUniform("hasCover", 1f); sh.setFloatUniform("mixAB", mix.value)
        } else {
            sh.setPicture("coverA", inputs.none); sh.setPicture("coverB", inputs.none)
            sh.setFloatUniform("hasCover", 0f); sh.setFloatUniform("mixAB", 1f)
        }
        sh.setFloatUniform("pass", pass)
        sh.setFloatUniform("seamless", if (seamless) 1f else 0f)
    }
    Canvas(modifier.glPlace(gl)) {
        tick.longValue
        if (gl != null) {
            // Android 10 to 12: from here on the clock asks for the pictures (see GlClock)
            val ask = {
                val lv = level * st.density
                if (lv <= .01f || frame.isEmpty) gl.clear()
                else now(lv).let { f -> gl.draw(CORONA, wholeBox(f.box.left, f.box.top, f.box.right, f.box.bottom), hole = { insideBox(frame.left, frame.top, frame.right, frame.bottom) }) { setUp(it, f, 0f) } }
            }
            clock.now = ask; ask()
            // (the marker by blending: a grain there is whole, or too faint to carry it)
            clipRect(frame.left, frame.top, frame.right, frame.bottom, ClipOp.Difference) { with(gl) { show(marking()) } }
            return@Canvas
        }
        val lv = level * st.density
        if (lv <= .01f || frame.isEmpty) { legacy?.reset(); return@Canvas }
        val f = now(lv)
        if (legacy != null) {
            // before Android 13: the same grains, on the CPU
            val lc = legacy
            val paper = panelPaper(bg)
            val tint = ink.palette.fg.toArgb()
            val n = f.lanes.toInt()
            val colours = if (f.a != null && f.b != null) laneColours.get(n, f.a, f.b, mix.value, frame, tint, paper) else null
            val marks = mark && colours != null
            lc.request(LegacyCorona.Params(frame.left, frame.top, frame.right, frame.bottom, 0f, f.cell, f.reach, n, f.gk, f.baseDens,
                st.time, st.bloom, st.leanX * f.reach, st.leanY * f.reach, st.pushX * dens, st.pushY * dens, colours, tint, paper, marks))
            lc.draw(this)
            if (marks) drawIntoCanvas { c ->
                val r = lc.bounds()
                if (!r.isEmpty) { c.saveLayer(r, legacyMarkPaint); lc.drawMarked(this); c.restore() }
            }
            return@Canvas
        }
        // Clip out the cover to draw the four strips with one outer rectangle. Separate antialiased rectangles
        // leave seams where the strips meet on fractional pixels.
        clipRect(frame.left, frame.top, frame.right, frame.bottom, ClipOp.Difference) {
            if (shader != null && brush != null) {
                setUp(AgslInputs(shader), f, 0f)
                drawRect(brush, f.box.topLeft, f.box.size)
                if (marking() && markShader != null && markBrush != null) {
                    setUp(AgslInputs(markShader), f, 1f)
                    drawRect(markBrush, f.box.topLeft, f.box.size, blendMode = BlendMode.DstIn)
                }
            }
        }
    }
}

/** One frame of the corona: how far the grains get, how large they are, in how many lanes, how near they come, how many; the covers; the box round it all. */
private class CoronaFrame(val reach: Float, val cell: Float, val lanes: Float, val gk: Float, val baseDens: Float,
    val a: android.graphics.Bitmap?, val b: android.graphics.Bitmap?, val box: Rect)

private val legacyMarkPaint by lazy(LazyThreadSafetyMode.NONE) {
    androidx.compose.ui.graphics.Paint().apply { blendMode = BlendMode.DstOut; alpha = 1f / 255f }
}

/**
 * The legacy corona's colours, a lane each: the two covers' (their small copies) where the lane leaves the frame, as
 * the shader samples them (a pixel in from the edge), blended by [mix] and toned (grainTone); sampled again only when a
 * cover, the frame or the lanes change, toned again only when the blend or the colours do.
 */
private class LaneColours {
    private var ka: android.graphics.Bitmap? = null; private var kb: android.graphics.Bitmap? = null
    private var kf = Rect.Zero; private var kn = 0
    private var ra = IntArray(0); private var rb = IntArray(0); private var out = IntArray(0)
    private var km = Float.NaN; private var kt = 0; private var kp = 0
    private val e = FloatArray(2)
    fun get(lanes: Int, a: android.graphics.Bitmap, b: android.graphics.Bitmap, mix: Float, frame: Rect,
            tint: Int, paper: Int): IntArray {
        if (a !== ka || b !== kb || frame != kf || lanes != kn) {
            val sa = soft(a); val sb = if (b === a) sa else soft(b)
            ra = IntArray(lanes); rb = IntArray(lanes); out = IntArray(lanes)
            for (i in 0 until lanes) {
                LegacyCorona.laneEdge(frame.left, frame.top, frame.right, frame.bottom, 0f, i, lanes, e)
                val x = e[0].coerceIn(frame.left + 1f, frame.right - 1f); val y = e[1].coerceIn(frame.top + 1f, frame.bottom - 1f)
                ra[i] = at(sa, x, y, frame); rb[i] = at(sb, x, y, frame)
            }
            ka = a; kb = b; kf = frame; kn = lanes; km = Float.NaN
        }
        if (mix != km || tint != kt || paper != kp) {
            // a new array each time (the worker may still be reading the last)
            out = IntArray(lanes)
            for (i in 0 until lanes) {
                val p = ra[i]; val q = rb[i]
                fun ch(s: Int) = ((((p shr s) and 255) + (((q shr s) and 255) - ((p shr s) and 255)) * mix)).roundToInt()
                out[i] = LegacyCorona.grainTone(android.graphics.Color.rgb(ch(16), ch(8), ch(0)), tint, paper)
            }
            km = mix; kt = tint; kp = paper
        }
        return out
    }
    private fun soft(b: android.graphics.Bitmap) =
        if (b.config == android.graphics.Bitmap.Config.HARDWARE) b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else b
    private fun at(b: android.graphics.Bitmap, x: Float, y: Float, f: Rect): Int {
        val bx = ((x - f.left) / f.width * b.width).toInt().coerceIn(0, b.width - 1)
        val by = ((y - f.top) / f.height * b.height).toInt().coerceIn(0, b.height - 1)
        return b.getPixel(bx, by)
    }
}

/** The corona's two cover inputs, made again only when the bitmap or the frame changes (not every frame). */
private class CoverInputs {
    val none = ShaderPicture(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)) {
        android.graphics.LinearGradient(0f, 0f, 1f, 0f, 0, 0, android.graphics.Shader.TileMode.CLAMP)
    }
    private val bmp = arrayOfNulls<android.graphics.Bitmap>(2)
    private val box = arrayOfNulls<Rect>(2)
    private val made = arrayOfNulls<ShaderPicture>(2)
    fun get(i: Int, b: android.graphics.Bitmap, frame: Rect): ShaderPicture {
        if (bmp[i] !== b || box[i] != frame || made[i] == null) {
            val sx = b.width / frame.width; val sy = b.height / frame.height
            made[i] = ShaderPicture(b, sx, sy, -frame.left * sx, -frame.top * sy) { coverShader(b, frame) }
            bmp[i] = b; box[i] = frame
        }
        return made[i]!!
    }
}

/** A small bitmap stretched over [frame], smoothly sampled. */
private fun coverShader(b: android.graphics.Bitmap, frame: Rect): android.graphics.Shader =
    android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply {
        if (android.os.Build.VERSION.SDK_INT >= 33) filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(android.graphics.Matrix().apply { setScale(frame.width / b.width, frame.height / b.height); postTranslate(frame.left, frame.top) })
    }

/**
 * Inertia, perspective and audio envelope shared by both cover corona variants. Playing, the corona spreads out from
 * the cover; paused, it draws back in: its grains flow back the way they came (their clock runs backwards) while its
 * outer edge closes in on the cover, slowing as the last of them go in.
 */
class CoverCoronaMotion {
    var time = 0f
    /** How far the corona is spread out: 0 drawn into the cover, 1 all the way out. */
    var on = 0f
    /** The grains' clock's pace: 1 flowing out, below 0 flowing back in. */
    var pace = 0f
    var loud = 0f
    /** How far out the corona reaches now (0..1; the shaders' bloom: they close it in over the part of it that shows). */
    val bloom get() = on
    /** Its grains' share: whole while it is out, thinning only as the last of it goes in. */
    val density get() = (on / .3f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    var leanX = 0f; var leanY = .1f      // where the outer grains have drifted, in reaches
    var rise = 1f                        // how much nearer the viewer the outer grains are (perspective)
    var pushX = 0f; var pushY = 0f       // inertia: dp, a damped spring driven by the phone's acceleration
    var velX = 0f; var velY = 0f
    /**
     * The borderless soft edge's (封面粒子, 无边框) own: set before each [step]. Its grains are a loose body of ink round
     * the picture, not a corona thrown off a frame: they lean less than half as far, follow the phone a little behind and
     * settle without swinging (a spring just short of swinging, rather than a quick follow that passed on every tremor
     * of the sensors), are pushed by the hand less and settle at once, and on a pause their clock turns round gently.
     */
    var soft = false
    var softLeanX = 0f; var softLeanY = .05f   // reaches, as leanX
    private var softLeanVX = 0f; private var softLeanVY = 0f
    var softPushX = 0f; var softPushY = 0f     // dp, as pushX
    private var softVelX = 0f; private var softVelY = 0f
    var last = 0L
    fun step(now: Long, playing: Boolean, dens: Float): Boolean {
        // the frames' own times (a slow frame never makes the corona slower to go in or out), short of a long gap
        val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .25f)
        last = now
        // out over 1.1 s, back in over 1 s; the clock turns round quickly (.12 s) and, going back, slows to a stop as
        // the corona closes on the cover
        on = if (playing) min(1f, on + dt / 1.1f) else max(0f, on - dt / 1f)
        if (soft) {
            // (the soft edge's grains turn round over a third of a second, and flow back in no faster than out)
            val want = if (playing) 1f else -1.2f * (on / .35f).coerceIn(0f, 1f)
            pace += (want - pace) * (1f - kotlin.math.exp(-dt / .3f))
        } else {
            val want = if (playing) 1f else -1.8f * (on / .35f).coerceIn(0f, 1f)
            pace += (want - pace) * min(1f, dt / .12f)
        }
        // wrapped: a float that keeps growing loses the grain's precision
        time = ((time + dt * pace) % 1000f + 1000f) % 1000f
        loud += ((AudioPulse.read(System.nanoTime())?.first ?: 0f) - loud) * min(1f, dt / .4f)
        // the tilt: across the glass the grains drift downhill; lying flat, they hardly drift at all
        // (quickly: a slow follow on top of the sensors' own read as the grains lagging behind the phone)
        val tx = DeviceMotion.fallX * .55f; val ty = DeviceMotion.fallY * .55f
        leanX += (tx - leanX) * min(1f, dt / .06f); leanY += (ty - leanY) * min(1f, dt / .06f)
        // and rising towards the viewer: a little held upright, much more lying back (they come straight up at you)
        rise += (.35f + .85f * max(0f, -DeviceMotion.fallZ) - rise) * min(1f, dt / .08f)
        // inertia: the hand's acceleration pushes the grains the other way, a quick, slightly springy settle
        // (w 13 rad/s, damping .55: they answer the hand within a few frames and swing back once; softer, the swing
        // came so late it read as a delay). Paused, the hand no longer pushes them: they settle and the loop ends,
        // however the phone moves
        val ax = if (playing) -DeviceMotion.accX * 1850f else 0f; val ay = if (playing) -DeviceMotion.accY * 1850f else 0f
        val w2 = 169f; val c = 14.3f
        // in small steps: the spring is stiff for one frame of a slow phone
        var left = dt
        while (left > 0f) {
            val h = min(left, 1f / 120f); left -= h
            velX += (ax - w2 * pushX - c * velX) * h; velY += (ay - w2 * pushY - c * velY) * h
            pushX = (pushX + velX * h).coerceIn(-70f, 70f); pushY = (pushY + velY * h).coerceIn(-70f, 70f)
        }
        // the soft edge's: leaning .3 of a reach (the corona's .55), on a spring of 7 rad/s damped just short of a swing
        // (it has turned most of the way in a third of a second, all of it in about two thirds); pushed by the hand .6
        // as hard on a spring of 10 rad/s damped as much, so a jolt moves it and lets go without swinging back
        if (soft) {
            val tx = DeviceMotion.fallX * .3f; val ty = DeviceMotion.fallY * .3f
            val sax = if (playing) -DeviceMotion.accX * 1100f else 0f; val say = if (playing) -DeviceMotion.accY * 1100f else 0f
            left = dt
            while (left > 0f) {
                val h = min(left, 1f / 120f); left -= h
                softLeanVX += (49f * (tx - softLeanX) - 13.3f * softLeanVX) * h; softLeanVY += (49f * (ty - softLeanY) - 13.3f * softLeanVY) * h
                softLeanX += softLeanVX * h; softLeanY += softLeanVY * h
                softVelX += (sax - 100f * softPushX - 19f * softVelX) * h; softVelY += (say - 100f * softPushY - 19f * softVelY) * h
                softPushX = (softPushX + softVelX * h).coerceIn(-50f, 50f); softPushY = (softPushY + softVelY * h).coerceIn(-50f, 50f)
            }
        }
        // (once all of it is in nothing of it shows, however its clock still turns)
        return playing || on > 0f || kotlin.math.abs(pushX) + kotlin.math.abs(pushY) > .5f ||
            (soft && kotlin.math.abs(softPushX) + kotlin.math.abs(softPushY) > .5f)
    }
}

/**
 * Before Android 13 (no shader): the corona worked out on the CPU, grain by grain, as the shaders work it out (CORONA,
 * and the borderless cover's own grains): the same lanes round the frame, the same slots along them moving out at the
 * same pace, the same share of them showing by how far out they are, the same sizes and soft round shapes further out,
 * the same fading with age and distance, the same drawing in on a pause, lean and jolt, in the same colours; each pixel
 * of a grain only where the shader's lookup gives it that grain. (Float rounding apart, the same pixels: a few in a
 * hundred differ.) Worked out off the main thread ([request]: the frame drawn is the one before, finished), into
 * tiles round the frame; a tile no grain is in is neither drawn nor sent to the GPU.
 */
class LegacyCorona {
    /** One frame of it: the frame the grains leave from (its corners' radius), the shaders' uniforms, the colours. */
    class Params(
        val l: Float, val t: Float, val r: Float, val b: Float, val round: Float,
        val cell: Float, val reach: Float, val lanes: Int, val gk: Float, val baseDens: Float, val time: Float, val bloom: Float,
        val leanX: Float, val leanY: Float, val pushX: Float, val pushY: Float,
        /** Each lane's grains' colour (opaque, toned as the shaders' grainTone), null for [tint]. */
        val colours: IntArray?, val tint: Int, val paper: Int,
        /** The true screen's marker: grains that show enough are opaque (the paper mixed in) and marked, as the shader's. */
        val mark: Boolean,
        /** The borderless soft edge the grains fade in over: its core less the frame's inset, its spread (0: none). */
        val fillCore: Float = 0f, val fillSpread: Float = 0f,
        /** The borderless soft edge's own grains, flowing out into these (null: none). */
        val band: Band? = null,
        /**
         * Round the borderless soft edge the tilt and the jolt act from the whole picture out: from this far inside the
         * frame (its emit), over that and the reach (0: from the frame, as round a framed cover).
         */
        val tiltFrom: Float = 0f,
        /** How much the borderless soft edge's outline swells and draws in (the shader's outline: 1 墨迹, less 方正): its swells, its finer wander. */
        val swell: Float = 1f, val fine: Float = 1f,
        /** The soft edge's corners' norm (the shader's squareP: 2 round, more nearly square). */
        val squareP: Float = 2f,
        /** The tilt's growth outwards (the shader's leanPow) and the share of its drift kept inwards (upKeep). */
        val leanPow: Float = 1.3f, val upKeep: Float = 1f,
        /** How far the grains' colour is kept from the paper's (the shader's toneC). */
        val toneC: Float = .3f,
    ) {
        /** The same frame as [o] (nothing to work out again). */
        fun sameAs(o: Params): Boolean = l == o.l && t == o.t && r == o.r && b == o.b && round == o.round && cell == o.cell &&
            reach == o.reach && lanes == o.lanes && gk == o.gk && baseDens == o.baseDens && time == o.time && bloom == o.bloom &&
            leanX == o.leanX && leanY == o.leanY && pushX == o.pushX && pushY == o.pushY && colours.contentEquals(o.colours) &&
            tint == o.tint && paper == o.paper && mark == o.mark && fillCore == o.fillCore && fillSpread == o.fillSpread &&
            tiltFrom == o.tiltFrom && swell == o.swell && fine == o.fine && squareP == o.squareP &&
            leanPow == o.leanPow && upKeep == o.upKeep && toneC == o.toneC && (band === o.band || (band != null && o.band != null && band.sameAs(o.band)))
    }

    /**
     * 封面粒子's soft edge (the borderless cover's shader's softEdge, on the CPU): inside [core] the picture is whole (drawn
     * apart); from there out over [spread], and on in a sparse tail as far again, its grains flow out on their lanes, the
     * corona's first part, carried by the tilt and the jolt (the frame's leanX ... pushY) as the corona's grains are:
     * [pic] the picture ([w] px square, the colour matrix and the paper's colour in it), [seed] its wear; during a change
     * [old] the leaving cover's, a [mix] share of the pixels already the new one's. [emit]: from the whole part out to
     * where the corona's grains leave; [pace]: the lanes' grains a second at the whole picture, before their own lane's
     * share of it (活跃度 in it); [flow] the worn edge's clock; [fibre] the paper's fibres ([fibreN] px square, repeated)
     * where the cover is printed on paper; [reach] the corona's.
     */
    class Band(
        val size: Float, val core: Float, val spread: Float, val rounding: Float, val emit: Float, val cell: Float,
        val pace: Float, val time: Float, val flow: Float, val pic: IntArray, val w: Int, val seed: Float,
        val old: IntArray?, val oldW: Int, val oldSeed: Float, val mix: Float,
        val fibre: IntArray?, val fibreN: Int, val tint: Int, val paper: Int, val reach: Float,
    ) {
        fun sameAs(o: Band): Boolean = size == o.size && core == o.core && spread == o.spread && rounding == o.rounding &&
            emit == o.emit && cell == o.cell && pace == o.pace && time == o.time && flow == o.flow && pic === o.pic && w == o.w &&
            seed == o.seed && old === o.old && oldW == o.oldW && oldSeed == o.oldSeed && mix == o.mix && fibre === o.fibre &&
            tint == o.tint && paper == o.paper && reach == o.reach
    }

    /** One frame's pixels, a tile at a time. */
    private class Buf {
        var gx0 = 0; var gy0 = 0; var cols = 0; var rows = 0
        var px = arrayOfNulls<IntArray>(0)
        var stamp = LongArray(0)
        var opaque = BooleanArray(0)
        var no = 0L
    }
    private var work = Buf()
    private var ready: Buf? = null
    private val lock = Any()
    @Volatile private var busy = false
    private val worker = Worker()
    private var asked: Params? = null
    /** Called (on the worker's thread) when a frame has been worked out, to have it drawn. */
    @Volatile var onReady: (() -> Unit)? = null

    // the main thread's: the tiles' bitmaps, and which are shown
    private val bitmaps = HashMap<Long, android.graphics.Bitmap>()
    private var shownNo = -1L
    private val shownX = IntArray(MAX_TILES); private val shownY = IntArray(MAX_TILES)
    private val shownBmp = arrayOfNulls<android.graphics.Bitmap>(MAX_TILES); private val shownOpaque = BooleanArray(MAX_TILES)
    private var shown = 0
    private val markPaint = android.graphics.Paint().apply {
        // only the opaque pixels (the marked grains): alpha 255 stays, anything less goes
        colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(
            1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 255f, -254f * 255f))
    }

    /** Works [p] out off the main thread, unless the last is still being worked out (a slow phone skips a frame). */
    fun request(p: Params) {
        if (busy) return
        // (the same frame again, as a still soft edge is drawn again and again: nothing new to work out)
        asked?.let { if (it.sameAs(p)) return }
        asked = p
        busy = true
        EXECUTOR.execute {
            try { compute(p) } finally { busy = false }
            onReady?.invoke()
        }
    }

    /** Works [p] out here and now (tests). */
    fun update(p: Params) = compute(p)

    /** Forgets what it showed (the corona is all in): the next time it shows, nothing old comes back. */
    fun reset() {
        synchronized(lock) { ready = null }
        shown = 0
        asked = null
    }

    private fun compute(p: Params) {
        val b = work
        worker.run(p, b)
        synchronized(lock) {
            val old = ready
            ready = b
            work = old ?: Buf()
        }
    }

    /** The newest frame worked out, into the tiles' bitmaps (on the main thread, as they are drawn here). */
    private fun publish() {
        synchronized(lock) {
            val b = ready ?: return
            if (b.no == shownNo) return
            shownNo = b.no
            shown = 0
            for (ty in 0 until b.rows) for (tx in 0 until b.cols) {
                val i = ty * b.cols + tx
                if (b.stamp[i] != b.no || shown == MAX_TILES) continue
                val x = b.gx0 + tx; val y = b.gy0 + ty
                val key = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
                val bmp = bitmaps.getOrPut(key) { android.graphics.Bitmap.createBitmap(TILE, TILE, android.graphics.Bitmap.Config.ARGB_8888) }
                bmp.setPixels(b.px[i]!!, 0, TILE, 0, 0, TILE, TILE)
                shownX[shown] = x * TILE; shownY[shown] = y * TILE; shownBmp[shown] = bmp; shownOpaque[shown] = b.opaque[i]
                shown++
            }
        }
    }

    /** The newest frame worked out. */
    fun draw(scope: DrawScope) {
        publish()
        scope.drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            for (i in 0 until shown) nc.drawBitmap(shownBmp[i]!!, shownX[i].toFloat(), shownY[i].toFloat(), null)
        }
    }

    /** Its marked (opaque) grains alone, for the marker's replay (see markInk). */
    fun drawMarked(scope: DrawScope) = scope.drawIntoCanvas { c ->
        val nc = c.nativeCanvas
        for (i in 0 until shown) if (shownOpaque[i]) nc.drawBitmap(shownBmp[i]!!, shownX[i].toFloat(), shownY[i].toFloat(), markPaint)
    }

    /** Where the grains drawn are (their tiles'), for a layer round them. */
    fun bounds(): Rect {
        if (shown == 0) return Rect.Zero
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = Int.MIN_VALUE; var b = Int.MIN_VALUE
        for (i in 0 until shown) { l = min(l, shownX[i]); t = min(t, shownY[i]); r = max(r, shownX[i] + TILE); b = max(b, shownY[i] + TILE) }
        return Rect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
    }

    /** The working out itself (one frame at a time: on the worker thread, or the caller's in tests). */
    private class Worker {
        private var cx = 0f; private var cy = 0f; private var hx = 0f; private var hy = 0f; private var rr = 0f
        private var speeds = FloatArray(0); private var speedReach = 0f
        private var densT = FloatArray(0); private var fillT = FloatArray(0)
        private val fillFor = FloatArray(3)
        private var no = 0L

        // the soft edge's share of grains left (the shader's softKeep), tabled finely (a 1024th of its spread)
        private val keepT = FloatArray(1538)
        private var keepMade = false
        private fun keepTable() {
            if (keepMade) return
            for (i in keepT.indices) keepT[i] = softKeep(i / 1024f)
            keepMade = true
        }
        private fun keepX(x: Float): Float {
            if (x >= 1.5f) return 0f
            val f = max(x, 0f) * 1024f; val i = f.toInt()
            return keepT[i] + (keepT[i + 1] - keepT[i]) * (f - i)
        }
        // the corona's share round the soft edge by its way out over the outline's reach there (the shader's bell),
        // tabled as finely; past 1.2 none shows anyway (faded out by 1.05)
        private val bellT = FloatArray(1231).also { t -> for (i in t.indices) t[i] = exp(-((i / 1024f) / .7f).pow(2.4f)) }
        private fun bellX(x: Float): Float {
            val f = min(max(x, 0f), 1.2f) * 1024f; val i = min(f.toInt(), 1228)
            return bellT[i] + (bellT[i + 1] - bellT[i]) * (f - i)
        }

        // the outline round the soft edge's whole part (the shader's rimOf, and the corona's swelling with its clock),
        // tabled a px apart along each side and round each corner; [rimAt] gives them where a pixel leaves it
        private var rimSeed = Float.NaN; private var rimCore = -1f; private var rimIn = -1f; private var rimRd = -1f
        private var rimTime = Float.NaN; private var rimSide = 0; private var rimCorner = 0
        private var rimN = FloatArray(0); private var rimF = FloatArray(0); private var rimT = FloatArray(0)
        private val rimV = FloatArray(3)
        // (the outline itself as the shader reads it for the corona: its soft edge's lanes', a lane's at its middle, kept
        // to 2^-24: the shader's RimTable)
        private var laneCell = -1f; private var laneSide = 0; private var laneCorner = 0
        private var laneN = FloatArray(0); private var laneF = FloatArray(0); private var laneSpread = 0f
        private fun rimTables(seed: Float, core: Float, spread: Float, time: Float, cell: Float) {
            val inner = hx - rr; val rd = rr - core
            val size = 2f * cx
            val nS = ceil(2f * inner).toInt() + 2; val nC = ceil(1.5707964f * rd).toInt() + 2
            val n = 4 * nS + 4 * nC
            val fresh = rimSeed != seed || rimCore != core || rimIn != inner || rimRd != rd || rimN.size != n || laneCell != cell || laneSpread != spread
            if (fresh) {
                rimN = FloatArray(n); rimF = FloatArray(n); rimT = FloatArray(n)
                rimSeed = seed; rimCore = core; rimIn = inner; rimRd = rd; rimSide = nS; rimCorner = nC
                val lS = ceil(size / cell).toInt() + 2; val lC = floor(1.5707963f * (rd + .5f * spread) / cell).toInt() + 2
                laneCell = cell; laneSide = lS; laneCorner = lC
                laneN = FloatArray(4 * lS + 4 * lC); laneF = FloatArray(4 * lS + 4 * lC)
                var e = 0
                fun put(x: Float, y: Float) { laneN[e] = rim24(rimOf(x, y, size, seed)); laneF[e] = rim24(rimFine(x, y, size, seed)); e++ }
                for (side in 0..3) for (a in 0 until lS) {
                    val along = (a + .5f) * cell
                    when (side) {
                        0 -> put(cx - (inner + rd), along)
                        1 -> put(cx + (inner + rd), along)
                        2 -> put(along, cy - (inner + rd))
                        else -> put(along, cy + (inner + rd))
                    }
                }
                for (q in 0..3) {
                    val sx = if (q and 1 != 0) 1f else -1f; val sy = if (q and 2 != 0) 1f else -1f
                    for (a in 0 until lC) {
                        val ph = min((a + .5f) * cell / (rd + .5f * spread), 1.5707963f)
                        put(cx + sx * (inner + rd * cos(ph)), cy + sy * (inner + rd * sin(ph)))
                    }
                }
                laneSpread = spread
            } else if (rimTime == time) return
            rimTime = time
            for (k in 0 until 8) for (i in 0 until (if (k < 4) nS else nC)) {
                val x: Float; val y: Float
                if (k < 4) {
                    val t = (if (k < 2) cy else cx) - inner + i
                    when (k) {
                        0 -> { x = cx - inner - rd; y = t }
                        1 -> { x = cx + inner + rd; y = t }
                        2 -> { x = t; y = cy - inner - rd }
                        else -> { x = t; y = cy + inner + rd }
                    }
                } else {
                    val ph = min(i / max(rd, 1e-3f), 1.5707964f)
                    val sx = if ((k - 4) and 1 == 1) 1f else -1f; val sy = if ((k - 4) and 2 == 2) 1f else -1f
                    x = cx + sx * (inner + rd * cos(ph)); y = cy + sy * (inner + rd * sin(ph))
                }
                val j = (if (k < 4) k * nS else 4 * nS + (k - 4) * nC) + i
                if (fresh) { rimN[j] = rimOf(x, y, size, seed); rimF[j] = rimFine(x, y, size, seed) }
                rimT[j] = rim(x, y, size, seed * .9f + 31f + time * .09f, 17f - time * .06f)
            }
        }
        private fun rimAt(qx: Float, qy: Float) {
            val inner = rimIn
            val relX = qx - cx; val relY = qy - cy
            val rx = abs(relX) - inner; val ry = abs(relY) - inner
            val base: Int; val m: Int; val f: Float
            if (rx > 0f && ry > 0f) {
                base = 4 * rimSide + ((if (relX > 0f) 1 else 0) + (if (relY > 0f) 2 else 0)) * rimCorner; m = rimCorner
                f = atan2(ry, rx) * rimRd
            } else if (rx > ry) { base = (if (relX > 0f) 1 else 0) * rimSide; m = rimSide; f = qy - (cy - inner) }
            else { base = (if (relY > 0f) 3 else 2) * rimSide; m = rimSide; f = qx - (cx - inner) }
            val ff = f.coerceIn(0f, m - 1.001f); val i = ff.toInt(); val t = ff - i; val j = base + i
            rimV[2] = rimT[j] + (rimT[j + 1] - rimT[j]) * t
            // (the outline: its lane's, as the shader's table has it)
            val e = if (rx > 0f && ry > 0f) 4 * laneSide + ((if (relX > 0f) 1 else 0) + (if (relY > 0f) 2 else 0)) * laneCorner +
                floor(atan2(ry, rx) * (rimRd + .5f * laneSpread) / laneCell).toInt().coerceIn(0, laneCorner - 1)
            else if (rx > ry) (if (relX > 0f) 1 else 0) * laneSide + floor(qy / laneCell).toInt().coerceIn(0, laneSide - 1)
            else (if (relY > 0f) 3 else 2) * laneSide + floor(qx / laneCell).toInt().coerceIn(0, laneSide - 1)
            rimV[0] = laneN[e]; rimV[1] = laneF[e]
        }

        private fun edgeAt(ux: Float, uy: Float): Float = edgeAt(ux, uy, hx, hy, rr)
        // the corners' norm (the shader's squareP)
        private var sqP = 2f
        private fun outside(x: Float, y: Float): Float {
            val rx = abs(x - cx) - (hx - rr); val ry = abs(y - cy) - (hy - rr)
            val ox = max(rx, 0f); val oy = max(ry, 0f)
            // (as the shaders' length(): a plain square root, which hypot's careful one costs many times over)
            return max(cornerLen(ox, oy, sqP) - rr, 0f)
        }
        // how far out of the soft edge's whole part (the frame [tf] in, its corners as much less round) (the shader's softU)
        private var tfNow = 0f
        private fun softIn(x: Float, y: Float): Float {
            val rx = abs(x - cx) - (hx - rr); val ry = abs(y - cy) - (hy - rr)
            val ox = max(rx, 0f); val oy = max(ry, 0f)
            return max(cornerLen(ox, oy, sqP) + min(max(rx, ry), 0f) - (rr - tfNow), 0f)
        }

        fun run(p: Params, b: Buf) {
            no++
            b.no = no
            cx = (p.l + p.r) * .5f; cy = (p.t + p.b) * .5f; hx = (p.r - p.l) * .5f; hy = (p.b - p.t) * .5f
            rr = min(p.round, min(hx, hy))
            sqP = p.squareP
            val reach = p.reach; val cell = p.cell; val gk = p.gk; val lanes = p.lanes; val time = p.time; val bloom = p.bloom
            val leanX = p.leanX; val leanY = p.leanY; val pushX = p.pushX; val pushY = p.pushY
            val fillCore = p.fillCore; val fillSpread = p.fillSpread; val baseDens = p.baseDens
            // (round the soft edge the tilt counts from the whole picture, and may carry grains in over the frame)
            val tf = p.tiltFrom
            tfNow = tf
            val tilting = tf > 0f && (leanX != 0f || leanY != 0f || pushX != 0f || pushY != 0f)
            // the tiles cover as far as any grain can be: the reach, the lean's and the jolt's shift at their far end
            val farLean = if (p.leanPow == 1.3f) 1.84f else 1.6f.pow(p.leanPow)
            val m = reach * 1.6f + abs(leanX) * farLean + abs(leanY) * farLean + abs(pushX) * 1.6f + abs(pushY) * 1.6f + 8f
            val tx0 = Math.floorDiv((cx - hx - m).toInt() - 1, TILE); val ty0 = Math.floorDiv((cy - hy - m).toInt() - 1, TILE)
            val tx1 = Math.floorDiv((cx + hx + m).toInt() + 1, TILE); val ty1 = Math.floorDiv((cy + hy + m).toInt() + 1, TILE)
            if (tx0 < b.gx0 || ty0 < b.gy0 || tx1 >= b.gx0 + b.cols || ty1 >= b.gy0 + b.rows) {
                b.gx0 = tx0 - 1; b.gy0 = ty0 - 1; b.cols = tx1 - tx0 + 3; b.rows = ty1 - ty0 + 3
                b.px = arrayOfNulls(b.cols * b.rows); b.stamp = LongArray(b.cols * b.rows) { -1L }; b.opaque = BooleanArray(b.cols * b.rows)
            }
            val pitch = cell * 1.6f
            // round the soft edge (borderless): the outline's way round, its grains' reach there (fade) and how many
            val borderless = fillSpread > 0f
            val far = if (borderless) 1.32f * reach else reach
            val pr = (p.paper shr 16) and 255; val pg = (p.paper shr 8) and 255; val pb = p.paper and 255
            if (speeds.size != lanes || speedReach != reach) { speeds = FloatArray(lanes) { (.5f + .9f * hash(it.toFloat(), 3f)) * reach * .3f }; speedReach = reach }
            keepTable()
            if (borderless && baseDens > 0f) rimTables(p.band?.seed ?: 0f, fillCore, fillSpread, time, cell)
            // the share of grains by the way out, tabled (every half px) for a first look at each grain: the corona's,
            // falling off outwards, and the room the soft edge leaves it, rising outwards (round the soft edge, the
            // most of either the outline allows anywhere; each grain's pixels are then tested exactly)
            val nt = ((far + cell * 8f) * 2f).toInt() + 2
            if (densT.size < nt) { densT = FloatArray(nt); fillT = FloatArray(nt) }
            if (borderless && (fillFor[0] != fillCore || fillFor[1] != fillSpread || fillFor[2] != nt.toFloat())) {
                fillFor[0] = fillCore; fillFor[1] = fillSpread; fillFor[2] = nt.toFloat()
                for (i in 0 until nt) {
                    val u = i * .5f + fillCore
                    var most = 0f
                    for (a in 0..10) for (b in 0..10) {
                        val u0 = fillSpread * .8f * a / 10f; val sw = fillSpread * (.55f + .9f * b / 10f)
                        val kE = max(keepX((fillCore - u0) / sw), 1e-3f)
                        most = max(most, (1f - keepX((u - u0) / sw) / kE).coerceIn(0f, 1f))
                    }
                    fillT[i] = most
                }
            }
            for (i in 0 until nt) {
                val dq = i * .5f
                val grow = 1f + gk * dq
                if (borderless) densT[i] = min(.72f, baseDens * 1.18f * bellX(dq / (1.25f * reach)) / (grow * grow))
                else {
                    densT[i] = min(.72f, baseDens * (.9f * exp(-dq / (reach * .1f)) + .28f * exp(-dq / (reach * .35f))) / (grow * grow))
                    fillT[i] = 1f
                }
            }
            val eStep = exp(gk * pitch); val eHalf = exp(gk * pitch * .5f)
            val laneArc = 6.2831853f / lanes
            if (baseDens > 0f) for (lane in 0 until lanes) {
                val lf = lane.toFloat()
                val ang = ((lane + .5f) / lanes - .5f) * 6.2831853f
                val ux = cos(ang); val uy = sin(ang)
                // the lane's sides (the shader finds a pixel's lane by its angle)
                val loX = cos(ang - laneArc * .5f); val loY = sin(ang - laneArc * .5f)
                val hiX = cos(ang + laneArc * .5f); val hiY = sin(ang + laneArc * .5f)
                val te = edgeAt(ux, uy)
                val sp = speeds[lane]
                val col = p.colours?.get(lane) ?: p.tint
                val cr = (col shr 16) and 255; val cg = (col shr 8) and 255; val cb = col and 255
                // as far out along the lane as a grain can still be within reach of the frame
                val dmLimit = (far + cell * 4f) / max(abs(ux), abs(uy)) + 2f
                val s0 = floor((-sp * time) / pitch).toInt() - 1
                val s1 = floor((ln(1f + gk * dmLimit) / gk - sp * time) / pitch).toInt()
                var eLo = exp(gk * (s0 * pitch + sp * time))
                for (slot in s0..s1) {
                    // the slot's ends and its middle (where its grain sits), out from the frame along the lane
                    val eHi = eLo * eStep
                    val dLo = (eLo - 1f) / gk; val dHi = (eHi - 1f) / gk
                    val dm = (eLo * eHalf - 1f) / gk
                    eLo = eHi
                    if (dm < -cell) continue
                    val sf = slot.toFloat()
                    val bx = cx + ux * (te + dm) + (hash(lf + 7f, sf + 7f) - .5f) * .9f
                    val by = cy + uy * (te + dm) + (hash(lf + 13f, sf + 13f) - .5f) * .9f
                    val dq0 = outside(bx, by)
                    if (dq0 >= far + cell * 3f) continue
                    val hg = hash(lf, sf)
                    val lo = max(0f, dq0 - cell * 3f); val hi = dq0 + cell * 3f
                    if (hg >= densT[(lo * 2f).toInt()] * fillT[min(nt - 1, ceil(hi * 2f).toInt())]) continue
                    // round the soft edge: the outline where the grain left the whole part (the shader's, the grain's
                    // middle's), and then a closer look: the most its pixels can have
                    var fade = reach; var uS = 0f; var sw = 1f; var kE = 1f; var cE = 1f
                    if (borderless) {
                        rimAt(bx, by)
                        // (the shader's softLay: its swells only so far round their middle for 方正; the reach its own)
                        val nO = .5f + p.swell * (rimV[0] - .5f); val nF = .5f + p.fine * (rimV[1] - .5f)
                        uS = fillSpread * (.4f * nO + .4f * nF); sw = fillSpread * (.55f + .9f * nO)
                        fade = reach * (.45f + .5f * (.5f + p.swell * (rimV[0] - .5f)) + .3f * rimV[2])
                        kE = keepX((fillCore - uS) / sw); cE = min(kE / .3f, 1f)
                        val gl = 1f + gk * lo
                        if (hg >= min(.72f, baseDens * 1.18f * bellX(lo / fade) / (gl * gl)) * cE *
                            (1f - keepX((hi + fillCore - uS) / sw) / max(kE, 1e-3f)).coerceIn(0f, 1f)) continue
                    }
                    val lifeT = time * (.35f + .4f * hash(lf + 4f, sf + 4f)) + hash(lf + 9f, sf + 9f)
                    val life = lifeT - floor(lifeT)
                    val a0 = (.6f + .35f * hash(lf + 2f, sf + 2f)) * smooth(0f, .12f, life) * (1f - smooth(.7f, 1f, life))
                    if (a0 < .5f / 255f) continue
                    val k = ((dm + tf) / (reach + tf)).coerceIn(0f, 1.6f)
                    val kp = k.pow(p.leanPow)
                    var shx = leanX * kp + pushX * k; var shy = leanY * kp + pushY * k
                    // (only [upKeep] of its part in towards the picture: the shader's keepOut, along the lane)
                    if (p.upKeep < 1f) { val dn = shx * ux + shy * uy; if (dn < 0f) { shx -= (1f - p.upKeep) * dn * ux; shy -= (1f - p.upKeep) * dn * uy } }
                    val gxp = bx + shx; val gyp = by + shy
                    // its size at its middle: the pixels to look at
                    val czc = max(1f, min(cell * (1f + gk * dq0), min((te + dm) * laneArc, pitch * (1f + gk * dm)) - 1f))
                    val x0: Int; val y0: Int; val x1: Int; val y1: Int
                    if (czc < 3.5f) {
                        val kk = floor(czc + .5f).toInt()
                        x0 = floor(gxp - kk * .5f + .5f).toInt(); y0 = floor(gyp - kk * .5f + .5f).toInt()
                        x1 = x0 + kk - 1; y1 = y0 + kk - 1
                    } else {
                        x0 = floor(gxp - czc * .5f).toInt(); y0 = floor(gyp - czc * .5f).toInt()
                        x1 = floor(gxp + czc * .5f).toInt(); y1 = floor(gyp + czc * .5f).toInt()
                    }
                    // each pixel as the shader works it out: the grain only where the shader's lookup gives it this
                    // grain (its lane and slot), then its own distance out, size, share and fade
                    for (yy in y0..y1) for (xx in x0..x1) {
                        val px = xx + .5f; val py = yy + .5f
                        if (outside(px, py) <= 0f && !(tilting && softIn(px, py) > 0f)) continue
                        val qx = px - shx; val qy = py - shy
                        val rx = qx - cx; val ry = qy - cy
                        if (loX * ry - loY * rx < 0f || hiX * ry - hiY * rx >= 0f) continue
                        val rho = max(sqrt(rx * rx + ry * ry), 1e-3f)
                        val d = rho - edgeAt(rx / rho, ry / rho)
                        if (d <= 0f || d < dLo || d >= dHi) continue
                        val dq = outside(qx, qy)
                        val grow = 1f + gk * dq
                        var dens: Float
                        if (borderless) {
                            dens = min(.72f, baseDens * 1.18f * bellX(dq / fade) / (grow * grow)) * cE
                            dens *= (1f - keepX((dq + fillCore - uS) / sw) / max(kE, 1e-3f)).coerceIn(0f, 1f)
                        } else dens = min(.72f, baseDens * (.9f * exp(-dq / (reach * .1f)) + .28f * exp(-dq / (reach * .35f))) / (grow * grow))
                        if (hg >= dens) continue
                        val cz = max(1f, min(cell * grow, min(rho * laneArc, pitch * (1f + gk * d)) - 1f))
                        val ex = px - gxp; val ey = py - gyp
                        val r2 = sqrt(ex * ex + ey * ey) / (.5f * cz)
                        if (cz < 3.5f) {
                            val kk = floor(cz + .5f)
                            val fx = xx - floor(gxp - kk * .5f + .5f); val fy = yy - floor(gyp - kk * .5f + .5f)
                            if (fx < 0f || fy < 0f || fx >= kk || fy >= kk) continue
                        } else if (r2 > 1f) continue
                        val soft = ((grow - 1f) * 1.4f).coerceIn(0f, 1f)
                        if (soft > 0f && hash(xx + .37f, yy + .37f) > 1f - soft * smooth(.24f, 1f, r2)) continue
                        var a = a0 * (if (borderless) 1f - smooth(fade * .85f, fade * 1.05f, dq) else 1f - smooth(reach * .5f, reach, dq)) / sqrt(grow)
                        if (bloom < 1f) {
                            val e = if (borderless) fade * 1.75f * spreadOf(bloom)
                                else reach * (.55f * bloom + (1.3f - .55f * bloom) * smooth(.85f, 1f, bloom))
                            a *= 1f - smooth(e * .6f - 1f, e, dq)
                        }
                        if (a < .5f / 255f) continue
                        val marked = p.mark && a > .3f
                        val c = if (marked) {
                            android.graphics.Color.argb(255, (pr + (cr - pr) * a).roundToInt(), (pg + (cg - pg) * a).roundToInt(), (pb + (cb - pb) * a).roundToInt())
                        } else android.graphics.Color.argb((a * 255f).roundToInt().coerceIn(0, 255), cr, cg, cb)
                        put(b, xx, yy, c, marked)
                    }
                }
            }
            p.band?.let { bd ->
                // (during a change each pixel is the new cover's or still the leaving one's, by chance, a [mix] share new)
                if (bd.old != null && bd.mix < 1f) {
                    band(bd, b, p, bd.pic, bd.w, bd.seed, bd.mix, true)
                    band(bd, b, p, bd.old, bd.oldW, bd.oldSeed, bd.mix, false)
                } else band(bd, b, p, bd.pic, bd.w, bd.seed, 1f, true)
            }
        }

        // the soft edge's lanes (the shader's softEdge): a lane's share of places (all, then fewer as its grains speed up,
        // down to 2 in 5, then slowly, as the corona's), its grains' lengths out from the whole part, and back
        private fun remap(th: Float) = if (th < .26f) th * th / .3848f else if (th < .74f) (th - .13f) / .74f else 1f - (1f - th) * (1f - th) / .3848f
        private fun rho(u: Float, u1: Float, lam: Float, reach: Float): Float {
            val ub = u1 + .91629f * lam
            return if (u < u1) 1f else if (u < ub) exp(-(u - u1) / lam) else .4f / (1f + (u - ub) / reach)
        }
        private fun mass(u: Float, u1: Float, lam: Float, reach: Float): Float {
            val ub = u1 + .91629f * lam
            return if (u < u1) u else if (u < ub) u1 + lam * (1f - exp(-(u - u1) / lam)) else u1 + .6f * lam + .4f * reach * ln(1f + (u - ub) / reach)
        }
        private fun at(m: Float, u1: Float, lam: Float, reach: Float): Float {
            val mb = u1 + .6f * lam
            return if (m < u1) m else if (m < mb) u1 - lam * ln(max(1f - (m - u1) / lam, 1e-6f)) else u1 + .91629f * lam + reach * (exp((m - mb) / (.4f * reach)) - 1f)
        }

        // the tilt's way along each side: per pixel out from the whole part (a column for the left and right sides, a row
        // for the top and bottom), how far out the grain seen there sits (the shader's solve, which on a side depends
        // on that alone) and how far it has drifted, across and out
        private val sideRoot = Array(4) { FloatArray(0) }
        private val sideSx = Array(4) { FloatArray(0) }
        private val sideSy = Array(4) { FloatArray(0) }
        private val sideFirst = IntArray(4); private val sideN = IntArray(4); private val sideFolds = BooleanArray(4)
        // the tilt's drift by the way out, tabled (see band's sagAt), and one look-up's
        private var sagX = FloatArray(0); private var sagY = FloatArray(0); private var sagP = FloatArray(0)
        private var slopeX = FloatArray(0); private var slopeY = FloatArray(0)
        private val sg = FloatArray(5)
        // the soft edge's way out at the last guess (wo) and the drift there as kept in (kd), the solve's
        private val wo = FloatArray(2); private val kd = FloatArray(2)
        // the picture's colours toned (grainTone), worked out as they are first needed (0: not yet)
        private var tonedOf: IntArray? = null; private var tonedC = 0f; private var tonedTint = 0; private var tonedPaper = 0
        private var toned = IntArray(0)

        // the picture with the paper's fibres on it, as a grain takes its colour from where it sits (its pixel's, times the
        // fibre there), worked out once a picture instead of at every grain's pixel; two of them, a change's leaving cover
        private val fpPic = arrayOfNulls<IntArray>(2); private val fpFib = arrayOfNulls<IntArray>(2)
        private val fpOut = arrayOfNulls<IntArray>(2)
        private fun fibred(pic: IntArray, w: Int, fib: IntArray, n: Int): IntArray {
            for (i in 0..1) if (fpPic[i] === pic && fpFib[i] === fib) return fpOut[i]!!
            fpPic[1] = fpPic[0]; fpFib[1] = fpFib[0]; fpOut[1] = fpOut[0]
            val out = IntArray(w * w)
            for (iy in 0 until w) for (ix in 0 until w) {
                val col = pic[iy * w + ix]
                val f = (fib[Math.floorMod(iy, n) * n + Math.floorMod(ix, n)] and 255) / 255f
                out[iy * w + ix] = android.graphics.Color.rgb((((col shr 16) and 255) * f).roundToInt(), (((col shr 8) and 255) * f).roundToInt(), ((col and 255) * f).roundToInt())
            }
            fpPic[0] = pic; fpFib[0] = fib; fpOut[0] = out
            return out
        }

        /** One cover's soft edge: lane by lane, grain by grain, each grain's pixels as the shader gives them it. */
        private fun band(bd: Band, b: Buf, p: Params, pic: IntArray, w: Int, seed: Float, mix: Float, isNew: Boolean) {
            val mark = p.mark
            val s = bd.size; val c = s * .5f; val cell = bd.cell; val sp = bd.spread; val rd = bd.rounding; val reach = bd.reach
            val inner = c - bd.core - rd
            val end = SOFT_TAIL * sp
            val ue = max(bd.emit, .1f * sp)
            val toning = bd.emit > .1f * sp
            val s7 = seed * 7f
            val rm = rd + .5f * sp
            val fl = bd.flow
            keepTable()
            // (the picture with its fibres, worked out once: where a grain's pixel is the picture's own, as on a cover no
            // larger than its picture)
            val fib0 = bd.fibre
            val fp = if (fib0 != null && s <= w && pic.size == w * w) fibred(pic, w, fib0, bd.fibreN) else null

            // the tilt and the jolt (the shader's): a grain u out of the whole part has drifted lean k^leanPow + push k, k
            // its way out over the way to the frame and the reach (the jolt at most a quarter of that way), only [upKeep]
            // of its part in towards the picture
            val lp = p.leanPow; val keepIn = 1f - p.upKeep; val sq = p.squareP
            val span = reach + max(bd.emit, 0f)
            val lX = p.leanX; val lY = p.leanY
            var jX = p.pushX; var jY = p.pushY
            val pl = hypot(jX, jY)
            if (pl > .25f * span) { jX *= .25f * span / pl; jY *= .25f * span / pl }
            val kEnd = min(end / span, 1.6f)
            val sagEnd = (abs(lX) + abs(lY)) * kEnd.pow(lp) + (abs(jX) + abs(jY)) * kEnd
            // (hardly drifted at all, it is drawn as if still: less than a twentieth of a pixel out at the very end)
            val sagging = (lX != 0f || lY != 0f || jX != 0f || jY != 0f) && sagEnd > .05f
            fun sagK(u: Float) = (u / span).coerceIn(0f, 1.6f)
            // (the drift, k^leanPow and how fast the drift grows, by the way out, tabled every 16th of a px: a power a pixel
            // costs too much; past 1.6 spans the drift stops growing, as the shader's)
            val nS = (min(4f * sp, 1.6f * span) * 16f).toInt() + 2
            if (sagging) {
                if (sagX.size < nS) { sagX = FloatArray(nS); sagY = FloatArray(nS); sagP = FloatArray(nS); slopeX = FloatArray(nS); slopeY = FloatArray(nS) }
                for (i in 0 until nS) {
                    val k = sagK(i / 16f); val kp = if (k > 0f) k.pow(lp) else 0f
                    sagX[i] = lX * kp + jX * k; sagY[i] = lY * kp + jY * k; sagP[i] = kp
                    if (k > 0f && k < 1.6f) { slopeX[i] = (lX * (lp * kp / k) + jX) / span; slopeY[i] = (lY * (lp * kp / k) + jY) / span }
                    else { slopeX[i] = 0f; slopeY[i] = 0f }
                }
            }
            // the drift [u] out into sg: across, down, k^leanPow, and how fast it grows across and down
            fun sagAt(u: Float) {
                val f = (u * 16f).coerceIn(0f, nS - 1.001f); val i = f.toInt(); val t = f - i
                sg[0] = sagX[i] + (sagX[i + 1] - sagX[i]) * t; sg[1] = sagY[i] + (sagY[i + 1] - sagY[i]) * t
                sg[2] = sagP[i] + (sagP[i + 1] - sagP[i]) * t
                sg[3] = slopeX[i] + (slopeX[i + 1] - slopeX[i]) * t; sg[4] = slopeY[i] + (slopeY[i + 1] - slopeY[i]) * t
            }
            // the way out at q (rel: q less the middle; r: how far past the inner square, across and down), into wo: the
            // shader's (cornerGrad round a corner, else straight out from the nearer side)
            fun wayOut(relX: Float, relY: Float, rx: Float, ry: Float) {
                val sgx = if (relX < 0f) -1f else 1f; val sgy = if (relY < 0f) -1f else 1f
                if (rx > 0f && ry > 0f) {
                    if (sq <= 2f) { val l = sqrt(rx * rx + ry * ry); wo[0] = rx / l * sgx; wo[1] = ry / l * sgy }
                    else {
                        val l = max(cornerLen(rx, ry, sq), 1e-6f)
                        wo[0] = (rx / l).pow(sq - 1f) * sgx; wo[1] = (ry / l).pow(sq - 1f) * sgy
                    }
                } else if (rx > ry) { wo[0] = sgx; wo[1] = 0f } else { wo[0] = 0f; wo[1] = sgy }
            }
            // (dx, dy) with only [upKeep] of its part in along the way out wo (made a unit): the shader's keepOut, into kd
            fun keepOut(dx: Float, dy: Float) {
                var nx = wo[0]; var ny = wo[1]
                val l = sqrt(nx * nx + ny * ny); if (l > 0f) { nx /= l; ny /= l }
                val dn = dx * nx + dy * ny
                if (dn < 0f && keepIn > 0f) { kd[0] = dx - keepIn * dn * nx; kd[1] = dy - keepIn * dn * ny } else { kd[0] = dx; kd[1] = dy }
            }
            // where the grain seen at (px, py) sits out of the whole part: the shader's steps of Newton's method, from where
            // it would sit undrifted, or from a nearer guess [from] (then done as soon as it hardly moves: the same root);
            // the drift there (as kept in) left in kd
            fun solve(px: Float, py: Float, steps: Int, from: Float = -1f): Float {
                var uu = run {
                    val rx = abs(px - c) - inner; val ry = abs(py - c) - inner
                    wayOut(px - c, py - c, rx, ry)
                    max((if (rx > 0f && ry > 0f) cornerLen(rx, ry, sq) else max(rx, ry)) - rd, 0f)
                }
                if (uu <= 0f) { kd[0] = 0f; kd[1] = 0f; return 0f }
                if (from > 0f) uu = from
                for (i in 0 until steps) {
                    val was = uu
                    sagAt(uu)
                    keepOut(sg[0], sg[1])
                    val qx = px - kd[0]; val qy = py - kd[1]
                    keepOut(sg[3], sg[4])
                    val slX = kd[0]; val slY = kd[1]
                    val rlx = qx - c; val rly = qy - c
                    val rx = abs(rlx) - inner; val ry = abs(rly) - inner
                    wayOut(rlx, rly, rx, ry)
                    val su = max(cornerLen(max(rx, 0f), max(ry, 0f), sq) + min(max(rx, ry), 0f) - rd, 0f)
                    uu = (uu - (su - uu) / min(-(wo[0] * slX + wo[1] * slY) - 1f, -.2f)).coerceIn(1e-3f, 4f * sp)
                    if (from > 0f && abs(uu - was) < 1e-3f) break
                }
                sagAt(uu)
                keepOut(sg[0], sg[1])
                return uu
            }

            // a pixel of grain (lane [lane], number [k]) if it is there, [qx], [qy] where the grain seen there sits (the
            // pixel itself, unless the tilt has carried it): in [lane] (side 0..3: left, right, top, bottom; 4..7 the
            // corners), [uk, uk + cell) out; the lane's soft edge starts thinning [u0] out, over [sw], none past [endL]
            val toneC = p.toneC
            fun pixel(xx: Int, yy: Int, qx: Float, qy: Float, side: Int, j: Float, k: Float, uk: Float, jx: Float, jy: Float, u0: Float, sw: Float, endL: Float) {
                val relX = qx - c; val relY = qy - c
                val rx = abs(relX) - inner; val ry = abs(relY) - inner
                val u: Float
                if (rx > 0f && ry > 0f) {
                    if (side < 4) return
                    val cs = (if (relX > 0f) 1 else 0) + (if (relY > 0f) 2 else 0)
                    if (side != 4 + cs) return
                    u = cornerLen(rx, ry, sq) - rd
                    // (its way out first: the angle only for the few that are as far out as the grain)
                    if (u <= 0f || u >= endL || u < uk || u >= uk + cell) return
                    if (floor(atan2(ry, rx) * rm / cell) != j) return
                } else if (rx > ry) {
                    if (side != (if (relX > 0f) 1 else 0)) return
                    u = rx - rd
                    if (floor(qy / cell) != j) return
                } else {
                    if (side != (if (relY > 0f) 3 else 2)) return
                    u = ry - rd
                    if (floor(qx / cell) != j) return
                }
                if (u <= 0f || u >= endL || u < uk || u >= uk + cell) return
                if (mix < 1f && (hash(xx + .5f, yy + 61.7f) < mix) != isNew) return
                // its colour (and the paper's fibres) from where it sits, on the picture; past the box a little either side
                // of where it left, each grain its own way, further apart further out (the shader's)
                val ox = max(abs(qx - c) - c, 0f); val oy = max(abs(qy - c) - c, 0f)
                val js = 2f * min(.6f * (ox + oy), 10f)
                val sx = (qx + jx * js).coerceIn(.5f, s - .5f); val sy = (qy + jy * js).coerceIn(.5f, s - .5f)
                val ix = sx.toInt().coerceIn(0, w - 1); val iy = sy.toInt().coerceIn(0, w - 1)
                val i = iy * w + ix
                var col = pic[i]
                val fib = bd.fibre
                val src = if (fp != null) fp else if (fib == null) pic else null
                if (fp != null) col = fp[i]
                else if (fib != null) {
                    val n = bd.fibreN
                    val f = (fib[Math.floorMod(sy.toInt(), n) * n + Math.floorMod(sx.toInt(), n)] and 255) / 255f
                    col = android.graphics.Color.rgb((((col shr 16) and 255) * f).roundToInt(), (((col shr 8) and 255) * f).roundToInt(), ((col and 255) * f).roundToInt())
                }
                // (turned gradually as fewer are left: the shader's softToned, mixed in as its inked)
                if (toning) {
                    val t = 1f - smooth(.05f, 1f, keepX((u - u0) / sw))
                    if (t > 0f) {
                        val tc = if (src != null) {
                            if (tonedOf !== src || tonedC != toneC || tonedTint != bd.tint || tonedPaper != bd.paper) {
                                if (toned.size < src.size) toned = IntArray(src.size) else java.util.Arrays.fill(toned, 0)
                                tonedOf = src; tonedC = toneC; tonedTint = bd.tint; tonedPaper = bd.paper
                            }
                            toned[i].takeIf { it != 0 } ?: grainTone(col, bd.tint, bd.paper, toneC).also { toned[i] = it }
                        } else grainTone(col, bd.tint, bd.paper, toneC)
                        if (t >= 1f) col = tc
                        else {
                            fun ch(v: Int, sh: Int) = (v shr sh) and 255
                            fun mx(sh: Int) = (ch(col, sh) + (ch(tc, sh) - ch(col, sh)) * t).roundToInt()
                            col = android.graphics.Color.rgb(mx(16), mx(8), mx(0))
                        }
                    }
                }
                put(b, xx, yy, col or (0xff shl 24), mark)
            }

            // drifting: each side's way out, tabled (see sideRoot); the pixel along it [o] out from the whole part
            fun along(side: Int, o: Int): Int = if (side == 0 || side == 2) sideFirst[side] - o else sideFirst[side] + o
            if (sagging) {
                val base = c - inner - rd
                val reachOut = end + sagEnd + 3f
                for (side in 0..3) {
                    val n = ceil(reachOut).toInt() + 3
                    if (sideRoot[side].size < n) { sideRoot[side] = FloatArray(n); sideSx[side] = FloatArray(n); sideSy[side] = FloatArray(n) }
                    // (the first pixel out of the whole part: its middle past the whole part's edge)
                    sideFirst[side] = if (side == 0 || side == 2) ceil(base - .5f).toInt() - 1 else floor(s - base - .5f).toInt() + 1
                    sideN[side] = n
                    var folds = false
                    for (o in 0 until n) {
                        val a = along(side, o) + .5f
                        val u = if (side < 2) solve(a, c, 4) else solve(c, a, 4)
                        sideRoot[side][o] = u; sideSx[side][o] = kd[0]; sideSy[side][o] = kd[1]
                        if (o > 0 && u < sideRoot[side][o - 1]) folds = true
                    }
                    sideFolds[side] = folds
                }
            }

            fun lane(side: Int, j: Int) {
                val lf = (if (side < 4) side * 1000f else 4000f + (side - 4) * 1000f) + j
                // (a corner lane's sector: from ta round to tb)
                var ca = 0f; var sa = 0f; var cb = 0f; var sb = 0f
                if (side >= 4) {
                    val ta = j * cell / rm; val tb = min((j + 1) * cell / rm, 1.5707964f)
                    ca = cos(ta); sa = sin(ta); cb = cos(tb); sb = sin(tb)
                }
                // the lane's soft edge: the outline where it leaves the whole part (its middle), as the shader's softLay
                val ox: Float; val oy: Float
                if (side < 4) {
                    val t = (j + .5f) * cell
                    when (side) {
                        0 -> { ox = c - inner - rd; oy = t }
                        1 -> { ox = c + inner + rd; oy = t }
                        2 -> { ox = t; oy = c - inner - rd }
                        else -> { ox = t; oy = c + inner + rd }
                    }
                } else {
                    val ph = min((j + .5f) * cell / rm, 1.5707964f)
                    val sx = if ((side - 4) and 1 == 1) 1f else -1f; val sy = if ((side - 4) and 2 == 2) 1f else -1f
                    ox = c + sx * (inner + rd * cos(ph)); oy = c + sy * (inner + rd * sin(ph))
                }
                // (from the shader's table: kept to 2^-24)
                val nO = .5f + p.swell * (rim24(rimOf(ox, oy, s, seed)) - .5f)
                val nF = .5f + p.fine * (rim24(rimFine(ox, oy, s, seed)) - .5f)
                val uS = sp * (.4f * nO + .4f * nF); val sw = sp * (.55f + .9f * nO)
                val endL = uS + 1.5f * sw
                val u1 = uS + .6f * sw
                val lam = .25f * sw * (.8f + .4f * hash(lf + 2.7f, s7 + 2.7f))
                // (by the whole picture slow: the pace there is the lane's own share at the corona's grains' root, at
                // most half of it)
                val rate = bd.pace * min(exp(-max(ue - u1, 0f) / lam), .55f) * (.7f + .6f * hash(lf + 1.3f, s7 + 1.3f))
                val gone = rate * bd.time - hash(lf + 4.1f, s7 + 4.1f)
                val k0 = floor(-gone).toInt(); val k1 = floor(mass(endL, u1, lam, reach) / cell - gone).toInt()
                var u0 = at((k0 + gone) * cell, u1, lam, reach)
                // (drifting, along a side: the first pixel out whose grain sits as far out as this one; the grains lie
                // further and further out along the lane, so it only ever moves on: the same one a search would find)
                var oFirst = 0
                for (ki in k0..k1) {
                    val k = ki.toFloat()
                    val uN = at((k + 1f + gone) * cell, u1, lam, reach)
                    val room = uN - u0 - cell
                    val uk = if (room > 0f) u0 + room * hash(lf + seed + 41.3f, k + seed + 41.3f) else u0
                    u0 = uN
                    if (uk + cell <= 0f || uk >= endL) continue
                    // its threshold (as the shader's), the noise in it only when the hash alone does not decide
                    val limit = keepX((uk - uS) / sw) / rho(uk, u1, lam, reach)
                    if (limit < 1f) {
                        val hh = .74f * hash(lf + s7, k + s7)
                        if (remap(hh) >= limit) continue
                        if (remap(hh + .26f) >= limit && remap(hh + .26f * vnoise(lf / 3.1f + seed + fl * .23f, k / 3.1f + seed - fl * .17f)) >= limit) continue
                    }
                    // (where its colour comes from: its own way either side of where it left)
                    val gjx = hash(lf + seed + 51.7f, k + seed + 51.7f) - .5f; val gjy = hash(lf + seed + 77.3f, k + seed + 77.3f) - .5f
                    val jf = j.toFloat()
                    if (side < 4 && sagging) {
                        // the pixels out along the side where the grain seen sits as far out as this one, then across them
                        // the ones in its lane, carried as far
                        val roots = sideRoot[side]; val nn = sideN[side]
                        var o = 0
                        if (!sideFolds[side]) {
                            while (oFirst < nn && roots[oFirst] < uk - 1e-3f) oFirst++
                            o = oFirst
                        }
                        while (o < nn) {
                            val u = roots[o]
                            if (u >= uk + cell + 1e-3f) { if (sideFolds[side]) { o++; continue } else break }
                            if (u < uk - 1e-3f) { o++; continue }
                            val a = along(side, o)
                            val dx = sideSx[side][o]; val dy = sideSy[side][o]
                            val drift = if (side < 2) dy else dx
                            val t0 = ceil(jf * cell + drift - .5f - .01f).toInt(); val t1 = ceil((jf + 1f) * cell + drift - .5f + .01f).toInt() - 1
                            for (t in t0..t1) {
                                if (side < 2) pixel(a, t, a + .5f - dx, t + .5f - dy, side, jf, k, uk, gjx, gjy, uS, sw, endL)
                                else pixel(t, a, t + .5f - dx, a + .5f - dy, side, jf, k, uk, gjx, gjy, uS, sw, endL)
                            }
                            o++
                        }
                        continue
                    }
                    when (side) {
                        0, 1, 2, 3 -> {
                            // across: the lane's pixels; out: from uk, a grain long
                            val a0 = ceil(j * cell - .5f).toInt(); val a1 = ceil((j + 1) * cell - .5f).toInt() - 1
                            val base = c - inner - rd
                            // (the pixels whose middles are a grain long from uk out, and one more each way for float
                            // rounding: each is tested as the shader does)
                            val o0: Int; val o1: Int
                            if (side == 0 || side == 2) { o0 = floor(base - uk - cell - .5f + .02f).toInt(); o1 = floor(base - uk - .5f + .02f).toInt() }
                            else { o0 = ceil(s - base + uk - .5f - .02f).toInt(); o1 = ceil(s - base + uk + cell - .5f - .02f).toInt() }
                            for (o in o0..o1) {
                                // (pixel()'s own test of its way out, first, as it works it out: the one more each way
                                // mostly misses)
                                val uo = abs(o + .5f - c) - inner - rd
                                if (uo < uk || uo >= uk + cell) continue
                                for (a in a0..a1) {
                                    if (side < 2) pixel(o, a, o + .5f, a + .5f, side, jf, k, uk, gjx, gjy, uS, sw, endL) else pixel(a, o, a + .5f, o + .5f, side, jf, k, uk, gjx, gjy, uS, sw, endL)
                                }
                            }
                        }
                        else -> {
                            val sx = if ((side - 4) and 1 == 1) 1f else -1f; val sy = if ((side - 4) and 2 == 2) 1f else -1f
                            val ri = rd + max(uk, 0f); val ro = rd + min(uk + cell, endL)
                            // (a point [R] out in the corners' norm at angle t lies R cos t / |(cos t, sin t)| across, and
                            // as far down by sin t: across falls and down grows with t)
                            val la = cornerLen(ca, sa, sq); val lb = cornerLen(cb, sb, sq)
                            val rx0 = ri * cb / lb; val rx1 = ro * ca / la; val ry0 = ri * sa / la; val ry1 = ro * sb / lb
                            val xa = c + sx * (inner + rx0); val xb = c + sx * (inner + rx1)
                            val ya = c + sy * (inner + ry0); val yb = c + sy * (inner + ry1)
                            if (!sagging) {
                                // (the pixels whose middles may be in it)
                                for (yy in ceil(min(ya, yb) - .52f).toInt()..floor(max(ya, yb) - .48f).toInt())
                                    for (xx in ceil(min(xa, xb) - .52f).toInt()..floor(max(xa, xb) - .48f).toInt()) pixel(xx, yy, xx + .5f, yy + .5f, side, jf, k, uk, gjx, gjy, uS, sw, endL)
                            } else {
                                // carried by the drift at its inner and outer ends: the pixels that may be in it, a first look
                                // (where it sits by its middle's drift, off by at most how much the drift changes along the
                                // grain), then the shader's own solve
                                sagAt(uk); val dxA0 = sg[0]; val dyA0 = sg[1]; val pA = sg[2]
                                sagAt(uk + cell); val dxB0 = sg[0]; val dyB0 = sg[1]; val pB = sg[2]
                                sagAt(uk + .5f * cell); val dxM0 = sg[0]; val dyM0 = sg[1]
                                val tol0 = (abs(lX) + abs(lY)) * (pB - pA) + (abs(jX) + abs(jY)) * (sagK(uk + cell) - sagK(uk)) + .03f
                                // (as kept in, the way out across the lane's angles: its drift at either end at five of them,
                                // the middle one's to look first, as far off it as the way out turns across the lane)
                                var dxLo = Float.MAX_VALUE; var dxHi = -Float.MAX_VALUE; var dyLo = Float.MAX_VALUE; var dyHi = -Float.MAX_VALUE
                                var dxM = dxM0; var dyM = dyM0; var turn = 0f
                                var nMx = 0f; var nMy = 0f
                                if (keepIn > 0f) {
                                    val ta = j * cell / rm; val tb = min((j + 1) * cell / rm, 1.5707964f)
                                    var n0x = 0f; var n0y = 0f
                                    for (a in 0..4) {
                                        val th = ta + (tb - ta) * a / 4f
                                        wayOut(sx, sy, cos(th), sin(th))
                                        if (a == 0) { n0x = wo[0]; n0y = wo[1] }
                                        if (a == 2) { nMx = wo[0]; nMy = wo[1] }
                                        if (a == 4) turn = hypot(wo[0] - n0x, wo[1] - n0y)
                                        for (e in 0..1) {
                                            keepOut(if (e == 0) dxA0 else dxB0, if (e == 0) dyA0 else dyB0)
                                            dxLo = min(dxLo, kd[0]); dxHi = max(dxHi, kd[0]); dyLo = min(dyLo, kd[1]); dyHi = max(dyHi, kd[1])
                                        }
                                    }
                                    wo[0] = nMx; wo[1] = nMy
                                    keepOut(dxM0, dyM0); dxM = kd[0]; dyM = kd[1]
                                } else { dxLo = min(dxA0, dxB0); dxHi = max(dxA0, dxB0); dyLo = min(dyA0, dyB0); dyHi = max(dyA0, dyB0) }
                                val tol = tol0 + 2f * keepIn * hypot(dxB0, dyB0) * turn + keepIn * hypot(dxB0, dyB0) * turn * turn
                                for (yy in ceil(min(ya, yb) + dyLo - .52f - tol).toInt()..floor(max(ya, yb) + dyHi - .48f + tol).toInt())
                                    for (xx in ceil(min(xa, xb) + dxLo - .52f - tol).toInt()..floor(max(xa, xb) + dxHi - .48f + tol).toInt()) {
                                        val px = xx + .5f; val py = yy + .5f
                                        val ax = abs(px - dxM - c) - inner; val ay = abs(py - dyM - c) - inner
                                        if (ax < -tol || ay < -tol) continue
                                        val mx = max(ax, 0f); val my = max(ay, 0f)
                                        val ua = cornerLen(mx, my, sq) - rd
                                        if (ua < uk - tol || ua >= uk + cell + tol) continue
                                        if (ca * ay - sa * ax < -tol || cb * ay - sb * ax > tol) continue
                                        val u = solve(px, py, 6, max(ua, 1e-3f))
                                        if (u <= 0f) continue
                                        pixel(xx, yy, px - kd[0], py - kd[1], side, jf, k, uk, gjx, gjy, uS, sw, endL)
                                    }
                            }
                        }
                    }
                }
            }
            if (inner > 0f) {
                val j0 = floor((c - inner) / cell).toInt(); val j1 = floor((c + inner) / cell).toInt()
                for (side in 0..3) for (j in j0..j1) lane(side, j)
            }
            val corner = ceil(1.5707964f * rm / cell).toInt()
            for (side in 4..7) for (j in 0 until corner) lane(side, j)
        }

        private fun put(b: Buf, x: Int, y: Int, c: Int, marked: Boolean) {
            // (TILE is 64: a shift is the floor division, negative too)
            val tx = x shr 6; val ty = y shr 6
            val gx = tx - b.gx0; val gy = ty - b.gy0
            if (gx < 0 || gy < 0 || gx >= b.cols || gy >= b.rows) return
            val i = gy * b.cols + gx
            val px = b.px[i] ?: IntArray(TILE * TILE).also { b.px[i] = it }
            if (b.stamp[i] != b.no) { java.util.Arrays.fill(px, 0); b.stamp[i] = b.no; b.opaque[i] = false }
            px[((y and 63) shl 6) + (x and 63)] = c
            if (marked) b.opaque[i] = true
        }
    }

    companion object {
        private const val TILE = 64
        /**
         * 封面粒子's soft edge reaches at most this many spreads out of the whole part (the shader's softLay: where the
         * outline lies furthest out it starts thinning at most .8 spreads out, over one and a half of its 1.45
         * spreads).
         */
        const val SOFT_TAIL = 3f
        private const val MAX_TILES = 512
        /** One worker for the corona (only one is ever on screen). */
        private val EXECUTOR = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "legacy-corona").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }

        /** From the middle of the frame ([hx], [hy] its half sides, [rr] its corners' radius) out to it, along ([ux], [uy]). */
        private fun edgeAt(ux: Float, uy: Float, hx: Float, hy: Float, rr: Float): Float {
            val ax = abs(ux); val ay = abs(uy)
            var te = min(hx / max(ax, 1e-4f), hy / max(ay, 1e-4f))
            val ccx = hx - rr; val ccy = hy - rr
            if (rr > 0f && ax * te > ccx && ay * te > ccy) {
                val b = ax * ccx + ay * ccy
                te = b + sqrt(max(b * b - (ccx * ccx + ccy * ccy) + rr * rr, 0f))
            }
            return te
        }

        /** Where lane [lane] of [lanes] leaves the frame ([l], [t], [r], [b], corners [round]), for its colour. */
        fun laneEdge(l: Float, t: Float, r: Float, b: Float, round: Float, lane: Int, lanes: Int, out: FloatArray) {
            val hx = (r - l) * .5f; val hy = (b - t) * .5f
            val ang = ((lane + .5f) / lanes - .5f) * 6.2831853f
            val ux = cos(ang); val uy = sin(ang)
            val te = edgeAt(ux, uy, hx, hy, min(round, min(hx, hy)))
            out[0] = (l + r) * .5f + ux * te; out[1] = (t + b) * .5f + uy * te
        }

        /** The shaders' hash, on the CPU. */
        fun hash(x: Float, y: Float): Float {
            fun fr(v: Float) = v - floor(v)
            var p0 = fr(x * .1031f); var p1 = fr(y * .1031f); var p2 = fr(x * .1031f)
            val d = p0 * (p1 + 33.33f) + p1 * (p2 + 33.33f) + p2 * (p0 + 33.33f)
            p0 += d; p1 += d; p2 += d
            return fr((p0 + p1) * p2)
        }
        /** The shaders' value noise, on the CPU. */
        private fun vnoise(x: Float, y: Float): Float {
            val ix = floor(x); val iy = floor(y)
            var fx = x - ix; var fy = y - iy
            fx = fx * fx * (3f - 2f * fx); fy = fy * fy * (3f - 2f * fy)
            val a = hash(ix, iy); val b = hash(ix + 1f, iy); val c = hash(ix, iy + 1f); val d = hash(ix + 1f, iy + 1f)
            val lo = a + (b - a) * fx; val hi = c + (d - c) * fx
            return lo + (hi - lo) * fy
        }
        private fun smooth(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
        /**
         * The borderless soft edge's share of grains left [x] of its spreads out from where it starts thinning (the
         * shader's softKeep): hardly any go at first, then more and more quickly, the last few gradually; none past 1.5.
         */
        fun softKeep(x: Float): Float {
            if (x >= 1.5f) return 0f
            return exp(-(max(x, 0f) / .78f).pow(2.4f)) * (1f - smooth(1.2f, 1.5f, x))
        }
        /** The shaders' outline round the borderless soft edge (rim): at ([x], [y]) on a [size] px cover, read at [ox], [oy]. */
        fun rim(x: Float, y: Float, size: Float, ox: Float, oy: Float): Float {
            val ax = x / (.24f * size) + ox; val ay = y / (.24f * size) + oy
            val n = .55f * vnoise(ax, ay) + .3f * vnoise(ax * 2.7f + 5.3f, ay * 2.7f + 5.3f) + .15f * vnoise(ax * 7.3f + 11.1f, ay * 7.3f + 11.1f)
            return (.5f + (n - .5f) * 2.6f).coerceIn(0f, 1f)
        }
        /** A cover's own outline (the shader's rimOf: x) and its finer swells (y) at ([x], [y]). */
        fun rimOf(x: Float, y: Float, size: Float, seed: Float): Float = rim(x, y, size, seed * 1.7f, seed * 2.3f)
        fun rimFine(x: Float, y: Float, size: Float, seed: Float): Float =
            (.5f + (vnoise(x / (.09f * size) + seed * 3.1f, y / (.09f * size) + (7f - seed)) - .5f) * 1.5f).coerceIn(0f, 1f)
        /**
         * The shaders' cornerLen: how far out from a corner ([x], [y], both >= 0) is, in the norm [p] (2: a circle; more:
         * nearer a square, 方正's 6 worked out without a power).
         */
        fun cornerLen(x: Float, y: Float, p: Float): Float {
            if (p <= 2f) return sqrt(x * x + y * y)
            val m = max(x, y); val n = min(x, y)
            if (n <= 0f) return max(m, 0f)
            val t = n / m
            return m * (if (p == 6f) { val t2 = t * t; Math.cbrt(Math.sqrt(1.0 + t2 * t2 * t2)).toFloat() } else (1f + t.pow(p)).pow(1f / p))
        }
        /** [v] as the shader's tables keep it (24 bits). */
        fun rim24(v: Float): Float = (v.toDouble() * 16777216.0).roundToLong().coerceIn(0L, 16777215L) / 16777216f
        /** The shader's spreadOf: how far out the corona round the soft edge is cut as it spreads out or draws in ([b] bloom). */
        fun spreadOf(b: Float): Float {
            val bc = b.coerceIn(0f, 1f); val b4 = bc * bc * bc * bc
            return .4224f * sqrt(bc) - .0847f * bc + .2294f * bc * bc + .2096f * b4 * b4 * b4 + .2233f * smooth(.97f, 1f, bc)
        }
        /** The shaders' grainTone: the cover's colour a little toward the ink, kept [apart] from the paper (luminance). */
        fun grainTone(c: Int, tint: Int, paper: Int, apart: Float = .3f): Int {
            fun ch(v: Int, s: Int) = ((v shr s) and 255) / 255f
            var r = ch(c, 16); var g = ch(c, 8); var b = ch(c, 0)
            r += (ch(tint, 16) - r) * .18f; g += (ch(tint, 8) - g) * .18f; b += (ch(tint, 0) - b) * .18f
            val lp = .299f * ch(paper, 16) + .587f * ch(paper, 8) + .114f * ch(paper, 0)
            val lc = .299f * r + .587f * g + .114f * b
            if (abs(lc - lp) < apart) {
                if (lp > .5f) { val f = max(lp - apart, 0f) / max(lc, 1e-3f); r *= f; g *= f; b *= f }
                else { val to = min(lp + apart, 1f); val f = ((to - lc) / max(1f - lc, 1e-3f)).coerceIn(0f, 1f); r += (1f - r) * f; g += (1f - g) * f; b += (1f - b) * f }
            }
            return android.graphics.Color.argb(255, (r * 255f).roundToInt().coerceIn(0, 255), (g * 255f).roundToInt().coerceIn(0, 255), (b * 255f).roundToInt().coerceIn(0, 255))
        }
    }
}

/** The paper as the panel shows it (the toner pass's white: a touch darker, a hint cooler), as the shaders take it. */
fun panelPaper(bg: Color): Int = Color(bg.red * .93f + .012f, bg.green * .93f + .012f, bg.blue * .93f + .02f).toArgb()

// ---------- buffering: ink sweeping along the progress bar ----------

private const val SWEEP = """
uniform float y0;         // the bar's line, px
uniform float x;          // the band's middle, px
uniform float wid;        // how long it is along the bar, px
uniform float thick;      // half its height at the middle, px
uniform float level;      // fades in and out
uniform float cell;       // the dither's grain (the lyrics' blur), px
layout(color) uniform half4 ink;
half4 main(float2 p) {
    float dx = (p.x - x) / wid;
    float along = exp(-dx * dx);
    // a drop of ink running along the line, glowing out round it: fullest in its middle, tapering to the line itself
    // at its ends, its halo thinning out into loose grains
    float hh = thick * (0.25 + 0.75 * along);
    float dy = (p.y - y0) / hh;
    float cov = along * exp(-2.2 * dy * dy) * level;
    // like the lyrics' blur: solid in the core, two-tone grains towards its edges (no smooth gray)
    float2 q = floor(p / cell);
    float t = fract(52.9829189 * fract(dot(q, float2(0.06711056, 0.00583715))));
    float k = cov > 0.9 ? 1.0 : (cov > t ? 1.0 : 0.0);
    return ink * half(k);
}
"""

/**
 * Buffering (playing, but the stream has to catch up): a band of ink sweeps along the whole progress bar from left to
 * right, again and again, instead of the screen looking paused. Read [at] or [drawInkSweep] in draw code only (the
 * band moves every frame; only the bar redraws). [x]: the band's middle as a share of the bar (it starts and ends
 * past either end); [level]: fades in and out.
 */
class BufferSweep internal constructor() {
    var x by androidx.compose.runtime.mutableFloatStateOf(-1f)
        internal set
    var level by androidx.compose.runtime.mutableFloatStateOf(0f)
        internal set
    /** How strongly the band covers the point a share [f] along the bar, 0..1 (cells: C's blocks, D's segments). */
    fun at(f: Float): Float { if (level <= 0f) return 0f; val d = (f - x) / SWEEP_W; return level * exp(-d * d) }
    private val made by lazy { runCatching { android.graphics.RuntimeShader(SWEEP) }.getOrNull() }
    internal val shader: android.graphics.RuntimeShader? get() = if (runtimeShaders) made else null
    internal val brush: ShaderBrush? by lazy { shader?.let { ShaderBrush(it) } }
    internal var gl: GlPicture? = null
}

private const val SWEEP_W = .15f      // the band's length along the bar, as a share of it (about two of these show)
private const val SWEEP_MS = 1150f    // one pass

/** The sweep for a bar: running while [on] (and while it fades out after). */
@Composable
fun rememberBufferSweep(on: Boolean): BufferSweep {
    val ink = LocalInk.current
    val s = remember { BufferSweep() }
    s.gl = if (glEffects) rememberGlPicture() else null
    val run = on && !ink.instant
    LaunchedEffect(run) {
        if (!run && s.level <= 0f) return@LaunchedEffect
        var last = 0L
        var phase = 0f
        while (true) {
            val more = withFrameNanos { now ->
                val dt = if (last == 0L) 0f else min(.1f, (now - last) / 1e9f); last = now
                s.level = (s.level + (if (run) dt / .15f else -dt / .3f)).coerceIn(0f, 1f)
                phase = (phase + dt * 1000f / SWEEP_MS) % 1f
                // eased: it gathers speed from the left end and slows into the right one, like a stroke of the brush
                val e = phase * phase * (3f - 2f * phase)
                // (from just past the left end: it shows from the first moment of buffering)
                s.x = -SWEEP_W * 1.2f + (1f + SWEEP_W * 2.4f) * e
                run || s.level > 0f
            }
            if (!more) { s.x = -1f; break }
        }
    }
    return s
}

/** A's look: a drop of ink running along the bar's line at [y] (its edges grained like the lyrics' blur). */
fun DrawScope.drawInkSweep(s: BufferSweep, y: Float, color: Color, thick: Float = 6.5f * density) {
    val lv = s.level
    if (lv <= .01f) return
    val wid = size.width * SWEEP_W
    val cx = s.x * size.width
    val sh = s.shader; val brush = s.brush
    // only along the bar itself: it comes in at the left end and goes out at the right one
    clipRect(0f, y - thick - 2f, size.width, y + thick + 2f) {
        fun setUp(i: ShaderInputs) {
            i.setFloatUniform("y0", y); i.setFloatUniform("x", cx); i.setFloatUniform("wid", wid)
            i.setFloatUniform("thick", thick); i.setFloatUniform("level", lv)
            i.setFloatUniform("cell", max(1f, kotlin.math.round(density * .75f)))
            i.setColorUniform("ink", color.toArgb())
        }
        val gl = s.gl
        if (gl != null) {
            val l = max(0f, cx - wid * 2.2f)
            gl.draw(SWEEP, wholeBox(l, y - thick - 2f, min(size.width, l + wid * 4.4f), y + thick + 2f), fill = ::setUp)
            with(gl) { show() }
        } else if (sh != null && brush != null) {
            setUp(AgslInputs(sh))
            drawRect(brush, Offset(max(0f, cx - wid * 2.2f), y - thick - 2f), androidx.compose.ui.geometry.Size(wid * 4.4f, thick * 2f + 4f))
        } else {
            // before Android 13: a soft band of ink on the line
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, color.copy(alpha = lv), Color.Transparent), cx - wid * 1.6f, cx + wid * 1.6f),
                Offset(cx - wid * 1.6f, y - thick * .5f), androidx.compose.ui.geometry.Size(wid * 3.2f, thick))
        }
    }
}

/** An LCD cell's darkening for a sweep's cover [a] (0..1): whole steps, as a panel switches its cells. */
fun lcdStep(a: Float): Float = when { a > .66f -> 1f; a > .36f -> .6f; a > .14f -> .3f; else -> 0f }

/**
 * 封面粒子 · 无边框: the picture's edge breaks up into ink dots instead of ending at a frame. Within [band] of the edge
 * whole grains of the picture give way to the paper, few at first and nearly all at the very edge (the corners round
 * off), so the picture thins out into the page grain by grain and the corona's grains carry on from there. Each grain
 * is either the picture's own pixel or plain paper, never a mix of the two: no gray or muddy rim, and the picture
 * keeps its colours (and its marker) wherever it shows. A mask made once per size, drawn in the paper colour over the
 * picture: no shader, so it looks the same on every Android version.
 */
fun Modifier.inkEdge(on: Boolean, band: androidx.compose.ui.unit.Dp = 14.dp): Modifier = if (!on) this else composed {
    val ink = LocalInk.current
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    val paper = ink.palette.bg
    val filter = remember(paper) { androidx.compose.ui.graphics.ColorFilter.tint(paper.copy(alpha = 1f), BlendMode.SrcIn) }
    drawWithContent {
        drawContent()
        val w = size.width.toInt(); val h = size.height.toInt()
        if (w < 8 || h < 8) return@drawWithContent
        val cell = max(1, kotlin.math.round(dens * .75f).toInt())
        drawImage(edgeMask(w, h, (band.value * dens).toInt().coerceAtMost(minOf(w, h) / 3), cell), colorFilter = filter)
    }
}

/**
 * The top and bottom of a scrolling band thin out in ink dots, the paper showing through more and more towards the
 * end, instead of the band's edge cutting a line of text in two (the same dots as [inkEdge], so the band's ends read
 * as the page's own grain, not as a fade).
 */
fun Modifier.inkFadeEnds(band: androidx.compose.ui.unit.Dp): Modifier = composed {
    val ink = LocalInk.current
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    val paper = ink.palette.bg
    val filter = remember(paper) { androidx.compose.ui.graphics.ColorFilter.tint(paper.copy(alpha = 1f), BlendMode.SrcIn) }
    drawWithContent {
        drawContent()
        val w = size.width.toInt(); val h = size.height.toInt()
        if (w < 8 || h < 8) return@drawWithContent
        val cell = max(1, kotlin.math.round(dens * .75f).toInt())
        drawImage(edgeMask(w, h, (band.value * dens).toInt().coerceAtMost(h / 3), cell, ends = true), colorFilter = filter)
    }
}

private val edgeMasks = android.util.LruCache<String, ImageBitmap>(6)

/** Alpha mask of the grains that give way: 1 = paper. Grain order as the ink morph's (hash with a little value noise). */
private fun edgeMask(w: Int, h: Int, band: Int, cell: Int, ends: Boolean = false): ImageBitmap = edgeMasks.get("$w/$h/$band/$cell/$ends") ?: run {
    val px = IntArray(w * h)
    val b = band.toFloat().coerceAtLeast(1f)
    fun hash(x: Int, y: Int): Float {
        var n = x * 374761393 + y * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        return ((n xor (n ushr 16)) and 0xFFFFFF) / 16777216f
    }
    fun vnoise(x: Float, y: Float): Float {
        val ix = kotlin.math.floor(x).toInt(); val iy = kotlin.math.floor(y).toInt(); val fx = x - ix; val fy = y - iy
        val a = hash(ix, iy); val c = hash(ix + 1, iy); val d = hash(ix, iy + 1); val e = hash(ix + 1, iy + 1)
        val sx = fx * fx * (3 - 2 * fx); val sy = fy * fy * (3 - 2 * fy)
        return (a + (c - a) * sx) + ((d + (e - d) * sx) - (a + (c - a) * sx)) * sy
    }
    val cw = (w + cell - 1) / cell; val ch = (h + cell - 1) / cell
    for (cy in 0 until ch) for (cx in 0 until cw) {
        // the grain's middle, its depth into the picture: rounded at the corners (radius = band)
        val mx = (cx + .5f) * cell; val my = (cy + .5f) * cell
        val dx = if (ends) Float.MAX_VALUE else minOf(mx, w - mx); val dy = minOf(my, h - my)
        val ox = max(0f, b - dx); val oy = max(0f, b - dy)
        val depth = b - kotlin.math.sqrt(ox * ox + oy * oy)
        if (depth >= b) continue
        val t = (depth / b).coerceIn(0f, 1f)
        // share of grains gone: none at the inner end of the band, most but never all at the very edge (the picture's
        // last grains reach the edge, where the corona's first ones carry on: no strip of bare paper between them)
        // (a band's ends: all of it at the very end, as text there would show cut)
        val gone = if (ends) 1f - t * t * (3f - 2f * t) else .9f * (1f - t).let { it * kotlin.math.sqrt(it) }
        val order = .74f * hash(cx, cy) + .26f * vnoise(cx / 3.1f, cy / 3.1f)
        if (order >= gone) continue
        for (yy in cy * cell until minOf(h, (cy + 1) * cell)) for (xx in cx * cell until minOf(w, (cx + 1) * cell)) px[yy * w + xx] = -0x1000000
    }
    android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap().also { edgeMasks.put("$w/$h/$band/$cell/$ends", it) }
}
