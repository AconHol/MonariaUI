package ink.music.ui
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import ink.music.ui.theme.CoverCoronaMotion
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import ink.music.ui.theme.MorphEase
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import ink.music.core.model.AudioPulse
import ink.music.core.model.sized
import ink.music.ui.theme.DeviceMotion
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.LocalPictureMarked
import ink.music.ui.theme.LocalMarkPictures
import ink.music.ui.theme.animatedArtworkColor
import ink.music.ui.theme.pictureRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.*

/*
 * 冲蚀下落 (A, 无边框 → 无边框效果): the 0.24.28 erosion cover, kept exactly as it was (the user's own pick, with its
 * own way of changing covers). Only its entry point and its image class are renamed so it can live beside the shader
 * cover in CoverErosion.kt; nothing it draws has changed.
 */
@Composable
internal fun ErosionFallCover(
    url: String?, side: Dp, playing: Boolean, particles: Boolean, strength: Float,
    modifier: Modifier = Modifier, fallSpace: Dp = 20.dp,
) {
    val context = LocalContext.current
    val ink = LocalInk.current
    val mark = LocalMarkPictures.current && !LocalPictureMarked.current && !ink.inkOnImages
    val filter = remember(ink) { if (ink.coverTint) ColorFilter.colorMatrix(surfaceMatrix(ink)) else null }
    // (there from the first frame when the page comes back, see PlayerArt)
    var current by remember { mutableStateOf(url?.let(PlayerArt::falling)) }
    var old by remember { mutableStateOf<FallInk?>(null) }
    val change = remember { Animatable(1f) }
    var changing by remember { mutableStateOf(false) }
    val clock = remember { mutableFloatStateOf(0f) }
    val painter = remember { CoverErosionPainter() }
    val animate = !ink.instant && !ink.eink
    val shedding = animate && particles && playing
    var sweepGravity by remember { mutableStateOf(Offset(0f, 1f)) }
    // Falling Erosion uses gravity even when paused during a track swap.
    DeviceMotion.Track(animate, fast = true)

    // the newest picture loaded (a new holder each time, so the same picture loaded again still counts)
    var arrived by remember { mutableStateOf<FallArrival?>(null) }
    val inkNow by rememberUpdatedState(ink)

    LaunchedEffect(url, context) {
        // Retain actual artwork while the next URL loads. Errors must not replace it with white.
        val key = url?.let(::revealKey)
        val newest = arrived.let { if (it != null) it.ink else current }
        if (key != null && newest?.key == key) return@LaunchedEffect
        // Back to the picture still shown while another waits: that one is dropped.
        if (key != null && current?.key == key) { arrived = FallArrival(current); return@LaunchedEffect }
        val next = if (url == null) null else PlayerArt.loadFalling(context, url) ?: return@LaunchedEffect
        if (newest == null && next == null) return@LaunchedEffect
        arrived = FallArrival(next)
    }

    // The changes, one after another: a cover ready while one is still changing waits for it to finish (a quick skip
    // never makes a half-eroded picture jump whole or the falling grains vanish), then the newest one comes in.
    LaunchedEffect(animate) {
        snapshotFlow { arrived }.collect { a ->
            if (a == null) return@collect
            val next = a.ink
            if (next != null && current?.key == next.key || current == null && next == null) return@collect
            val previous = current
            val run = animate && next != null && (previous != null && inkNow.partialRefresh || inkNow.imageReveal)
            // Initialise all draw state before the first animation frame.
            change.snapTo(if (run) 0f else 1f)
            sweepGravity = coverGravity(DeviceMotion.fallX, DeviceMotion.fallY)
            old = if (run) previous else null
            current = next
            changing = run
            try {
                if (run) change.animateTo(1f, tween(620, easing = LinearEasing))
            } finally {
                changing = false
                old = null
            }
        }
    }

    // Erosion shares a vsync clock between its contour, beads and detached grains.
    // A slowly changing shape does not mean the drawing should advance in jumps.
    LaunchedEffect(animate, particles, playing, current != null) {
        if (!animate || current == null) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) clock.floatValue += ((now - last) / 1e9f).coerceIn(0f, .12f)
                last = now
            }
        }
    }
    Canvas(modifier.size(side).pictureRect()) {
        val to = current
        val from = old
        if (to == null && from == null || size.minDimension < 8f) return@Canvas
        with(painter) {
            paint(from, to, if (changing) change.value else 1f, if (animate) clock.floatValue else 0f,
                shedding, strength, filter, mark, fallSpace.toPx(),
                gravity = coverGravity(DeviceMotion.fallX, DeviceMotion.fallY), sweepGravity = sweepGravity,
                backdrop = ink.palette.bg)
        }
    }
}

