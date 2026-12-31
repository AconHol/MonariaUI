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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The cover shader made faster (0.25.2: the change's front's rag reads its two noises' lattice from a table instead of
 * hashing eight times a call; 3D 沙盘's solve shares what every grain kind and both answers have in common and reads
 * the picture once, for the grain seen; no grains looked for past the room they fade out in; the marker pass skips
 * the box's whole middle) draws what 0.25.1's did (kept in the test resources, given 0.25.2's one change to the look):
 * still, arriving, crumbling and sand in every direction, worn, streaming and hard edges, with and without the marker
 * and the corona, over paper and over nothing. The table keeps the hashes to 2^-24 and blends them in another order,
 * so the front can sit a millionth of a px off: a pixel in some tens of thousands of those drawn lands on its other
 * side (75 of 2.2 million here); every other pixel is the same, byte for byte.
 * (0.25.3 changed 封面粒子's soft edge on purpose: still, rounded at the corners, the corona drawing in when paused; it
 * is left out here. The worn and the hard edge, with the corona spread all the way out from a square frame, still
 * compare. 0.25.4 gave the corona's grains their contrast-kept colour from the root out, which the reference is given
 * too, and made 3D 沙盘 one body of sand instead of three kinds of grain: its frames are checked against themselves,
 * drawn with and without the bound that leaves out the pixels no grain can reach yet. 0.27.2 tore the crumbling front
 * and gave it more crumbs on purpose: covers under way are left out here, CoverErosionShaderTest holds them to what they
 * should look like.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverErosionSpeedupTest {
    private val side = 80f
    private val off = 24f
    private val band = 10f
    // 0.25.1's shader, with 0.25.2's one change to the look (3D 沙盘's old cover thins out behind the front)
    private val reference: String = javaClass.classLoader!!.getResource("erosion-0.25.1.sksl")!!.readText().let {
        val was = "if (ahead(p) > (sand > 0.5 ? 0.0 : fall.w * h(floor(p / cell) + 17.0 + seeds.y))) {"
        check(it.contains(was))
        val near = "    col.rgb = mix(cc, col.rgb, half(smoothstep(0.0, reach * 0.4, dq)));\n"
        check(it.contains(near))
        it.replace(was, "if (ahead(p) > (sand > 0.5 ? -fall.w : fall.w) * h(floor(p / cell) + 17.0 + seeds.y)) {")
            // 0.25.4: the corona's grains are the contrast-kept colour from the root (they used to start as the
            // picture's own colour and could not be seen where it matched the paper)
            .replace(near, "")
    }

    /** A picture with something different at every pixel, so a grain from anywhere else would show. */
    private fun art(seed: Int): Shader {
        val n = 32
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        for (y in 0 until n) for (x in 0 until n) {
            val h = (x * 73856093) xor (y * 19349663) xor (seed * 83492791)
            b.setPixel(x, y, Color.rgb(40 + (x * 6 + seed * 20) % 200, 30 + (y * 7) % 210, 20 + ((h ushr 8) and 0xff) % 220))
        }
        return BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(side / n, side / n) })
        }
    }

    private class Case(
        val style: Float, val tr: FloatArray, val gdir: FloatArray = floatArrayOf(0f, 1f), val sand: Float = 0f,
        val fall3: FloatArray = floatArrayOf(0f, 1f, 0f), val corona: Float = 0f, val cell: Float = 1f,
        val softness: Float = 1f, val marks: FloatArray = floatArrayOf(1f, 1f), val erode: Float = 1f,
    ) {
        override fun toString() = "style $style tr ${tr.toList()} gdir ${gdir.toList()} sand $sand fall ${fall3.toList()} " +
            "corona $corona cell $cell soft $softness marks ${marks.toList()} erode $erode"
    }

    // compiled once each (a compile per render would swamp the timing)
    private val compiled = HashMap<Pair<Boolean, Float>, RuntimeShader>()
    private fun shader(src: String, c: Case, pass: Float, mark: Float, bounded: Boolean = true): RuntimeShader =
        compiled.getOrPut((src === reference) to pass) { RuntimeShader(src) }.apply {
        val inset = 6f
        setFloatUniform("size", side, side)
        setFloatUniform("cell", c.cell)
        setFloatUniform("band", band)
        setFloatUniform("flow", 2.5f)
        setFloatUniform("erode", c.erode)
        setFloatUniform("softness", c.softness)
        setFloatUniform("style", c.style)
        setFloatUniform("core", 7f * c.softness)
        setFloatUniform("spread", 7f * c.softness + 6f)
        if (src === reference) setFloatUniform("stream", 3.5f)
        else {
            setFloatUniform("rounding", 0f); setFloatUniform("frameRound", 0f); setFloatUniform("bloom", 1f)
            // (round a frame, as the player sets them: corners round, all of the drift, the corona's contrast)
            setFloatUniform("outline", 1f, 1f); setFloatUniform("squareP", 2f); setFloatUniform("upKeep", 1f); setFloatUniform("toneC", .3f)
            RimTable().none(ink.music.ui.theme.AgslInputs(this))
        }
        setFloatUniform("seeds", 11.5f, 3.25f)
        if (src !== reference) RagTable().apply(ink.music.ui.theme.AgslInputs(this), 11.5f, band, side, c.cell)
        setInputShader("artA", art(1))
        setInputShader("artB", art(2))
        setInputShader("fibre", art(3))
        setFloatUniform("surface", 1f)
        setFloatUniform("cm", floatArrayOf(.9f, .05f, 0f, 0f, 0f, .9f, .05f, 0f, .05f, 0f, .87f, 0f, 0f, 0f, 0f, 1f))
        setFloatUniform("co", .07f, .07f, .07f, 0f)
        setColorUniform("bg", Color.rgb(236, 235, 230))
        setColorUniform("paper", Color.rgb(220, 219, 219))
        setColorUniform("tint", Color.rgb(20, 20, 20))
        setFloatUniform("mark", mark)
        setFloatUniform("marks", c.marks[0], c.marks[1])
        setFloatUniform("pass", pass)
        setFloatUniform("tr", c.tr[0], c.tr[1], c.tr[2], c.tr[3])
        setFloatUniform("gdir", c.gdir[0], c.gdir[1])
        setFloatUniform("fall", 1900f, side * .5f + 20f, if (c.tr[1] > .8f) .4f else 0f, band * 1.1f)
        setFloatUniform("room", 20f)
        setFloatUniform("sand", c.sand)
        setFloatUniform("fall3", c.fall3[0], c.fall3[1], c.fall3[2], side * 1.6f)
        if (src !== reference) setFloatUniform("sandReach",
            if (bounded) sandReach(c.tr[1], 1900f, c.fall3[0], c.fall3[1], c.fall3[2], side, c.cell) else 1e9f)
        setFloatUniform("corona", c.corona)
        setFloatUniform("frame", inset, inset, side - inset, side - inset); setFloatUniform("lead", 0f); setFloatUniform("speed", 1f)
        setFloatUniform("boxGeo", side * .5f, side * .5f, side * .5f - inset, side * .5f - inset)
        val reach = 30f
        val lanes = Math.round(6.2831853f * (side / 2f - inset) / (c.cell * 1.6f)).toFloat()
        setFloatUniform("pre", 1f / reach, c.cell * 1.6f, 6.2831853f / lanes, 1.5f)
        setFloatUniform("time", 2.7f)
        setFloatUniform("reach", reach)
        setFloatUniform("lanes", lanes)
        setFloatUniform("lean", 1f, 2f)
        setFloatUniform("leanPow", 1.3f)
        setFloatUniform("push", .5f, 0f)
    }

    /** The colour pass, then (marking) the marker pass, as the player draws them, over [under] (null: nothing). */
    private fun render(src: String, c: Case, mark: Float, under: Int?, bounded: Boolean = true): ByteArray = renderHw { cv ->
        if (under != null) cv.drawColor(under)
        cv.translate(off, off)
        cv.drawRect(-off, -off, SIZE - off, SIZE - off, Paint().apply { shader = shader(src, c, 0f, mark, bounded) })
        if (mark > .5f) cv.drawRect(-off, -off, SIZE - off, SIZE - off,
            Paint().apply { shader = shader(src, c, 1f, mark, bounded); xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
    }

    private fun sandCases(): List<Case> {
        val start = side * .5f + band * 2.4f
        val sandSpeed = (2f * start + band * 1.1f) / (1.5f * .5f)
        val out = ArrayList<Case>()
        for (style in listOf(0f, 1f, 2f))
            for (fall in listOf(floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 1f, 0f), floatArrayOf(.6f, .8f, 0f), floatArrayOf(0f, 0f, -1f), floatArrayOf(.3f, .5f, .81f), floatArrayOf(-.2f, .4f, -.89f)))
                for (t in listOf(.05f, .1f, .2f, .35f, .6f, .9f, 1.3f))
                    out += Case(style, floatArrayOf(1f, t, sandSpeed, start), sand = 1f, fall3 = fall,
                        gdir = if (fall[0] != 0f) floatArrayOf(.6f, .8f) else floatArrayOf(0f, 1f), corona = if (t == .35f) 1f else 0f)
        out += Case(0f, floatArrayOf(1f, .4f, sandSpeed, start), sand = 1f, fall3 = floatArrayOf(0f, 0f, 1f), cell = 3f, softness = 2f, erode = 1.35f)
        out += Case(2f, floatArrayOf(1f, .4f, sandSpeed, start), sand = 1f, fall3 = floatArrayOf(0f, 1f, 0f), cell = 2f, softness = .5f, corona = 1f)
        out += Case(0f, floatArrayOf(1f, .4f, sandSpeed, start), sand = 1f, fall3 = floatArrayOf(0f, 1f, 0f), marks = floatArrayOf(0f, 1f))
        return out
    }

    /** 3D 沙盘 skips the pixels no grain can have reached yet ([sandReach]); every pixel it draws is the same without that. */
    @Test fun sandBoundLeavesOutOnlyWhatNoGrainReaches() {
        var pixels = 0L; var differ = 0L; var bounded = 0L; var whole = 0L; var drawn = 0
        for (c in sandCases()) for ((mark, under) in listOf(0f to null, 1f to Color.rgb(236, 235, 230))) {
            val t0 = System.nanoTime()
            val want = render(EROSION_SKSL, c, mark, under, bounded = false)
            val t1 = System.nanoTime()
            val got = render(EROSION_SKSL, c, mark, under, bounded = true)
            val t2 = System.nanoTime()
            whole += t1 - t0; bounded += t2 - t1
            var any = false
            for (i in want.indices step 4) {
                if (want[i + 3].toInt() == 0 && got[i + 3].toInt() == 0) continue
                pixels++; any = true
                if ((0 until 4).any { want[i + it] != got[i + it] }) differ++
            }
            if (any) drawn++
        }
        println("3D 沙盘 renders on the CPU: unbounded ${whole / 1_000_000} ms, bounded ${bounded / 1_000_000} ms")
        assertTrue("the cases draw something", drawn > 0)
        assertEquals("pixels differing with the bound ($pixels drawn)", 0L, differ)
    }

    private fun cases(): List<Case> {
        val out = ArrayList<Case>()
        for (style in listOf(0f, 2f)) {
            out += Case(style, floatArrayOf(0f, 0f, 1f, 0f))
            out += Case(style, floatArrayOf(0f, 0f, 1f, 0f), corona = 1f)
        }
        // coarser grains, a wide soft edge, a deeper wear; a cover with see-through parts (no marker)
        out += Case(0f, floatArrayOf(0f, 0f, 1f, 0f), cell = 3f, softness = 2f, erode = 1.35f, corona = 1f)
        out += Case(2f, floatArrayOf(0f, 0f, 1f, 0f), cell = 2f, softness = .5f, corona = 1f)
        out += Case(0f, floatArrayOf(0f, 0f, 1f, 0f), marks = floatArrayOf(0f, 1f))
        out += Case(2f, floatArrayOf(0f, 0f, 1f, 0f), marks = floatArrayOf(1f, 0f))
        return out
    }

    @Test fun drawsExactlyWhatTheSlowerShaderDid() {
        var compared = 0; var drawn = 0
        var pixels = 0L; var differ = 0L
        for (c in cases()) for ((mark, under) in listOf(0f to null, 1f to Color.rgb(236, 235, 230), 1f to null)) {
            val want = render(reference, c, mark, under)
            val got = render(EROSION_SKSL, c, mark, under)
            for (i in want.indices step 4) {
                val shown = want[i + 3].toInt() != 0 || got[i + 3].toInt() != 0
                if (!shown) continue
                pixels++
                if ((0 until 4).any { want[i + it] != got[i + it] }) differ++
            }
            compared++
            if (under == null && want.indices.step(4).any { want[it + 3].toInt() != 0 }) drawn++
        }
        assertTrue("the cases draw something ($drawn of $compared)", drawn > compared / 2)
        println("pixels drawn $pixels, differing $differ")
        assertTrue("at most a pixel in ten thousand differs ($differ of $pixels)", differ * 10_000 <= pixels)
    }

    companion object {
        private const val SIZE = 128
        private var reader: ImageReader? = null
        private var renderer: HardwareRenderer? = null
        private var root: RenderNode? = null

        /** One frame, the bytes as the renderer left them (premultiplied). */
        private fun renderHw(draw: (Canvas) -> Unit): ByteArray {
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
                val out = ByteArray(SIZE * SIZE * 4)
                for (y in 0 until SIZE) for (x in 0 until SIZE) {
                    val i = y * plane.rowStride + x * plane.pixelStride
                    for (k in 0 until 4) out[(y * SIZE + x) * 4 + k] = buf.get(i + k)
                }
                return out
            } finally { img.close() }
        }

        @AfterClass @JvmStatic fun tearDown() {
            renderer?.destroy(); renderer = null; reader?.close(); reader = null; root = null
        }
    }
}
