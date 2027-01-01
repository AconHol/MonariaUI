package ink.music.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.view.Surface
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The effects of Android 13 and up on Android 10 to 12: the very same shaders, translated ([glslOf]) and run by OpenGL on a
 * thread of its own. What comes out is a hardware bitmap (Android 10 is the first where one can be made of what OpenGL
 * drew without copying it), drawn where the effect goes, in its place among everything else; it is a frame or two behind
 * the screen it belongs to, which a grain on its way does not show.
 *
 * - [GlPicture]: something a shader draws by itself (the corona, a borderless cover, the ink wash).
 * - [GlLayer]: something on the page drawn through a shader (the ink morph, the lyrics out of focus, a page fading into
 *   another), all of them together on one [GlStage].
 *
 * Android 8 and 9 (and a device where OpenGL fails: [failed]) keep the simpler drawing they had.
 */
object GlEffects {
    /** The setting: off until the user turns it on (0.29.0 turned it on by itself on an upgraded phone). */
    var on by mutableStateOf(false)
    /** OpenGL does not work here (a shader that will not compile, no context): back to the simpler drawing at once. */
    var failed by mutableStateOf(false)
        internal set

    private var asked = false
    private var context: Context? = null

    /**
     * Called as the app opens, before anything is drawn. A graphics driver that takes the app down with it would do so again
     * at every start: after three starts in a row that did not live through their first pictures, the effects
     * stay off for this version of the app, or until the setting is turned on again ([turn]).
     */
    fun start(c: Context) {
        if (asked) return
        asked = true
        context = c.applicationContext
        if (!available) return
        runCatching { if (trials(c) >= 3) failed = true; on = prefs(c).getBoolean("on", false) }
    }

    /**
     * The setting (完整视觉效果): kept here too, for the next start is drawn before the settings are read. [again]: the
     * user turned it on, so effects that had failed get another try.
     */
    fun turn(to: Boolean, again: Boolean = false) {
        if (again && to) { fine(); if (failed && !GlFxTried.broken) failed = false }
        if (on == to) return
        on = to
        val c = context ?: return
        runCatching { prefs(c).edit().putBoolean("on", to).apply() }
    }

    /** Android 10 to 12: older ones cannot show what OpenGL drew, newer ones have the shaders themselves. */
    val available: Boolean get() = !runtimeShaders && Build.VERSION.SDK_INT >= 29 && !forceSimpleDrawing

    private fun prefs(c: Context) = c.getSharedPreferences("ink_gl", Context.MODE_PRIVATE)
    private fun version(c: Context) = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode }.getOrDefault(0L)
    private fun trials(c: Context) = prefs(c).let { if (it.getLong("version", -1) == version(c)) it.getInt("trials", 0) else 0 }

    /** OpenGL is about to start (its own thread). */
    @Synchronized internal fun trying() { if (tried) return; tried = true; val c = context ?: return; runCatching { val n = trials(c) + 1; prefs(c).edit().putLong("version", version(c)).putInt("trials", n).commit() } }
    private var tried = false
    /** It has been drawing for a while. */
    internal fun fine() { val c = context ?: return; runCatching { prefs(c).edit().putInt("trials", 0).apply() } }
}

/** Whether OpenGL itself said no in this run (no use asking again before the app starts anew). */
internal object GlFxTried { @Volatile var broken = false }

/** Whether the effects are drawn by OpenGL here (see [GlEffects]). */
val glEffects: Boolean get() = GlEffects.available && GlEffects.on && !GlEffects.failed

/** Whether the shader effects are drawn at all: natively (Android 13 and up) or by OpenGL. */
val shaderEffects: Boolean get() = runtimeShaders || glEffects

/** Gets the programs of [agsl] ready ahead of their first use, where the effects are drawn by OpenGL. */
fun warmGl(vararg agsl: String) { if (glEffects) for (s in agsl) GlFx.run { GlFx.program(s) } }

/** The box of whole pixels round [l], [t], [r], [b]. */
fun wholeBox(l: Float, t: Float, r: Float, b: Float) = IntRect(floor(l).toInt(), floor(t).toInt(), ceil(r).toInt(), ceil(b).toInt())

/** The box of whole pixels inside [l], [t], [r], [b]; null: there is none. */
fun insideBox(l: Float, t: Float, r: Float, b: Float): IntRect? =
    IntRect(ceil(l).toInt(), ceil(t).toInt(), floor(r).toInt(), floor(b).toInt()).takeIf { it.width > 0 && it.height > 0 }