private class FallArrival(val ink: FallInk?)

internal class FallInk(val key: String, private val bitmap: Bitmap) {
    val seed = key.hashCode()
    val image = bitmap.asImageBitmap()
    // Android often flags decoded PNGs and software-drawn sample art as alpha-capable
    // even when every source pixel is opaque. Inspect that case before opting out of
    // the True Screen colour marker. This scan runs once on the image loading dispatcher.
    val opaque = !bitmap.hasAlpha() || bitmap.isActuallyOpaque()
    val crop = coverInkCrop(bitmap.width, bitmap.height)
    fun exactColor(x: Float, y: Float): Color {
        val (origin, extent) = crop
        val ix = (origin.x + extent.width * x.coerceIn(0f, 1f)).toInt().coerceIn(0, image.width - 1)
        val iy = (origin.y + extent.height * y.coerceIn(0f, 1f)).toInt().coerceIn(0, image.height - 1)
        return Color(bitmap.getPixel(ix, iy))
    }

    private val paletteSize = 96
    private val palette = IntArray(paletteSize * paletteSize).also { colors ->
        val small = Bitmap.createScaledBitmap(bitmap, paletteSize, paletteSize, true)
        small.getPixels(colors, 0, paletteSize, 0, 0, paletteSize, paletteSize)
        if (small !== bitmap) small.recycle()
    }
    fun color(x: Float, y: Float): Color {
        val (origin, extent) = crop
        val ix = (paletteSize * (origin.x + extent.width * x.coerceIn(0f, 1f)) / image.width).toInt().coerceIn(0, paletteSize - 1)
        val iy = (paletteSize * (origin.y + extent.height * y.coerceIn(0f, 1f)) / image.height).toInt().coerceIn(0, paletteSize - 1)
        return Color(palette[iy * paletteSize + ix])
    }
}

private fun Bitmap.isActuallyOpaque(): Boolean {
    val scanline = IntArray(width)
    for (y in 0 until height) {
        getPixels(scanline, 0, width, 0, y, width, 1)
        if (scanline.any { it ushr 24 != 255 }) return false
    }
    return true
}

private const val EdgeSteps = 32
private const val Tau = 6.2831853f

internal fun inkHash(value: Int): Float {
    val mixed = (value xor (value ushr 16)) * 0x45d9f3b
    val h = (mixed xor (mixed ushr 16)) * 0x45d9f3b
    return ((h xor (h ushr 16)) and 0xffffff) / 16777216f
}

/** Depth of the live edge in band widths. The same function is used for the emitter's birth point. */
internal fun erosionDepth(seed: Int, side: Int, u: Float, time: Float): Float {
    val n = seed + side * 5137
    val corner = (1f - min(u, 1f - u) * 8f).coerceIn(0f, 1f)
    val wave = sin(u * 21f + time * 1.4f + inkHash(n) * Tau) * .16f +
        sin(u * 49f - time * .9f + inkHash(n + 1) * Tau) * .075f
    val q = u * EdgeSteps
    val i = floor(q).toInt()
    val f = q - i
    val tooth = (inkHash(n + i * 97) * (1f - f) + inkHash(n + (i + 1) * 97) * f - .5f) * .20f
    // The lower edge gives way in loose pockets. Multiple travelling/deforming
    // waves prevent it from reading as a rigid profile sliding up and down.
    val undercut = if (side == 2) {
        val phase = inkHash(n + 17) * Tau
        .20f * sin(u * 12f - time * 2.05f + phase) +
            .12f * sin(u * 25f + time * 2.8f - phase) +
            .055f * sin(u * 57f - time * 3.7f)
    } else 0f
    return (.51f + .6f * corner * corner + wave + tooth + undercut).coerceIn(.11f, 1.4f)
}

