package ink.music.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.media.ImageReader
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The player cover's shader, run by Skia on the CPU: the worn edge cuts the picture (never paints paper), it
 * changes with time, the marker only lands on the picture, the old cover falls the way gravity points, and the shed
 * grains carry the picture's colours; the soft edge (封面粒子) keeps the middle whole, rounds the corners and flows out
 * into the corona as one layer of grains, and the corona draws back into the cover when the music stops; a cover still arriving sheds nothing ahead of its front (no outline of the part not there yet); the framed (hard) cover is
 * its whole square; and 3D 沙盘's grains are the picture until they let go, then fall in perspective.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverErosionShaderTest {
    /**
     * The lookup tables' 24-bit values are put together below 1. On GPUs that keep a half in 16 bits, a byte of one times
     * 65536 is infinite, and the cover went to one flat colour (tablets, 12-21): nothing here can run such a GPU, so the
     * shader is held to the way that is safe on them.
     */
    @Test
    fun tablesAreReadWithoutLeavingSixteenBits() {
        val code = EROSION_SKSL.lines().joinToString("\n") { it.substringBefore("//") }
        assertTrue("65536.0 only divides", Regex("""\*\s*(65536|16777216)""").find(code) == null)
        assertEquals(2, Regex("""unpack24\((rimT|ragT)\.eval\(""").findAll(code).count())
        assertEquals("every read of a table goes through unpack24", 2, Regex("""(rimT|ragT)\.eval\(""").findAll(code).count())
        // the same number as before wherever the maths is exact, for every kind of byte
        for (v in listOf(0, 1, 255, 256, 65535, 65536, 8388608, 11184810, 16777215)) {
            val (r, g, b) = Triple(v shr 16, (v shr 8) and 255, v and 255)
            assertEquals(v / 16777216f, b / 16777216f + g / 65536f + r / 256f, 0f)
        }
    }

    private val side = 80f
    private val off = 24f             // the box sits here in the 128 px render
    private val band = 10f
    private val cell = 2f
    private val red = Color.rgb(200, 40, 30)
    private val blue = Color.rgb(30, 60, 190)

    private fun solid(c: Int): Shader {
        val b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(c) }
        return BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(side / 16f, side / 16f) })
        }
    }

    private data class Setup(
        val flow: Float = 0f, val pass: Float = 0f, val mark: Float = 0f,
        val tr: FloatArray = floatArrayOf(0f, 0f, 1f, 0f), val gdir: FloatArray = floatArrayOf(0f, 1f),
        val corona: Float = 0f, val time: Float = 3f, val old: Int? = null,
        val softness: Float = 1f,
        val style: Float = 0f, val inset: Float = 10f, val bloom: Float = 1f, val frameRound: Float = 0f,
        val sand: Float = 0f, val fall3: FloatArray = floatArrayOf(0f, 1f, 0f),
        val core: Float = CORE, val spread: Float = SPREAD, val rounding: Float = ROUNDING, val cellPx: Float = 2f,
        val bandPx: Float = 10f, val seedB: Float = 3.25f, val paper: Int = Color.rgb(220, 219, 219),
        val lean: FloatArray = floatArrayOf(0f, 2f), val push: FloatArray = floatArrayOf(0f, 0f), val softPace: Float = 1f,
        val swell: Float = 1f, val fine: Float = 1f, val squareP: Float = 2f,
        // (the app's: round the soft edge its own tilt, keep and tone; round a frame the corona's)
        val leanPow: Float = if (style == 1f) SOFT_LEAN_POW else 1.3f, val upKeep: Float = if (style == 1f) SOFT_UP_KEEP else 1f,
        val toneC: Float = if (style == 1f) SOFT_TONE_C else .3f,
        /** The picture in stripes across (4 px of [newColor], 4 of blue) instead of one colour. */
        val stripes: Boolean = false,
        /** Drawn by the program specialised to it (erosionSource), not the general one. */
        val special: Boolean = false,
    ) {
        /** 柔边轮廓 方正 (the app's default): its swells and corners. */
        fun square() = copy(swell = SQUARE_SWELL, fine = SQUARE_FINE, squareP = SQUARE_P)
    }

    private fun striped(c: Int): Shader {
        val b = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        for (y in 0 until 80) for (x in 0 until 80) b.setPixel(x, y, if ((y / 4) % 2 == 0) c else blue)
        return BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    private fun shader(s: Setup, newColor: Int = red): RuntimeShader {
        val src = if (s.special) erosionSource(s.style == 1f, s.sand > .5f, s.mark > .5f, s.pass) else EROSION_SKSL
        return RuntimeShader(src).apply { setUp(this, s, newColor, src) }
    }

    private fun setUp(sh: RuntimeShader, s: Setup, newColor: Int, src: String) = sh.apply {
        // (a program specialised to them has these as constants)
        fun opt(name: String, v: Float) { if (src.contains("uniform float $name;")) setFloatUniform(name, v) }
        setFloatUniform("size", side, side)
        setFloatUniform("cell", s.cellPx)
        setFloatUniform("band", s.bandPx)
        setFloatUniform("flow", s.flow)
        setFloatUniform("erode", 1f)
        setFloatUniform("softness", s.softness)
        opt("style", s.style)
        setFloatUniform("core", s.core)
        setFloatUniform("spread", s.spread)
        setFloatUniform("rounding", s.rounding)
        setFloatUniform("seeds", 11.5f, s.seedB)
        RagTable().apply(ink.music.ui.theme.AgslInputs(this), 11.5f, s.bandPx, side, s.cellPx)
        if (s.style == 1f) RimTable().apply(ink.music.ui.theme.AgslInputs(this), 11.5f, s.seedB, side, s.cellPx, s.core, s.rounding, s.spread) else RimTable().none(ink.music.ui.theme.AgslInputs(this))
        setInputShader("artA", solid(s.old ?: newColor))
        setInputShader("artB", if (s.stripes) striped(newColor) else solid(newColor))
        setInputShader("fibre", solid(Color.WHITE))
        setFloatUniform("surface", 0f)
        setFloatUniform("cm", FloatArray(16) { if (it % 5 == 0) 1f else 0f })
        setFloatUniform("co", 0f, 0f, 0f, 0f)
        setColorUniform("bg", Color.rgb(236, 235, 230))
        setColorUniform("paper", s.paper)
        setColorUniform("tint", Color.rgb(20, 20, 20))
        opt("mark", s.mark)
        setFloatUniform("marks", 1f, 1f)
        opt("pass", s.pass)
        setFloatUniform("tr", s.tr[0], s.tr[1], s.tr[2], s.tr[3])
        setFloatUniform("gdir", s.gdir[0], s.gdir[1])
        setFloatUniform("fall", 1900f, side * .5f + 20f, 0f, band * 1.1f)
        setFloatUniform("room", 20f)
        opt("sand", s.sand)
        setFloatUniform("fall3", s.fall3[0], s.fall3[1], s.fall3[2], side * 1.6f)
        setFloatUniform("sandReach", sandReach(s.tr[1], 1900f, s.fall3[0], s.fall3[1], s.fall3[2], side, s.cellPx))
        setFloatUniform("corona", s.corona)
        val inset = s.inset
        setFloatUniform("frame", inset, inset, side - inset, side - inset); setFloatUniform("lead", 0f); setFloatUniform("speed", 1f)
        setFloatUniform("softPace", s.softPace)
        setFloatUniform("outline", s.swell, s.fine)
        setFloatUniform("squareP", s.squareP)
        setFloatUniform("upKeep", s.upKeep)
        setFloatUniform("toneC", s.toneC)
        setFloatUniform("frameRound", s.frameRound)
        setFloatUniform("bloom", s.bloom)
        setFloatUniform("boxGeo", side * .5f, side * .5f, side * .5f - inset, side * .5f - inset)
        val reach = 40f
        val lanes = Math.round(6.2831853f * (side / 2f - inset) / (s.cellPx * 1.6f)).toFloat()
        setFloatUniform("pre", 1f / reach, s.cellPx * 1.6f, 6.2831853f / lanes, 1.5f)
        setFloatUniform("time", s.time)
        setFloatUniform("reach", reach)
        setFloatUniform("lanes", lanes)
        setFloatUniform("lean", s.lean[0], s.lean[1])
        setFloatUniform("leanPow", s.leanPow)
        setFloatUniform("push", s.push[0], s.push[1])
    }

    /** One render: [under] the page (null: transparent), then the colour pass, then (marking) the marker pass. */
    private fun render(s: Setup, under: Int? = null, newColor: Int = red): IntArray = renderHw { cv ->
        if (under != null) cv.drawColor(under)
        cv.translate(off, off)
        cv.drawRect(-off, -off, SIZE - off, SIZE - off, Paint().apply { shader = shader(s.copy(pass = 0f), newColor) })
        if (s.mark > .5f) cv.drawRect(-off, -off, SIZE - off, SIZE - off,
            Paint().apply { shader = shader(s.copy(pass = 1f), newColor); xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
    }

    private fun at(px: IntArray, x: Int, y: Int) = px[(y + off.toInt()) * SIZE + x + off.toInt()]
    /** The leaving cover's blue, as it is or (a grain come away from it) a little darker or lighter. */
    private fun isOld(c: Int) = Color.alpha(c) > 0 && Color.blue(c) > Color.red(c) + 40
    private fun inBox(x: Int, y: Int) = x in 0 until side.toInt() && y in 0 until side.toInt()

    @Test fun wornEdgeCutsThePictureAndNeverPaintsPaper() {
        val px = render(Setup())
        var holes = 0
        for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
            val c = at(px, x, y)
            if (!inBox(x, y)) { assertEquals("nothing outside the cover at ($x,$y)", 0, Color.alpha(c)); continue }
            assertTrue("each pixel is the picture or untouched at ($x,$y): ${Integer.toHexString(c)}", c == red || Color.alpha(c) == 0)
            if (Color.alpha(c) == 0) holes++
        }
        assertEquals("the middle is the picture", red, at(px, 40, 40))
        assertTrue("the edge wears away ($holes holes)", holes > 300)
        // within a grain of the box's edge nearly all is page, deep inside none of it
        var outer = 0; var deep = 0
        for (i in 0 until side.toInt()) { if (Color.alpha(at(px, i, 0)) == 0) outer++; if (Color.alpha(at(px, i, 34)) == 0 && i in 34..46) deep++ }
        assertTrue("the outermost row is mostly gone ($outer)", outer > side * .7f)
        assertEquals("deep inside nothing is gone", 0, deep)
    }

    @Test fun edgeChangesShapeOverTimeButNotInside() {
        val a = render(Setup(flow = 0f)); val b = render(Setup(flow = 6f))
        var changed = 0
        for (y in 0 until side.toInt()) for (x in 0 until side.toInt()) {
            val d = minOf(minOf(x, side.toInt() - 1 - x), minOf(y, side.toInt() - 1 - y))
            if (at(a, x, y) != at(b, x, y)) { changed++; assertTrue("only the edge changes (d=$d)", d < band * 3.05f) }
        }
        assertTrue("the worn edge moves ($changed pixels)", changed > 150)
    }

    /** The sides stay straight (only the grains in the soft edge change); 柔边 widens the soft edge. */
    @Test fun sidesStayStraightAndSoftnessWidensTheEdge() {
        val big = 1200f; val b = 60f; val c = 3f
        // along the top edge, the picture's share of the outer 3 bands, window by window: the line's depth there
        fun spread(flow: Float): Float {
            val depths = (0 until 20).map { wi ->
                var on = 0; var all = 0
                for (y in 0 until (3 * b).toInt() step 2) for (x in 200 + wi * 40 until 240 + wi * 40 step 2) {
                    all++; if (ErosionMask.present(x + .5f, y + .5f, big, 3.25f, b, c, 1f, flow = flow)) on++
                }
                3 * b * (1f - on.toFloat() / all)
            }
            val m = depths.average().toFloat()
            return kotlin.math.sqrt(depths.map { (it - m) * (it - m) }.average().toFloat())
        }
        for (flow in listOf(0f, 7f, 23f)) {
            val straight = spread(flow)
            assertTrue("straight sides at flow $flow (spread ${straight / b} bands)", straight < .12f * b)
        }
        fun deepestHole(softness: Float): Int = (0 until (4 * b).toInt()).last { y ->
            (200 until 1000 step 3).any { x -> !ErosionMask.present(x + .5f, y + .5f, big, 3.25f, b, c, softness) } }
        assertTrue("a wider soft edge reaches further in", deepestHole(.5f) + b < deepestHole(2f))
    }

    @Test fun markerLandsOnlyOnThePicture() {
        // (the worn edge, and the soft edge with its rounded corners: the marker pass's shortcut in the middle must not
        // reach into them)
        for (style in listOf(0f, 1f)) {
            val plain = render(Setup(style = style), under = Color.WHITE)
            val px = render(Setup(style = style, mark = 1f), under = Color.WHITE)
            var marked = 0
            for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
                val a = Color.alpha(at(px, x, y))
                if (at(plain, x, y) == red) { assertEquals("picture pixels carry the marker at ($x,$y), style $style", 254, a); marked++ }
                else assertEquals("the page keeps its alpha at ($x,$y), style $style", 255, a)
            }
            assertTrue(marked > 3000)
        }
    }

    @Test fun oldCoverCrumblesTheWayGravityPoints() {
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / (.9f * .68f)
        // half way: the new cover above the front, the old one below it
        val mid = render(Setup(tr = floatArrayOf(1f, .9f * .34f, speed, start), old = blue))
        fun count(px: IntArray, color: Int, ys: IntRange, xs: IntRange = 0 until side.toInt()) = ys.sumOf { y -> xs.count { x -> at(px, x, y).let { if (color == blue) isOld(it) else it == color } } }
        assertTrue("new cover on top", count(mid, red, 0..10) > count(mid, blue, 0..10) * 2)
        assertTrue("old cover below", count(mid, blue, 56..68) > count(mid, red, 56..68) * 4)
        // later: crumbs of the old cover over the new one and falling out below the box
        val late = render(Setup(tr = floatArrayOf(1f, .9f * .62f, speed, start), old = blue))
        val crumbsBelow = (side.toInt() until side.toInt() + 20).sumOf { y -> (0 until side.toInt()).count { x -> isOld(at(late, x, y)) } }
        assertTrue("old grains fall out below the cover ($crumbsBelow)", crumbsBelow > 4)
        // sideways gravity: the new cover comes in from the left
        val side2 = render(Setup(tr = floatArrayOf(1f, .9f * .34f, speed, start), gdir = floatArrayOf(1f, 0f), old = blue))
        val left = count(side2, red, 0 until side.toInt(), 12..24); val right = count(side2, blue, 0 until side.toInt(), 56..68)
        assertTrue("sideways: new on the left ($left), old on the right ($right)", left > 200 && right > 200)
    }

    /** 碎裂下落 without 3D 沙盘: the front is torn unevenly, and not one profile sliding down: it changes as it goes. */
    @Test fun theFrontIsTornAndChangesOnItsWay() {
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / .68f
        // where the old cover is whole again, column by column (up from the bottom to the first pixel that is not its own)
        fun front(t: Float): FloatArray {
            val px = render(Setup(style = 2f, tr = floatArrayOf(1f, t, speed, start), old = blue))
            return FloatArray(side.toInt()) { x -> (side.toInt() - 1 downTo 0).firstOrNull { at(px, x, it) != blue }?.toFloat() ?: -1f }
        }
        fun FloatArray.level() = average().toFloat().let { m -> FloatArray(size) { this[it] - m } }
        fun rough(a: FloatArray) = kotlin.math.sqrt(a.map { it * it }.average()).toFloat()
        val early = front(.3f).level(); val late = front(.42f).level()
        for (f in listOf(early, late)) {
            assertTrue("torn: ${rough(f)} px", rough(f) > band * .35f)
            assertTrue("deep and shallow: ${f.max() - f.min()} px", f.max() - f.min() > band * 1.4f)
        }
        val change = rough(FloatArray(early.size) { early[it] - late[it] })
        assertTrue("it changes on its way: $change px", change > 2f)
    }

    /** What stays behind on the new cover, then falls: plenty of it, seen against the picture, in grains of one [cell]. */
    @Test fun crumbsStayBehindInSingleGrains() {
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / .68f
        val px = render(Setup(style = 2f, tr = floatArrayOf(1f, .42f, speed, start), old = blue))
        val rows = 20..40           // the front has passed here a moment ago
        val grains = rows.sumOf { y -> (0 until side.toInt()).count { x -> isOld(at(px, x, y)) } }
        val share = grains / (rows.count() * side)
        assertTrue("a good many ($share)", share in .05f..0.45f)
        // blue (.26) on red (.34) could hardly be told apart: they have been taken lighter
        fun lum(c: Int) = (.299f * Color.red(c) + .587f * Color.green(c) + .114f * Color.blue(c)) / 255f
        val seen = rows.flatMap { y -> (0 until side.toInt()).map { x -> at(px, x, y) } }.filter { isOld(it) }.map { lum(it) }.average()
        assertTrue("they stand out from the picture they lie on ($seen on ${lum(red)})", seen > lum(red) + .15f)
        // across, every grain fills its column of [cell] px and no more
        for (y in rows) for (i in 0 until side.toInt() / 2) assertEquals("a grain is a cell wide at (${i * 2}, $y)", isOld(at(px, i * 2, y)), isOld(at(px, i * 2 + 1, y)))
    }

    /** Falling out over the soft edge, the old cover's grains change their tone little by little, not at the box's edge. */
    @Test fun crumbsDrawNoLineAlongTheBox() {
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / .68f
        fun lum(c: Int) = (.299f * Color.red(c) + .587f * Color.green(c) + .114f * Color.blue(c)) / 255f
        val frames = (0..5).map { render(Setup(style = 1f, tr = floatArrayOf(1f, .56f + .03f * it, speed, start), old = blue).square()) }
        fun tone(ys: IntRange) = frames.flatMap { px -> ys.flatMap { y -> (12 until 68).map { x -> at(px, x, y) } } }.filter { isOld(it) }.map { lum(it) }
        val inside = tone(side.toInt() - 2 until side.toInt()); val outside = tone(side.toInt() until side.toInt() + 2)
        assertTrue("enough of them (${inside.size}, ${outside.size})", inside.size >= 30 && outside.size >= 30)
        assertEquals("the same tone either side of the box's edge", inside.average(), outside.average(), .06)
    }

    /** The soft edge's own ink crumbles as the rest does: left out of it, the box stood out as a band with no old grains. */
    @Test fun theSoftEdgeCrumblesWithTheCover() {
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / .68f
        // (just above the front as it comes down: what is old there is a grain left behind or falling)
        val frames = (0..5).map { .34f + .03f * it }.map { t ->
            val front = (speed * t - start + side * .5f).toInt()
            render(Setup(style = 1f, tr = floatArrayOf(1f, t, speed, start), old = blue).square()) to (front - 34 until front - 18)
        }
        fun share(vararg xs: IntRange): Double = frames.flatMap { (px, ys) -> ys.flatMap { y -> xs.flatMap { r -> r.map { x -> at(px, x, y) } } } }
            .filter { Color.alpha(it) > 0 }.let { on -> on.count { isOld(it) }.toDouble() / on.size }
        val w = side.toInt()
        val inside = share(0 until 8, w - 8 until w); val outside = share(-8 until 0, w until w + 8)
        assertTrue("as many old grains past the box as in it ($inside, $outside)", inside > .05 && outside > .5 * inside && outside < 2 * inside)
    }

    @Test fun shedGrainsCarryThePicturesColour() {
        val px = render(Setup(corona = 1f))
        var grains = 0
        for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
            if (inBox(x, y)) continue
            val c = at(px, x, y)
            if (Color.alpha(c) < 8) continue
            grains++
            // (premultiplied: the ratios hold whatever the grain's alpha)
            assertTrue("a grain is the picture's red, not ink or paper: ${Integer.toHexString(c)}",
                Color.red(c) > 2 * Color.green(c) && Color.red(c) > 2 * Color.blue(c))
        }
        assertTrue("the cover sheds grains ($grains)", grains > 20)
    }

    @Test fun stillMaskMatchesTheShaderAtRest() {
        for (softness in listOf(1f, 1.6f, .6f)) {
            val px = render(Setup(softness = softness))
            var differ = 0
            for (y in 0 until side.toInt()) for (x in 0 until side.toInt()) {
                val gpu = Color.alpha(at(px, x, y)) != 0
                val cpu = ErosionMask.present(x + .5f, y + .5f, side, 3.25f, band, cell, softness)
                if (gpu != cpu) differ++
            }
            assertTrue("the pre-13 mask is the same wear (soft $softness: $differ differ)", differ < 40)
        }
    }

    /**
     * 封面粒子's soft edge: whole inside the core (its corners rounded); from there out to the end of the spread (part of
     * it past the box) the picture thins into grains, hardly at first and more and more outwards; round the corners it
     * thins on a curve, so a corner is barer than a side at the same depth.
     */
    @Test fun softEdgeKeepsTheMiddleAndRoundsTheCorners() {
        val a = render(Setup(style = 1f))
        var outside = 0
        for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
            val c = at(a, x, y)
            assertTrue("each pixel is the picture or untouched at ($x,$y)", c == red || Color.alpha(c) == 0)
            val d = minOf(minOf(x, side.toInt() - 1 - x), minOf(y, side.toInt() - 1 - y))
            if (d >= CORE + ROUNDING + 1) assertEquals("whole inside the core at ($x,$y)", red, c)
            if (!inBox(x, y) && c == red) outside++
            // never further out than it reaches past the box (where the outline lies furthest out)
            val out = maxOf(maxOf(-x, x - side.toInt() + 1), maxOf(-y, y - side.toInt() + 1))
            if (out > ink.music.ui.theme.LegacyCorona.SOFT_TAIL * SPREAD - CORE + 2) assertEquals("nothing past its reach at ($x,$y)", 0, Color.alpha(c))
        }
        assertTrue("the edge reaches a little past the box ($outside)", outside > 30)
        // thick by the whole picture, thinning outwards
        fun share(d: Int) = (16 until 64).count { x -> at(a, x, d) == red }
        println("soft edge's grains by depth (of 48): " + (CORE.toInt() - 1 downTo -14).joinToString(" ") { "$it:${share(it)}" })
        assertTrue("thinning outwards (${share(CORE.toInt() - 1)} vs ${share(-3)} vs ${share(-13)})",
            share(CORE.toInt() - 1) > share(-3) && share(-3) > 2 * share(-13))
        assertTrue("hardly thinned at all next to the whole part (${share(CORE.toInt() - 1)} of 48)", share(CORE.toInt() - 1) >= 44)
        // the box's four corners (5 px squares) against the middles of its four sides, as deep in
        val n = side.toInt() - 1
        var corners = 0; var sides = 0
        for (i in 0..4) for (j in 0..4) for ((x, y) in listOf(i to j, n - i to j, i to n - j, n - i to n - j)) if (at(a, x, y) == red) corners++
        for (i in 30 until 50) for (j in 0..4) for ((x, y) in listOf(i to j, i to n - j, j to i, n - j to i)) if (at(a, x, y) == red) sides++
        assertTrue("the corners thin out round, barer than the sides ($corners of 100 vs $sides of 400)", corners * 4 * 1.3f < sides)
    }

    /**
     * The soft edge and the corona are one layer of grains flowing out (no line between grains that stand and grains
     * that go): by the whole picture they hardly move (a pixel there seldom changes: no paper flickers through the
     * picture), further out more and more, the corona's grains faster still; the whole part never changes; with the
     * clock stopped (paused) nothing moves.
     */
    @Test fun softEdgeFlowsOutIntoTheCorona() {
        val inset = .67f
        fun frame(t: Float) = render(Setup(style = 1f, corona = 1f, inset = inset, frameRound = ROUNDING + CORE - inset, time = t))
        val frames = (0 until 8).map { frame(3f + it / 30f) }
        // by depth below the box's top edge (the middle of the side): changes per pixel per frame
        fun rate(ds: IntRange): Float {
            var changed = 0; var n = 0
            for (i in 0 until frames.size - 1) for (d in ds) for (x in 20 until 60) {
                n++; if (at(frames[i], x, d) != at(frames[i + 1], x, d)) changed++
            }
            return changed / n.toFloat()
        }
        val whole = rate(CORE.toInt() + 1 until CORE.toInt() + 12)
        val inner = rate(CORE.toInt() - 3 until CORE.toInt())
        val outer = rate(-12 until -4)
        val corona = rate(-24 until -16)
        println("changes per pixel per frame: whole %.3f, inner %.3f, outer %.3f, corona %.3f".format(whole, inner, outer, corona))
        assertEquals("the whole part never changes", 0f, whole)
        assertTrue("by the whole picture the grains hardly move ($inner)", inner < .06f)
        assertTrue("further out they go faster ($outer vs $inner)", outer > 2f * inner)
        assertTrue("the soft edge's own grains move ($outer)", outer > .05f)
        // (the picture's grains: opaque, in its colour or turning to the grains'; the corona's show through)
        var pictureMoved = 0
        for (d in -14 until CORE.toInt()) for (x in 20 until 60) if ((Color.alpha(at(frames[0], x, d)) == 255) != (Color.alpha(at(frames[7], x, d)) == 255)) pictureMoved++
        assertTrue("the picture's grains are among them ($pictureMoved)", pictureMoved > 20)
        val a = frame(3f); val b = frame(3f)
        assertTrue("paused (the clock still), nothing moves", a.contentEquals(b))
        val later = render(Setup(style = 1f, flow = 6f))
        val still = render(Setup(style = 1f))
        var changed = 0
        for (i in 0 until SIZE * SIZE) if (later[i] != still[i]) changed++
        assertTrue("its clumps drift with the worn edge's slow clock too ($changed)", changed > 20)
    }

    /** Paused, the corona draws back into the cover (bloom 0: nothing of it); half way, it reaches half as far. */
    @Test fun coronaDrawsBackIntoTheCover() {
        val bare = render(Setup(style = 1f))
        fun grains(bloom: Float): Pair<Int, Float> {
            val px = render(Setup(style = 1f, corona = 1f, bloom = bloom, frameRound = 8f))
            var count = 0; var far = 0f
            for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
                if (px[(y + off.toInt()) * SIZE + x + off.toInt()] == bare[(y + off.toInt()) * SIZE + x + off.toInt()]) continue
                count++
                // how far out of the frame the grains are born on (inset 10)
                val dx = maxOf(10 - x, 0, x - (side.toInt() - 10)); val dy = maxOf(10 - y, 0, y - (side.toInt() - 10))
                far = maxOf(far, kotlin.math.sqrt((dx * dx + dy * dy).toFloat()))
            }
            return count to far
        }
        val (all, allFar) = grains(1f)
        val (half, halfFar) = grains(.5f)
        val (none, _) = grains(0f)
        assertEquals("drawn all the way in: only the picture's soft edge", 0, none)
        assertTrue("half way in, fewer grains ($half vs $all)", half in 1 until all)
        // (reach 40: half way, the corona's edge is at most 1.25 * .5 of where the outline lets it reach, 1.25 * 40; a
        // grain is a few px wide and drifts with the tilt)
        assertTrue("half way in, not as far out ($halfFar vs $allFar)", halfFar < allFar && halfFar <= 1.25f * .5f * 1.25f * 40f + 8f)
    }

    /**
     * 封面粒子 as the player draws it (its grains leave from just inside the box): from the whole picture out through the
     * soft edge into the corona the grains thin out evenly, with no sparser line where the one meets the other (there
     * was one at the box's edge, a pale outline between the picture's edge and its corona).
     */
    @Test fun softEdgeRunsIntoTheCoronaWithoutAGap() {
        val inset = .67f
        val n = 10
        val weight = FloatArray(30)                       // by depth below the box's top edge, -14 .. 15
        for (k in 0 until n) {
            val px = render(Setup(style = 1f, corona = 1f, inset = inset, frameRound = ROUNDING + CORE - inset, time = 3f + k * .37f))
            for (d in -14..15) for (x in 20 until 60) weight[d + 14] += Color.alpha(at(px, x, d)) / 255f
        }
        fun at(d: Int) = weight[d + 14] / (n * 40)
        println("density by depth: " + (-14..15).joinToString(" ") { "$it:%.2f".format(at(it)) })
        val edge = (-1..2).minOf { at(it) }
        val beyond = (-10..-3).maxOf { at(it) }
        assertTrue("as thick at the box's edge as further out (${"%.2f".format(edge)} vs ${"%.2f".format(beyond)})", edge >= beyond * .85f)
        assertTrue("thicker inside (${"%.2f".format(at(6))} vs ${"%.2f".format(edge)})", at(6) > edge)
    }

    /** How many soft-edge pixels lie [u] out of the whole part, over the middle 40 px of all four sides. */
    private fun sideInk(px: IntArray, u: Int): Int {
        val n = side.toInt(); val d = CORE.toInt() - u
        return (20 until 60).sumOf { i ->
            listOf(at(px, d, i), at(px, n - 1 - d, i), at(px, i, d), at(px, i, n - 1 - d)).count { Color.alpha(it) > 0 }
        }
    }

    /**
     * The soft edge's share of grains by the way out (from where it starts to thin): hardly any go at first, then more
     * and more quickly, the last few gradually (a bell's side, not a straight slope, nor a line where it ends); none past
     * one and a half spreads. Drawn, it is thick by the whole picture and thins outwards, none past its reach.
     */
    @Test fun softEdgeThinsSlowlyThenQuickly() {
        val k = ink.music.ui.theme.LegacyCorona.Companion
        val drops = (0 until 15).map { k.softKeep(it / 10f) - k.softKeep((it + 1) / 10f) }
        println("softKeep by tenths: " + (0..15).joinToString(" ") { "%.3f".format(k.softKeep(it / 10f)) })
        assertTrue("hardly any go at first (${k.softKeep(.2f)})", k.softKeep(.2f) > .95f)
        assertTrue("then more and more quickly", drops[0] < drops[2] && drops[2] < drops[4] && drops[4] < drops[6])
        assertTrue("the last few gradually", drops[13] < drops[9] && k.softKeep(1.3f) > 0f)
        assertEquals("none past one and a half spreads", 0f, k.softKeep(1.5f))
        val frames = (0 until 12).map { render(Setup(style = 1f, lean = floatArrayOf(0f, 0f), time = 3f + it * .71f)) }
        fun ink(us: IntRange) = frames.sumOf { f -> us.sumOf { sideInk(f, it) } } / (frames.size * us.count() * 160f)
        val shares = (0 until 8).map { ink(1 + 3 * it until 4 + 3 * it) }
        println("soft edge's share by the way out (3 px apart): " + shares.joinToString(" ") { "%.3f".format(it) })
        assertTrue("thick by the whole picture (${shares[0]})", shares[0] > .9f)
        for (i in 0 until 7) assertTrue("thinning outwards ($shares)", shares[i] >= shares[i + 1])
    }

    /**
     * How far the soft edge reaches changes round the cover (its outline is no rounded square): along the sides some
     * stretches reach much further than others, each cover its own way; and still it is the same from frame to frame.
     */
    @Test fun outlineIsNoRoundedSquare() {
        fun reach(seed: Float, square: Boolean = false): FloatArray {
            val frames = (0 until 10).map { val s = Setup(style = 1f, lean = floatArrayOf(0f, 0f), seedB = seed, time = 3f + it * .53f)
                render(if (square) s.square() else s) }
            val n = side.toInt()
            // per position along the four sides (12 to 67), how many grains its lane has out of the whole part
            val out = FloatArray(4 * 56)
            for (f in frames) for (i in 12 until 68) for (u in 1 until 30) {
                val d = CORE.toInt() - u
                if (d < -off.toInt()) continue
                listOf(at(f, d, i), at(f, n - 1 - d, i), at(f, i, d), at(f, i, n - 1 - d)).forEachIndexed { side, c ->
                    if (Color.alpha(c) > 0) out[side * 56 + i - 12] += 1f / frames.size
                }
            }
            // smoothed over 7 lanes (a lane alone is a handful of grains)
            return FloatArray(out.size) { j -> val sd = j / 56; val i = j % 56
                (maxOf(0, i - 3)..minOf(55, i + 3)).map { out[sd * 56 + it] }.average().toFloat() }
        }
        val a = reach(3.25f); val b = reach(41.7f)
        val lo = a.min(); val hi = a.max()
        println("grains per lane round the cover: %.1f to %.1f".format(lo, hi))
        assertTrue("some stretches reach much further than others ($lo to $hi)", hi > 1.6f * lo)
        var apart = 0f
        for (i in a.indices) apart += abs(a[i] - b[i])
        println("another cover's outline: %.1f apart a lane on average".format(apart / a.size))
        assertTrue("each cover its own way", apart / a.size > .15f * (a.average().toFloat()))
        // 方正: a square with straight sides, as far out as the middle of the swells (what is left is the grains' own chance)
        val sq = reach(3.25f, square = true)
        val sLo = sq.min(); val sHi = sq.max()
        println("方正: grains per lane round the cover: %.1f to %.1f (墨迹 %.1f to %.1f)".format(sLo, sHi, lo, hi))
        assertTrue("方正 has no swells (${sHi - sLo} vs ${hi - lo})", sHi - sLo < .3f * (hi - lo))
        assertTrue("about as far out on the whole (${sq.average()} vs ${a.average()})", abs(sq.average() - a.average()) < .2f * a.average())
    }

    /**
     * The tilt carries the soft edge's grains as it does the corona's, from the whole picture out: held upright the edge
     * sags (ink moves from above the picture to below it: the outline's own way round it, uneven already lying flat,
     * carried downwards), and on the sides its grains have drifted down. The whole part never moves.
     */
    @Test fun softEdgeSagsWithTheTilt() {
        val inset = .67f
        fun frame(lean: FloatArray) = render(Setup(style = 1f, inset = inset, frameRound = ROUNDING + CORE - inset, lean = lean))
        val flat = frame(floatArrayOf(0f, 0f)); val upright = frame(floatArrayOf(0f, 16f))
        val n = side.toInt()
        fun ink(px: IntArray, ys: IntRange) = ys.sumOf { y -> (20 until 60).count { x -> Color.alpha(at(px, x, y)) > 0 } }
        val aboveFlat = ink(flat, -22..-1); val belowFlat = ink(flat, n until n + 22)
        val above = ink(upright, -22..-1); val below = ink(upright, n until n + 22)
        println("ink above / below the box: lying flat $aboveFlat / $belowFlat, upright $above / $below")
        assertTrue("upright, less of it above ($above vs $aboveFlat flat) and more below ($below vs $belowFlat)",
            above < aboveFlat && below > belowFlat)
        // (gently: above, only a part of the drift in towards the picture counts)
        assertTrue("it hangs: below over above grows (${below / above.toFloat()} vs ${belowFlat / aboveFlat.toFloat()})",
            below / above.toFloat() > 1.2f * belowFlat / aboveFlat.toFloat())
        val whole = (CORE + ROUNDING + 1).toInt()
        for (y in whole until n - whole) for (x in whole until n - whole) assertEquals("the whole part stays at ($x,$y)", at(flat, x, y), at(upright, x, y))
        // the left side, 12 px out of the whole part: its grains are the flat edge's, moved down by about their drift
        val x = CORE.toInt() - 12
        val best = (-2..6).maxBy { dy -> (15 until 65).count { y -> (Color.alpha(at(upright, x, y)) > 0) == (Color.alpha(at(flat, x, y - dy)) > 0) } }
        println("the left side's grains, 12 px out, moved down $best px")
        assertTrue("on the sides they drift down ($best px)", best >= 1)
    }

    /** Soft-edge ink past the box over [frames]: in the corner squares (both x and y off it), and off the middle of the sides. */
    private fun cornerAndSide(frames: List<IntArray>): Pair<Float, Float> {
        val n = side.toInt(); var corner = 0; var sides = 0
        for (f in frames) for (y in -off.toInt() until n + off.toInt()) for (x in -off.toInt() until n + off.toInt()) {
            if (Color.alpha(at(f, x, y)) == 0) continue
            val ox = x < 0 || x >= n; val oy = y < 0 || y >= n
            if (ox && oy) corner++ else if ((ox && y in 20 until 60) || (oy && x in 20 until 60)) sides++
        }
        return corner / frames.size.toFloat() to sides / frames.size.toFloat()
    }

    /**
     * 柔边轮廓 方正 reads as a square: its corners filled out nearly as far as its sides reach (the corners' norm nearly a
     * square's), where 墨迹's round off.
     */
    @Test fun squareOutlineFillsItsCorners() {
        fun frames(square: Boolean) = (0 until 8).map { val st = Setup(style = 1f, lean = floatArrayOf(0f, 0f), time = 3f + it * .61f)
            render(if (square) st.square() else st) }
        val (cInk, sInk) = cornerAndSide(frames(false))
        val (cSq, sSq) = cornerAndSide(frames(true))
        // (per px of side: 4 sides of 40 px; 4 corner squares)
        println("soft edge past the box: 墨迹 corners %.0f sides %.0f (%.2f), 方正 corners %.0f sides %.0f (%.2f)".format(cInk, sInk, cInk / sInk, cSq, sSq, cSq / sSq))
        assertTrue("方正's corners fill out further than 墨迹's (${cSq / sSq} vs ${cInk / sInk})", cSq / sSq > 1.4f * (cInk / sInk))
    }

    /**
     * Past the box a soft edge's grain takes its colour from the picture a little either side of where it left (each
     * grain its own), so that a striped picture's edge runs out into mixed grains, not drawn out into streaks.
     */
    @Test fun grainsPastTheBoxAreNoStreaks() {
        var outside = 0; var other = 0
        for (k in 0 until 6) {
            val px = render(Setup(style = 1f, lean = floatArrayOf(0f, 0f), stripes = true, time = 3f + k * .43f))
            // the left side, 4 px and more past the box: a grain's colour against its own row's
            for (y in 4 until 76) for (x in -off.toInt() until -4) {
                val c = at(px, x, y)
                if (Color.alpha(c) < 128) continue
                val own = if ((y / 4) % 2 == 0) red else blue
                outside++
                if (Color.blue(c) > Color.red(c) != (Color.blue(own) > Color.red(own))) other++
            }
        }
        println("grains past the box: $other of $outside take another row's colour")
        assertTrue("drawn ($outside)", outside > 100)
        assertTrue("many take another row's colour: no streaks ($other of $outside)", other * 5 > outside)
    }

    /**
     * Round a picture as light as the paper the soft edge's grains turn the grains' colour gradually as they thin out,
     * not all at once (no grey ring round the picture): many shades between, not two.
     */
    @Test fun grainsTurnGradually() {
        val white = Color.rgb(236, 235, 230)
        val inset = .67f
        val shades = HashSet<Int>()
        var grains = 0
        for (k in 0 until 4) {
            val px = render(Setup(style = 1f, inset = inset, frameRound = ROUNDING + CORE - inset, lean = floatArrayOf(0f, 0f), time = 3f + k * .5f), newColor = white)
            for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
                val d = minOf(minOf(x, side.toInt() - 1 - x), minOf(y, side.toInt() - 1 - y))
                if (d >= CORE) continue
                val c = at(px, x, y)
                if (Color.alpha(c) < 255) continue
                grains++; shades += (.299f * Color.red(c) + .587f * Color.green(c) + .114f * Color.blue(c)).toInt() / 4
            }
        }
        println("soft edge round a paper-white picture: $grains grains in ${shades.size} shades")
        assertTrue("many shades between the picture's and the grains' (${shades.size})", shades.size >= 8)
    }

    /**
     * Held upright the soft edge sags downwards, but above the picture it is not pressed in: only a part of the drift
     * in towards the picture carries grains (above it stays about as deep as lying flat, and is pressed into no hard
     * edge), while below it hangs.
     */
    @Test fun uprightTheTopIsNotSquashed() {
        val inset = .67f
        fun frames(lean: FloatArray) = (0 until 6).map { render(Setup(style = 1f, inset = inset, frameRound = ROUNDING + CORE - inset, lean = lean, time = 3f + it * .57f).square()) }
        val flat = frames(floatArrayOf(0f, 0f)); val upright = frames(floatArrayOf(0f, 12f))
        val n = side.toInt()
        // per row above the box (and below): the share of the middle 40 px with ink
        fun row(fs: List<IntArray>, y: Int) = fs.sumOf { f -> (20 until 60).count { x -> Color.alpha(at(f, x, y)) > 0 } } / (fs.size * 40f)
        val aboveFlat = (-22..-1).sumOf { row(flat, it).toDouble() }; val above = (-22..-1).sumOf { row(upright, it).toDouble() }
        val belowFlat = (n until n + 22).sumOf { row(flat, it).toDouble() }; val below = (n until n + 22).sumOf { row(upright, it).toDouble() }
        println("upright: above %.2f (flat %.2f), below %.2f (flat %.2f) rows' worth".format(above, aboveFlat, below, belowFlat))
        assertTrue("above, still most of its depth ($above vs $aboveFlat)", above > .6 * aboveFlat && above < aboveFlat)
        assertTrue("below, it hangs ($below vs $belowFlat)", below > 1.15 * belowFlat)
        // above, from the whole part out: it thins out over about as many rows as lying flat (not pressed into an edge)
        fun thinning(fs: List<IntArray>) = (-22 until CORE.toInt()).count { row(fs, it) in .1f..0.9f }
        val wFlat = thinning(flat); val w = thinning(upright)
        println("above, rows thinning out: upright $w, flat $wFlat; " + (-22 until CORE.toInt()).joinToString(" ") { "%.2f".format(row(upright, it)) })
        assertTrue("not pressed into a hard edge ($w vs $wFlat rows)", w >= .75f * wFlat)
    }

    /**
     * Paused, the corona draws in (playing, it spreads out) from the first moment to the last, evenly: every step of
     * the way fewer grains than the step before, none much more than another.
     */
    @Test fun coronaDrawsInEvenly() {
        val inset = .67f
        val bare = render(Setup(style = 1f, inset = inset, frameRound = ROUNDING + CORE - inset).square())
        val steps = (20 downTo 0).map { it / 20f }
        // (how much of it shows: its pixels' alpha, all of them together)
        val counts = steps.map { b ->
            val px = render(Setup(style = 1f, corona = 1f, bloom = b, inset = inset, frameRound = ROUNDING + CORE - inset).square())
            px.indices.sumOf { if (px[it] != bare[it]) Color.alpha(px[it]) else 0 }
        }
        println("corona's alpha as it draws in (bloom 1 .. 0 by 20ths): $counts")
        assertTrue("it starts at once (${counts[1]} vs ${counts[0]})", counts[1] < counts[0])
        for (i in 1 until counts.size) assertTrue("fewer each step ($counts)", counts[i] <= counts[i - 1])
        val drops = (1 until counts.size).map { counts[it - 1] - counts[it] }
        assertTrue("no step much more than another ($drops)", drops.max() <= counts[0] * .16f)
        assertEquals("all in: none left", 0, counts.last())
    }

    /**
     * The programs the player draws with are the shader specialised to the cover's settings (its style, the marker,
     * the pass, 3D 沙盘 as constants): pixel for pixel the general one's, still, during a change, marked and framed.
     */
    @Test fun specialisedProgramsAreTheGeneralOnes() {
        val inset = .67f
        val soft = Setup(style = 1f, corona = 1f, inset = inset, frameRound = ROUNDING + CORE - inset)
        // (a change a third of the way: the front half across, crumbs falling)
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / (.9f * .68f)
        fun tr(t: Float) = floatArrayOf(1f, .9f * t, speed, start)
        val cases = listOf(
            soft, soft.square(), soft.copy(lean = floatArrayOf(5f, 11f), push = floatArrayOf(2f, -1f)).square(),
            soft.copy(bloom = .4f).square(),
            soft.copy(old = blue, tr = tr(.45f), gdir = floatArrayOf(.2f, .98f)).square(),
            soft.copy(old = blue, tr = tr(.45f), mark = 1f).square(),
            soft.copy(old = blue, tr = tr(.5f), sand = 1f).square(),
            Setup(corona = 1f), Setup(corona = 1f, mark = 1f), Setup(corona = 1f, old = blue, tr = tr(.4f)),
            Setup(style = 2f, corona = 1f), Setup(style = 2f, corona = 1f, old = blue, tr = tr(.5f), sand = 1f))
        for ((i, c) in cases.withIndex()) {
            val general = render(c, under = if (c.mark > 0f) Color.WHITE else null)
            val special = render(c.copy(special = true), under = if (c.mark > 0f) Color.WHITE else null)
            val differ = general.indices.count { general[it] != special[it] }
            val drawn = general.count { Color.alpha(it) != 0 }
            println("case $i: $differ of ${general.size} px differ ($drawn drawn)")
            assertTrue("case $i drawn", drawn > 1000)
            assertEquals("case $i: the specialised program's pixels are the general one's", 0, differ)
        }
    }

    /** 活跃度: the soft edge's grains flow at the setting's pace (0: they stand still; 2: twice as busy as 1). */
    @Test fun activitySetsTheSoftEdgesPace() {
        fun churn(pace: Float): Int {
            val frames = (0 until 6).map { render(Setup(style = 1f, lean = floatArrayOf(0f, 0f), softPace = pace, time = 3f + it / 30f)) }
            var changed = 0
            for (i in 0 until frames.size - 1) for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt())
                if (at(frames[i], x, y) != at(frames[i + 1], x, y)) changed++
            return changed
        }
        val still = churn(0f); val normal = churn(1f); val brisk = churn(2f)
        println("soft edge's changes over 5 frames: 活跃度 0: $still, 1: $normal, 2: $brisk")
        assertEquals("at 0 it stands still", 0, still)
        assertTrue("at 2 busier than at 1 ($brisk vs $normal)", normal > 20 && brisk > 1.4f * normal)
    }

    /**
     * A picture the colour of the paper: its soft edge's outer grains and its corona's grains still show, the grains'
     * own colour (darker than the paper), right from the box's edge out.
     */
    @Test fun grainsShowRoundAPaperColouredPicture() {
        val white = Color.rgb(236, 235, 230)
        val inset = .67f
        val px = render(Setup(style = 1f, corona = 1f, inset = inset, frameRound = ROUNDING + CORE - inset), newColor = white)
        val edge = render(Setup(style = 1f, corona = 0f, inset = inset, frameRound = ROUNDING + CORE - inset), newColor = white)
        fun lum(c: Int): Float { val a = Color.alpha(c) / 255f
            return (.299f * Color.red(c) + .587f * Color.green(c) + .114f * Color.blue(c)) / 255f / a }
        var corona = 0; var pale = 0; var toned = 0
        for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
            val c = at(px, x, y)
            if (Color.alpha(c) < 128) continue
            // (the corona's grains: where the soft edge alone has none)
            if (c != at(edge, x, y)) { corona++; if (lum(c) > .75f) pale++ }
            else if (lum(c) < .75f) toned++
        }
        assertTrue("the corona sheds ($corona)", corona > 40)
        assertEquals("none of its grains is the paper's colour ($corona grains)", 0, pale)
        assertTrue("nor all of the soft edge's thinning grains ($toned)", toned > 40)
    }

    /** 封面粒子's soft edge's grains on the CPU (LegacyCorona.Band), with the shader's settings here. */
    private fun legacyBand(still: SoftStill, g: SoftGeo, cellPx: Float, time: Float, seed: Float, fg: Int, paper: Int, pace: Float = 1f) =
        ink.music.ui.theme.LegacyCorona.Band(side, g.core, g.spread, g.rounding, g.core - g.root, cellPx, .8f * .285f * 40f / cellPx * pace,
            time, 0f, still.plain, still.w, seed, null, 0, 0f, 1f, null, 0, fg, paper, 40f)

    /** The CPU's frame: its grains (LegacyCorona's tiles), then the whole part over them (softStill). */
    private fun legacyFrame(lc: ink.music.ui.theme.LegacyCorona, still: SoftStill): IntArray = renderHw { cv ->
        cv.translate(off, off)
        androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(androidx.compose.ui.unit.Density(1f), androidx.compose.ui.unit.LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(cv), androidx.compose.ui.geometry.Size(side, side)) { lc.draw(this) }
        cv.drawBitmap(still.bitmap.asAndroidBitmap(), -still.pad, -still.pad, null)
    }

    /**
     * Before Android 13 the player draws 封面粒子 on the CPU: the whole part once a cover (softStill), the soft edge's
     * grains each frame (LegacyCorona.Band): the same grains in the same places, flowing the same way, carried the same
     * way by the tilt and the jolt, the outer ones in the grains' colour, as the shader at the same moment (its corona
     * aside, here none).
     */
    @Test fun legacySoftEdgeIsTheShaders() {
        val density = 1f
        val look = BorderlessLook()
        val cellPx = borderlessCell(look.grain, density, 1f)
        val bandPx = erosionBand(side, density)
        val g = softGeo(side, bandPx, cellPx, look.soft)
        val bg = androidx.compose.ui.graphics.Color(0xFFECEBE6)
        val fg = androidx.compose.ui.graphics.Color(0xFF141414)
        val paper = Color.rgb(Math.round((bg.red * .93f + .012f) * 255f), Math.round((bg.green * .93f + .012f) * 255f), Math.round((bg.blue * .93f + .02f) * 255f))
        val white = Color.rgb(236, 235, 230)
        // (colour, time, lean, push, 柔边轮廓 方正): upright with hardly a tilt, tilted hard, and jolted, 墨迹 and 方正
        for ((colour, time, lean, push, square) in listOf(
            listOf(red, 3f, floatArrayOf(0f, 2f), floatArrayOf(0f, 0f), false), listOf(white, 3f, floatArrayOf(0f, 2f), floatArrayOf(0f, 0f), false),
            listOf(red, 7.4f, floatArrayOf(0f, 2f), floatArrayOf(0f, 0f), false), listOf(red, 5.1f, floatArrayOf(8f, 14f), floatArrayOf(0f, 0f), false),
            listOf(white, 9.3f, floatArrayOf(-12f, 6f), floatArrayOf(3f, -2f), false),
            listOf(red, 6.2f, floatArrayOf(0f, 2f), floatArrayOf(0f, 0f), true), listOf(white, 3f, floatArrayOf(0f, 2f), floatArrayOf(0f, 0f), true),
            listOf(white, 4.8f, floatArrayOf(6f, 12f), floatArrayOf(0f, 0f), true), listOf(red, 5.6f, floatArrayOf(0f, 12f), floatArrayOf(0f, 0f), true),
            listOf(red, 8.1f, floatArrayOf(-9f, -8f), floatArrayOf(2f, 3f), true))) {
            colour as Int; time as Float; lean as FloatArray; push as FloatArray; square as Boolean
            val sq = BorderlessLook(ink = !square)
            val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
            val art = CoverInk("cover-$colour", bitmap)
            val still = softStill(art, side, density, look, bg, fg, null)
            val lc = ink.music.ui.theme.LegacyCorona()
            lc.update(ink.music.ui.theme.LegacyCorona.Params(g.root, g.root, side - g.root, side - g.root, g.rounding + g.core - g.root, cellPx, 40f,
                still.lanes.size, 1f / 40f, 0f, time, 1f, lean[0], lean[1], push[0], push[1], still.lanes, fg.toArgb(), paper, false, g.core - g.root, g.spread,
                legacyBand(still, g, cellPx, time, art.seed, fg.toArgb(), paper), tiltFrom = g.core - g.root, swell = sq.swell, fine = sq.fine,
                squareP = sq.squareP, leanPow = SOFT_LEAN_POW, upKeep = SOFT_UP_KEEP, toneC = SOFT_TONE_C))
            val cpu = legacyFrame(lc, still)
            val gpu = render(Setup(style = 1f, time = time, inset = g.root, frameRound = g.rounding + g.core - g.root, core = g.core, spread = g.spread,
                rounding = g.rounding, cellPx = cellPx, bandPx = bandPx, seedB = art.seed, paper = paper, lean = lean, push = push,
                swell = sq.swell, fine = sq.fine, squareP = sq.squareP), newColor = colour)
            var shown = 0; var differ = 0
            for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
                val a = at(gpu, x, y); val b = at(cpu, x, y)
                if (Color.alpha(a) == 0 && Color.alpha(b) == 0) continue
                shown++
                val same = Color.alpha(a) == Color.alpha(b) && abs(Color.red(a) - Color.red(b)) <= 2 &&
                    abs(Color.green(a) - Color.green(b)) <= 2 && abs(Color.blue(a) - Color.blue(b)) <= 2
                if (!same) differ++
            }
            println("legacy soft edge, colour ${Integer.toHexString(colour)} t $time lean ${lean.toList()} push ${push.toList()} 方正 $square: $differ of $shown differ")
            assertTrue("drawn ($shown)", shown > 5000)
            // (float rounding: a grain on the line between two places, a toned colour a step off; tilted hard and
            // jolted, a column whose drift is half a pixel puts its grains in one lane or the next)
            assertTrue("the same grains, the same colours ($differ of $shown differ)", differ * 100 <= shown)
        }
    }

    /**
     * Before Android 13 the whole part of the picture is drawn once a cover (softStill), the soft edge's grains round
     * it: its corners must be the shader's (in the outline's norm, nearly square for 方正), or a sliver of paper shows
     * between it and the grains (the grains start where the shader's whole part ends).
     */
    @Test fun legacyWholePartHasTheShadersCorners() {
        val density = 1f
        val bg = androidx.compose.ui.graphics.Color(0xFFECEBE6)
        val fg = androidx.compose.ui.graphics.Color(0xFF141414)
        val art = CoverInk("cover-corners", Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(red) })
        for (square in listOf(true, false)) {
            val look = BorderlessLook(ink = !square)
            val cellPx = borderlessCell(look.grain, density, 1f)
            val g = softGeo(side, erosionBand(side, density), cellPx, look.soft)
            val still = softStill(art, side, density, look, bg, fg, null)
            val bmp = still.bitmap.asAndroidBitmap()
            val pad = still.pad.roundToInt()
            val inner = side / 2f - g.core - g.rounding
            var wrong = 0; var whole = 0
            for (yy in 0 until bmp.height) for (xx in 0 until bmp.width) {
                val px = xx - pad + .5f; val py = yy - pad + .5f
                val rx = abs(px - side / 2f) - inner; val ry = abs(py - side / 2f) - inner
                val u = ink.music.ui.theme.LegacyCorona.cornerLen(maxOf(rx, 0f), maxOf(ry, 0f), look.squareP) + minOf(maxOf(rx, ry), 0f) - g.rounding
                val drawn = Color.alpha(bmp.getPixel(xx, yy)) > 0
                if (u <= 0f) whole++
                // (a hair's breadth either way: float rounding on the line itself)
                if (abs(u) > .01f && drawn != (u <= 0f)) wrong++
            }
            println("legacy whole part, 方正 $square: $wrong of $whole px off the shader's corners")
            assertEquals("the whole part's corners are the shader's (方正 $square)", 0, wrong)
        }
    }

    /**
     * The whole part and the grains round it leave no line of paper between them, whatever the cover's size. (Worked out for
     * sizes a fraction of a pixel apart, they leave one down the right and along the bottom.)
     */
    @Test fun legacySoftEdgeJoinsTheWholePart() {
        assertEquals("open lines", emptyList<String>(), openLines(0f))
        assertTrue("the test sees a line", openLines(.45f).isNotEmpty())
    }

    /** The lines of paper left where the whole part is worked out for a cover [less] px smaller. */
    private fun openLines(less: Float): List<String> {
        val bg = androidx.compose.ui.graphics.Color(0xFFECEBE6); val fg = androidx.compose.ui.graphics.Color(0xFF141414)
        val art = CoverInk("cover-join", Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(red) })
        val open = mutableListOf<String>()
        for ((density, sizes) in if (less > 0f) listOf(1.375f to (412..412)) else listOf(1.375f to (300..470 step 2), 2f to (500..700 step 25), 2.75f to (700..900 step 50)))
            for (n in sizes) for (lean in listOf(0f, .25f)) {
                val s = n.toFloat(); val look = BorderlessLook()
                val cellPx = borderlessCell(look.grain, density, 1f)
                val g = softGeo(s, erosionBand(s, density), cellPx, look.soft)
                val still = softStill(art, s - less, density, look, bg, fg, null)
                val reach = 46f * density
                val lc = ink.music.ui.theme.LegacyCorona()
                val band = ink.music.ui.theme.LegacyCorona.Band(s, g.core, g.spread, g.rounding, g.core - g.root, cellPx, .8f * .285f * reach / cellPx, 3f, 0f,
                    still.plain, still.w, art.seed, null, 0, 0f, 1f, null, 0, fg.toArgb(), bg.toArgb(), reach)
                lc.update(ink.music.ui.theme.LegacyCorona.Params(g.root, g.root, s - g.root, s - g.root, g.rounding + g.core - g.root, cellPx, reach,
                    still.lanes.size, 1f / reach, 0f, 3f, 1f, 0f, lean * reach, 0f, 0f, still.lanes, fg.toArgb(), bg.toArgb(), false, g.core - g.root, g.spread,
                    band, tiltFrom = g.core - g.root, swell = look.swell, fine = look.fine, squareP = look.squareP,
                    leanPow = SOFT_LEAN_POW, upKeep = SOFT_UP_KEEP, toneC = SOFT_TONE_C))
                val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
                val cv = android.graphics.Canvas(bmp)
                androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(androidx.compose.ui.unit.Density(1f), androidx.compose.ui.unit.LayoutDirection.Ltr,
                    androidx.compose.ui.graphics.Canvas(cv), androidx.compose.ui.geometry.Size(s, s)) { lc.draw(this) }
                cv.drawBitmap(still.bitmap.asAndroidBitmap(), -still.pad, -still.pad, null)
                val from = (g.core + g.rounding).toInt() + 2; val length = n - 2 * from
                for (o in -2..2) {
                    val near = (g.core.toInt() + o); val far = n - 1 - near
                    fun holes(x: (Int) -> Int, y: (Int) -> Int) = (from until n - from).count { Color.alpha(bmp.getPixel(x(it), y(it))) == 0 }
                    val sides = listOf(holes({ near }, { it }), holes({ far }, { it }), holes({ it }, { near }), holes({ it }, { far }))
                    if (sides.any { it * 2 > length }) open += "$n px at $density, lean $lean, core ${g.core} $o: $sides of $length"
                }
            }
        if (less > 0f) println("a whole part $less px smaller: $open")
        return open
    }

    /**
     * Before Android 13 the corona round 封面粒子's soft edge is worked out on the CPU (LegacyCorona, under the CPU soft
     * edge): with the shader's settings, nearly every pixel round the picture is the shader's (soft edge, the corona
     * coming in over it, and the corona beyond).
     */
    @Test fun legacyCoronaIsTheShadersShed() {
        val density = 1f
        val look = BorderlessLook()
        val cellPx = borderlessCell(look.grain, density, 1f)
        val bandPx = erosionBand(side, density)
        val g = softGeo(side, bandPx, cellPx, look.soft)
        val bg = androidx.compose.ui.graphics.Color(0xFFECEBE6)
        val fg = androidx.compose.ui.graphics.Color(0xFF141414)
        val paper = Color.rgb(Math.round((bg.red * .93f + .012f) * 255f), Math.round((bg.green * .93f + .012f) * 255f), Math.round((bg.blue * .93f + .02f) * 255f))
        val reach = 40f
        var shownAll = 0; var differAll = 0
        // (柔边轮廓 墨迹, then 方正; the last two drawing in)
        for ((colour, time, lean, square, bloom) in listOf(listOf(red, 3f, floatArrayOf(0f, 2f), false, 1f), listOf(Color.rgb(236, 235, 230), 5.7f, floatArrayOf(0f, 2f), false, 1f),
                listOf(red, 9.1f, floatArrayOf(0f, 2f), false, 1f), listOf(red, 4.4f, floatArrayOf(7f, 13f), false, 1f), listOf(red, 6.6f, floatArrayOf(0f, 2f), true, 1f),
                listOf(Color.rgb(236, 235, 230), 5.7f, floatArrayOf(0f, 2f), true, 1f), listOf(red, 4.4f, floatArrayOf(7f, 13f), true, 1f),
                listOf(red, 7.7f, floatArrayOf(0f, 12f), true, .6f), listOf(red, 3.3f, floatArrayOf(0f, 2f), true, .25f))) {
            colour as Int; time as Float; lean as FloatArray; square as Boolean; bloom as Float
            val sq = BorderlessLook(ink = !square)
            val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
            val art = CoverInk("cover-$colour", bitmap)
            val still = softStill(art, side, density, look, bg, fg, null)
            val gpu = render(Setup(style = 1f, corona = 1f, time = time, inset = g.root, frameRound = g.rounding + g.core - g.root, core = g.core,
                spread = g.spread, rounding = g.rounding, cellPx = cellPx, bandPx = bandPx, seedB = art.seed, paper = paper, lean = lean,
                swell = sq.swell, fine = sq.fine, squareP = sq.squareP, bloom = bloom), newColor = colour)
            val lanes = still.lanes.size
            val lc = ink.music.ui.theme.LegacyCorona()
            lc.update(ink.music.ui.theme.LegacyCorona.Params(g.root, g.root, side - g.root, side - g.root, g.rounding + g.core - g.root, cellPx, reach,
                lanes, 1f / reach, 1.5f, time, bloom, lean[0], lean[1], 0f, 0f, still.lanes, fg.toArgb(), paper, false, g.core - g.root, g.spread,
                legacyBand(still, g, cellPx, time, art.seed, fg.toArgb(), paper), tiltFrom = g.core - g.root, swell = sq.swell, fine = sq.fine,
                squareP = sq.squareP, leanPow = SOFT_LEAN_POW, upKeep = SOFT_UP_KEEP, toneC = SOFT_TONE_C))
            val cpu = legacyFrame(lc, still)
            var shown = 0; var differ = 0
            for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
                val d = minOf(minOf(x, side.toInt() - 1 - x), minOf(y, side.toInt() - 1 - y))
                if (d >= g.core) continue                 // the whole picture: the same either way
                val a = at(gpu, x, y); val b = at(cpu, x, y)
                if (Color.alpha(a) == 0 && Color.alpha(b) == 0) continue
                shown++
                val same = abs(Color.alpha(a) - Color.alpha(b)) <= 3 && abs(Color.red(a) - Color.red(b)) <= 3 &&
                    abs(Color.green(a) - Color.green(b)) <= 3 && abs(Color.blue(a) - Color.blue(b)) <= 3
                if (!same) differ++
            }
            println("legacy corona round the soft edge, colour ${Integer.toHexString(colour)} t $time lean ${lean.toList()} 方正 $square bloom $bloom: $differ of $shown differ")
            shownAll += shown; differAll += differ
        }
        assertTrue("drawn ($shownAll)", shownAll > 3000)
        assertTrue("the shader's pixels ($differAll of $shownAll differ)", differAll * 100 <= shownAll * 4)
    }

    /** A cover arriving (its first load) sheds grains only where it has come: no outline ahead. */
    @Test fun arrivingCoverShedsNothingAheadOfItsFront() {
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / (.9f * .68f)
        for (mark in listOf(0f, 1f)) {
            val none = render(Setup(corona = 1f, mark = mark, tr = floatArrayOf(2f, 0f, speed, start)), under = if (mark > 0f) Color.WHITE else null)
            val drawn = none.count { if (mark > 0f) it != Color.WHITE else Color.alpha(it) != 0 }
            assertEquals("before the front comes in nothing at all (mark $mark)", 0, drawn)
        }
        // a quarter of the way: the top is there and sheds; below the front nothing, not even the grains' outline
        val part = render(Setup(corona = 1f, tr = floatArrayOf(2f, .9f * .24f, speed, start)))
        var below = 0; var above = 0
        for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
            if (inBox(x, y) || Color.alpha(at(part, x, y)) < 8) continue
            if (y > 46) below++ else above++
        }
        assertTrue("grains shed where the cover has come ($above)", above > 5)
        assertEquals("no grains where it has not", 0, below)
    }

    /** Framed (hard): the whole square at rest; changing, the old cover still crumbles and falls. */
    @Test fun hardCoverIsTheWholeSquareAndStillCrumbles() {
        val px = render(Setup(style = 2f))
        for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt())
            assertEquals("whole square at ($x,$y)", if (inBox(x, y)) red else 0, if (inBox(x, y)) at(px, x, y) else Color.alpha(at(px, x, y)))
        val start = side * .5f + band * FRONT_LEAD
        val speed = (2f * start + band * 1.1f) / (.9f * .68f)
        val mid = render(Setup(style = 2f, tr = floatArrayOf(1f, .9f * .34f, speed, start), old = blue))
        assertEquals("the old cover's corner is square", blue, at(mid, 0, side.toInt() - 1))
        assertEquals("the new one's too", red, at(mid, 0, 0))
    }

    /**
     * 3D 沙盘: until the front reaches them the grains are the old picture, whole; after, they fall in perspective. Into
     * the paper they shrink towards the middle and never leave the box; down the glass they pour out below it. Every
     * pixel is a picture's own colour (or untouched), never paper.
     */
    @Test fun sandGrainsFallInPerspective() {
        val start = side * .5f + band * 2.4f
        val speed = (2f * start + band * 1.1f) / (1.5f * .5f)
        fun sand(t: Float, fall: FloatArray) = render(Setup(style = 2f, old = blue, sand = 1f, fall3 = fall, tr = floatArrayOf(1f, t, speed, start)))
        val still = sand(0f, floatArrayOf(0f, 0f, 1f))
        for (y in 0 until side.toInt()) for (x in 0 until side.toInt()) assertEquals("the old picture, whole, at ($x,$y)", blue, at(still, x, y))
        // into the paper: crumbs of the old cover over the new one where the front has passed (it is at y 50 now), all
        // inside the box, thinning out as they sink
        val deep = sand(.4f, floatArrayOf(0f, 0f, 1f))
        var out = 0; var crumbs = 0
        for (y in -off.toInt() until SIZE - off.toInt()) for (x in -off.toInt() until SIZE - off.toInt()) {
            val c = at(deep, x, y)
            assertTrue("a picture's colour or nothing at ($x,$y): ${Integer.toHexString(c)}", c == red || isOld(c) || Color.alpha(c) == 0)
            if (!isOld(c)) continue
            if (!inBox(x, y)) out++ else if (y < 44) crumbs++
        }
        assertEquals("falling into the paper stays inside the box", 0, out)
        assertTrue("old grains over the new cover where the front has passed ($crumbs)", crumbs > 200)
        fun share(ys: IntRange) = ys.sumOf { y -> (0 until side.toInt()).count { x -> isOld(at(deep, x, y)) } }
        assertTrue("fewer the longer they have sunk (${share(14..23)} vs ${share(34..43)})", share(14..23) * 2 < share(34..43))
        // down the glass: they pour out below the box
        val down = sand(.55f, floatArrayOf(0f, 1f, 0f))
        val below = (side.toInt() until SIZE - off.toInt()).sumOf { y -> (0 until side.toInt()).count { x -> isOld(at(down, x, y)) } }
        assertTrue("falling down the glass they leave the box ($below)", below > 20)
        // marked: the falling grains carry the marker like the picture
        val marked = render(Setup(style = 2f, old = blue, sand = 1f, fall3 = floatArrayOf(0f, 1f, 0f), tr = floatArrayOf(1f, .55f, speed, start), mark = 1f), under = Color.WHITE)
        for (y in side.toInt() until SIZE - off.toInt()) for (x in 0 until side.toInt())
            if (isOld(at(down, x, y))) assertEquals("a falling grain is marked at ($x,$y)", 254, Color.alpha(at(marked, x, y)))
    }

    /**
     * 3D 沙盘: each grain falls on from frame to frame. The grains of one frame are found again a few pixels further down
     * in the next, not where they were: strewn afresh at every place on the screen they flickered there and nothing of
     * them was seen to move, however many frames a second.
     */
    @Test fun sandGrainsKeepFalling() {
        val met = DoubleArray(8); val chance = DoubleArray(8)
        for (i in 0 until 6) {
            fun frame(t: Float) = render(Setup(style = 2f, old = blue, sand = 1f, cellPx = 1f, tr = floatArrayOf(1f, t, 600f, 64f), special = true))
            val a = frame(.165f + i * .004f); val b = frame(.175f + i * .004f)
            for (y in 2 until 20) for (s in met.indices) {
                // (row by row: there are more grains the lower the row)
                val here = (0 until side.toInt()).filter { isOld(at(a, it, y)) }
                met[s] += here.count { isOld(at(b, it, y + s)) }.toDouble()
                chance[s] += here.size * (0 until side.toInt()).count { isOld(at(b, it, y + s)) } / side.toDouble()
            }
        }
        // how much oftener than by chance a grain is met again [s] px further down
        val again = met.indices.map { met[it] / chance[it] }
        val best = again.indices.maxBy { again[it] }
        assertTrue("a few pixels further down in 10 ms: $again", best in 2..4)
        assertTrue("and oftener than in its old place: $again", again[best] - 1 > 1.4 * (again[0] - 1))
    }

    /**
     * 3D 沙盘 sinking into the paper is drawn out where it moves away from the front. The gaps that leaves lie strewn among the
     * grains: without that a whole row was missing each time the sand had come one grain further, a bright line along the front.
     */
    @Test fun drawnOutSandHasNoLines() {
        val n = side.toInt()
        for (i in 0 until 16) {
            val px = render(Setup(style = 2f, old = blue, sand = 1f, cellPx = 1f, bandPx = 1f, tr = floatArrayOf(1f, .15f + i * .005f, 600f, 64f), special = true,
                fall3 = floatArrayOf(0f, -.5f, .87f)))
            val rows = (0 until n).map { y -> (0 until n).count { isOld(at(px, it, y)) } / side }
            for (y in 3 until n - 3) {
                val around = minOf(rows.subList(y - 3, y).max(), rows.subList(y + 1, y + 4).max())
                if (around > .75f) assertTrue("frame $i, row $y: ${rows[y]} between rows of $around", around - rows[y] < .25f)
            }
        }
    }

    /** 墨粒大小: 细 is one device pixel whatever the density; 中 the framed corona's; 粗 coarser still. */
    @Test fun fineGrainIsOnePixel() {
        for (density in listOf(1f, 2.625f, 3.5f)) {
            assertEquals(1f, borderlessCell(1f, density, 1f))
            assertEquals(1f, borderlessCell(1f, density, .35f))
            assertTrue(borderlessCell(1.75f, density, 1f) >= borderlessCell(1f, density, 1f))
            assertTrue(borderlessCell(2.5f, density, 1f) > borderlessCell(1.75f, density, 1f))
        }
        assertEquals(2f, borderlessCell(1.75f, 2.625f, 1f))
    }

    companion object {
        private const val SIZE = 128
        private const val CORE = 7f
        private const val SPREAD = 13f
        private const val ROUNDING = 6.5f
        private var reader: ImageReader? = null
        private var renderer: HardwareRenderer? = null
        private var root: RenderNode? = null

        private fun renderHw(draw: (Canvas) -> Unit): IntArray {
            if (renderer == null) {
                val r = ImageReader.newInstance(SIZE, SIZE, PixelFormat.RGBA_8888, 2)
                val n = RenderNode("root").apply { setPosition(0, 0, SIZE, SIZE) }
                renderer = HardwareRenderer().apply { setContentRoot(n); setSurface(r.surface) }
                reader = r; root = n
            }
            val cv = root!!.beginRecording(SIZE, SIZE)
            cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            draw(cv)
            root!!.endRecording()
            renderer!!.createRenderRequest().syncAndDraw()
            val img = reader!!.acquireNextImage()!!
            try {
                val plane = img.planes[0]
                val buf = plane.buffer
                val out = IntArray(SIZE * SIZE)
                for (y in 0 until SIZE) for (x in 0 until SIZE) {
                    val i = y * plane.rowStride + x * plane.pixelStride
                    // (Robolectric's native renderer leaves the bytes in B, G, R, A order)
                    val b = buf.get(i).toInt() and 0xff; val g = buf.get(i + 1).toInt() and 0xff
                    val r = buf.get(i + 2).toInt() and 0xff; val a = buf.get(i + 3).toInt() and 0xff
                    // premultiplied in the buffer: the pictures here are opaque or absent, so a == 255 or 0
                    out[y * SIZE + x] = Color.argb(a, r, g, b)
                }
                return out
            } finally { img.close() }
        }

        @AfterClass @JvmStatic fun tearDown() {
            renderer?.destroy(); renderer = null; reader?.close(); reader = null; root = null
        }
    }
}