/** The OpenGL side all of it shares: one thread, one context, the programs and the pictures they read. */
@RequiresApi(29)
internal object GlFx {
    private const val TAG = "InkGl"
    // (EGL_IMG_context_priority)
    private const val CONTEXT_PRIORITY = 0x3100
    private const val PRIORITY_LOW = 0x3103
    val main = promptMain()
    private val thread by lazy { HandlerThread("ink-fx", Process.THREAD_PRIORITY_DISPLAY).apply { start() } }
    private val gl by lazy { Handler(thread.looper) }
    /** Waits for the GPU to finish a picture, so that neither the screen nor the next picture does. */
    val waiting by lazy { Handler(HandlerThread("ink-fx-done", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper) }
    val handler get() = gl

    var display: EGLDisplay = EGL14.EGL_NO_DISPLAY; private set
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    var config: EGLConfig? = null; private set
    private var idle: EGLSurface = EGL14.EGL_NO_SURFACE
    private var asked = false
    var largest = 4096; private set
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    /** Runs [block] on OpenGL's thread with the context current; anything going wrong turns the effects off. */
    fun run(block: () -> Unit) { gl.post { now(block) } }
    fun now(block: () -> Unit) {
        try { if (ready()) block() else fail("no context") } catch (e: Throwable) { fail(e.toString()) }
    }

    fun fail(why: String) {
        android.util.Log.w(TAG, "OpenGL effects off: $why")
        GlFxTried.broken = true
        main.post { GlEffects.failed = true }
    }

    private fun ready(): Boolean {
        if (context != EGL14.EGL_NO_CONTEXT) return true
        if (asked) return false
        asked = true
        GlEffects.trying()
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) return false
        val attrs = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RENDERABLE_TYPE, 0x40 /* OpenGL ES 3 */, EGL14.EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0) || n[0] == 0) return false
        config = configs[0]
        // (after the pages' own drawing, where the GPU can tell them apart: a picture that takes it several frames held up
        // everything else on the screen, a list being scrolled too)
        val after = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty().split(' ').contains("EGL_IMG_context_priority")
        fun make(vararg more: Int) = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, *more, EGL14.EGL_NONE), 0)
            ?.takeIf { it != EGL14.EGL_NO_CONTEXT }
        val c = (if (after) make(CONTEXT_PRIORITY, PRIORITY_LOW) else null) ?: make() ?: return false
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(display, idle, idle, c)) return false
        context = c
        val m = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, m, 0); largest = m[0].coerceIn(2048, 8192)
        GLES30.glDisable(GLES30.GL_BLEND); GLES30.glDisable(GLES30.GL_DITHER); GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        main.postDelayed({ GlEffects.fine() }, 1500)
        return true
    }

    fun current(s: EGLSurface = idle): Boolean = EGL14.eglMakeCurrent(display, s, s, context)

    // ---- programs ----
    class Program(val id: Int) {
        class Input(val at: Int, val type: Int, val size: Int)
        val inputs = HashMap<String, Input>()
        fun set(name: String, v: FloatArray) {
            val u = inputs[name] ?: return
            when (u.type) {
                GLES30.GL_FLOAT -> GLES30.glUniform1fv(u.at, min(u.size, v.size), v, 0)
                GLES30.GL_FLOAT_VEC2 -> GLES30.glUniform2fv(u.at, min(u.size, v.size / 2), v, 0)
                GLES30.GL_FLOAT_VEC3 -> GLES30.glUniform3fv(u.at, min(u.size, v.size / 3), v, 0)
                GLES30.GL_FLOAT_VEC4 -> GLES30.glUniform4fv(u.at, min(u.size, v.size / 4), v, 0)
                GLES30.GL_FLOAT_MAT4 -> GLES30.glUniformMatrix4fv(u.at, 1, false, v, 0)
                else -> GLES30.glUniform1i(u.at, v[0].toInt())
            }
        }
        fun set(name: String, a: Float) { inputs[name]?.let { if (it.type == GLES30.GL_FLOAT) GLES30.glUniform1f(it.at, a) else GLES30.glUniform1i(it.at, a.toInt()) } }
        fun set(name: String, a: Float, b: Float) { inputs[name]?.let { GLES30.glUniform2f(it.at, a, b) } }
        fun set(name: String, a: Float, b: Float, c: Float, d: Float) { inputs[name]?.let { GLES30.glUniform4f(it.at, a, b, c, d) } }
    }
    private val programs = HashMap<String, Program>()

    /** [agsl]'s program, compiled the first time it is asked for. */
    fun program(agsl: String): Program = programs.getOrPut(agsl) { link(CORNERS, glslOf(agsl)) }
    /** The same for a shader written in GLSL. */
    fun own(fragment: String, corners: String = CORNERS): Program = programs.getOrPut(fragment) { link(corners, fragment) }

    private fun link(corners: String, fragment: String): Program {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type); GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES30.glGetShaderInfoLog(s).take(400) }
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, corners))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fragment))
        GLES30.glBindAttribLocation(p, 0, "pos")
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "program: " + GLES30.glGetProgramInfoLog(p).take(400) }
        return Program(p).also { made ->
            val n = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_ACTIVE_UNIFORMS, n, 0)
            val size = IntArray(1); val type = IntArray(1)
            for (i in 0 until n[0]) {
                val name = GLES30.glGetActiveUniform(p, i, size, 0, type, 0).substringBefore('[')
                made.inputs[name] = Program.Input(GLES30.glGetUniformLocation(p, name), type[0], size[0])
            }
        }
    }

    fun use(p: Program, i: GlInputs?) {
        GLES30.glUseProgram(p.id)
        if (i == null) return
        for ((k, v) in i.values) p.set(k, v)
        var unit = 1
        for ((k, pic) in i.pictures) {
            val u = p.inputs[k] ?: continue
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            val b = pic.bitmap
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture(b))
            wrap(if (pic.smooth) GLES30.GL_LINEAR else GLES30.GL_NEAREST, if (pic.repeat) GLES30.GL_REPEAT else GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glUniform1i(u.at, unit)
            val w = b.width.toFloat(); val h = b.height.toFloat()
            p.set(k + "_at", pic.sx / w, pic.sy / h, pic.tx / w, pic.ty / h)
            if (pic.repeat) p.set(k + "_in", -1e6f, -1e6f, 1e6f, 1e6f) else p.set(k + "_in", .5f / w, .5f / h, 1f - .5f / w, 1f - .5f / h)
            unit++
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun wrap(filter: Int, wrap: Int = GLES30.GL_CLAMP_TO_EDGE, target: Int = GLES30.GL_TEXTURE_2D) {
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, filter); GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, wrap); GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, wrap)
    }

    /** Draws over [x], [y], [w], [h] of what is being drawn into (from its bottom left). */
    fun fill(x: Int, y: Int, w: Int, h: Int) {
        GLES30.glViewport(x, y, w, h)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    // ---- the pictures the shaders read, as textures: the last few, by the bitmap itself ----
    private class Tex(val of: WeakReference<Bitmap>, val id: Int)
    private val textures = ArrayList<Tex>()
    private fun texture(b: Bitmap): Int {
        textures.indexOfFirst { it.of.get() === b }.let { i -> if (i >= 0) { val t = textures.removeAt(i); textures.add(t); return t.id } }
        val it = textures.iterator()
        while (it.hasNext()) { val t = it.next(); if (t.of.get() == null) { GLES30.glDeleteTextures(1, intArrayOf(t.id), 0); it.remove() } }
        while (textures.size > 11) GLES30.glDeleteTextures(1, intArrayOf(textures.removeAt(0).id), 0)
        val id = IntArray(1); GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        val soft = if (b.config == Bitmap.Config.HARDWARE || b.config != Bitmap.Config.ARGB_8888 && b.config != Bitmap.Config.RGB_565) b.copy(Bitmap.Config.ARGB_8888, false) else b
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, soft, 0)
        if (soft !== b) soft.recycle()
        textures.add(Tex(WeakReference(b), id[0]))
        return id[0]
    }


    const val CORNERS = """#version 300 es
in vec2 pos;
void main() { gl_Position = vec4(pos, 0.0, 1.0); }
"""
}

/**
 * Where OpenGL draws a picture to be shown: an [ImageReader] standing in for a window. What it drew comes back as a
 * bitmap on the very same memory. OpenGL's thread, except where said.
 */