internal fun edgePoint(edge: Int, u: Float, inset: Float, w: Float, h: Float): Offset = when (edge) {
    0 -> Offset(u * w, inset)
    1 -> Offset(w - inset, u * h)
    2 -> Offset((1f - u) * w, h - inset)
    else -> Offset(inset, (1f - u) * h)
}

internal fun outward(edge: Int) = when (edge) {
    0 -> Offset(0f, -1f)
    1 -> Offset(1f, 0f)
    2 -> Offset(0f, 1f)
    else -> Offset(-1f, 0f)
}

internal fun coverFallOffset(age: Float, distance: Float) = distance * age * age

/** The sensors already give screen-space axes (including landscape). Keep gentle
 * page-down motion if the display is flat, without drowning out side or inverted tilt. */
internal fun coverGravity(x: Float, y: Float): Offset {
    val strength = hypot(x, y)
    val fallback = (.30f - strength).coerceAtLeast(0f) * 1.5f
    return Offset(x, y + fallback)
}

/** The same coordinate frame is used to clip the old/new covers and time each edge release. */
internal class ErosionAxes(gravity: Offset) {
    private val direction = if (gravity.getDistance() > .05f) gravity / gravity.getDistance() else Offset(0f, 1f)
    private val across = Offset(direction.y, -direction.x)
    private val span = abs(direction.x) + abs(direction.y)
    fun coordinates(p: Offset, w: Float, h: Float): Offset {
        val x = p.x / w - .5f
        val y = p.y / h - .5f
        return Offset(.5f + (x * across.x + y * across.y) / span,
                      .5f + (x * direction.x + y * direction.y) / span)
    }
    fun point(u: Float, v: Float, w: Float, h: Float): Offset {
        val p = (across * (u - .5f) + direction * (v - .5f)) * span
        return Offset((.5f + p.x) * w, (.5f + p.y) * h)
    }
}

internal class CoverErosionPainter {
    private val silhouette = Path()
    private val sweep = Path()
    private val grainMarkers = Path()
    private var lastRim: RimKey? = null
    private data class RimKey(val w: Float, val h: Float, val band: Float, val cell: Float, val a: Int, val b: Int, val time: Float, val change: Float)

