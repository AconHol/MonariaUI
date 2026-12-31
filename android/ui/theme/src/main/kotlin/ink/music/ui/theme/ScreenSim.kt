package ink.music.ui.theme

import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.isSpecified

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * "True screen" (settings, design-spec 4.1): the picture is re-sampled the way the real panel would show it.
 *  - A: 16 gray levels between ink and paper with a 4x4 ordered dither, per device pixel (covers turn gray, like e-ink).
 *  - C: one sample per LCD pixel (the pixel font's cell), 8 gray levels with ordered dither, light seams between pixels.
 *  - D: one round dot per cell, colours posterised to 5 levels per channel; the panel shows between the dots.
 * Needs RuntimeShader (Android 13+).
 */
val trueScreenSupported: Boolean get() = true
/** The full panel simulation needs RuntimeShader (Android 13+); older versions get [simFallback], a simpler look. */
val trueScreenFull: Boolean get() = Build.VERSION.SDK_INT >= 33 && !forceLegacyScreen

/** The panel grid in force: pixel text snaps to it so every glyph pixel lands on exactly one panel pixel. */
class SimGrid(val cell: Int) { var origin by mutableStateOf(Offset.Zero) }
val LocalSimGrid = staticCompositionLocalOf<SimGrid?> { null }

/**
 * Where something drawn cell by cell stands on the panel's grid. Off the grid by a device pixel or two, one panel pixel
 * covers parts of two cells, and takes the inkier of them: light strokes on a dark bar grew thin or went missing.
 */
class PanelPlace(val grid: SimGrid?) {
    // how far into a panel pixel the element stands: written only when that changes, and what reads it draws again
    private var phase by mutableStateOf(Offset.Zero)
    internal fun at(c: androidx.compose.ui.layout.LayoutCoordinates) {
        val g = grid ?: return
        val p = c.positionInWindow() - g.origin
        phase = Offset(p.x.mod(g.cell.toFloat()), p.y.mod(g.cell.toFloat()))
    }
    /** The place on the grid nearest to [x], [y] (in the element's own coordinates); as it is without a grid. */
    fun snap(x: Float, y: Float): Offset {
        val g = grid?.cell?.toFloat() ?: return Offset(x, y)
        return Offset(((phase.x + x) / g).roundToInt() * g - phase.x, ((phase.y + y) / g).roundToInt() * g - phase.y)
    }
}

@Composable
fun rememberPanelPlace(): PanelPlace { val g = LocalSimGrid.current; return remember(g) { PanelPlace(g) } }
/** Follows the element wherever it goes (a list scrolling carries it along without placing it anew). */
fun Modifier.panelPlace(place: PanelPlace): Modifier = if (place.grid == null) this else onGloballyPositioned { place.at(it) }

/** Panel pitch in device pixels: the cell of 13 sp pixel text. */
@Composable
fun simCell(): Int = with(LocalDensity.current) { kotlin.math.max(2, (13.sp.toPx() / 12f).roundToInt()) }

/**
 * Marks a picture so the A toner texture leaves it alone: after it is drawn, its own rectangle (and nothing else) has
 * its alpha multiplied by 254/255 (DstIn), which the ink shader recognises. The paper sits outside the effect layer,
 * so the marked pixels reach the shader with exactly that alpha. Used for covers when 图片墨色 is off.
 *
 * The marker only survives on whole pixels, so a marked picture never changes by alpha: its entrances and changes
 * go grain by grain (the ink morph, [grainFade]), never as a fade; and a layer drawn over the page (the list's motion
 * blur) is drawn opaque and copied, not blended (a blended layer turned its pictures gray).
 */
fun Modifier.noToner(on: Boolean, shape: androidx.compose.ui.graphics.Shape? = null): Modifier = if (!on) this else drawWithContent {
    drawContent()
    // [shape]: a round picture marks its circle only, not the paper in its corners
    if (shape == null) drawRect(Color.Black.copy(alpha = 254f / 255f), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
    else drawOutline(shape.createOutline(size, layoutDirection, this), Color.Black.copy(alpha = 254f / 255f), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
}

/**
 * [noToner] for a picture that changes grain by grain in its own box (its entrance over the placeholder, a new picture
 * replacing it). While [changing], only what the box holds is marked, as [animatedArtworkColor] marks: the page's
 * paper seen between the grains is left to the panel. (Marked with the rest, that paper skipped the panel and showed
 * as a white square where the picture was landing, whenever a picture came in on a page already in place.) Otherwise
 * the whole box, as [noToner]: the same pixels, with the picture covering it all.
 */
fun Modifier.pictureMarker(on: Boolean, shape: androidx.compose.ui.graphics.Shape? = null, changing: () -> Boolean): Modifier =
    if (!on) this else drawWithContent {
        drawContent()
        if (changing()) markArtworkInk(androidx.compose.ui.geometry.Rect(Offset.Zero, size)) { drawContent() }
        else if (shape == null) drawRect(Color.Black.copy(alpha = 254f / 255f), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
        else drawOutline(shape.createOutline(size, layoutDirection, this), Color.Black.copy(alpha = 254f / 255f), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
    }

/** Mark an artwork-only layer **after** its motion and old/new compositing. Do not install this on
 * an already marked region, or on content with paper/text behind the art. Unlike [noToner],
 * adjacent paper is untouched even where the image has clipped holes, grains or transparency.
 */
fun Modifier.animatedArtworkColor(mark: Boolean): Modifier = if (!mark) this else drawWithContent {
    drawContent()
    markArtworkInk(androidx.compose.ui.geometry.Rect(Offset.Zero, size)) { drawContent() }
}

// The transparent replay contains only actual art, not the parent's paper. On a solid artwork
// pixel this removes exactly one 8-bit alpha unit from the composite that the panel sees.
@androidx.annotation.VisibleForTesting
fun androidx.compose.ui.graphics.drawscope.DrawScope.markArtworkInk(
    bounds: androidx.compose.ui.geometry.Rect, replay: () -> Unit,
) = drawIntoCanvas { canvas ->
    canvas.saveLayer(bounds, artworkMarkerPaint)
    canvas.clipRect(bounds)
    replay()
    canvas.restore()
}

private val artworkMarkerPaint by lazy(LazyThreadSafetyMode.NONE) {
    androidx.compose.ui.graphics.Paint().apply {
        blendMode = androidx.compose.ui.graphics.BlendMode.DstOut
        alpha = 1f / 255f
    }
}

/** True when the whole A screen carries the toner texture (so text does not add its own on top). */
val LocalInkGlass = staticCompositionLocalOf { false }
/** True when an A screen effect is active, so pictures should carry the "leave me alone" marker (Modifier.noToner). */
val LocalMarkPictures = staticCompositionLocalOf { false }
/**
 * A with True Screen: how the panel shows a colour of the interface ([panelShade]), for interface drawn inside a marked
 * picture's box (a cover's placeholder), which the marker keeps from the panel pass; null when colours show as they are.
 */
val LocalPanelShade = staticCompositionLocalOf<((Color) -> Color)?> { null }

/**
 * The gray A's panel (SIM, mode 0) turns an unmarked colour [c] into, between its charcoal ink and its light gray white,
 * without the grain and the 16 levels' dither (they average out to this). Drawn raw under a picture's marker, the
 * interface's own colours were the paper's, a good deal lighter than the panel shows the page round them: a cover's
 * placeholder stood out as a white square, most of all as the picture came in over it.
 */
fun panelShade(c: Color, ink: Color, paper: Color): Color {
    fun g(v: Float) = Math.pow(v.coerceAtLeast(0f).toDouble(), 1.0 / 2.2).toFloat()
    fun l(v: Float) = Math.pow(v.coerceIn(0f, 1f).toDouble(), 2.2).toFloat()
    fun lum(r: Float, gg: Float, b: Float) = .299f * r + .587f * gg + .114f * b
    val li = lum(g(ink.red), g(ink.green), g(ink.blue))
    val lp = lum(g(paper.red), g(paper.green), g(paper.blue))
    val t = ((lum(g(c.red), g(c.green), g(c.blue)) - li) / (lp - li).coerceAtLeast(.001f)).coerceIn(0f, 1f)
    fun ch(i: Float, p: Float, add: Float): Float {
        val inkG = g(i) * .65f + .3f * .35f
        val white = g(p) * .93f + add
        return l(inkG + (white - inkG) * t)
    }
    return Color(ch(ink.red, paper.red, .012f), ch(ink.green, paper.green, .012f), ch(ink.blue, paper.blue, .02f), c.alpha)
}

/** The colour the panel shows its paper in, under marked pictures (see [noToner]). */

/**
 * Wraps [content] in the simulated panel when [on]; with [inkTexture] (A) every dark thing on screen, not only text,
 * gets the toner's uneven density and pin holes: buttons, icons, rules, filled boxes.
 */
@Composable
fun TrueScreen(on: Boolean, modifier: Modifier = Modifier, inkTexture: Boolean = false, content: @Composable () -> Unit) {
    val ink = LocalInk.current
    val cell = simCell()
    val grid = remember(cell) { SimGrid(cell) }
    val mode = when { ink.isA -> 0; ink.isC -> 1; else -> 2 }
    // Before Android 13: the same shaders, run by OpenGL. The pages live in a view of their own for that, and stay in it
    // with nothing to run too (C and D without the true screen, 完整视觉效果 off): moved in or out of it they would be
    // there twice for a moment, which their saved state does not allow.
    val hosted = !trueScreenFull && (GlEffects.available || LocalLegacyScreen.current && legacyScreenAvailable)
    // (null: D's own screen, inside the one round the whole app, just came. The pages may still be where they were until
    // this composition is done, so its view gets them a frame later; the change of screens covers that frame.)
    val within = LocalHosted.current
    var inside by remember { mutableStateOf<Boolean?>(if (hosted && within) null else hosted) }
    if (inside != hosted) {
        androidx.compose.runtime.LaunchedEffect(hosted) { androidx.compose.runtime.withFrameNanos { }; inside = hosted }
        Box(modifier.background(ink.palette.bg))
        return
    }
    if (hosted) {
        val look = if (LocalLegacyScreen.current && legacyScreenAvailable && (on || inkTexture)) LegacyLook(on, inkTexture, mode, cell, ink.palette.fg, ink.palette.bg, ink.lcdColor) else null
        LegacyScreenHost(look, modifier.background(ink.palette.bg).onPlaced { grid.origin = it.positionInWindow() }) {
            CompositionLocalProvider(LocalSimGrid provides (if (look == null || mode == 0 || !on) null else grid), LocalInkGlass provides (look != null && inkTexture),
                LocalMarkPictures provides (look != null && mode == 0), LocalPanelShade provides shade(look != null && mode == 0 && on, ink.palette.fg, ink.palette.bg)) {
                CompositionLocalProvider(LocalHosted provides true) { Box(if (look != null) Modifier else Modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                    .then(if (on) Modifier.simFallback(mode, cell, ink.palette.fg, ink.palette.bg) else Modifier)) { content() } }
            }
        }
        return
    }
    val sim = on && trueScreenFull
    val tex = inkTexture && trueScreenFull
    val lite = on && !trueScreenFull
    val fx = remember(sim, tex, mode, cell, ink.palette.fg, ink.palette.bg, ink.lcdColor) {
        if (sim && tex && mode == 0 && Build.VERSION.SDK_INT >= 33) {
            simInkEffect(ink.palette.fg, ink.palette.bg)
        } else {
            val s = if (sim) simEffect(mode, cell, ink.palette.fg, ink.palette.bg, ink.lcdColor) else null
            val t = if (tex) inkEffect(ink.palette.bg) else null
            if (s != null && t != null && Build.VERSION.SDK_INT >= 33) chain(s, t) else s ?: t
        }
    }
    // One structure whether an effect is on or off: toggling never rebuilds the pages under it (a rebuild used to
    // cancel whatever the page had running, e.g. the panel swap, leaving a blank screen).
    // The paper is painted outside the effect layer, so pictures marked "no toner" (see Modifier.noToner) show through.
    Box(modifier.background(ink.palette.bg).onPlaced { grid.origin = it.positionInWindow() }.graphicsLayer {
        renderEffect = fx; clip = fx != null
        // Without an effect round it the interface was drawn onto the window itself, where anything cleared is black. In a
        // layer it is paper, as it is under the effect. (Before Android 13, where such changes are cut out by blending.)
        if (!trueScreenFull) compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
    }
        .then(if (lite) Modifier.simFallback(mode, cell, ink.palette.fg, ink.palette.bg) else Modifier)) {
        CompositionLocalProvider(LocalSimGrid provides (if (mode == 0 || !sim) null else grid), LocalInkGlass provides tex, LocalMarkPictures provides (mode == 0 && (sim || tex)),
            LocalPanelShade provides shade(mode == 0 && sim, ink.palette.fg, ink.palette.bg)) { content() }
    }
}

/** The pages are in the view of a [LegacyScreenHost]. */
private val LocalHosted = staticCompositionLocalOf { false }

@Composable
private fun shade(on: Boolean, ink: Color, paper: Color): ((Color) -> Color)? =
    remember(on, ink, paper) { if (on) { c: Color -> panelShade(c, ink, paper) } else null }

private const val SIM = """
uniform shader content;
uniform float cell;
uniform float mode;
uniform float colour;
layout(color) uniform half4 ink;
layout(color) uniform half4 paper;
// content and layout(color) uniforms are in the (linear) working space; levels are chosen in gamma space
float3 toG(float3 c) { return pow(max(c, float3(0.0)), float3(1.0 / 2.2)); }
float3 toL(float3 c) { return pow(c, float3(2.2)); }
float bayer2(float2 a) { a = floor(a); return fract(a.x * 0.5 + a.y * a.y * 0.75); }
float bayer4(float2 a) { return bayer2(0.5 * a) * 0.25 + bayer2(a); }
// content is premultiplied; a transparent layer (D's matrix screen) shows the panel colour behind it
float3 over(half4 c) { return float3(c.rgb) + float3(paper.rgb) * (1.0 - float(c.a)); }
// UI pixels lie on the ink-paper line (text, rules, faded labels): they are quantised to the nearest level with no
// dither, which would break glyphs into speckles; only pictures (off the line) are dithered.
float dithG(float3 g, float3 gi, float3 dd, float invDD, float b) {
    float t = clamp(dot(g - gi, dd) * invDD, 0.0, 1.0);
    return distance(g, gi + dd * t) < 0.06 ? 0.5 : b;
}
bool marked(float a) { return a > 0.9863 && a < 0.9984; }   // 251.5/255 .. 254.6/255: the noToner marker
half4 main(float2 p) {
    float3 Y = float3(0.299, 0.587, 0.114);
    if (mode < 0.5) {
        half4 c0 = content.eval(p);
        // A: marked pictures (图片墨色 off) keep their colours; only the UI goes to 16 grays
        // a band, not the exact value: a blur over the picture (动态模糊, the ink morph) reworks its pixels and lands a
        // step or two off 254/255, which used to turn the covers gray for as long as the list moved
        if (marked(float(c0.a))) return half4(half3(over(c0)), 1.0);
        float3 gp = toG(float3(paper.rgb));
        float2 cap = floor(p / 2.0);
        float grain = fract(sin(dot(cap, float2(12.9898, 78.233))) * 43758.5453) - 0.5;
        float3 panelWhite = gp * 0.93 + float3(0.012, 0.012, 0.02);
        if (c0.a == 0.0 || (c0.a == 1.0 && c0.rgb == paper.rgb)) {
            return half4(half3(toL(clamp(panelWhite + grain * 0.032, 0.0, 1.0))), 1.0);
        }
        float3 gi = toG(float3(ink.rgb));
        float li = dot(gi, Y);
        float lp = dot(gp, Y);
        float invSpan = 1.0 / max(lp - li, 0.001);
        float3 dd = gp - gi;
        float invDD = 1.0 / max(dot(dd, dd), 0.0001);
        float3 oc = over(c0);
        float3 og = toG(oc);
        float t = clamp((dot(og, Y) - li) * invSpan, 0.0, 1.0);
        float q = clamp(floor(t * 15.0 + dithG(og, gi, dd, invDD, bayer4(p))) / 15.0, 0.0, 1.0);
        // a real e-ink panel: its white is a light gray, its black a soft charcoal, and the surface shows the fine
        // grain of the microcapsules (still, not flickering), strongest on the light areas
        float3 panelInk = mix(gi, float3(0.3), 0.35);
        float3 g = mix(panelInk, panelWhite, q) + grain * (0.01 + 0.022 * q);
        return half4(half3(toL(clamp(g, 0.0, 1.0))), 1.0);
    }
    float3 gi = toG(float3(ink.rgb));
    float3 gp = toG(float3(paper.rgb));
    float li = dot(gi, Y);
    float lp = dot(gp, Y);
    float invSpan = 1.0 / max(lp - li, 0.001);
    float3 dd = gp - gi;
    float invDD = 1.0 / max(dot(dd, dd), 0.0001);
    float2 id = floor(p / cell);
    float2 f = p / cell - id;
    // one value per panel pixel, but not just its centre: a 1 px rule or a thin stroke between centres would vanish.
    // Five samples, the inkiest wins (lines and strokes survive; flat areas are unchanged)
    half4 h0 = content.eval((id + 0.5) * cell);
    float3 c = over(h0);
    float3 cg = toG(c);
    float best = clamp((dot(cg, Y) - li) * invSpan, 0.0, 1.0);
    for (int k = 0; k < 4; k++) {
        float2 o = float2(k == 1 || k == 3 ? 0.8 : 0.2, k >= 2 ? 0.8 : 0.2);
        half4 hsm = content.eval((id + o) * cell);
        if (hsm != h0) {
            float3 sm = over(hsm);
            float3 smg = toG(sm);
            float r = clamp((dot(smg, Y) - li) * invSpan, 0.0, 1.0);
            if (r < best - 0.04) { best = r; c = sm; cg = smg; }
        }
    }
    if (mode < 1.5) {
        float b = dithG(cg, gi, dd, invDD, bayer4(id));
        float3 col;
        if (colour > 0.5 && b != 0.5) {
            // colour pixels (setting 彩色像素): pictures keep their colour, 7 levels a channel with the same dither,
            // seen through the panel's tinted glass; the interface stays in the panel's gray levels
            float3 g = clamp(floor(cg * 6.0 + float3(b)) / 6.0, 0.0, 1.0);
            col = toL(mix(g, g * gp, 0.3));
        } else {
            float q = clamp(floor(best * 7.0 + b) / 7.0, 0.0, 1.0);
            col = toL(mix(gi, gp, q));
        }
        // the gap between LCD pixels shows a little of the unlit glass
        if (cell >= 3.0 && (f.x > 1.0 - 1.0 / cell || f.y > 1.0 - 1.0 / cell)) col = mix(col, float3(paper.rgb), 0.25);
        return half4(half3(col), 1.0);
    }
    float3 g = cg;
    if (distance(g, gp) > 0.04 && distance(g, gi) > 0.04) {
        float b = dithG(cg, gi, dd, invDD, bayer4(id));
        if (b == 0.5) { float t = clamp(dot(g - gi, dd) * invDD, 0.0, 1.0); g = gi + dd * (floor(t * 4.0 + 0.5) / 4.0); }
        else g = clamp(floor(g * 4.0 + float3(b)) / 4.0, 0.0, 1.0);
    }
    float d = length(f - 0.5);
    float m = clamp((0.44 - d) * cell + 0.5, 0.0, 1.0);
    float3 base = toL(gp * 0.94);
    return half4(half3(mix(base, toL(g), m)), 1.0);
}
"""

private const val INK = """
uniform shader content;
uniform shader toner;
layout(color) uniform half4 paper;
float lumG(float3 c) { return dot(pow(max(c, float3(0.0)), float3(1.0 / 2.2)), float3(0.299, 0.587, 0.114)); }
bool marked(float a) { return a > 0.9863 && a < 0.9984; }   // 251.5/255 .. 254.6/255: the noToner marker
half4 main(float2 p) {
    half4 c = content.eval(p);
    if (c.a == 0.0) return half4(paper.rgb, 1.0);
    // pictures drawn with the 254/255 alpha marker keep their own pixels, and keep the marker for the panel pass
    if (marked(float(c.a))) return c;
    if (c.a == 1.0 && c.rgb == paper.rgb) return half4(paper.rgb, 1.0);
    float3 col = float3(c.rgb) + float3(paper.rgb) * (1.0 - float(c.a));
    // how much ink is here, relative to the paper; only inked pixels take the toner's density
    float d = clamp(1.0 - lumG(col) / max(lumG(float3(paper.rgb)), 0.001), 0.0, 1.0);
    if (d <= 0.03) return half4(half3(col), 1.0);
    float n = float(toner.eval(p).a);
    // gray ink (muted text, neighbouring lyric lines) takes the toner's unevenness too, a little less than black
    float k = mix(1.0, n, smoothstep(0.03, 0.4, d) * (0.75 + 0.25 * smoothstep(0.3, 0.7, d)));
    return half4(half3(mix(float3(paper.rgb), col, k)), 1.0);
}
"""

/** Single-pass Theme A panel + toner shader (replaces chain(SIM, INK) when both are enabled). */
private const val SIM_INK = """
uniform shader content;
uniform shader toner;
layout(color) uniform half4 ink;
layout(color) uniform half4 paper;
float3 toG(float3 c) { return pow(max(c, float3(0.0)), float3(1.0 / 2.2)); }
float3 toL(float3 c) { return pow(c, float3(2.2)); }
float bayer2(float2 a) { a = floor(a); return fract(a.x * 0.5 + a.y * a.y * 0.75); }
float bayer4(float2 a) { return bayer2(0.5 * a) * 0.25 + bayer2(a); }
bool marked(float a) { return a > 0.9863 && a < 0.9984; }
half4 main(float2 p) {
    half4 c = content.eval(p);
    if (marked(float(c.a))) {
        return half4(half3(float3(c.rgb) + float3(paper.rgb) * (1.0 - float(c.a))), 1.0);
    }
    float3 Y = float3(0.299, 0.587, 0.114);
    float3 gp = toG(float3(paper.rgb));
    float2 cap = floor(p / 2.0);
    float grain = fract(sin(dot(cap, float2(12.9898, 78.233))) * 43758.5453) - 0.5;
    float3 panelWhite = gp * 0.93 + float3(0.012, 0.012, 0.02);
    if (c.a == 0.0 || (c.a == 1.0 && c.rgb == paper.rgb)) {
        return half4(half3(toL(clamp(panelWhite + grain * 0.032, 0.0, 1.0))), 1.0);
    }
    float3 col = float3(c.rgb) + float3(paper.rgb) * (1.0 - float(c.a));
    float lp = dot(gp, Y);
    float3 cg = toG(col);
    float d = clamp(1.0 - dot(cg, Y) / max(lp, 0.001), 0.0, 1.0);
    if (d > 0.03) {
        float n = float(toner.eval(p).a);
        float k = mix(1.0, n, smoothstep(0.03, 0.4, d) * (0.75 + 0.25 * smoothstep(0.3, 0.7, d)));
        col = floor(clamp(mix(float3(paper.rgb), col, k), 0.0, 1.0) * 255.0 + 0.5) / 255.0;
        cg = toG(col);
    } else if (c.a < 1.0) {
        col = floor(clamp(col, 0.0, 1.0) * 255.0 + 0.5) / 255.0;
        cg = toG(col);
    }
    float3 gi = toG(float3(ink.rgb));
    float li = dot(gi, Y);
    float t = clamp((dot(cg, Y) - li) / max(lp - li, 0.001), 0.0, 1.0);
    float3 dd = gp - gi;
    float dt = clamp(dot(cg - gi, dd) / max(dot(dd, dd), 0.0001), 0.0, 1.0);
    float b = distance(cg, gi + dd * dt) < 0.06 ? 0.5 : bayer4(p);
    float q = clamp(floor(t * 15.0 + b) / 15.0, 0.0, 1.0);
    float3 panelInk = mix(gi, float3(0.3), 0.35);
    float3 res = mix(panelInk, panelWhite, q) + grain * (0.01 + 0.022 * q);
    return half4(half3(toL(clamp(res, 0.0, 1.0))), 1.0);
}
"""

@androidx.annotation.RequiresApi(33)
private fun chain(outer: RenderEffect, inner: RenderEffect): RenderEffect =
    android.graphics.RenderEffect.createChainEffect(outer.asAndroidRenderEffect(), inner.asAndroidRenderEffect()).asComposeRenderEffect()

private fun inkEffect(paper: Color): RenderEffect? {
    if (Build.VERSION.SDK_INT < 33) return null
    run {
        val tile = freshInkTile().asAndroidBitmap()
        val sh = android.graphics.RuntimeShader(INK).apply {
            setInputShader("toner", android.graphics.BitmapShader(tile, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT))
            setColorUniform("paper", paper.copy(alpha = 1f).toArgb())
        }
        return android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content").asComposeRenderEffect()
    }
}

private fun simEffect(mode: Int, cell: Int, ink: Color, paper: Color, colour: Boolean = false): RenderEffect? {
    if (Build.VERSION.SDK_INT < 33) return null
    run {
        val sh = android.graphics.RuntimeShader(SIM).apply {
            setFloatUniform("cell", cell.toFloat())
            setFloatUniform("mode", mode.toFloat())
            setFloatUniform("colour", if (colour) 1f else 0f)
            // layout(color) uniforms: the platform converts them into the shader's working colour space
            setColorUniform("ink", ink.copy(alpha = 1f).toArgb())
            setColorUniform("paper", paper.copy(alpha = 1f).toArgb())
        }
        return android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content").asComposeRenderEffect()
    }
}

@androidx.annotation.RequiresApi(33)
private fun simInkEffect(ink: Color, paper: Color): RenderEffect {
    val tile = freshInkTile().asAndroidBitmap()
    val sh = android.graphics.RuntimeShader(SIM_INK).apply {
        setInputShader("toner", android.graphics.BitmapShader(tile, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT))
        setColorUniform("ink", ink.copy(alpha = 1f).toArgb())
        setColorUniform("paper", paper.copy(alpha = 1f).toArgb())
    }
    return android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content").asComposeRenderEffect()
}

@androidx.annotation.VisibleForTesting
object ScreenSimShaders {
    const val simSksl = SIM
    const val inkSksl = INK
    const val simInkSksl = SIM_INK
}


/**
 * True screen before Android 13 (no RuntimeShader): a simpler look made of a colour filter and overlay textures.
 *  A: the panel's grayish white and its still grain; C: gray levels and the seams between LCD pixels;
 *  D: the dot mask (the panel showing between round dots).
 */
private fun Modifier.simFallback(mode: Int, cell: Int, ink: Color, paper: Color): Modifier = drawWithContent {
    if (mode == 1) {
        val gray = androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) }
        drawIntoCanvas { c ->
            val pnt = androidx.compose.ui.graphics.Paint().apply { colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(gray) }
            c.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height), pnt)
            drawContent()
            c.restore()
        }
    } else drawContent()
    when (mode) {
        0 -> { drawRect(Color.Black, alpha = .07f); drawRect(fallbackTile(0, cell, paper), alpha = .5f) }
        1 -> drawRect(fallbackTile(1, cell, paper))
        else -> drawRect(fallbackTile(2, cell, paper.copy(red = paper.red * .94f, green = paper.green * .94f, blue = paper.blue * .94f)))
    }
}

private val fallbackTiles = HashMap<String, androidx.compose.ui.graphics.ShaderBrush>()
private fun fallbackTile(mode: Int, cell: Int, c: Color): androidx.compose.ui.graphics.ShaderBrush = fallbackTiles.getOrPut("$mode/$cell/${c.toArgb()}") {
    val n = if (mode == 0) 64 else kotlin.math.max(2, cell)
    val rnd = java.util.Random(7)
    val px = IntArray(n * n) { i ->
        val x = i % n; val y = i / n
        when (mode) {
            0 -> if (rnd.nextFloat() < .18f) Color.Black.copy(alpha = .10f).toArgb() else if (rnd.nextFloat() < .3f) Color.White.copy(alpha = .12f).toArgb() else 0
            1 -> if (n >= 3 && (x == n - 1 || y == n - 1)) c.copy(alpha = .25f).toArgb() else 0
            else -> { val d = kotlin.math.hypot(x + .5f - n / 2f, y + .5f - n / 2f) / n; if (d > .44f) c.toArgb() else 0 }
        }
    }
    val bmp = android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888)
    androidx.compose.ui.graphics.ShaderBrush(androidx.compose.ui.graphics.ImageShader(bmp.asImageBitmap(), androidx.compose.ui.graphics.TileMode.Repeated, androidx.compose.ui.graphics.TileMode.Repeated))
}
