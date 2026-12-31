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
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.media.ImageReader
import ink.music.ui.theme.AmbientShaders
import ink.music.ui.theme.GRAIN_SKSL_FOR_TEST
import ink.music.ui.theme.MorphShaders
import ink.music.ui.theme.PANEL_FADE_SKSL
import ink.music.ui.theme.ScreenSimShaders
import ink.music.ui.theme.applyMorphUniforms
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/**
 * Byte-for-byte Skia CPU equivalence verification between v0.24.2 reference shaders and the optimized shaders.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ShaderEquivalenceTest {

    private fun renderHwBytes(w: Int, h: Int, draw: (Canvas) -> Unit): ByteArray {
        ensureRenderer()
        val cv = rootNode!!.beginRecording(MAX_W, MAX_H)
        cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        cv.save()
        cv.clipRect(0, 0, w, h)
        draw(cv)
        cv.restore()
        rootNode!!.endRecording()
        hwRenderer!!.createRenderRequest().syncAndDraw()
        val img = imageReader!!.acquireNextImage()!!
        try {
            val plane = img.planes[0]
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val buf = plane.buffer
            val out = ByteArray(w * h * 4)
            var dst = 0
            for (y in 0 until h) {
                buf.position(y * rowStride)
                if (pixelStride == 4) {
                    buf.get(out, dst, w * 4)
                    dst += w * 4
                } else {
                    for (x in 0 until w) {
                        out[dst++] = buf.get()
                        out[dst++] = buf.get()
                        out[dst++] = buf.get()
                        out[dst++] = buf.get()
                        buf.position(buf.position() + pixelStride - 4)
                    }
                }
            }
            return out
        } finally {
            img.close()
        }
    }

    private fun renderShaderBytes(w: Int, h: Int, sh: RuntimeShader, bg: Int? = null): ByteArray = renderHwBytes(w, h) { cv ->
        if (bg != null) cv.drawColor(bg)
        val p = Paint().apply { shader = sh; isAntiAlias = false; isFilterBitmap = false }
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    }

    private fun renderNodeEffectBytes(w: Int, h: Int, input: Bitmap, fx: RenderEffect): ByteArray = renderHwBytes(w, h) { cv ->
        val child = RenderNode("fx").apply {
            setPosition(0, 0, w, h)
            setRenderEffect(fx)
            val c = beginRecording(w, h)
            c.drawBitmap(input, 0f, 0f, null)
            endRecording()
        }
        cv.drawRenderNode(child)
    }

    private fun assertByteIdentical(label: String, w: Int, expected: ByteArray, actual: ByteArray) {
        assertEquals("$label size", expected.size, actual.size)
        var diffs = 0
        var firstInfo = ""
        for (i in expected.indices step 4) {
            if (expected[i] != actual[i] || expected[i + 1] != actual[i + 1] || expected[i + 2] != actual[i + 2] || expected[i + 3] != actual[i + 3]) {
                diffs += 4
                if (firstInfo.isEmpty()) {
                    val px = i / 4
                    val x = px % w
                    val y = px / w
                    firstInfo = "first@($x,$y) exp=(${expected[i].toInt() and 0xff},${expected[i+1].toInt() and 0xff},${expected[i+2].toInt() and 0xff},${expected[i+3].toInt() and 0xff}) act=(${actual[i].toInt() and 0xff},${actual[i+1].toInt() and 0xff},${actual[i+2].toInt() and 0xff},${actual[i+3].toInt() and 0xff})"
                }
            }
        }
        assertEquals("$label byte diff ($firstInfo)", 0, diffs)
    }

    @Test
    fun panelFadesKeepPictureMarkersThroughAlphaBlending() {
        val paper = Color.rgb(236, 235, 230)
        val red = Color.argb(254, 221, 36, 36)
        val blue = Color.argb(254, 36, 36, 221)
        val packed = Bitmap.createBitmap(intArrayOf(red, paper, paper, red, paper, blue, paper, blue), 4, 2, Bitmap.Config.ARGB_8888)
        val shader = RuntimeShader(PANEL_FADE_SKSL).apply {
            setFloatUniform("height", 1f)
            setColorUniform("paper", paper)
        }
        fun render(progress: Float, frozen: Boolean): ByteArray {
            shader.setFloatUniform("progress", progress)
            shader.setFloatUniform("frozen", if (frozen) 1f else 0f)
            val effect = RenderEffect.createRuntimeShaderEffect(shader, "content")
            return renderNodeEffectBytes(4, 2, packed, effect)
        }
        for (frozen in listOf(false, true)) {
            val start = render(0f, frozen)
            val mid = render(.5f, frozen)
            val end = render(1f, frozen)
            for (index in 0..3) {
                assertEquals("old pixel $index (frozen=$frozen)", if (index == 0 || index == 3) 254 else 255, start[index * 4 + 3].toInt() and 255)
                assertEquals("new pixel $index (frozen=$frozen)", if (index == 1 || index == 3) 254 else 255, end[index * 4 + 3].toInt() and 255)
                assertEquals("blended pixel $index (frozen=$frozen)", if (index == 2) 255 else 254, mid[index * 4 + 3].toInt() and 255)
            }
            // the hardware readback is B, G, R, A
            fun r(pixel: Int) = mid[pixel * 4 + 2].toInt() and 255
            fun g(pixel: Int) = mid[pixel * 4 + 1].toInt() and 255
            fun b(pixel: Int) = mid[pixel * 4].toInt() and 255
            assertTrue("outgoing red survives", r(0) - g(0) > 50)
            assertTrue("incoming blue survives", b(1) - g(1) > 30)
            assertTrue("overlapping covers retain both colours", r(3) - g(3) > 50 && b(3) - g(3) > 30)
        }
    }

    @Test
    fun panelFadeMixesPicturesWithThePanelsPaperNotRawPaper() {
        // a cover on the old page, plain paper on the new one, near the end of the fade: the pixel should be close to
        // the panel white the true-screen pass gives paper (~207 here), not the raw paper (236)
        val paper = Color.rgb(236, 235, 230)
        val cover = Color.argb(254, 221, 36, 36)
        val input = Bitmap.createBitmap(intArrayOf(cover, paper), 1, 2, Bitmap.Config.ARGB_8888)
        val shader = RuntimeShader(PANEL_FADE_SKSL).apply {
            setFloatUniform("height", 1f); setFloatUniform("frozen", 0f); setFloatUniform("progress", .95f)
            setColorUniform("paper", paper)
        }
        val out = renderNodeEffectBytes(1, 2, input, RenderEffect.createRuntimeShaderEffect(shader, "content"))
        val g = out[1].toInt() and 255
        assertEquals("still a picture", 254, out[3].toInt() and 255)
        assertTrue("green $g near the panel white", g in 190..214)
    }

    @Test
    fun panelFadeFillsUncoveredStripsWithPaper() {
        val paper = Color.rgb(236, 235, 230)
        val empty = Bitmap.createBitmap(intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT), 1, 2, Bitmap.Config.ARGB_8888)
        val shader = RuntimeShader(PANEL_FADE_SKSL).apply {
            setFloatUniform("height", 1f)
            setColorUniform("paper", paper)
        }
        for (frozen in listOf(0f, 1f)) for (progress in listOf(0f, .5f, 1f)) {
            shader.setFloatUniform("progress", progress)
            shader.setFloatUniform("frozen", frozen)
            val out = renderNodeEffectBytes(1, 2, empty, RenderEffect.createRuntimeShaderEffect(shader, "content"))
            // the hardware readback is B, G, R, A
            assertEquals("alpha (frozen=$frozen, p=$progress)", 255, out[3].toInt() and 255)
            assertEquals("red", 236, out[2].toInt() and 255)
            assertEquals("blue", 230, out[0].toInt() and 255)
        }
    }

    private fun makeMorphInput(w: Int, h: Int, pad: Int, partsCount: Int): Pair<Bitmap, List<FloatArray>> {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(Color.TRANSPARENT)
        val p = Paint().apply { isAntiAlias = true }
        val boxes = ArrayList<FloatArray>()
        if (partsCount == 0) {
            p.color = Color.argb(254, 42, 118, 86)
            cv.drawRect(pad.toFloat(), pad.toFloat(), (pad + 18).toFloat(), (h - pad).toFloat(), p)
            p.color = Color.argb(255, 25, 25, 25)
            p.textSize = 14f
            cv.drawText("Hi 墨", (pad + 20).toFloat(), (pad + 20).toFloat(), p)
            p.color = Color.argb(140, 25, 25, 25)
            cv.drawLine(pad.toFloat(), (h - pad - 2).toFloat(), (w - pad).toFloat(), (h - pad - 2).toFloat(), p)
        } else {
            val cols = 4
            for (i in 0 until partsCount) {
                val r = i / cols
                val c = i % cols
                val l = pad + c * 10f
                val tp = pad + r * 9f
                val rr = l + (if (i % 3 == 0) 11f else 8f)
                val bb = tp + (if (i % 4 == 1) 10f else 7f)
                boxes.add(floatArrayOf(l, tp, rr, bb))
                if (i % 4 == 0) {
                    p.color = Color.argb(254, 60 + i * 10, 90, 150)
                    cv.drawRect(l, tp, rr, bb, p)
                } else {
                    p.color = Color.argb(255, 25, 25, 25)
                    p.textSize = 8f
                    cv.drawText("T$i", l + 1f, bb - 1f, p)
                }
            }
            p.color = Color.argb(180, 110, 109, 104)
            cv.drawRect(pad.toFloat(), (h - pad - 2).toFloat(), (w - pad).toFloat(), (h - pad).toFloat(), p)
        }
        return bmp to boxes
    }

    private fun makePanelInput(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(Color.rgb(0xEC, 0xEB, 0xE6))
        val p = Paint().apply { isAntiAlias = true }
        val clearP = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        cv.drawRect(0f, 0f, w.toFloat(), 10f, clearP)
        p.color = Color.rgb(0x19, 0x19, 0x19)
        p.strokeWidth = 1f
        cv.drawLine(0f, 16f, w.toFloat(), 16f, p)
        p.textSize = 14f
        cv.drawText("Monaria 墨迹 01", 6f, 34f, p)
        for (i in 0 until w) {
            val v = (i * 255) / max(1, w - 1)
            p.color = Color.rgb(v, v, v)
            cv.drawPoint(i.toFloat(), 42f, p)
            cv.drawPoint(i.toFloat(), 43f, p)
        }
        p.color = Color.argb(254, 48, 128, 92)
        cv.drawRect(8f, 50f, 44f, 84f, p)
        p.color = Color.argb(180, 194, 82, 29)
        cv.drawRect(52f, 50f, 88f, 84f, p)
        return bmp
    }

    @Test
    fun morphMatchesV0242ByteForByte() {
        val t0 = System.nanoTime()
        val w = 64
        val h = 64
        val density = 2.0f
        val padDp = 8f
        val padPx = padDp * density

        val partCounts = listOf(0, 1, 4, 16)
        val ts = listOf(0.01f, 0.25f, 0.55f, 0.79f, 0.81f, 0.99f)
        val leavings = listOf(false, true)
        val motionConfigs = listOf(
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f),
            floatArrayOf(1f, 0.4f, 0.5f, -0.75f, 3.5f, -2.5f),
            floatArrayOf(1f, -0.5f, 0.6f, 0.7f, -2.0f, 4.0f),
        )

        val refShader = RuntimeShader(MORPH_REF)
        val optShaders = MorphShaders.Variant.entries.associateWith { RuntimeShader(MorphShaders.buildSksl(it.hasParts, it.hasMotion)) }
        var pairs = 0

        for (nparts in partCounts) {
            val (inputBmp, boxList) = makeMorphInput(w, h, 10, nparts)
            val inputShader = BitmapShader(inputBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val iw = (w - 2f * padPx).coerceAtLeast(1f)
            val ih = (h - 2f * padPx).coerceAtLeast(1f)

            for (leaving in leavings) {
                for (t in ts) {
                    if (!leaving && t * 1.25f >= 1f) continue
                    for (mc in motionConfigs) {
                        val hasMotion = mc[0] > 0.5f
                        val fallX = mc[1]; val fallY = mc[2]; val fallZ = mc[3]
                        val accX = mc[4]; val accY = mc[5]
                        val lvl = if (hasMotion) 1.1f else 0f
                        val flat = if (hasMotion) kotlin.math.abs(fallZ) else 0f
                        val sink = if (hasMotion) -fallZ * 0.42f * lvl.coerceAtMost(1.6f) else 0f
                        val sp = 1.0f
                        val far = nparts == 1 && !leaving
                        fun sprOf(pic: Boolean, ew: Float, eh: Float): Float {
                            val base = if (pic) min(ew, eh) * 0.08f else 2f * density + min(ew, eh) * 0.25f
                            return (base * sp * (if (far) 1.8f else 1f) * (1f - 0.5f * flat * lvl.coerceAtMost(1f))).coerceAtMost(padPx * 0.45f)
                        }
                        val spread = sprOf(nparts == 0, iw, ih)
                        val lift = minOf(0.12f, padPx / (padPx + maxOf(iw, ih) / 2f))
                        val jolt = if (hasMotion) minOf(2f, 1f + 0.07f * hypot(accX, accY)) else 1f
                        val pushX = if (hasMotion) (-accX * 2.4f * density * lvl).coerceIn(-80f * density, 80f * density) else 0f
                        val pushY = if (hasMotion) (-accY * 2.4f * density * lvl).coerceIn(-80f * density, 80f * density) else 0f
                        val travel = if (hasMotion) lvl * jolt * (14f * density + 0.22f * sqrt(iw * ih)) else 0f
                        val amp = if (hasMotion) (travel * (if (far) 2.2f else 1f)).coerceAtMost(padPx * (if (far) 0.85f else 0.75f)) else 0f
                        val defocus = if (hasMotion) (if (nparts == 0) 18f else 10f) * density else 0f

                        val boxes = FloatArray(64)
                        val spreads = FloatArray(16)
                        val margins = FloatArray(16)
                        var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY
                        var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
                        var maxSpread = 0f; var maxMargin = 0f
                        val tt = t.toDouble().pow(1.3).toFloat()
                        val t085 = if (hasMotion && sink != 0f) t.toDouble().pow(0.85).toFloat() else 0f
                        val dir = if (leaving) 1f else -1f
                        val deep = kotlin.math.abs(sink) * 1.75f
                        val maxZ = if (hasMotion) deep * t085 else 0f
                        val zMin = if (hasMotion && sink * dir < 0f) maxOf(sink * dir * t085 * 1.75f, -lift) else 0f
                        val maxPushDrift = if (hasMotion) (amp * 1.3f * maxOf(kotlin.math.abs(fallX), kotlin.math.abs(fallY)) + maxOf(kotlin.math.abs(pushX), kotlin.math.abs(pushY))) * tt else 0f

                        for (i in boxList.indices) {
                            val b = boxList[i]
                            boxes[i * 4] = b[0]; boxes[i * 4 + 1] = b[1]; boxes[i * 4 + 2] = b[2]; boxes[i * 4 + 3] = b[3]
                            val bw = b[2] - b[0]; val bh = b[3] - b[1]
                            val spr = sprOf(i % 4 == 0, bw, bh)
                            spreads[i] = spr
                            val mOld = spr * 1.9f + defocus * 0.5f + amp + 2f
                            val mTight = if (!hasMotion) spr * 1.99f * tt + 1f
                            else {
                                val dBound = spr * 1.99f * tt + maxPushDrift + defocus * minOf(maxZ, if (sink * dir < 0f) maxOf(lift, maxZ) else maxZ)
                                val zShift = if (zMin < 0f) maxOf(bw, bh) * 0.5f * (-zMin) else 0f
                                (if (zMin < 0f) (zShift + dBound) / (1f + zMin).coerceAtLeast(0.01f) else dBound) + 2f
                            }
                            val pm = minOf(mOld, mTight)
                            margins[i] = pm
                            minX = min(minX, b[0]); minY = min(minY, b[1])
                            maxX = max(maxX, b[2]); maxY = max(maxY, b[3])
                            maxSpread = max(maxSpread, spr)
                            maxMargin = max(maxMargin, pm)
                        }

                        refShader.setInputShader("content", inputShader)
                        refShader.setFloatUniform("frame", w.toFloat(), h.toFloat(), padPx, density)
                        refShader.setFloatUniform("morph", t, if (leaving) 1f else 0f, spread, nparts.toFloat())
                        if (hasMotion) refShader.setFloatUniform("motion", fallX, fallY, pushX, pushY)
                        refShader.setFloatUniform("depth", amp, sink, lift, defocus)
                        if (nparts > 0) {
                            refShader.setFloatUniform("parts", boxes)
                            refShader.setFloatUniform("partSpread", spreads)
                            refShader.setFloatUniform("partBounds", minX, minY, maxX, maxY)
                            refShader.setFloatUniform("maxPartSpread", maxSpread)
                        }

                        val variant = MorphShaders.Variant.entries[(if (nparts > 0) 1 else 0) + (if (hasMotion) 2 else 0)]
                        val optShader = optShaders.getValue(variant)
                        optShader.setInputShader("content", inputShader)
                        applyMorphUniforms(
                            ink.music.ui.theme.AgslInputs(optShader), w.toFloat(), h.toFloat(), padPx, density, t, leaving, spread, nparts,
                            tt, t085, sink, lift, amp, defocus, fallX, fallY, pushX, pushY,
                            boxes, spreads, margins, minX, minY, maxX, maxY, maxMargin + 1f, hasMotion,
                        )

                        val expected = renderShaderBytes(w, h, refShader)
                        val actual = renderShaderBytes(w, h, optShader)
                        assertByteIdentical("MORPH parts=$nparts leaving=$leaving t=$t motion=$hasMotion z=$fallZ", w, expected, actual)
                        pairs++
                    }
                }
            }
        }
        assert(pairs >= 120)
        println("ShaderEquivalenceTest.morph: $pairs pairs in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    @Test
    fun grainMatchesV0242ByteForByte() {
        val t0 = System.nanoTime()
        val w = 48; val h = 48; val density = 2.0f
        val input = makePanelInput(w, h)
        val inputShader = BitmapShader(input, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val ref = RuntimeShader(GRAIN_REF)
        val opt = RuntimeShader(GRAIN_SKSL_FOR_TEST)
        for (leaving in listOf(false, true)) {
            for (q in listOf(1, 6, 12, 18, 23)) {
                val t = q / 24f
                ref.setInputShader("content", inputShader)
                ref.setFloatUniform("t", t); ref.setFloatUniform("dens", density); ref.setFloatUniform("inv", if (leaving) 1f else 0f)
                opt.setInputShader("content", inputShader)
                opt.setFloatUniform("keep", 1f - t); opt.setFloatUniform("d07", 0.7f * density); opt.setFloatUniform("inv", if (leaving) 1f else 0f)
                assertByteIdentical("GRAIN q=$q leaving=$leaving", w, renderShaderBytes(w, h, ref), renderShaderBytes(w, h, opt))
            }
        }
        println("ShaderEquivalenceTest.grain in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    @Test
    fun screenSimInkAndFusedMatchV0242ByteForByte() {
        val t0 = System.nanoTime()
        val w = 96; val h = 96
        val input = makePanelInput(w, h)
        val inputShader = BitmapShader(input, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val tonerBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            val r = java.util.Random(7)
            for (y in 0 until 32) for (x in 0 until 32) {
                val a = ((0.6f + 0.4f * r.nextFloat()) * 255).toInt()
                setPixel(x, y, Color.argb(a, 0, 0, 0))
            }
        }
        val tonerShader = BitmapShader(tonerBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        val palettes = listOf(
            "A" to (Color.rgb(0x19, 0x19, 0x19) to Color.rgb(0xEC, 0xEB, 0xE6)),
            "C-backlight" to (Color.rgb(0x1E, 0x21, 0x25) to Color.rgb(0xD8, 0xE6, 0xEC)),
            "C-dark" to (Color.rgb(0x1E, 0x21, 0x25) to Color.rgb(0xC4, 0xC7, 0xBF)),
            "D-backlight" to (Color.rgb(0x0F, 0x17, 0x1A) to Color.rgb(0xD0, 0xE4, 0xE7)),
            "D-dark" to (Color.rgb(0x17, 0x1A, 0x10) to Color.rgb(0xC3, 0xC7, 0xB8)),
        )

        val simRef = RuntimeShader(SIM_REF)
        val simOpt = RuntimeShader(ScreenSimShaders.simSksl)
        val inkRef = RuntimeShader(INK_REF).apply {
            setInputShader("content", inputShader)
            setInputShader("toner", tonerShader)
        }
        val inkOpt = RuntimeShader(ScreenSimShaders.inkSksl).apply {
            setInputShader("content", inputShader)
            setInputShader("toner", tonerShader)
        }
        val simForChain = RuntimeShader(SIM_REF).apply {
            setFloatUniform("cell", 3f); setFloatUniform("mode", 0f); setFloatUniform("colour", 0f)
        }
        val inkForChain = RuntimeShader(INK_REF).apply { setInputShader("toner", tonerShader) }
        val simInk = RuntimeShader(ScreenSimShaders.simInkSksl).apply { setInputShader("toner", tonerShader) }

        for ((pname, pair) in palettes) {
            val (inkColor, paperColor) = pair
            inkRef.setColorUniform("paper", paperColor)
            inkOpt.setColorUniform("paper", paperColor)
            assertByteIdentical("INK $pname", w, renderShaderBytes(w, h, inkRef), renderShaderBytes(w, h, inkOpt))

            for (mode in listOf(0f, 1f, 2f)) {
                for (colour in if (mode == 1f) listOf(0f, 1f) else listOf(0f)) {
                    for (sh in listOf(simRef, simOpt)) {
                        sh.setInputShader("content", inputShader)
                        sh.setFloatUniform("cell", 3f)
                        sh.setFloatUniform("mode", mode)
                        sh.setFloatUniform("colour", colour)
                        sh.setColorUniform("ink", inkColor)
                        sh.setColorUniform("paper", paperColor)
                    }
                    assertByteIdentical("SIM $pname mode=$mode colour=$colour", w, renderShaderBytes(w, h, simRef), renderShaderBytes(w, h, simOpt))
                }
            }

            if (pname == "A") {
                simForChain.setColorUniform("ink", inkColor); simForChain.setColorUniform("paper", paperColor)
                inkForChain.setColorUniform("paper", paperColor)
                val chainedFx = RenderEffect.createChainEffect(
                    RenderEffect.createRuntimeShaderEffect(simForChain, "content"),
                    RenderEffect.createRuntimeShaderEffect(inkForChain, "content"),
                )
                val chainedOut = renderNodeEffectBytes(w, h, input, chainedFx)

                simInk.setColorUniform("ink", inkColor); simInk.setColorUniform("paper", paperColor)
                val simInkOut = renderNodeEffectBytes(w, h, input, RenderEffect.createRuntimeShaderEffect(simInk, "content"))
                assertByteIdentical("SIM_INK $pname fused vs chain", w, chainedOut, simInkOut)
            }
        }
        println("ShaderEquivalenceTest.screenSim in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    @Test
    fun washMatchesV0242ByteForByte() {
        val t0 = System.nanoTime()
        val ref = RuntimeShader(WASH_REF)
        val opt = RuntimeShader(AmbientShaders.washSksl)
        val flowX = 123.4f; val flowY = -56.7f
        val env = 0.65f; val level = 1.2f
        val tint = Color.rgb(0x19, 0x19, 0x19)
        for ((w, h, dens, depth) in listOf(
            listOf(96f, 96f, 2.0f, 64f),
            listOf(128f, 128f, 0.3f, 20f),
        )) {
            val wi = w.toInt(); val hi = h.toInt()
            val k9 = 9f * dens
            for (levels in listOf(0f, 15f)) {
                for (cell in listOf(0f, 4f)) {
                    ref.setFloatUniform("size", w, h)
                    ref.setFloatUniform("dens", dens); ref.setFloatUniform("cell", cell)
                    ref.setFloatUniform("flow", flowX, flowY); ref.setFloatUniform("depth", depth)
                    ref.setFloatUniform("env", env); ref.setFloatUniform("level", level)
                    ref.setFloatUniform("levels", levels); ref.setColorUniform("tint", tint)

                    opt.setFloatUniform("size", w, h)
                    opt.setFloatUniform("k9", k9)
                    opt.setFloatUniform("cell", cell)
                    opt.setFloatUniform("flow", flowX, flowY); opt.setFloatUniform("depth", depth)
                    opt.setFloatUniform("most", depth * 1.6f); opt.setFloatUniform("d95", 95f * dens)
                    opt.setFloatUniform("veinFlow", flowX / (260f * dens), flowY / (260f * dens))
                    opt.setFloatUniform("aScale", level * (0.1f + 0.11f * env)); opt.setFloatUniform("cap", 0.34f)
                    opt.setFloatUniform("levels", levels); opt.setColorUniform("tint", tint)

                    assertByteIdentical("WASH w=$wi dens=$dens levels=$levels cell=$cell", wi, renderShaderBytes(wi, hi, ref), renderShaderBytes(wi, hi, opt))
                }
            }
        }
        println("ShaderEquivalenceTest.wash in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    /**
     * 墨韵律动 as a pass over the pages (A): a marked picture is left exactly as it was, even at the screen's edge; the
     * page round it darkens as the wash drawn over it with Multiply did (within a step), and the middle is untouched.
     */
    @Test
    fun washPassLeavesMarkedPicturesAlone() {
        val w = 128; val h = 128; val dens = 2f; val depth = 24f
        val paper = Color.rgb(0xEC, 0xEB, 0xE6)
        val tint = Color.rgb(0x19, 0x19, 0x19)
        fun set(sh: RuntimeShader) {
            sh.setFloatUniform("size", w.toFloat(), h.toFloat()); sh.setFloatUniform("k9", 9f * dens); sh.setFloatUniform("cell", 0f)
            sh.setFloatUniform("flow", 12f, -7f); sh.setFloatUniform("depth", depth); sh.setFloatUniform("most", depth * 1.6f)
            sh.setFloatUniform("d95", 95f * dens); sh.setFloatUniform("veinFlow", 12f / (260f * dens), -7f / (260f * dens))
            sh.setFloatUniform("aScale", 1f * (0.1f + 0.11f * 0.8f)); sh.setFloatUniform("cap", 0.34f)
            sh.setFloatUniform("levels", 0f); sh.setColorUniform("tint", tint)
        }
        // the page, and a marked picture (alpha 254) reaching the left edge
        val page = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            val c = Canvas(this); c.drawColor(paper)
            c.drawRect(0f, 30f, 40f, 70f, Paint().apply { color = Color.rgb(200, 40, 30) })
            c.drawRect(0f, 30f, 40f, 70f, Paint().apply { color = Color.argb(254, 0, 0, 0); xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        }
        val plain = renderHwBytes(w, h) { cv -> cv.drawBitmap(page, 0f, 0f, null) }
        val pass = RuntimeShader(AmbientShaders.washPassSksl).also { set(it) }
        val passed = renderNodeEffectBytes(w, h, page, RenderEffect.createRuntimeShaderEffect(pass, "content"))
        // the wash drawn over the page as before, for comparison
        val canvasWash = RuntimeShader(AmbientShaders.washSksl).also { set(it) }
        val drawn = renderHwBytes(w, h) { cv ->
            cv.drawBitmap(page, 0f, 0f, null)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = canvasWash; blendMode = android.graphics.BlendMode.MULTIPLY })
        }
        fun px(b: ByteArray, x: Int, y: Int, c: Int) = b[(y * w + x) * 4 + c].toInt() and 0xff
        var darker = 0; var worst = 0; var where = ""
        for (y in 0 until h) for (x in 0 until w) {
            val inPicture = x < 40 && y in 30 until 70
            for (c in 0..3) {
                if (inPicture) assertEquals("the picture is untouched at ($x,$y)", px(plain, x, y, c), px(passed, x, y, c))
                else if (kotlin.math.abs(px(drawn, x, y, c) - px(passed, x, y, c)) > worst) {
                    worst = kotlin.math.abs(px(drawn, x, y, c) - px(passed, x, y, c))
                    where = "($x,$y) c$c plain ${(0..3).map { px(plain, x, y, it) }} drawn ${(0..3).map { px(drawn, x, y, it) }} pass ${(0..3).map { px(passed, x, y, it) }}"
                }
            }
            if (!inPicture && px(passed, x, y, 0) < px(plain, x, y, 0) - 4) darker++
            // (more than 1.6 depths from every edge)
            if (x in 56..72 && y in 56..72) for (c in 0..3) assertEquals("the middle is untouched", px(plain, x, y, c), px(passed, x, y, c))
        }
        assertTrue("the edge darkens ($darker px)", darker > 300)
        assertTrue("as the wash drawn over the page did (worst $worst at $where)", worst <= 3)
    }

    @Test
    fun coronaMatchesV0242ByteForByte() {
        val t0 = System.nanoTime()
        val w = 128; val h = 128
        val fl = 36f; val ft = 36f; val fr = 92f; val fb = 92f
        val reach = 28f; val cell = 2f; val time = 3.7f; val lanes = round(6.2831853f * 28f / (cell * 1.6f))
        val leanX = 8f; val leanY = -5f; val pushX = -4f; val pushY = 6f
        val level = 1.1f; val loud = 0.5f; val rise = 0.7f
        val tint = Color.rgb(0x19, 0x19, 0x19)
        val bg = Color.rgb(0xEC, 0xEB, 0xE6)
        val paper = Color.rgb((0xEC * 0.93f + 0.012f * 255).toInt(), (0xEB * 0.93f + 0.012f * 255).toInt(), (0xE6 * 0.93f + 0.02f * 255).toInt())

        val covA = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.rgb(40, 110, 80)) }
        val covB = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.rgb(190, 90, 40)) }
        fun makeCovShader(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale((fr - fl) / b.width, (fb - ft) / b.height); postTranslate(fl, ft) })
        }
        val shA = makeCovShader(covA); val shB = makeCovShader(covB)

        val ref = RuntimeShader(CORONA_REF)
        val opt = RuntimeShader(AmbientShaders.coronaSksl)

        fun setRef(pass: Float, hasCover: Float, mark: Float) {
            ref.setFloatUniform("frame", fl, ft, fr, fb); ref.setFloatUniform("cell", cell)
            ref.setFloatUniform("time", time); ref.setFloatUniform("reach", reach)
            ref.setFloatUniform("lanes", lanes); ref.setFloatUniform("lean", leanX, leanY)
            ref.setFloatUniform("push", pushX, pushY); ref.setFloatUniform("level", level)
            ref.setFloatUniform("loud", loud); ref.setFloatUniform("rise", rise)
            ref.setFloatUniform("hasCover", hasCover); ref.setFloatUniform("mixAB", 0.4f)
            ref.setInputShader("coverA", shA); ref.setInputShader("coverB", shB)
            ref.setFloatUniform("mark", mark); ref.setFloatUniform("pass", pass)
            ref.setColorUniform("tint", tint); ref.setColorUniform("paper", paper)
        }
        fun setOpt(pass: Float, hasCover: Float, mark: Float) {
            val gk = max(rise, 0.01f) / reach
            opt.setFloatUniform("frame", fl, ft, fr, fb)
            opt.setFloatUniform("boxGeo", (fl + fr) * 0.5f, (ft + fb) * 0.5f, (fr - fl) * 0.5f, (fb - ft) * 0.5f)
            opt.setFloatUniform("pre", gk, cell * 1.6f, 6.2831853f / lanes, 1.5f * level * (0.85f + 0.3f * loud))
            opt.setFloatUniform("cell", cell); opt.setFloatUniform("time", time)
            opt.setFloatUniform("reach", reach); opt.setFloatUniform("lanes", lanes)
            opt.setFloatUniform("bloom", 1f)     // spread all the way out (playing): as before
            opt.setFloatUniform("lean", leanX, leanY); opt.setFloatUniform("push", pushX, pushY)
            opt.setFloatUniform("hasCover", hasCover); opt.setFloatUniform("mixAB", 0.4f)
            opt.setInputShader("coverA", shA); opt.setInputShader("coverB", shB)
            opt.setFloatUniform("mark", mark); opt.setFloatUniform("pass", pass)
            opt.setColorUniform("tint", tint); opt.setColorUniform("paper", paper); opt.setColorUniform("bg", bg)
        }

        fun drawStrips(cv: Canvas, sh: RuntimeShader, xfer: PorterDuffXfermode?) {
            val p = Paint().apply { shader = sh; xfermode = xfer; isAntiAlias = false }
            val l = max(0f, fl - reach * 1.05f - max(0f, -(leanX * 1.84f + pushX * 1.6f)))
            val t = max(0f, ft - reach * 1.05f - max(0f, -(leanY * 1.84f + pushY * 1.6f)))
            val r = min(w.toFloat(), fr + reach * 1.05f + max(0f, leanX * 1.84f + pushX * 1.6f))
            val bt = min(h.toFloat(), fb + reach * 1.05f + max(0f, leanY * 1.84f + pushY * 1.6f))
            if (ft > t) cv.drawRect(l, t, r, ft, p)
            if (bt > fb) cv.drawRect(l, fb, r, bt, p)
            if (fl > l) cv.drawRect(l, ft, fl, fb, p)
            if (r > fr) cv.drawRect(fr, ft, r, fb, p)
        }

        for ((hasCover, mark) in listOf(0f to 0f, 1f to 0f, 1f to 1f)) {
            val expBmp = renderHwBytes(w, h) { expCv ->
                expCv.drawColor(bg)
                setRef(0f, hasCover, mark)
                expCv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = ref })
                if (mark > 0.5f) {
                    setRef(1f, hasCover, mark)
                    expCv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = ref; xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
                }
            }

            val actBmp = renderHwBytes(w, h) { actCv ->
                actCv.drawColor(bg)
                setOpt(0f, hasCover, mark)
                drawStrips(actCv, opt, null)
                if (mark > 0.5f) {
                    setOpt(1f, hasCover, mark)
                    drawStrips(actCv, opt, PorterDuffXfermode(PorterDuff.Mode.DST_IN))
                }
            }
            assertByteIdentical("CORONA 4-strip hasCover=$hasCover mark=$mark", w, expBmp, actBmp)
        }
        println("ShaderEquivalenceTest.corona in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    @Test
    fun ditherMatchesV0242ByteForByte() {
        val t0 = System.nanoTime()
        val w = 80; val h = 48
        val input = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            val cv = Canvas(this)
            cv.drawColor(Color.TRANSPARENT)
            val p = Paint().apply { isAntiAlias = true; color = Color.argb(255, 25, 25, 25); textSize = 18f }
            cv.drawText("歌词模糊测试", 6f, 28f, p)
        }
        val inputShader = BitmapShader(input, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val ref = RuntimeShader(DITHER_REF)
        val opt = RuntimeShader(DITHER)
        for (past in listOf(false, true)) {
            for (q in listOf(1, 10, 20, 40, 80, 120)) {
                val d = q / 40f
                val gain = 1f + 0.35f * d.coerceAtMost(1f)
                val dots = (1f - 0.17f * d) * (if (past) 1f - 0.12f * d.coerceAtMost(1f) else 1f)
                val sharp = (1f - d / 1.1f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
                for (sh in listOf(ref, opt)) {
                    sh.setInputShader("content", inputShader)
                    sh.setFloatUniform("ink", 0.3f, 0.3f, 0.28f, 1f)
                    sh.setFloatUniform("gain", gain)
                    sh.setFloatUniform("dots", dots)
                    sh.setFloatUniform("cell", 2f)
                    sh.setFloatUniform("sharp", sharp)
                }
                assertByteIdentical("DITHER q=$q past=$past", w, renderShaderBytes(w, h, ref), renderShaderBytes(w, h, opt))
            }
        }
        println("ShaderEquivalenceTest.dither in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    companion object {
        private const val MAX_W = 128
        private const val MAX_H = 128
        private var imageReader: ImageReader? = null
        private var hwRenderer: HardwareRenderer? = null
        private var rootNode: RenderNode? = null

        private fun ensureRenderer() {
            if (hwRenderer != null) return
            val reader = ImageReader.newInstance(MAX_W, MAX_H, PixelFormat.RGBA_8888, 2)
            val renderer = HardwareRenderer()
            val root = RenderNode("root").apply { setPosition(0, 0, MAX_W, MAX_H) }
            renderer.setContentRoot(root)
            renderer.setSurface(reader.surface)
            imageReader = reader
            hwRenderer = renderer
            rootNode = root
        }

        @AfterClass
        @JvmStatic
        fun tearDownRenderer() {
            hwRenderer?.destroy(); hwRenderer = null
            imageReader?.close(); imageReader = null
            rootNode = null
        }

        private const val MORPH_REF = """
uniform shader content;
uniform float4 frame;
uniform float4 morph;
uniform float4 motion;
uniform float4 depth;
uniform float4 partBounds;
uniform float maxPartSpread;
uniform float4 parts[16];
uniform float partSpread[16];
float hash(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1, 0)), f.x), mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
}
float depthAt(float2 q, float2 lo, float2 hi, float2 hs) {
    float2 e = min(q - lo, hi - q);
    return clamp(min(e.x / hs.x, e.y / hs.y), 0.0, 1.0);
}
float3 travel(float2 p, float2 lo, float2 hi, float spr, bool own, float r24, float hh, float z, float2 jit, float tt, float2 mot) {
    float dens = frame.w;
    float2 mid = (lo + hi) * 0.5;
    float2 hs = max((hi - lo) * 0.5, float2(1.0));
    float2 q = own ? mid + (p - mid) * (1.0 + z) : p;
    float2 rel = q - mid;
    float2 ed = max(hs - abs(rel), float2(0.0)) + 3.0 * dens;
    float2 e = sign(rel) / (ed * ed * ed * ed);
    float2 n = e / max(length(e), 1e-30);
    float rim = 1.0 - depthAt(q, lo, hi, hs);
    float go = spr * (0.12 + 0.88 * pow(rim, 1.5)) * 1.9 * r24;
    float2 D = (n + float2(-n.y, n.x) * hh * 0.6) * go * tt;
    if (depth.x > 0.0) D += mot;
    return float3(q - D + jit, z);
}
half4 grain(float2 p, float3 s, float2 lo, float2 hi, inout float nn) {
    float t = morph.x, inv = morph.y, dens = frame.w;
    float sink = depth.y, lift = depth.z;
    half4 col = content.eval(s.xy);
    float a = float(col.a);
    if (a < 0.004) return half4(0);
    bool leaving = inv > 0.5;
    if (nn < 0.0) {
        nn = 0.74 * hash(floor(p) + 71.3) + 0.26 * vn(p / (0.7 * dens) + float2(3.0, 9.0));
        if (leaving) nn = 1.0 - nn;
    }
    float2 hs = max((hi - lo) * 0.5, float2(1.0));
    float deep = clamp(abs(sink) / 0.3, 0.0, 1.0);
    float rate = mix(1.45, 1.0, smoothstep(0.0, 0.6, depthAt(s.xy, lo, hi, hs))) * (1.0 - 0.3 * deep);
    float tk = leaving ? t : min(1.0, t * 1.25);
    float z = s.z;
    float fog = z >= 0.0 ? 1.0 - 0.7 * clamp(z / 0.45, 0.0, 1.0) : 1.0 - 0.8 * clamp(-z / max(lift, 0.01), 0.0, 1.0);
    float keep = clamp(a * (1.0 + 1.6 * tk), 0.0, 1.0) * clamp(1.0 - tk * rate, 0.0, 1.0) * fog * (1.0 - smoothstep(0.78, 1.0, tk));
    if (a > 0.9863 && a < 0.9984) {
        if (keep <= nn) return half4(0);
        return half4(col.rgb / col.a * 0.996078, 0.996078);
    }
    float k = smoothstep(max(nn - 0.05, 0.0), nn + 0.05, keep);
    if (k <= 0.0) return half4(0);
    return half4(col.rgb / col.a, 1.0) * half(k);
}
bool inside(float2 q, float4 b) { return q.x >= b.x && q.x <= b.z && q.y >= b.y && q.y <= b.w; }
half4 main(float2 p) {
    float nparts = morph.w;
    float t = morph.x, inv = morph.y, dens = frame.w;
    float2 g = floor(p);
    bool leaving = inv > 0.5;
    float dir = leaving ? 1.0 : -1.0;
    float r = 0.25 * vn(p / (2.5 * dens) + float2(inv * 17.0, 3.0)) + 0.75 * hash(g);
    float r24 = pow(r, 2.4);
    float hh = hash(g + 5.3) - 0.5;
    float tt = pow(t, 1.3);
    float z = 0.0;
    float2 jit = float2(0.0);
    if (depth.y != 0.0) {
        z = max(depth.y * dir * pow(t, 0.85) * (0.25 + 1.5 * hash(g + 31.7)), -depth.z);
        jit = (float2(hash(g + 11.1), hash(g + 23.9)) - 0.5) * 2.0 * depth.w * abs(z);
    }
    float2 mot = float2(0.0);
    if (depth.x > 0.0) mot = dir * (motion.xy * depth.x * (0.4 + 0.9 * r) * (leaving ? 1.0 : 0.85) + motion.zw) * tt;
    float nn = -1.0;
    float margin = maxPartSpread * 1.9 + depth.w * 0.5 + depth.x + 3.0;
    if (nparts > 0.0 && inside(p, partBounds + float4(-margin, -margin, margin, margin))) {
        for (int i = 0; i < 16; i++) {
            if (float(i) >= nparts) break;
            float4 b = parts[i];
            float m = partSpread[i] * 1.9 + depth.w * 0.5 + depth.x + 2.0;
            if (p.x > b.x - m && p.x < b.z + m && p.y > b.y - m && p.y < b.w + m) {
                float3 s = travel(p, b.xy, b.zw, partSpread[i], true, r24, hh, z, jit, tt, mot);
                if (inside(s.xy, b)) { half4 c = grain(p, s, b.xy, b.zw, nn); if (c.a > 0.0) return c; }
            }
        }
    }
    float2 lo = float2(frame.z); float2 hi = frame.xy - lo;
    float3 s = travel(p, lo, hi, morph.z, nparts < 0.5, r24, hh, z, jit, tt, mot);
    if (nparts > 0.0 && inside(s.xy, partBounds)) {
        for (int i = 0; i < 16; i++) {
            if (float(i) >= nparts) break;
            if (inside(s.xy, parts[i])) return half4(0);
        }
    }
    return grain(p, s, lo, hi, nn);
}
"""

        private const val GRAIN_REF = """
uniform shader content;
uniform float t;
uniform float dens;
uniform float inv;
float hash(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1, 0)), f.x), mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
}
half4 main(float2 p) {
    half4 c = content.eval(p);
    if (c.a < 0.004) return half4(0);
    float n = 0.74 * hash(floor(p) + 71.3) + 0.26 * vn(p / (0.7 * dens) + float2(3.0, 9.0));
    if (inv > 0.5) n = 1.0 - n;
    if (1.0 - t <= n) return half4(0);
    return c;
}
"""

        private const val SIM_REF = """
uniform shader content;
uniform float cell;
uniform float mode;
uniform float colour;
layout(color) uniform half4 ink;
layout(color) uniform half4 paper;
float3 toG(float3 c) { return pow(max(c, float3(0.0)), float3(1.0 / 2.2)); }
float3 toL(float3 c) { return pow(c, float3(2.2)); }
float bayer2(float2 a) { a = floor(a); return fract(a.x * 0.5 + a.y * a.y * 0.75); }
float bayer4(float2 a) { return bayer2(0.5 * a) * 0.25 + bayer2(a); }
float lumG(float3 c) { return dot(toG(c), float3(0.299, 0.587, 0.114)); }
float ramp(float3 c) {
    float li = lumG(float3(ink.rgb)); float lp = lumG(float3(paper.rgb));
    return clamp((lumG(c) - li) / max(lp - li, 0.001), 0.0, 1.0);
}
float3 over(half4 c) { return float3(c.rgb) + float3(paper.rgb) * (1.0 - float(c.a)); }
float3 tone(float q) { return toL(mix(toG(float3(ink.rgb)), toG(float3(paper.rgb)), q)); }
float dith(float3 c, float b) {
    float3 g = toG(c); float3 gi = toG(float3(ink.rgb)); float3 gp = toG(float3(paper.rgb));
    float3 d = gp - gi; float t = clamp(dot(g - gi, d) / max(dot(d, d), 0.0001), 0.0, 1.0);
    return distance(g, gi + d * t) < 0.06 ? 0.5 : b;
}
bool marked(float a) { return a > 0.9863 && a < 0.9984; }
half4 main(float2 p) {
    if (mode < 0.5) {
        half4 c0 = content.eval(p);
        if (marked(float(c0.a))) return half4(half3(over(c0)), 1.0);
        float t = ramp(over(c0));
        float q = clamp(floor(t * 15.0 + dith(over(c0), bayer4(p))) / 15.0, 0.0, 1.0);
        float3 gi = toG(float3(ink.rgb)); float3 gp = toG(float3(paper.rgb));
        float3 panelWhite = gp * 0.93 + float3(0.012, 0.012, 0.02);
        float3 panelInk = mix(gi, float3(0.3), 0.35);
        float2 cap = floor(p / 2.0);
        float grain = fract(sin(dot(cap, float2(12.9898, 78.233))) * 43758.5453) - 0.5;
        float3 g = mix(panelInk, panelWhite, q) + grain * (0.01 + 0.022 * q);
        return half4(half3(toL(clamp(g, 0.0, 1.0))), 1.0);
    }
    float2 id = floor(p / cell);
    float2 f = p / cell - id;
    float3 c = over(content.eval((id + 0.5) * cell));
    float best = ramp(c);
    for (int k = 0; k < 4; k++) {
        float2 o = float2(k == 1 || k == 3 ? 0.8 : 0.2, k >= 2 ? 0.8 : 0.2);
        float3 sm = over(content.eval((id + o) * cell));
        float r = ramp(sm);
        if (r < best - 0.04) { best = r; c = sm; }
    }
    if (mode < 1.5) {
        float b = dith(c, bayer4(id));
        float3 col;
        if (colour > 0.5 && b != 0.5) {
            float3 g = clamp(floor(toG(c) * 6.0 + float3(b)) / 6.0, 0.0, 1.0);
            col = toL(mix(g, g * toG(float3(paper.rgb)), 0.3));
        } else {
            float t = ramp(c);
            float q = clamp(floor(t * 7.0 + b) / 7.0, 0.0, 1.0);
            col = tone(q);
        }
        if (cell >= 3.0 && (f.x > 1.0 - 1.0 / cell || f.y > 1.0 - 1.0 / cell)) col = mix(col, float3(paper.rgb), 0.25);
        return half4(half3(col), 1.0);
    }
    float3 g = toG(c);
    float3 gp = toG(float3(paper.rgb)); float3 gi = toG(float3(ink.rgb));
    if (distance(g, gp) > 0.04 && distance(g, gi) > 0.04) {
        float b = dith(c, bayer4(id));
        if (b == 0.5) { float3 dd = gp - gi; float t = clamp(dot(g - gi, dd) / max(dot(dd, dd), 0.0001), 0.0, 1.0); g = gi + dd * (floor(t * 4.0 + 0.5) / 4.0); }
        else g = clamp(floor(g * 4.0 + float3(b)) / 4.0, 0.0, 1.0);
    }
    float d = length(f - 0.5);
    float m = clamp((0.44 - d) * cell + 0.5, 0.0, 1.0);
    float3 base = toL(gp * 0.94);
    return half4(half3(mix(base, toL(g), m)), 1.0);
}
"""

        private const val INK_REF = """
uniform shader content;
uniform shader toner;
layout(color) uniform half4 paper;
float lumG(float3 c) { return dot(pow(max(c, float3(0.0)), float3(1.0 / 2.2)), float3(0.299, 0.587, 0.114)); }
bool marked(float a) { return a > 0.9863 && a < 0.9984; }
half4 main(float2 p) {
    half4 c = content.eval(p);
    float3 col = float3(c.rgb) + float3(paper.rgb) * (1.0 - float(c.a));
    if (marked(float(c.a))) return c;
    float d = clamp(1.0 - lumG(col) / max(lumG(float3(paper.rgb)), 0.001), 0.0, 1.0);
    float n = float(toner.eval(p).a);
    float k = mix(1.0, n, smoothstep(0.03, 0.4, d) * (0.75 + 0.25 * smoothstep(0.3, 0.7, d)));
    return half4(half3(mix(float3(paper.rgb), col, k)), 1.0);
}
"""

        private const val WASH_REF = """
uniform float2 size;
uniform float dens;
uniform float cell;
uniform float2 flow;
uniform float depth;
uniform float env;
uniform float level;
uniform float levels;
layout(color) uniform half4 tint;
float h(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float bayer2(float2 a) { a = floor(a); return fract(dot(a, float2(0.5, a.y * 0.75))); }
float bayer4(float2 a) { return bayer2(0.5 * a) * 0.25 + bayer2(a) + 1.0 / 32.0; }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(h(i), h(i + float2(1, 0)), f.x), mix(h(i + float2(0, 1)), h(i + float2(1, 1)), f.x), f.y);
}
float fbm(float2 x) { return 0.55 * vn(x) + 0.3 * vn(x * 2.07 + float2(5.2, 1.3)) + 0.15 * vn(x * 4.31 + float2(1.7, 9.2)); }
half4 main(float2 p) {
    float2 q = cell > 0.5 ? (floor(p / cell) + 0.5) * cell : p;
    float k = 9.0 * dens;
    float e = -k * log(exp(-q.x / k) + exp(-q.y / k) + exp(-(size.x - q.x) / k) + exp(-(size.y - q.y) / k));
    float most = depth * 1.6;
    if (e >= most) return half4(0);
    float2 x = (q + flow) / (95.0 * dens);
    float w = fbm(x + 0.7 * float2(vn(x * 0.6 + 3.1), vn(x * 0.6 - 2.3)));
    float reach = depth * (0.4 + 1.2 * w);
    if (e >= reach) return half4(0);
    float f = 1.0 - e / reach;
    float tone = f * f * (3.0 - 2.0 * f);
    float vein = 0.7 + 0.6 * fbm(x * 2.4 - flow / (260.0 * dens));
    float a = clamp(level * tone * vein * (0.1 + 0.11 * env), 0.0, 0.34);
    if (levels > 0.5) a = floor(a * levels + bayer4(p)) / levels;
    return tint * half(a);
}
"""

        private const val CORONA_REF = """
uniform float4 frame;
uniform float cell;
uniform float time;
uniform float reach;
uniform float lanes;
uniform float2 lean;
uniform float2 push;
uniform float level;
uniform float loud;
uniform float rise;
uniform float hasCover;
uniform float mixAB;
uniform shader coverA;
uniform shader coverB;
uniform float mark;
uniform float pass;
layout(color) uniform half4 tint;
layout(color) uniform half4 paper;
float h(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
half4 none() { return pass > 0.5 ? half4(1.0) : half4(0.0); }
float2 shiftAt(float k) { return lean * pow(k, 1.3) + push * k; }
float4 laneAt(float2 q) {
    float2 c0 = (frame.xy + frame.zw) * 0.5;
    float2 hs = (frame.zw - frame.xy) * 0.5;
    float2 rel = q - c0;
    float rho = max(length(rel), 1e-3);
    float2 u = rel / rho;
    float te = min(hs.x / max(abs(u.x), 1e-4), hs.y / max(abs(u.y), 1e-4));
    float a0 = (atan(rel.y, rel.x) / 6.2831853 + 0.5) * lanes;
    return float4(mod(floor(a0), lanes), fract(a0), rho, te);
}
float speedOf(float lane) { return (0.5 + 0.9 * h(float2(lane, 3.0))) * reach * 0.3; }
float3 grainAt(float lane, float slot, float gk, float pitch) {
    float2 c0 = (frame.xy + frame.zw) * 0.5;
    float2 hs = (frame.zw - frame.xy) * 0.5;
    float ang = ((lane + 0.5) / lanes - 0.5) * 6.2831853;
    float2 u = float2(cos(ang), sin(ang));
    float te = min(hs.x / max(abs(u.x), 1e-4), hs.y / max(abs(u.y), 1e-4));
    float dm = (exp(gk * ((slot + 0.5) * pitch + speedOf(lane) * time)) - 1.0) / gk;
    float2 jit = (float2(h(float2(lane, slot) + 7.0), h(float2(lane, slot) + 13.0)) - 0.5) * 0.9;
    return float3(c0 + u * (te + dm) + jit + shiftAt(clamp(dm / reach, 0.0, 1.6)), dm);
}
half4 main(float2 p) {
    float2 v = p - clamp(p, frame.xy, frame.zw);
    float d0 = length(v);
    if (d0 <= 0.0) return none();
    float gk = max(rise, 0.01) / reach;
    float pitch = cell * 1.6;
    float2 q = p - shiftAt(clamp(d0 / reach, 0.0, 1.6));
    float4 L = laneAt(q);
    if (L.z - L.w <= 0.0) return none();
    float slot = floor((log(1.0 + gk * (L.z - L.w)) / gk - speedOf(L.x) * time) / pitch);
    float3 G = grainAt(L.x, slot, gk, pitch);
    q = p - shiftAt(clamp(G.z / reach, 0.0, 1.6));
    L = laneAt(q);
    float d = L.z - L.w;
    if (d <= 0.0) return none();
    float lane = L.x;
    float dl = log(1.0 + gk * d) / gk - speedOf(lane) * time;
    slot = floor(dl / pitch);
    G = grainAt(lane, slot, gk, pitch);
    float2 g = float2(lane, slot);
    float dq = length(q - clamp(q, frame.xy, frame.zw));
    float grow = 1.0 + gk * dq;
    float room = min(L.z * 6.2831853 / lanes, pitch * (1.0 + gk * d));
    float cz = max(1.0, min(cell * grow, room - 1.0));
    float rr = length(p - G.xy) / (0.5 * cz);
    if (cz < 3.5) {
        float k = floor(cz + 0.5);
        float2 f = floor(p) - floor(G.xy - k * 0.5 + 0.5);
        if (f.x < 0.0 || f.y < 0.0 || f.x >= k || f.y >= k) return none();
    } else if (rr > 1.0) return none();
    float soft = clamp((grow - 1.0) * 1.4, 0.0, 1.0);
    if (h(floor(p) + 0.37) > mix(1.0, 1.0 - smoothstep(0.24, 1.0, rr), soft)) return none();
    float life = fract(h(g + 9.0) + time * (0.35 + 0.4 * h(g + 4.0)));
    float dens = min(0.72, 1.5 * level * (0.9 * exp(-dq / (reach * 0.1)) + 0.28 * exp(-dq / (reach * 0.35))) * (0.85 + 0.3 * loud) / (grow * grow));
    if (h(g) >= dens) return none();
    float a = (0.6 + 0.35 * h(g + 2.0)) * smoothstep(0.0, 0.12, life) * (1.0 - smoothstep(0.7, 1.0, life));
    a *= (1.0 - smoothstep(reach * 0.5, reach, dq)) / sqrt(grow);
    half4 col = tint;
    if (hasCover > 0.5) {
        float2 c0 = (frame.xy + frame.zw) * 0.5;
        float2 e = clamp(c0 + (q - c0) / L.z * L.w, frame.xy + 1.0, frame.zw - 1.0);
        half3 cc = mix(coverA.eval(e).rgb, coverB.eval(e).rgb, half(mixAB));
        col = half4(mix(cc, tint.rgb, 0.18), 1.0);
        half3 Y = half3(0.299, 0.587, 0.114);
        float lp = float(dot(paper.rgb, Y));
        float lc = float(dot(col.rgb, Y));
        const float GAP = 0.3;
        if (abs(lc - lp) < GAP) {
            if (lp > 0.5) col.rgb = col.rgb * half(max(lp - GAP, 0.0) / max(lc, 1e-3));
            else { float to = min(lp + GAP, 1.0); col.rgb = mix(col.rgb, half3(1.0), half(clamp((to - lc) / max(1.0 - lc, 1e-3), 0.0, 1.0))); }
        }
        if (mark > 0.5 && a > 0.3) return pass > 0.5 ? half4(0.996078) : half4(mix(paper.rgb, col.rgb, half(a)), 1.0);
    }
    if (pass > 0.5) return half4(1.0);
    return col * half(a);
}
"""

        private const val DITHER_REF = """
uniform shader content;
uniform half4 ink;
uniform float gain;
uniform float dots;
uniform float cell;
uniform float sharp;
half4 main(float2 p) {
    half4 c = content.eval(p);
    float a = clamp(float(c.a) * gain, 0.0, 1.0) * dots;
    float2 q = floor(p / cell);
    float t = fract(52.9829189 * fract(dot(q, float2(0.06711056, 0.00583715))));
    float k = mix(a > t ? 1.0 : 0.0, a, sharp);
    float3 own = c.a > 0.001 ? float3(c.rgb) / float(c.a) : float3(ink.rgb);
    return half4(half3(mix(float3(ink.rgb), own, sharp) * k), half(k));
}
"""
    }
}