    fun DrawScope.paint(
        from: FallInk?, to: FallInk?, change: Float, time: Float, shedding: Boolean,
        strength: Float, filter: ColorFilter?, mark: Boolean, fallSpace: Float = 20.dp.toPx(),
        gravity: Offset = Offset(0f, 1f), sweepGravity: Offset = gravity, backdrop: Color? = null,
    ) {
        val w = size.width
        val h = size.height
        val band = (size.minDimension * .06f).coerceIn(6.dp.toPx(), 18.dp.toPx())
            .coerceAtMost(size.minDimension * .15f)
        val cell = max(1f, density.roundToInt().toFloat())
        val morph = change < 1f
        val axes = if (morph) ErosionAxes(sweepGravity) else null
        val firstSeed = from?.seed ?: to?.seed ?: 0
        val lastSeed = to?.seed ?: firstSeed
        val motion = time
        fun depth(edge: Int, u: Float, phase: Float = motion): Float {
            val a = erosionDepth(firstSeed, edge, u, phase)
            val b = if (firstSeed == lastSeed) a else erosionDepth(lastSeed, edge, u, phase)
            return band * (a + (b - a) * change)
        }

        val rim = RimKey(w, h, band, cell, firstSeed, lastSeed, motion, change)
        if (rim != lastRim) {
            lastRim = rim
            silhouette.rewind()
            // The corner endpoints are inset along the tangent as well; a single closed path gives four
            // joined, cut corners, rather than a rectangular mask over four separate fades.
            for (edge in 0..3) {
                val tangent = if (edge % 2 == 0) w else h
                val inset = band * .83f / tangent
                for (i in 0..EdgeSteps) {
                    val u = inset + i.toFloat() / EdgeSteps * (1f - 2f * inset)
                    val p = edgePoint(edge, u, depth(edge, u), w, h)
                    if (edge == 0 && i == 0) silhouette.moveTo(p.x, p.y)
                    else silhouette.lineTo(p.x, p.y)
                }
            }
            silhouette.close()
            // Persistent, anchored beads move with the continuous contour, while their
            // neck stretches a little. Keep sub-pixel positions; snapping the path after
            // rounding time was causing a visible stall-and-jump even on fast frames.
            for (edge in 0..3) for (i in 1 until EdgeSteps * 2) {
                val u = i / (EdgeSteps * 2f)
                val n = edge * 761 + i * 97 // attachment sites persist while the artwork changes
                if (u < .065f || u > .935f || inkHash(n) > .55f) continue
                val r = cell * (.50f + .67f * inkHash(n + 1))
                val pulse = .5f + .5f * sin(motion * (1.15f + inkHash(n + 3)) + inkHash(n + 2) * Tau)
                val stretch = r * (.33f + .48f * pulse)
                val d = depth(edge, u)
                val p = edgePoint(edge, u, (d - stretch).coerceAtLeast(r), w, h)
                // The body and bead use the same real image as their ink source.
                silhouette.addOval(Rect(p.x - r, p.y - r, p.x + r, p.y + r), Path.Direction.Clockwise)
                if (inkHash(n + 5) < .42f) {
                    val fleck = edgePoint(edge, u, (d - r * (2.1f + .65f * pulse)).coerceAtLeast(cell * .36f), w, h)
                    val fr = r * .42f
                    silhouette.addOval(Rect(fleck.x - fr, fleck.y - fr, fleck.x + fr, fleck.y + fr), Path.Direction.Clockwise)
                }
            }
        }

        clipPath(silhouette) {
            if (!morph) to?.let { drawArt(it, filter, mark) }
            else if (axes != null) {
                // Complementary clips rather than alpha-blending two rectangles: the actual
                // page shows through whenever there is no picture on this side of the front.
                sweep.rewind()
                val start = axes.point(-.05f, -1f, w, h)
                sweep.moveTo(start.x, start.y)
                for (i in 0..32) {
                    val u = -.05f + i / 32f * 1.1f
                    val p = axes.point(u, erosionFront(change, u, firstSeed, time), w, h)
                    sweep.lineTo(p.x, p.y)
                }
                val end = axes.point(1.05f, -1f, w, h)
                sweep.lineTo(end.x, end.y)
                sweep.close()
                if (from != null) clipPath(sweep, ClipOp.Difference) { drawArt(from, filter, mark) }
                if (to != null) clipPath(sweep) { drawArt(to, filter, mark) }
            }
        }

        grainMarkers.rewind()
        clipPath(silhouette, ClipOp.Difference) {
            // Near the live rim the grains have its colour and are the size of an ink dot. Initial
            // positions come from the same contour (at birth), then drift and accelerate downwards.
            if (shedding && to != null) {
                val count = (84 * strength).toInt().coerceIn(12, 150)
                for (i in 0 until count) {
                    val n = lastSeed + i * 97
                    val life = .62f + inkHash(n + 3) * .64f
                    val age = (time / life + inkHash(n + 7)).mod(1f)
                    val cycle = floor(time / life + inkHash(n + 7)).toInt()
                    val birth = n + cycle * 13007
                    val edge = (inkHash(birth + 1) * 4).toInt().coerceIn(0, 3)
                    val u = .055f + .89f * inkHash(birth + 2)
                    val d = depth(edge, u, max(0f, time - age * life))
                    val p = edgePoint(edge, u, d, w, h)
                    val coord = axes?.coordinates(p, w, h)
                    val art = if (coord != null && coord.y > erosionFront(change, coord.x, firstSeed, time)) from ?: continue else to
                    val drift = outward(edge) * (age * band * (1.7f + inkHash(birth + 4)))
                    val fall = gravity * coverFallOffset(age, band * (1.8f + 2f * inkHash(birth + 9)))
                    val grain = cell * ((1.5f + inkHash(birth + 12)) * (1f - age * .65f))
                    val fade = ((.94f - age) / .19f).coerceIn(0f, 1f)
                    if (fade > 0f) drawGrain(art, p, p + drift + fall, grain * fade, mark, fallSpace, filter, backdrop)
                }
            }
            // A separate short burst follows the same falling front even with ambient particles off.
            if (axes != null && from != null) for (i in 0 until 64) {
                val n = firstSeed + i * 521
                val edge = i % 4
                val u = .04f + .92f * inkHash(n)
                val p = edgePoint(edge, u, erosionDepth(firstSeed, edge, u, motion) * band, w, h)
                val coord = axes.coordinates(p, w, h)
                val release = (coord.y - erosionFront(0f, coord.x, firstSeed, 0f)) / 1.26f + inkHash(n + 7) * .05f
                val age = (change - release) / .27f
                if (age !in 0f..0.96f) continue
                val fall = gravity * coverFallOffset(age, band * (4f + inkHash(n + 1) * 3f))
                val at = p + outward(edge) * (band * age * (1f + inkHash(n + 5))) + fall
                val grain = cell * ((1.8f + inkHash(n + 2) * 1.5f) * (1f - .7f * age))
                drawGrain(from, p, at, grain, mark, fallSpace, filter, backdrop)
            }
            if (mark) drawPath(grainMarkers, TonerMarker, blendMode = BlendMode.DstIn)
        }
    }