@RequiresApi(29)
private class GlTarget {
    var w = 0; private set
    var h = 0; private set
    private var roomySince = 0L
    private var reader: ImageReader? = null
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private val then = AtomicReference<((Image?, Bitmap?) -> Unit)?>(null)

    /** Room for [nw] x [nh], kept from one picture to the next as long as it is about the size asked for. */
    fun begin(nw: Int, nh: Int): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        val roomy = ((nw + 127) / 128 * 128L) * ((nh + 127) / 128 * 128L) * 3 < w.toLong() * h * 2
        if (!roomy) roomySince = 0L else if (roomySince == 0L) roomySince = now
        // (much smaller now: only once that has lasted, for what grows and shrinks with the beat)
        if (reader == null || nw > w || nh > h || roomy && now - roomySince > 2000) {
            roomySince = 0L
            val wait = then.getAndSet(null)
            drop()
            then.set(wait)
            w = (nw + 127) / 128 * 128; h = (nh + 127) / 128 * 128
            val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
            r.setOnImageAvailableListener({ done(it) }, GlFx.waiting)
            reader = r
            window = EGL14.eglCreateWindowSurface(GlFx.display, GlFx.config, r.surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(window != null && window != EGL14.EGL_NO_SURFACE) { "no surface" }
        }
        if (!GlFx.current(window)) return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glClearColor(0f, 0f, 0f, 0f); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        return true
    }

    /** Hands the picture over; [result] gets it on the main thread once the GPU is done with it (null: it went wrong). */
    fun end(result: (Image?, Bitmap?) -> Unit) {
        val e = GLES30.glGetError(); check(e == GLES30.GL_NO_ERROR) { "GL error $e" }
        then.set(result)
        if (!EGL14.eglSwapBuffers(GlFx.display, window)) nothing()
        GlFx.current()
    }

    /** Whoever waits for a picture hears that there is none. */
    private fun nothing() { then.getAndSet(null)?.let { give -> GlFx.main.post { give(null, null) } } }

    private fun done(r: ImageReader) {
        val img = runCatching { r.acquireNextImage() }.getOrNull()
        val give = then.getAndSet(null)
        if (img == null) { if (give != null) GlFx.main.post { give(null, null) }; return }
        // (before Android 13 taking the image waits for the GPU by itself)
        if (Build.VERSION.SDK_INT >= 33) runCatching { img.fence.use { it.awaitForever() } }
        val bmp = runCatching { img.hardwareBuffer?.use { Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB)) } }.getOrNull()
        if (give == null) { img.close(); return }
        if (bmp == null) GlFx.fail("no bitmap of it")
        GlFx.main.post { give(img, bmp) }
    }

    fun drop() {
        GlFx.current()
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(GlFx.display, window)
        window = EGL14.EGL_NO_SURFACE
        // (a bitmap still on screen holds on to its own memory)
        reader?.close(); reader = null; w = 0; h = 0
        // (a closed reader tells nobody of the picture it still had: whoever asked for it waited for ever, and that effect stood still)
        nothing()
    }
}

/** The pictures on screen now and just before it: a picture's memory is drawn into again only once neither shows it. */
@RequiresApi(29)
private class Shown {
    private var now: Image? = null; private var before: Image? = null
    fun next(i: Image) { runCatching { before?.close() }; before = now; now = i }
    fun clear() { runCatching { before?.close() }; runCatching { now?.close() }; before = null; now = null }
}

private val CLOSE = Density(1f)

/** [bmp]'s [src] as what [layer] shows, at [dst]. */
private fun paint(layer: GraphicsLayer, bmp: Bitmap, src: IntRect, dst: IntRect) =
    layer.record(CLOSE, LayoutDirection.Ltr, IntSize(max(1, dst.right), max(1, dst.bottom))) {
        drawImage(bmp.asImageBitmap(), src.topLeft, src.size, dst.topLeft, dst.size,
            filterQuality = if (src.size == dst.size) FilterQuality.None else FilterQuality.Low)
    }

/** Parts of a box of points, side by side in the buffer they are drawn into: where one lies there, px, and which part of the box it is. */
internal class Tile(val at: IntOffset, val on: IntRect)

/**
 * All of [box], or (with a [hole] in it that is left out) what lies round it: the sides, cut so that they take little room.
 * [k]: points a pixel; then each part has a pixel of what is next to it round it, for smoothing.
 */
internal class Tiles(box: IntRect, hole: IntRect?, private val k: Int) {
    val all = ArrayList<Tile>()
    val w: Int; val h: Int
    /** What is left out, on whole pixels (null: nothing is). */
    val hole: IntRect?
    val edge = if (k == 1) 0 else 1
    fun px(points: Int) = (points + k - 1) / k
    init {
        val o = hole?.intersect(box)?.let { r ->
            // (its edges on whole pixels)
            IntRect(box.left + px(r.left - box.left) * k, box.top + px(r.top - box.top) * k, box.left + (r.right - box.left) / k * k, box.top + (r.bottom - box.top) / k * k)
        }?.takeIf { it.width > 0 && it.height > 0 && it.width.toLong() * it.height * 8 > box.width.toLong() * box.height }
        this.hole = o
        if (o == null) { all += Tile(IntOffset(edge, edge), box); w = px(box.width) + 2 * edge; h = px(box.height) + 2 * edge } else {
            w = px(box.width) + 2 * edge
            var y = 0
            fun row(on: IntRect) { if (on.height > 0) { all += Tile(IntOffset(edge, y + edge), on); y += px(on.height) + 2 * edge } }
            row(IntRect(box.left, box.top, box.right, o.top)); row(IntRect(box.left, o.bottom, box.right, box.bottom))
            val lw = if (o.left > box.left) px(o.left - box.left) + 2 * edge else 0
            val rw = if (box.right > o.right) px(box.right - o.right) + 2 * edge else 0
            if (lw + rw > 0) {
                val n = (w / (lw + rw)).coerceIn(1, 8)
                val step = px((o.height + n - 1) / n) * k
                for (i in 0 until n) {
                    val t = o.top + i * step; val b = min(t + step, o.bottom)
                    if (t >= b) break
                    if (lw > 0) all += Tile(IntOffset(i * (lw + rw) + edge, y + edge), IntRect(box.left, t, o.left, b))
                    if (rw > 0) all += Tile(IntOffset(i * (lw + rw) + lw + edge, y + edge), IntRect(o.right, t, box.right, b))
                }
                y += px(step) + 2 * edge
            }
            h = y
        }
    }
}

