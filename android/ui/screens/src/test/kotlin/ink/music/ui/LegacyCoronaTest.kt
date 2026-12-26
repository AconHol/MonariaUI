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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import ink.music.ui.theme.AmbientShaders
import ink.music.ui.theme.LegacyCorona
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * Before Android 13 the corona is worked out on the CPU ([LegacyCorona]): it has to look as the shader's does. Both
 * drawn with the same settings (tint or the covers' colours, the marker, spread out or drawing in, leaning and jolted),
 * nearly every pixel is the same (a grain's pixel the shader gives a neighbouring grain where their shapes meet, and
 * the odd last-bit difference in a grain's place or fade).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LegacyCoronaTest {
    private val w = 220; private val h = 220
    private val fl = 70f; private val ft = 70f; private val fr = 150f; private val fb = 150f
    private val reach = 40f; private val cell = 2f
    private val lanes = round(6.2831853f * 40f / (cell * 1.6f))
    private val tint = Color.rgb(0x19, 0x19, 0x19)
    private val bg = Color.rgb(0xEC, 0xEB, 0xE6)
    private val paper = ink.music.ui.theme.panelPaper(androidx.compose.ui.graphics.Color(bg))

    private class Case(val time: Float, val bloom: Float, val hasCover: Boolean, val mark: Boolean, val lean: Float, val push: Float, val rise: Float)

    @Test fun cpuCoronaIsTheShaders() {
        val covA = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply {
            // an edge of several colours, one as light as the paper
            val c = Canvas(this); c.drawColor(Color.rgb(40, 110, 80))
            c.drawRect(0f, 0f, 12f, 24f, Paint().apply { color = Color.rgb(236, 235, 230) })
            c.drawRect(0f, 18f, 24f, 24f, Paint().apply { color = Color.rgb(20, 20, 30) })
        }
        val covB = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.rgb(190, 90, 40)) }
        val mixAB = .4f
        fun covShader(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale((fr - fl) / b.width, (fb - ft) / b.height); postTranslate(fl, ft) })
        }
        val sh = RuntimeShader(AmbientShaders.coronaSksl)
        val cases = listOf(
            Case(3.7f, 1f, false, false, 0f, 0f, .35f),
            Case(11.2f, 1f, true, false, 0f, 0f, .35f),
            Case(5.4f, 1f, true, true, 0f, 0f, 1.2f),
            Case(7.9f, .45f, true, false, 0f, 0f, .35f),
            Case(2.3f, 1f, true, true, 9f, 5f, .7f),
        )
        var total = 0; var off = 0; var shown = 0; var shownCpu = 0
        for (k in cases) {
            val gk = max(k.rise, .01f) / reach
            val base = 1.5f * (.85f + .3f * .4f)
            val leanX = k.lean; val leanY = k.lean * .6f; val pushX = -k.push; val pushY = k.push
            fun set(pass: Float) {
                sh.setFloatUniform("frame", fl, ft, fr, fb)
                sh.setFloatUniform("boxGeo", (fl + fr) * .5f, (ft + fb) * .5f, (fr - fl) * .5f, (fb - ft) * .5f)
                sh.setFloatUniform("pre", gk, cell * 1.6f, 6.2831853f / lanes, base)
                sh.setFloatUniform("cell", cell); sh.setFloatUniform("time", k.time)
                sh.setFloatUniform("reach", reach); sh.setFloatUniform("bloom", k.bloom)
                sh.setFloatUniform("lanes", lanes)
                sh.setFloatUniform("lean", leanX, leanY); sh.setFloatUniform("push", pushX, pushY)
                sh.setColorUniform("tint", tint); sh.setColorUniform("paper", paper); sh.setColorUniform("bg", bg)
                sh.setFloatUniform("mark", if (k.mark) 1f else 0f)
                sh.setFloatUniform("hasCover", if (k.hasCover) 1f else 0f); sh.setFloatUniform("mixAB", mixAB)
                sh.setInputShader("coverA", covShader(covA)); sh.setInputShader("coverB", covShader(covB))
                sh.setFloatUniform("pass", pass); sh.setFloatUniform("seamless", 0f)
            }
            val want = render { cv ->
                cv.drawColor(bg)
                cv.save(); cv.clipOutRect(fl, ft, fr, fb)
                set(0f); cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = sh })
                if (k.mark) { set(1f); cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = sh; xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }) }
                cv.restore()
            }
            val lc = LegacyCorona()
            val colours = if (!k.hasCover) null else IntArray(lanes.toInt()) { i ->
                val e = FloatArray(2); LegacyCorona.laneEdge(fl, ft, fr, fb, 0f, i, lanes.toInt(), e)
                fun at(b: Bitmap): Int {
                    val x = e[0].coerceIn(fl + 1f, fr - 1f); val y = e[1].coerceIn(ft + 1f, fb - 1f)
                    return b.getPixel(((x - fl) / (fr - fl) * b.width).toInt().coerceIn(0, b.width - 1), ((y - ft) / (fb - ft) * b.height).toInt().coerceIn(0, b.height - 1))
                }
                val p = at(covA); val q = at(covB)
                fun ch(s: Int) = Math.round(((p shr s) and 255) + ((((q shr s) and 255) - ((p shr s) and 255)) * mixAB))
                LegacyCorona.grainTone(Color.rgb(ch(16), ch(8), ch(0)), tint, paper)
            }
            lc.update(LegacyCorona.Params(fl, ft, fr, fb, 0f, cell, reach, lanes.toInt(), gk, base, k.time, k.bloom, leanX, leanY, pushX, pushY,
                colours, tint, paper, k.mark))
            val got = render { cv ->
                cv.drawColor(bg)
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(cv), Size(w.toFloat(), h.toFloat())) {
                    lc.draw(this)
                    if (k.mark) drawContext.canvas.let { c ->
                        c.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, w.toFloat(), h.toFloat()),
                            androidx.compose.ui.graphics.Paint().apply { blendMode = androidx.compose.ui.graphics.BlendMode.DstOut; alpha = 1f / 255f })
                        lc.drawMarked(this); c.restore()
                    }
                }
            }
            var o = 0; var s1 = 0; var s2 = 0; var both = 0; var maxBoth = 0; var onlyW = 0; var onlyG = 0
            for (i in 0 until w * h) {
                val a = i * 4
                var d = 0
                for (c in 0 until 4) d = max(d, abs((want[a + c].toInt() and 255) - (got[a + c].toInt() and 255)))
                // (read back as BGRA)
                fun isGrain(b: ByteArray) = abs((b[a].toInt() and 255) - Color.blue(bg)) + abs((b[a + 1].toInt() and 255) - Color.green(bg)) +
                    abs((b[a + 2].toInt() and 255) - Color.red(bg)) > 2
                val bgW = isGrain(want); val bgG = isGrain(got)
                if (bgW) s1++; if (bgG) s2++
                if (d > 3) { o++; if (bgW && bgG) { both++; maxBoth = max(maxBoth, d) } else if (bgW) onlyW++ else onlyG++ }
            }
            println("case t=${k.time} bloom=${k.bloom} cover=${k.hasCover} mark=${k.mark} lean=${k.lean}: grain px shader $s1 cpu $s2, differing $o (colour $both max $maxBoth, shader only $onlyW, cpu only $onlyG)")
            total += w * h; off += o; shown += s1; shownCpu += s2
        }
        println("all: grain px shader $shown cpu $shownCpu, differing $off of $total")
        assertTrue("as many grain pixels ($shownCpu vs $shown)", abs(shownCpu - shown) <= shown * .02f)
        assertTrue("nearly every pixel the same ($off differ of $shown grain pixels)", off <= shown * .06f)
    }

    /** What a frame costs on the CPU at the player's size (printed: the JVM here is a good deal faster than a phone). */
    @Test fun frameCost() {
        val s = 560f; val root = 1.2f
        val lc = LegacyCorona()
        val reach = 92f; val n = round(6.2831853f * ((s - 2 * root) / 2f) / (2f * 1.6f)).toInt()
        val colours = IntArray(n) { Color.rgb(60 + it % 100, 80, 120) }
        var t = 0f
        repeat(40) { lc.update(LegacyCorona.Params(root, root, s - root, s - root, 70f, 2f, reach, n, .35f / reach, 1.5f * .97f, t, 1f, 0f, .2f * reach, 0f, 0f, colours, tint, paper, true, 42.5f, 56.3f)); t += 1f / 60f }
        val t0 = System.nanoTime()
        repeat(120) { lc.update(LegacyCorona.Params(root, root, s - root, s - root, 70f, 2f, reach, n, .35f / reach, 1.5f * .97f, t, 1f, 0f, .2f * reach, 0f, 0f, colours, tint, paper, true, 42.5f, 56.3f)); t += 1f / 60f }
        val ms = (System.nanoTime() - t0) / 1e6 / 120
        println("legacy corona: %.2f ms a frame (%d lanes)".format(ms, n))
        assertTrue("cheap enough ($ms ms)", ms < 8.0)
    }

    /**
     * 封面粒子's soft edge, flowing, on the CPU too (the player's cover at full size, the finest grain: the most lanes
     * and grains there are): cheap enough for the worker a frame at a time.
     */
    @Test fun softEdgeFrameCost() {
        val density = 2.25f; val s = 675f
        val look = BorderlessLook()
        val cell = borderlessCell(look.grain, density, 1f)
        val g = softGeo(s, erosionBand(s, density), cell, look.soft)
        val w = s.toInt()
        val plain = IntArray(w * w) { Color.rgb(it % 200, 90, 140) }
        val reach = 46f * density
        val n = round(6.2831853f * ((s - 2 * g.root) / 2f) / (cell * 1.6f)).toInt()
        val colours = IntArray(n) { Color.rgb(60 + it % 100, 80, 120) }
        val lc = LegacyCorona()
        var t = 3f
        // (lean: the phone held upright, the tilt full; or lying flat, none)
        fun frame(edge: Boolean = true, corona: Boolean = true, lean: Float = .55f) {
            val band = if (!edge) null else LegacyCorona.Band(s, g.core, g.spread, g.rounding, g.core - g.root, cell, .8f * .285f * reach / cell, t, 0f,
                plain, w, 5.5f, null, 0, 0f, 1f, null, 0, tint, paper, reach)
            lc.update(LegacyCorona.Params(g.root, g.root, s - g.root, s - g.root, g.rounding + g.core - g.root, cell, reach, n, 1f / reach,
                if (corona) 1.5f else 0f, t, 1f, 0f, lean * reach, 0f, 0f, colours, tint, paper, true, g.core - g.root, g.spread, band,
                tiltFrom = g.core - g.root))
            t += 1f / 60f
        }
        fun cost(edge: Boolean, corona: Boolean, lean: Float = .55f): Double {
            repeat(20) { frame(edge, corona, lean) }
            // the quickest of six runs: this machine does the same work up to 40 % slower from one moment to the next,
            // and whatever else goes on only ever adds time
            return (1..6).minOf {
                val t0 = System.nanoTime()
                repeat(10) { frame(edge, corona, lean) }
                (System.nanoTime() - t0) / 1e6 / 10
            }
        }
        val edgeOnly = cost(true, false); val coronaOnly = cost(false, true)
        val ms = cost(true, true)
        val flat = cost(true, true, 0f)
        println("legacy soft edge + corona: %.2f ms a frame upright (soft edge %.2f, corona %.2f), %.2f lying flat".format(ms, edgeOnly, coronaOnly, flat))
        // (0.25.7's outline reaches further and its soft edge is thick further out than 0.25.6's, about twice the grains
        // to work out: some 37 ms upright and 27 flat here, against 19.6 and 15.7 before)
        assertTrue("cheap enough ($ms ms upright, $flat flat)", ms < 45.0 && flat < 34.0)
    }

    private fun render(draw: (Canvas) -> Unit): ByteArray {
        ensure()
        val cv = root!!.beginRecording(w, h)
        cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        draw(cv)
        root!!.endRecording()
        renderer!!.createRenderRequest().syncAndDraw()
        val img = reader!!.acquireNextImage()!!
        try {
            val plane = img.planes[0]
            val out = ByteArray(w * h * 4)
            val buf = plane.buffer
            for (y in 0 until h) { buf.position(y * plane.rowStride); buf.get(out, y * w * 4, w * 4) }
            return out
        } finally { img.close() }
    }

    companion object {
        private var renderer: HardwareRenderer? = null
        private var reader: ImageReader? = null
        private var root: RenderNode? = null
        private fun ensure() {
            if (renderer != null) return
            reader = ImageReader.newInstance(220, 220, PixelFormat.RGBA_8888, 2)
            root = RenderNode("root").apply { setPosition(0, 0, 220, 220) }
            renderer = HardwareRenderer().apply { setContentRoot(root); setSurface(reader!!.surface) }
        }
        @AfterClass @JvmStatic fun tearDown() { renderer?.destroy(); renderer = null; reader?.close(); reader = null; root = null }
    }
}