    private fun DrawScope.drawArt(art: FallInk, filter: ColorFilter?, mark: Boolean) {
        drawImage(art.image, art.crop.first, art.crop.second, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            colorFilter = filter, filterQuality = FilterQuality.Medium)
        // Keep the original one-bit toner bypass only where we drew opaque artwork, never over
        // untouched page pixels (including transparent PNGs and the holes in the fringe).
        if (mark && art.opaque) drawRect(TonerMarker, blendMode = BlendMode.DstIn)
    }

    private fun DrawScope.drawGrain(art: FallInk, source: Offset, at: Offset, diameter: Float, mark: Boolean, fallSpace: Float, filter: ColorFilter?, backdrop: Color?) {
        // Let a grain shrink before it reaches the bottom of its cover well, even on compact layouts.
        val edge = 25.dp.toPx()
        val clearance = minOf(at.x + edge, size.width + edge - at.x, at.y + edge, size.height + fallSpace - at.y)
        val d = diameter * (clearance / 7.dp.toPx()).coerceIn(0f, 1f)
        if (d < 1f) return
        val color = art.color(source.x / size.width, source.y / size.height)
        if (color.alpha < .95f) return
        val box = Size(d, d)
        val p = at - Offset(d * .5f, d * .5f)
        // A grain over still-printed artwork would apply the one-bit marker twice. Do not
        // draw it there: the image is that grain's continuation until it clears the rim.
        val visible = if (backdrop == null) color else separateDetachedInk(color, backdrop,
            ((at - source).getDistance() / 5.dp.toPx()).coerceIn(0f, 1f))
        drawRect(visible, p, box, colorFilter = filter)
        if (mark) grainMarkers.addRect(Rect(p, box), Path.Direction.Clockwise)
    }
}

internal fun erosionFront(progress: Float, x: Float, seed: Int, time: Float): Float {
    val phase = seed.mod(32).toFloat()
    val travel = progress * Tau
    val wave = .061f * sin(x * 13f + phase + travel * .65f) +
        .027f * sin(x * 31f - travel * .87f + time * 1.7f + phase)
    return progress * 1.26f - .13f + wave
}

private val TonerMarker = Color.Black.copy(alpha = 254f / 255f)


// Preserve the sampled colour at birth and for already legible pigments. A tiny
// shift toward ink (or light on dark paper) is visible only once the grain is free.
internal fun separateDetachedInk(color: Color, paper: Color, separation: Float): Color {
    fun tone(c: Color) = .299f * c.red + .587f * c.green + .114f * c.blue
    fun smooth(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    val base = tone(paper)
    val match = 1f - smooth((abs(tone(color) - base) - .015f) / .125f)
    val step = .15f * match * smooth(separation)
    if (step == 0f) return color
    val to = if (base >= .5f) 0f else 1f
    return color.copy(red = color.red + (to - color.red) * step,
        green = color.green + (to - color.green) * step, blue = color.blue + (to - color.blue) * step)
}