/** Something a shader draws by itself, over a box of its own. Main thread. See [rememberGlPicture]. */
@RequiresApi(29)
class GlPicture internal constructor(private val graphics: GraphicsContext, private val view: View) {
    private val held = lazy(LazyThreadSafetyMode.NONE) { graphics.createGraphicsLayer() }
    private val layer by held
    /** There is a picture to show (state). */
    var has by mutableStateOf(false); private set
    private class Job(val agsl: String, val inputs: GlInputs, val box: IntRect, val k: Int, val hole: IntRect?, val filled: Boolean)
    /** One finished picture: where its parts lie in it. */
    private class Made(val bitmap: Bitmap, val tiles: Tiles, val box: IntRect, val k: Int) { val hole get() = tiles.hole }
    /** All of a picture, for the part of it that stands still ([hole]) while what is round it moves; what it was drawn with. */
    private class Still(val made: Made, val agsl: String, val inputs: GlInputs, val hole: IntRect)
    private var still: Still? = null
    private var moving: Made? = null
    /** What [moving] leaves out is what stands still. */
    private var standing = false
    private val stillTarget = GlTarget(); private val stillShown = Shown()
    private val target = GlTarget(); private val shown = Shown()
    private val spare = ArrayList<GlInputs>()
    private var busy = false
    private var next: Job? = null
    /** What the picture shown (or being made) was drawn with: asked for the same again, there is nothing to do. */
    private var last: Job? = null
    private var gone = false
    private var marked = false
    private var blend = BlendMode.SrcOver
    /** Where it is on the page: see [glPlace]. */
    internal var place: LayoutCoordinates? = null

    /**
     * Draws [agsl] over [box] (whole pixels, the shader's own points) with what [fill] sets, as soon as OpenGL is free; asked
     * again before that, only the last is drawn. [k]: points a pixel (2: half as fine, smoothed; for soft things). [hole],
     * asked once [fill] is through: a part of the box where nothing shows, or ([filled]) where what shows does not
     * change by any of [MOVING]: it is left out, or kept from the picture before.
     */
    fun draw(agsl: String, box: IntRect, k: Int = 1, hole: () -> IntRect? = { null }, filled: Boolean = false, fill: (ShaderInputs) -> Unit) {
        if (gone || box.width <= 0 || box.height <= 0) return
        val i = next?.inputs ?: spare.removeLastOrNull() ?: GlInputs()
        fill(i)
        next = null
        val j = Job(agsl, i, box, k, hole(), filled)
        last?.let { if (it.agsl == agsl && it.box == box && it.k == k && it.inputs.same(i)) { spare.add(i); return } }
        if (busy) next = j else go(j)
    }

    private fun go(j: Job) {
        busy = true
        last?.let { spare.add(it.inputs) }
        last = j
        val kept = j.filled && j.hole != null && still.let { it != null && it.agsl == j.agsl && it.hole == j.hole && it.inputs.same(j.inputs, MOVING) }
        val all = j.filled && !kept
        val tiles = Tiles(j.box, if (all) null else j.hole, j.k)
        // (all of it stands still)
        if (tiles.all.isEmpty()) { busy = false; if (moving != null) { moving = null; record(); tell(null) }; return }
        // (all of it with a part that will stand still: that one stays, so it is made in a place of its own)
        val stays = all && j.hole != null
        val to = if (stays) stillTarget else target
        GlFx.run {
            check(tiles.w <= GlFx.largest && tiles.h <= GlFx.largest) { "too large: ${tiles.w} x ${tiles.h}" }
            val p = GlFx.program(j.agsl)
            if (to.begin(tiles.w, tiles.h)) {
                GlFx.use(p, j.inputs)
                for (t in tiles.all) {
                    val e = tiles.edge
                    p.set("fxView", t.at.x.toFloat(), t.at.y.toFloat(), to.h.toFloat(), j.k.toFloat())
                    p.set("fxFrom", t.on.left.toFloat(), t.on.top.toFloat())
                    val h = tiles.px(t.on.height)
                    GlFx.fill(t.at.x - e, to.h - t.at.y - h - e, tiles.px(t.on.width) + 2 * e, h + 2 * e)
                }
                to.end { img, bmp -> done(j, tiles, stays, img, bmp) }
            } else GlFx.main.post { done(j, tiles, stays, null, null) }
        }
    }

    private fun done(j: Job, tiles: Tiles, stays: Boolean, img: Image?, bmp: Bitmap?) {
        busy = false
        // (taken off the page, or cleared, while it was made)
        if (gone || last !== j) runCatching { img?.close() }
        if (gone) { free(); return }
        if (last === j && img != null && bmp != null) {
            val m = Made(bmp, tiles, j.box, j.k)
            val changed = changes(moving ?: still?.made, m)
            if (stays) { still = Still(m, j.agsl, GlInputs().also { j.inputs.copyTo(it) }, j.hole!!); moving = null; stillShown.next(img) }
            else { moving = m; standing = j.filled && m.hole != null; shown.next(img) }
            val first = !has
            record()
            has = true
            tell(if (first) null else changed)
        }
        next?.let { next = null; go(it) }
    }

    /** What is new on the page with [now] in the place of [was]. */
    private fun changes(was: Made?, now: Made): List<IntRect> {
        if (was == null) return listOf(now.box)
        val a = was.box; val b = now.box
        val box = IntRect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))
        val o = now.hole ?: return listOf(box)
        val before = was.hole
        val hole = if (before == null) { if (still?.made === was) o else return listOf(box) } else o.intersect(before)
        if (hole.width <= 0 || hole.height <= 0) return listOf(box)
        return listOf(IntRect(box.left, box.top, box.right, hole.top), IntRect(box.left, hole.bottom, box.right, box.bottom),
            IntRect(box.left, hole.top, hole.left, hole.bottom), IntRect(hole.right, hole.top, box.right, hole.bottom)).filter { it.width > 0 && it.height > 0 }
    }

    /** The page is to show it: where the panel shader runs over the pages, only [parts] of them are worked out again. */
    private fun tell(parts: List<IntRect>?) {
        val c = place
        if (parts != null && c != null && c.isAttached) {
            val host = panelOf(view)
            if (host != null && host.changed(parts.map { r ->
                    val p = listOf(r.topLeft, IntOffset(r.right, r.top), IntOffset(r.left, r.bottom), r.bottomRight).map { c.localToRoot(Offset(it.x.toFloat(), it.y.toFloat())) }
                    wholeBox(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x }, p.maxOf { it.y })
                })) return
        }
        view.invalidate()
    }

    private fun record() {
        val s = still; val m = moving
        val size = m?.box ?: s?.made?.box ?: return
        layer.record(CLOSE, LayoutDirection.Ltr, IntSize(max(1, size.right), max(1, size.bottom))) {
            drawIntoCanvas { canvas ->
                val c = canvas.nativeCanvas
                // (not smoothed at their edges: the parts meet without a line between them, however the page moves)
                val paint = android.graphics.Paint(0)
                fun one(b: Made, tile: Tile, on: IntRect) {
                    val k = b.k; val w = b.tiles.px(on.width); val h = b.tiles.px(on.height)
                    val x = tile.at.x + (on.left - tile.on.left) / k; val y = tile.at.y + (on.top - tile.on.top) / k
                    paint.isFilterBitmap = k != 1
                    c.drawBitmap(b.bitmap, android.graphics.Rect(x, y, x + w, y + h), android.graphics.Rect(on.left, on.top, on.left + w * k, on.top + h * k), paint)
                }
                fun all() {
                    if (s != null && (m == null || standing)) one(s.made, s.made.tiles.all[0], m?.hole ?: s.made.box)
                    if (m != null) for (t in m.tiles.all) one(m, t, t.on)
                }
                if (blend != BlendMode.SrcOver) paint.blendMode = blend.toAndroid()
                all()
                // True Screen's marker (see noToner): the same once more, taking one step of alpha from what is under it
                if (marked) { paint.blendMode = android.graphics.BlendMode.DST_OUT; paint.alpha = 1; all() }
            }
        }
    }

    /**
     * What there is now. [mark]: the pictures carry True Screen's marker. [blend]: laid over what is there that way. A new
     * picture shows by itself, nothing here needs drawing again for it.
     */
    fun DrawScope.show(mark: Boolean = false, blend: BlendMode = BlendMode.SrcOver) {
        if (!has) return
        if (marked != mark || this@GlPicture.blend != blend) { marked = mark; this@GlPicture.blend = blend; record() }
        drawLayer(layer)
    }

    /** Nothing to show any more: its memory goes back (it can be drawn again). */
    fun clear() {
        next = null; last = null
        if (!has) return
        has = false; still = null; moving = null
        shown.clear(); stillShown.clear()
        GlFx.run { target.drop(); stillTarget.drop() }
    }

    internal fun release() { gone = true; next = null; if (!busy) free() }
    private fun free() {
        if (held.isInitialized()) graphics.releaseGraphicsLayer(layer)
        still = null; moving = null
        shown.clear(); stillShown.clear(); GlFx.run { target.drop(); stillTarget.drop() }
    }

    companion object {
        /** What changes from one picture to the next while an effect runs. */
        val MOVING = setOf("time", "flow", "erode", "pre", "bloom", "lean", "push", "corona")
    }
}

private fun BlendMode.toAndroid(): android.graphics.BlendMode = when (this) {
    BlendMode.Multiply -> android.graphics.BlendMode.MULTIPLY
    BlendMode.Modulate -> android.graphics.BlendMode.MODULATE
    else -> error("no use for $this here")
}

/** Where [gl] is on the page, for what it draws there (null: nothing of the kind). */
fun Modifier.glPlace(gl: GlPicture?): Modifier = if (gl == null) this else onPlaced { gl.place = it }

/**
 * How an effect that moves by itself asks OpenGL for its next picture: each frame's clock calls [now], which the effect
 * sets as it draws, rather than having the effect drawn again. The page is then drawn again when the new picture is
 * there, not at every tick of the clock: on a GPU that needs longer than a frame for it, the whole page (and the panel's
 * pass over it) used to be drawn in between with nothing new in it, which made the effect slower still.
 */
class GlClock {
    var now: (() -> Unit)? = null
    private var posted = false
    /** Asks, once this frame's clocks have all run; false: it is not up to OpenGL. */
    fun ask(): Boolean {
        if (now == null) return false
        if (!posted) { posted = true; main.postAtFrontOfQueue { posted = false; now?.invoke() } }
        return true
    }
    private companion object { val main = promptMain() }
}

/** A [GlPicture] for as long as this is on the page (null: not drawn by OpenGL here). Ask [glEffects] round it. */
@RequiresApi(29)
@Composable
fun rememberGlPicture(): GlPicture {
    val g = LocalGraphicsContext.current; val v = LocalView.current
    val p = remember(g, v) { GlPicture(g, v) }
    DisposableEffect(p) { onDispose { p.release() } }
    return p
}

/** What a [GlLayer] is part of; each kind is drawn apart. */
enum class GlUse {
    /** Something on the page while it changes. */
    Part,
    /** A line of a song (they mostly stand still, while something else on the page changes). */
    Lyrics,
    /** A page fading into another. */
    Page,
}

/** Something on the page drawn through a shader. Main thread. See [rememberGlLayer]. */
@RequiresApi(29)
class GlLayer internal constructor(private val graphics: GraphicsContext, internal val view: View, private val stage: GlStage) {
    private var made = false
    internal val content by lazy(LazyThreadSafetyMode.NONE) { made = true; graphics.createGraphicsLayer() }
    internal val result by lazy(LazyThreadSafetyMode.NONE) { made = true; graphics.createGraphicsLayer() }
    /** There is a picture of it through the shader to show (state). */
    var has by mutableStateOf(false); internal set
    internal var agsl: String? = null
    internal val inputs = GlInputs()
    internal var sigma = 0f
    internal var margin = 0
    internal var out = IntRect.Zero
    internal var lively = false
    /** Since when it has been asked for. */
    private var since = 0L
    /** There is no room for it: it has to be drawn another way (state). */
    var refused by mutableStateOf(false); internal set
    /** Its first picture is still to come, and soon (a moment after it was first asked for). */
    val coming: Boolean get() = !has && !refused && android.os.SystemClock.uptimeMillis() - since < GlStage.LATE_MS
    /** What it holds was drawn again since it was last taken over to OpenGL. */
    internal var stale = true
    internal var size = IntSize.Zero

    /** Takes what [block] draws, as large as this is ([tall] times its height), as what goes through the shader (not drawn here). */
    fun DrawScope.take(tall: Int = 1, block: DrawScope.() -> Unit) {
        val whole = IntSize(ceil(this.size.width).toInt(), ceil(this.size.height).toInt() * tall)
        this@GlLayer.size = whole
        content.record(whole, block)
        stale = true
        if (agsl != null) stage.changed()
    }

    /**
     * Put it through [agsl] (its input: "content") with what [fill] sets, blurred first as RenderEffect blurs with [radius] (px);
     * [out]: the box the shader draws over, in the layer's own px; [margin]: how much room the blur has round the
     * content. [lively]: what it holds may change without being drawn again here (layers in it moving by themselves).
     */
    fun through(agsl: String, radius: Float, out: IntRect, margin: Int = 0, lively: Boolean = false, fill: (ShaderInputs) -> Unit) {
        if (this.agsl == null) { stale = true; refused = false; since = android.os.SystemClock.uptimeMillis() }
        this.agsl = agsl; this.out = out; this.margin = margin; this.lively = lively
        sigma = if (radius > 0f) .57735f * radius + .5f else 0f
        fill(inputs)
        stage.add(this)
        stage.changed()
    }

    /** It is drawn as it is again. */
    fun off() { if (agsl == null) return; agsl = null; has = false; stale = true; stage.remove(this) }

    fun DrawScope.show() { if (has) drawLayer(result) }

    internal fun release() { off(); if (made) { graphics.releaseGraphicsLayer(content); graphics.releaseGraphicsLayer(result) } }
}

@RequiresApi(29)
@Composable
fun rememberGlLayer(use: GlUse = GlUse.Part): GlLayer {
    val g = LocalGraphicsContext.current; val v = LocalView.current
    val l = remember(g, v) { GlLayer(g, v, GlStage.of(use)) }
    DisposableEffect(l) { onDispose { l.release() } }
    return l
}

/**
 * Everything drawn through a shader at once ([GlLayer]s): a frame's changes are gathered and, as the frame ends, all the
 * layers go side by side into one surface (a hardware canvas, so they draw as usual), from there through the blur and
 * their shaders into one picture, of which each shows its part. One hand-over a frame, however many there are; what
 * they hold is only taken over again when it changed ([GlLayer.lively]: now and then), so a step of an animation is
 * mostly a few numbers. Main thread, but for [render].
 */
@RequiresApi(29)
internal class GlStage private constructor(private val use: GlUse) {
    companion object {
        private val stages = GlUse.entries.map { GlStage(it) }
        fun of(use: GlUse) = stages[use.ordinal]
        private const val GAP = 2
        private const val REFRESH_MS = 48L
        private const val IDLE_MS = 2500L
        private const val SETTLE_MS = 250L
        private const val MISSING_MS = 1200L
        const val LATE_MS = 250L
        /** The most taken over at once, px (about two screens of a large phone): what has no room is drawn the simple way. */
        const val MOST = 7_000_000
    }

    private class Part(val layer: GlLayer, val agsl: String, val inputs: GlInputs, val sigma: Float, val margin: Int, val box: IntRect, val out: IntRect, val at: IntOffset)
    private class Batch(val parts: List<Part>, val w: Int, val h: Int, val outW: Int, val outH: Int, val fresh: Boolean, val asked: Long) {
        /** Its layers have reached OpenGL. */
        @Volatile var arrived = false
    }

    private val layers = LinkedHashSet<GlLayer>()
    private var busy = false; private var dirty = false; private var posted = false
    private var boxes = HashMap<GlLayer, IntRect>()
    private var inW = 0; private var inH = 0
    private var taken = 0L
    private var lost = 0
    private var surface: Surface? = null
    private var asking = false
    private val target = GlTarget(); private val shown = Shown()
    private val spare = ArrayList<GlInputs>()
    @Volatile private var batch: Batch? = null

    fun add(l: GlLayer) { layers.add(l) }
    fun remove(l: GlLayer) { layers.remove(l); boxes.remove(l); if (layers.isEmpty()) later() }

    fun changed() {
        dirty = true
        if (busy || posted || asking) return
        posted = true
        // (after the frame being drawn now: by then everything that changes in it has said so)
        GlFx.main.postAtFrontOfQueue { posted = false; submit() }
    }

    /** Side by side in rows, the tallest first: each one's box, and the whole's size; one that has no room is left out. */
    private fun pack(sizes: List<IntSize>, most: Int): Pair<List<IntRect?>, IntSize> {
        val w = max(sizes.maxOf { it.width } + 2 * GAP, 1024).coerceAtMost(most)
        val at = arrayOfNulls<IntRect>(sizes.size)
        var x = GAP; var y = GAP; var row = 0
        for (i in sizes.indices.sortedByDescending { sizes[it].height }) {
            val s = sizes[i]
            if (s.width + 2 * GAP > w) continue
            if (x + s.width + GAP > w) { x = GAP; y += row + GAP; row = 0 }
            if (y + s.height + GAP > kotlin.math.min(most, MOST / w)) continue
            at[i] = IntRect(IntOffset(x, y), s); x += s.width + GAP; row = max(row, s.height)
        }
        return at.toList() to IntSize(w, y + row + GAP)
    }

    private fun submit() {
        if (busy || !dirty || asking) return
        dirty = false
        val on = layers.filter { it.agsl != null && it.size.width > 0 && it.size.height > 0 && !it.out.isEmpty }
        if (on.isEmpty()) { if (layers.isEmpty()) later(); return }
        val now = android.os.SystemClock.uptimeMillis()
        val most = GlFx.largest
        fun boxOf(l: GlLayer) = IntSize(l.size.width + 2 * l.margin, l.size.height + 2 * l.margin)
        val fresh = on.any { it.stale || boxes[it]?.size != boxOf(it) } || on.any { it.lively } && now - taken >= REFRESH_MS
        if (fresh) {
            val (at, size) = pack(on.map(::boxOf), most)
            // (the surface grows as it must, and by a good step: a new size is a new set of buffers)
            val w = (size.width + 127) / 128 * 128; val h = (size.height + 511) / 512 * 512
            if (surface == null || w > inW || h > inH) { inW = max(w, inW); inH = max(h, inH); open(inW, inH); return }
            boxes = HashMap<GlLayer, IntRect>().apply { on.forEachIndexed { i, l -> at[i]?.let { put(l, it) } } }
        }
        // (what stands still by now may have changed since it was last taken over: once more when all is quiet)
        GlFx.main.removeCallbacks(settle)
        if (on.any { it.lively }) GlFx.main.postDelayed(settle, SETTLE_MS)
        val here = on.filter { boxes[it] != null }
        for (l in on) { val no = boxes[l] == null; if (l.refused != no) l.refused = no; if (no) l.has = false }
        if (here.isEmpty()) return
        val (outAt, outSize) = pack(here.map { it.out.size }, most)
        val parts = here.mapIndexedNotNull { i, l ->
            val o = outAt[i]
            if (o == null) { l.has = false; null }
            else Part(l, l.agsl!!, (spare.removeLastOrNull() ?: GlInputs()).also { l.inputs.copyTo(it) }, l.sigma, l.margin, boxes.getValue(l), l.out, o.topLeft)
        }
        if (parts.isEmpty()) return
        val b = Batch(parts, inW, inH, outSize.width, outSize.height, fresh, now)
        batch = b
        busy = true
        if (!fresh) { GlFx.run { render(b) }; return }
        taken = now
        val c = try { surface!!.lockHardwareCanvas() } catch (e: Exception) { busy = false; GlFx.fail(e.toString()); return }
        try {
            c.drawColor(0, PorterDuff.Mode.CLEAR)
            CanvasDrawScope().draw(CLOSE, LayoutDirection.Ltr, Canvas(c), Size(inW.toFloat(), inH.toFloat())) {
                for (l in here) {
                    val r = boxes.getValue(l)
                    l.stale = false
                    withTransform({ clipRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()); translate(r.left + l.margin.toFloat(), r.top + l.margin.toFloat()) }) { drawLayer(l.content) }
                }
            }
        } finally { surface!!.unlockCanvasAndPost(c) }
        GlFx.main.postDelayed(missing, MISSING_MS)
    }

    /** What the layers were drawn into has not arrived (the system lost that surface): the same again, on a new one. */
    private val missing: Runnable = Runnable {
        val b = batch
        // (not while OpenGL's thread is only busy: asked once it is through)
        GlFx.run { GlFx.main.post { if (busy && b != null && batch === b && b.fresh && !b.arrived) {
            if (++lost > 3) GlFx.fail("the layers never arrive") else {
                batch = null; busy = false; dirty = true
                for (p in b.parts) { spare.add(p.inputs); p.layer.stale = true }
                surface?.release(); surface = null
                submit()
            }
        } } }
    }

    /** A surface for the layers, [w] x [h] px (the last one goes: a new size is a new surface). */
    private fun open(w: Int, h: Int) {
        asking = true; dirty = true
        surface?.release(); surface = null
        GlFx.run {
            texture?.release()
            if (oes != 0) GLES30.glDeleteTextures(1, intArrayOf(oes), 0)
            val id = IntArray(1); GLES30.glGenTextures(1, id, 0); oes = id[0]
            val st = SurfaceTexture(oes)
            st.setDefaultBufferSize(w, h)
            st.setOnFrameAvailableListener({ from -> if (from === texture) GlFx.now { batch?.takeIf { it.fresh && !it.arrived }?.let { it.arrived = true; render(it) } } }, GlFx.handler)
            texture = st
            GlFx.main.post { surface = Surface(st); asking = false; changed() }
        }
    }

    // ---- OpenGL's thread ----
    private var texture: SurfaceTexture? = null
    private var oes = 0
    private val turn = FloatArray(16)
    private val tex = IntArray(2); private val fbo = IntArray(2); private var fw = 0; private var fh = 0
    /** What lies ready in the first of them, taken over and blurred: a layer's box and blur. The same again is not made again. */
    private val ready = HashMap<GlLayer, Pair<IntRect, Float>>()

    private fun rooms(w: Int, h: Int) {
        if (w == fw && h == fh) return
        dropRooms()
        GLES30.glGenTextures(2, tex, 0); GLES30.glGenFramebuffers(2, fbo, 0)
        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[i])
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GlFx.wrap(GLES30.GL_LINEAR)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[i])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[i], 0)
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "framebuffer" }
        }
        fw = w; fh = h
    }
    private fun dropRooms() {
        ready.clear()
        if (fw == 0) return
        GLES30.glDeleteFramebuffers(2, fbo, 0); GLES30.glDeleteTextures(2, tex, 0); fw = 0; fh = 0
    }

    /** How much smaller a blur is worked out: as the system does, until its spread is 4 px or less. */
    private fun shrink(sigma: Float): Int { var s = 1; while (sigma / s > 4f && s < 16) s *= 2; return s }

    private fun into(i: Int, clear: Boolean) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[i])
        if (clear) { GLES30.glViewport(0, 0, fw, fh); GLES30.glClearColor(0f, 0f, 0f, 0f); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT) }
    }

    private fun render(b: Batch) {
        val st = texture ?: return
        if (b.fresh) { st.updateTexImage(); st.getTransformMatrix(turn) }
        rooms(b.w, b.h)
        if (b.fresh) ready.clear()
        val parts = b.parts.filter { ready[it.layer] != it.box to it.sigma }
        if (parts.size == b.parts.size) ready.clear()
        // the layers side by side as they are (a strongly blurred one smaller), the right way up
        if (parts.isNotEmpty()) {
            into(0, clear = ready.isEmpty())
            if (ready.isNotEmpty()) {
                // (the others stay: only its own place is cleared, with the empty px round it)
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST); GLES30.glClearColor(0f, 0f, 0f, 0f)
                for (p in parts) { GLES30.glScissor(p.box.left - 1, p.box.top - 1, p.box.width + 2, p.box.height + 2); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT) }
                GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            }
            val take = GlFx.own(TAKE, TAKE_CORNERS)
            GlFx.use(take, null)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
            take.set("src", 0f); take.set("turn", turn); take.set("size", b.w.toFloat(), b.h.toFloat())
            for (p in parts) {
                val s = shrink(p.sigma)
                GlFx.wrap(if (s == 1) GLES30.GL_NEAREST else GLES30.GL_LINEAR, target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
                take.set("at", p.box.left.toFloat(), p.box.top.toFloat(), s.toFloat(), 0f)
                GlFx.fill(p.box.left, p.box.top, small(p.box.width, s), small(p.box.height, s))
                ready[p.layer] = p.box to p.sigma
            }
        }
        // the blur, across then down
        if (parts.any { it.sigma > 0f }) for (pass in 0..1) {
            into(1 - pass, clear = pass == 0)
            val blur = GlFx.own(BLUR)
            GlFx.use(blur, null)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[pass]); GlFx.wrap(GLES30.GL_LINEAR)
            blur.set("src", 0f); blur.set("px", 1f / b.w, 1f / b.h)
            for (p in parts) {
                if (p.sigma <= 0f) continue
                val s = shrink(p.sigma); val w = small(p.box.width, s); val h = small(p.box.height, s)
                weigh(p.sigma / s)
                blur.set("w", weights); blur.set("o", steps); blur.set("n", taps.toFloat())
                if (pass == 0) blur.set("dir", 1f, 0f) else blur.set("dir", 0f, 1f)
                // (one px round it is clear: past the layer's edge there is nothing)
                blur.set("within", p.box.left - .5f, p.box.top - .5f, p.box.left + w + .5f, p.box.top + h + .5f)
                GlFx.fill(p.box.left, p.box.top, w, h)
            }
        }
        // each through its shader, into the picture to be shown
        if (!target.begin(b.outW, b.outH)) { GlFx.main.post { done(b, null, null) }; return }
        for (p in b.parts) {
            val prog = GlFx.program(p.agsl)
            GlFx.use(prog, p.inputs)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0]); GlFx.wrap(GLES30.GL_LINEAR)
            val s = shrink(p.sigma); val w = small(p.box.width, s); val h = small(p.box.height, s)
            prog.set("content", 0f)
            prog.set("content_at", 1f / (s * b.w), 1f / (s * b.h), (p.box.left + p.margin / s.toFloat()) / b.w, (p.box.top + p.margin / s.toFloat()) / b.h)
            prog.set("content_in", (p.box.left - .5f) / b.w, (p.box.top - .5f) / b.h, (p.box.left + w + .5f) / b.w, (p.box.top + h + .5f) / b.h)
            prog.set("fxView", p.at.x.toFloat(), p.at.y.toFloat(), target.h.toFloat(), 1f)
            prog.set("fxFrom", p.out.left.toFloat(), p.out.top.toFloat())
            GlFx.fill(p.at.x, target.h - p.at.y - p.out.height, p.out.width, p.out.height)
        }
        target.end { img, bmp -> done(b, img, bmp) }
    }

    private fun small(n: Int, s: Int) = (n + s - 1) / s

    // a Gaussian of a spread (4 px or less), two neighbours at a time
    private val weights = FloatArray(8); private val steps = FloatArray(8); private var taps = 1
    private fun weigh(sigma: Float) {
        val r = ceil(sigma * 3f).toInt().coerceIn(1, 14)
        fun g(i: Int) = if (i > r) 0f else exp(-i * i / (2f * sigma * sigma))
        var sum = g(0); for (i in 1..r) sum += 2f * g(i)
        weights.fill(0f); steps.fill(0f)
        weights[0] = g(0) / sum; taps = 1
        var i = 1
        while (i <= r) { val a = g(i); val c = g(i + 1); weights[taps] = (a + c) / sum; steps[taps] = (i * a + (i + 1) * c) / (a + c); taps++; i += 2 }
    }

    // ---- main thread again ----
    private fun done(b: Batch, img: Image?, bmp: Bitmap?) {
        busy = false
        if (b.fresh) { GlFx.main.removeCallbacks(missing); lost = 0 }
        for (p in b.parts) spare.add(p.inputs)
        if (img != null && bmp != null) {
            val views = LinkedHashSet<View>()
            // (a first picture that took so long shows a moment long gone: what is drawn in its place stays until the next)
            val late = use == GlUse.Part && android.os.SystemClock.uptimeMillis() - b.asked > LATE_MS
            for (p in b.parts) {
                val l = p.layer
                if (l.agsl == null || l !in layers || late && !l.has) continue
                paint(l.result, bmp, IntRect(p.at, p.out.size), p.out)
                l.has = true
                views.add(l.view)
            }
            shown.next(img)
            for (v in views) v.invalidate()
        }
        if (layers.isEmpty()) later()
        if (dirty) submit()
    }

    private val settle = Runnable { for (l in layers) if (l.lively) { l.stale = true; l.lively = false; changed() } }

    private val rest = Runnable {
        if (layers.isNotEmpty()) return@Runnable
        if (busy || asking) { later(); return@Runnable }
        surface?.release(); surface = null; inW = 0; inH = 0; boxes.clear(); shown.clear(); spare.clear()
        GlFx.run {
            dropRooms(); target.drop()
            texture?.release(); texture = null
            if (oes != 0) { GLES30.glDeleteTextures(1, intArrayOf(oes), 0); oes = 0 }
        }
    }
    /** With nothing left to draw, the memory goes back after a while. */
    private fun later() { GlFx.main.removeCallbacks(rest); GlFx.main.postDelayed(rest, IDLE_MS) }
}

private const val TAKE_CORNERS = """
attribute vec2 pos;
void main() { gl_Position = vec4(pos, 0.0, 1.0); }
"""

/** The layers out of the surface they were drawn into (its picture is upside down in OpenGL's eyes: [turn]). */
private const val TAKE = """#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES src;
uniform mat4 turn;
uniform vec2 size;
uniform vec4 at;
vec4 px(vec2 a) { return texture2D(src, (turn * vec4(a.x / size.x, 1.0 - a.y / size.y, 0.0, 1.0)).xy); }
void main() {
    vec2 a = (gl_FragCoord.xy - at.xy) * at.z + at.xy;
    if (at.z < 3.0) { gl_FragColor = px(a); return; }
    float q = at.z * 0.25;
    gl_FragColor = 0.25 * (px(a + vec2(-q, -q)) + px(a + vec2(q, -q)) + px(a + vec2(-q, q)) + px(a + vec2(q, q)));
}
"""

private const val BLUR = """#version 300 es
precision highp float;
uniform highp sampler2D src;
uniform vec2 px;      // 1 / the texture's size
uniform vec2 dir;
uniform vec4 within;  // as far as it reads
uniform float w[8];
uniform float o[8];
uniform int n;
out vec4 colour;
vec4 at(vec2 p) { return texture(src, clamp(p, within.xy, within.zw) * px); }
void main() {
    vec2 p = gl_FragCoord.xy;
    vec4 c = at(p) * w[0];
    for (int i = 1; i < n; i++) c += (at(p + dir * o[i]) + at(p - dir * o[i])) * w[i];
    colour = c;
}
"""
