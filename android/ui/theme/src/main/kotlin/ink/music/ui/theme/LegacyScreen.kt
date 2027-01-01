package ink.music.ui.theme

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 完整视觉效果 (Android 10 to 12) and 兼容渲染 (a debug setting, Android 8 and 9): the true screen and the e-paper toner with the very same shaders as on
 * Android 13 and up, run by OpenGL ES 2.0 instead of RuntimeShader. The content draws into an off-screen surface
 * (a hardware canvas, so it renders as usual), a GL thread runs the panel shader over it into a TextureView shown in
 * its place. Touch and layout are untouched: the content stays where it is, only its pixels go the long way round.
 */
val legacyScreenAvailable: Boolean get() = Build.VERSION.SDK_INT in 26..32 || forceLegacyScreen

/**
 * For trying an older Android's drawing on a newer device: `setprop debug.ink.legacy_screen 1` as Android 10 to 12 draws
 * (by OpenGL, see [GlEffects]), 2 as Android 8 and 9 (the simpler drawing). Read once, at start.
 */
private val forced: String by lazy {
    runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.ink.legacy_screen") as String }.getOrDefault("")
}
internal val forceLegacyScreen: Boolean get() = forced == "1" || forced == "2"
internal val forceSimpleDrawing: Boolean get() = forced == "2"

/**
 * RuntimeShader effects (the ink morph, the corona, the borderless cover, the ink wash...): Android 13 and up. Off with
 * the debug property too, so a newer device shows what an older one draws (their fallbacks), 兼容渲染 included.
 *
 * Ask it around `remember` or `lazy`, never inside: `if (runtimeShaders) remember { RuntimeShader(…) } else null`. What
 * comes out of those is cast to RuntimeShader, and a cast looks for the class even when the value is null: before
 * Android 13 that ends the app (tools/check-old-android.py looks for it; the debug property does not show it).
 */
val runtimeShaders: Boolean get() = Build.VERSION.SDK_INT >= 33 && !forceLegacyScreen

/**
 * The paper laid over a picture. Before Android 10 Compose has no Multiply and quietly draws SrcOver instead (the paper's
 * fibre covered the whole cover); an opaque colour over a picture comes out the same with Modulate, which it has.
 */
val multiplyBlend: BlendMode = if (Build.VERSION.SDK_INT >= 29) BlendMode.Multiply else BlendMode.Modulate

/** The 兼容渲染 setting, provided by the shell. */
val LocalLegacyScreen = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Which of the panel shaders to run (see ScreenSim's SIM, INK and SIM_INK). */
internal data class LegacyLook(val sim: Boolean, val tex: Boolean, val mode: Int, val cell: Int, val ink: Color, val paper: Color, val colour: Boolean) {
    /** What the shaders would work out of the ink and the paper alone, the same for every pixel of the screen: once, here. */
    val fixed: Map<String, FloatArray> = run {
        fun g(v: Float) = Math.pow(maxOf(v, 0f).toDouble(), 1.0 / 2.2)
        fun lum(c: DoubleArray) = .299 * c[0] + .587 * c[1] + .114 * c[2]
        val gi = doubleArrayOf(g(ink.red), g(ink.green), g(ink.blue)); val gp = doubleArrayOf(g(paper.red), g(paper.green), g(paper.blue))
        val dd = DoubleArray(3) { gp[it] - gi[it] }
        fun one(v: Double) = floatArrayOf(v.toFloat())
        fun three(of: (Int) -> Double) = FloatArray(3) { of(it).toFloat() }
        mapOf("gi" to three { gi[it] }, "gp" to three { gp[it] }, "dd" to three { dd[it] }, "li" to one(lum(gi)), "lp" to one(lum(gp)),
            "invSpan" to one(1 / maxOf(lum(gp) - lum(gi), .001)), "invDD" to one(1 / maxOf(dd.sumOf { it * it }, .0001)),
            "panelWhite" to three { gp[it] * .93 + if (it == 2) .02 else .012 }, "panelInk" to three { gi[it] * .65 + .3 * .35 })
    }
}

/** [content] through the panel shader [look]; null: as it is (the pages stay the same ones, whichever it is). */
@Composable
internal fun LegacyScreenHost(look: LegacyLook?, modifier: Modifier, content: @Composable () -> Unit) {
    val parent = rememberCompositionContext()
    val current = rememberUpdatedState(content)
    AndroidView(modifier = modifier, factory = { ctx ->
        GlScreenLayout(ctx).also { host ->
            host.content.setParentCompositionContext(parent)
            host.content.setContent { current.value() }
        }
    }, update = { it.setLook(look) }, onRelease = { it.release() })
}

/**
 * The main thread, for what must not wait: a message sent the plain way is held back from the moment the page is to be
 * drawn again until it has been, so an effect's finished picture just missed the frame it was there for, each time.
 */
internal fun promptMain(): Handler = Looper.getMainLooper().let { if (Build.VERSION.SDK_INT >= 28) Handler.createAsync(it) else Handler(it) }

/** What the pages are in while the panel shader runs over them. Main thread. */
internal interface PanelHost {
    /**
     * Only [parts] of what the pages show (px from their top left) are to change, and nothing has to draw for it: an
     * effect's next picture. False: not now, the page is to be drawn again as for anything else.
     */
    fun changed(parts: List<IntRect>): Boolean
}

/** The [PanelHost] round [view], if there is one. */
internal fun panelOf(view: View): PanelHost? { var p = view.parent; while (p != null && p !is PanelHost) p = p.parent; return p as PanelHost? }

/** What goes to OpenGL with a picture of the pages: how to show it; which [parts] of it are new (null: all of it); whether the result is [kept] for the next that brings only parts. */
private class Handed(val look: LegacyLook, val parts: List<IntRect>?, val kept: Boolean)

@SuppressLint("ViewConstructor")
private class GlScreenLayout(context: Context) : FrameLayout(context), PanelHost {
    val content = ComposeView(context)
    private var output: TextureView? = null
    private val gl = GlPanel()
    private var look: LegacyLook? = null
    private var redirect = false
    /** A picture has come through the panel: until then the content shows as it is. */
    private var seen = false
    /** What changed in the content since it was last handed over: all of it, or only these parts. */
    private var whole = true
    private val parts = ArrayList<IntRect>()
    /** OpenGL keeps the last result, so that parts can be laid over it. */
    private var kept = false
    /** Whole pictures still to follow, one after another. */
    private var rounds = 0
    private var handedAt = 0L
    private var watched = false
    private var lost = 0
    /** How many times the window has drawn this. */
    private var drawn = 0

    init { addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }

    fun setLook(to: LegacyLook?) {
        if (to == look) return
        look = to
        if (to != null) { if (output == null) open() else redraw() } else if (output != null) close()
    }

    private fun redraw() { whole = true; invalidate() }

    private fun open() {
        val out = TextureView(context)
        out.isOpaque = true
        out.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                gl.start(st, w, h, next = { if (redirect) { if (gl.missed) whole = true; invalidate() } }) { if (output === out) { redirect = true; kept = false; redraw() } }
            }
            // (the first pictures after it may still go into buffers of the old size: a few more follow)
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = gl.resize(w, h) { kept = false; rounds = 3; redraw() }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { if (output === out || output == null) { redirect = false; seen = false; gl.stop() }; return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) { if (output === out && redirect && !seen) { seen = true; invalidate() } }
        }
        output = out
        addView(out, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun close() {
        val out = output ?: return
        redirect = false; seen = false; output = null
        removeView(out)
        gl.stop()
        invalidate()
    }

    // the content is not part of this view's own drawing, so a change inside it must redraw this view (which draws
    // it into the GL input again); Compose reports every layer change here, property-only ones included.
    // Only the content's: a new picture from the panel shader is a change of [output], and answering that with another
    // round kept the whole of it running at full speed with nothing moving on screen.
    override fun onDescendantInvalidated(child: View, target: View) { super.onDescendantInvalidated(child, target); if (child === content) { whole = true; if (redirect) invalidate() } }

    override fun changed(parts: List<IntRect>): Boolean {
        if (!redirect || !seen || gl.input == null) return false
        if (!whole) this.parts += parts
        invalidate()
        return true
    }

    /**
     * The content draws into the GL input surface instead of the window; everything else (the output) as usual.
     *
     * No more than one picture of it waits there. A surface has few buffers, and when none is free the system gives the
     * surface up for good: on Android 10 after waiting half a second for one, on 11 and 12 at once (there it also throws
     * away a picture still waiting when the next comes, which parts of one could not bear). The page then stood still,
     * though it still answered to touch. So while one waits, what changes is left for the next, which follows as
     * soon as OpenGL has taken it; and nobody has to wait for anybody.
     */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child !== content) return super.drawChild(canvas, child, drawingTime)
        val s = gl.input
        val l = look
        // (not ready yet: the content shows as it is, the output view is still blank)
        if (!redirect || s == null || l == null) return super.drawChild(canvas, child, drawingTime)
        fun plain() = if (seen) false else super.drawChild(canvas, child, drawingTime)
        if (seen && !whole && parts.isEmpty()) return false
        if (gl.waits) { gl.again = true; if (gl.waits) return plain(); gl.again = false }
        if (gl.missed) { gl.missed = false; whole = true }
        val now = SystemClock.uptimeMillis()
        val step = if (l.mode == 0) 1 else l.cell
        val only = if (whole || !kept || gl.keepsNothing) null else parts.map { it.grown(step, width, height) }.filter { it.width > 0 && it.height > 0 }
            .takeIf { p -> p.sumOf { it.width.toLong() * it.height } < width.toLong() * height * 3 / 4 }
        if (only != null && only.isEmpty()) { parts.clear(); return plain() }
        val c = try { s.lockHardwareCanvas() } catch (_: Exception) { renew(); return super.drawChild(canvas, child, drawingTime) }
        // (the result is kept only where parts alone were new: it costs a copy each time)
        kept = !whole
        gl.hand(Handed(l, only, kept))
        whole = rounds > 0; parts.clear()
        if (rounds > 0) { rounds--; gl.again = true }
        try {
            if (only != null) c.clipRect(only.minOf { it.left }, only.minOf { it.top }, only.maxOf { it.right }, only.maxOf { it.bottom })
            c.drawColor(0, PorterDuff.Mode.CLEAR)
            super.drawChild(c, child, drawingTime)
        } finally { s.unlockCanvasAndPost(c) }
        handedAt = now
        watchOn()
        return plain()
    }

    private fun IntRect.grown(step: Int, w: Int, h: Int) = IntRect(
        (Math.floorDiv(left - 1, step) * step).coerceIn(0, w), (Math.floorDiv(top - 1, step) * step).coerceIn(0, h),
        (-Math.floorDiv(-(right + 1), step) * step).coerceIn(0, w), (-Math.floorDiv(-(bottom + 1), step) * step).coerceIn(0, h))

    /** A picture that never arrives is one the system did not draw: its surface is gone, and only a new one helps. */
    private val watch = object : Runnable {
        override fun run() {
            watched = false
            if (!redirect || !gl.waits) { lost = 0; return }
            // (nothing is drawn while the app is out of sight: see onWindowVisibilityChanged)
            if (windowVisibility != VISIBLE) return
            watched = true
            val left = LOST_MS - (SystemClock.uptimeMillis() - handedAt)
            if (left > 0) { postDelayed(this, left); return }
            // (OpenGL's thread may only be busy, with a shader it had never made before: it answers when it is through)
            val since = handedAt; val then = drawn
            var answered = false
            gl.ask {
                answered = true; watched = false
                if (redirect && gl.waits) { if (handedAt == since) renew() else watchOn() }
            }
            // (never, though the window goes on drawing: it takes what OpenGL finished each time, so that is not what it waits for)
            postDelayed(object : Runnable {
                var tries = 0
                override fun run() {
                    if (answered || !redirect || windowVisibility != VISIBLE) return
                    if (glEffects && drawn - then >= 3 && ++tries > 3) GlFx.fail("the panel stands still") else { invalidate(); postDelayed(this, STUCK_MS / 4) }
                }
            }, STUCK_MS / 4)
        }
    }

    private fun watchOn() { if (!watched) { watched = true; postDelayed(watch, LOST_MS) } }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && redirect && gl.waits) { handedAt = SystemClock.uptimeMillis(); watchOn() }
    }

    override fun dispatchDraw(canvas: Canvas) { drawn++; super.dispatchDraw(canvas) }

    private fun renew() {
        if (++lost > 3) { if (glEffects) GlFx.fail("no surface for the panel"); return }
        gl.renew { kept = false; redraw() }
    }

    fun release() { redirect = false; gl.stop() }

    private companion object { const val LOST_MS = 900L; const val STUCK_MS = 6000L }
}

/** The GL side: one thread, the content as an external texture, the panel shader drawn into the TextureView. */
private class GlPanel {
    @Volatile var input: Surface? = null; private set
    /** A picture of the content is on its way, not taken yet. */
    @Volatile var waits = false; private set
    /** Main thread: something changed while it was; it is to hear when the picture is taken. */
    @Volatile var again = false
    @Volatile private var handed: Handed? = null
    private var next: () -> Unit = {}
    /** A picture did not come through: everything is to be drawn again. */
    @Volatile var missed = false
    /** There is no room for the last result here (the device cannot draw into a texture of that kind). */
    @Volatile var keepsNothing = false; private set
    private val main = promptMain()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var inputTexture: SurfaceTexture? = null
    private var oes = 0; private var toner = 0
    private var keptTexture = 0; private var keptRoom = 0; private var keptW = 0; private var keptH = 0
    private class Program(val id: Int) { private val at = HashMap<String, Int>(); fun at(name: String) = at.getOrPut(name) { GLES20.glGetUniformLocation(id, name) } }
    private var programs = HashMap<Int, Program>()
    private var w = 1; private var h = 1
    private val matrix = FloatArray(16)
    private val quad: java.nio.FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    /** Main thread, before the picture it goes with is drawn. */
    fun hand(it: Handed) { handed = it; waits = true }

    /** Runs [then] on the main thread once OpenGL's has done all it was asked so far. */
    fun ask(then: () -> Unit) { handler?.post { main.post(then) } }

    /** [next]: a picture was taken and there is more ([again]). [ready]: there is an [input]. Both on the main thread. */
    fun start(out: SurfaceTexture, width: Int, height: Int, next: () -> Unit, ready: () -> Unit) {
        stop()
        this.next = next
        if (glEffects) { GlEffects.trying(); Handler(Looper.getMainLooper()).postDelayed({ GlEffects.fine() }, 2500) }
        val t = HandlerThread("ink-gl", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        thread = t; val hd = Handler(t.looper); handler = hd
        w = width; h = height
        hd.post { if (setUp(out)) open(hd, ready) }
    }

    private fun open(hd: Handler, ready: () -> Unit) {
        val st = SurfaceTexture(oes).apply { setDefaultBufferSize(w, h); setOnFrameAvailableListener({ from -> if (from === inputTexture) arrived() }, hd) }
        inputTexture = st
        val s = Surface(st)
        main.post { if (handler === hd) { input = s; waits = false; again = false; ready() } else s.release() }
    }

    /** A new surface for the content in the place of one the system no longer draws into. */
    fun renew(ready: () -> Unit) {
        val hd = handler ?: return
        input?.release(); input = null
        hd.post { if (window != EGL14.EGL_NO_SURFACE) { inputTexture?.release(); inputTexture = null; contentTexture(); open(hd, ready) } }
    }

    /** [then]: the content is to be drawn again, at the new size. */
    fun resize(width: Int, height: Int, then: () -> Unit) {
        handler?.post { w = width; h = height; inputTexture?.setDefaultBufferSize(w, h); main.post(then) }
    }

    fun stop() {
        val hd = handler ?: return
        input?.release(); input = null; waits = false; again = false; missed = false; handed = null
        hd.post {
            inputTexture?.release(); inputTexture = null
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
                EGL14.eglDestroyContext(display, context); EGL14.eglTerminate(display)
            }
            display = EGL14.EGL_NO_DISPLAY; context = EGL14.EGL_NO_CONTEXT; window = EGL14.EGL_NO_SURFACE
            programs.clear(); oes = 0; toner = 0; keptTexture = 0; keptRoom = 0; keptW = 0; keptH = 0
        }
        thread?.quitSafely(); thread = null; handler = null
    }

    private fun setUp(out: SurfaceTexture): Boolean {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); if (!EGL14.eglInitialize(display, v, 0, v, 1)) return false
        val attrs = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0) || n[0] == 0) return false
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        window = EGL14.eglCreateWindowSurface(display, configs[0], out, intArrayOf(EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(display, window, window, context)) return false
        contentTexture()
        // the toner tile (96 px, not a power of two: wrapped in the shader, clamped here)
        toner = plainTexture()
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, freshInkTile().asAndroidBitmap(), 0)
        return true
    }

    private fun contentTexture() {
        if (oes != 0) GLES20.glDeleteTextures(1, intArrayOf(oes), 0)
        val id = IntArray(1); GLES20.glGenTextures(1, id, 0); oes = id[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        pixels(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
    }
    private fun plainTexture(): Int {
        val id = IntArray(1); GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        pixels(GLES20.GL_TEXTURE_2D)
        return id[0]
    }
    /** Read pixel by pixel, not past the edge. */
    private fun pixels(target: Int) {
        for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(target, p, GLES20.GL_NEAREST)
        for (p in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(target, p, GLES20.GL_CLAMP_TO_EDGE)
    }

    /** Room for the last result, at the size there is now. */
    private fun keepRoom(): Boolean {
        if (keptRoom != 0 && keptW == w && keptH == h) return true
        if (keptRoom != 0) { GLES20.glDeleteFramebuffers(1, intArrayOf(keptRoom), 0); GLES20.glDeleteTextures(1, intArrayOf(keptTexture), 0) }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        keptTexture = plainTexture()
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        val f = IntArray(1); GLES20.glGenFramebuffers(1, f, 0); keptRoom = f[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, keptRoom)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, keptTexture, 0)
        keptW = w; keptH = h
        return GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
    }

    private fun program(kind: Int): Program = programs.getOrPut(kind) {
        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
            val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) android.util.Log.w("LegacyScreen", GLES20.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, GlShaders.VERTEX))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, when (kind) { 0 -> GlShaders.HEADER + GlShaders.SIM; 1 -> GlShaders.HEADER + GlShaders.INK; 2 -> GlShaders.HEADER + GlShaders.SIM_INK; else -> GlShaders.COPY }))
        GLES20.glBindAttribLocation(p, 0, "pos")
        GLES20.glLinkProgram(p)
        Program(p)
    }

    /** The content's next picture is there: its place is free again as soon as it is taken, before anything is drawn with it. */
    private fun arrived() {
        val st = inputTexture ?: return
        val taken = runCatching { st.updateTexImage() }.isSuccess
        val it = handed
        if (it != null && it.kept && taken && window != EGL14.EGL_NO_SURFACE && !keepRoom()) keepsNothing = true
        if (!taken) missed = true
        waits = false
        if (again || missed) { again = false; main.post(next) }
        if (!taken || it == null || window == EGL14.EGL_NO_SURFACE) return
        // (parts of a page of another size: all of the new one follows)
        if (it.parts != null && (keptW != w || keptH != h)) return
        st.getTransformMatrix(matrix)
        draw(it)
        EGL14.eglSwapBuffers(display, window)
    }

    private fun draw(it: Handed) {
        val l = it.look
        val keeps = (it.kept || it.parts != null) && !keepsNothing
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, if (keeps) keptRoom else 0)
        val p = program(if (l.sim && l.tex && l.mode == 0) 2 else if (l.sim) 0 else 1)
        GLES20.glUseProgram(p.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES20.glUniform1i(p.at("content"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, toner)
        GLES20.glUniform1i(p.at("toner"), 1)
        GLES20.glUniformMatrix4fv(p.at("texMatrix"), 1, false, matrix, 0)
        GLES20.glUniform2f(p.at("size"), w.toFloat(), h.toFloat())
        GLES20.glUniform1f(p.at("cell"), l.cell.toFloat())
        GLES20.glUniform1f(p.at("mode"), l.mode.toFloat())
        GLES20.glUniform1f(p.at("colour"), if (l.colour) 1f else 0f)
        GLES20.glUniform4f(p.at("ink"), l.ink.red, l.ink.green, l.ink.blue, 1f)
        GLES20.glUniform4f(p.at("paper"), l.paper.red, l.paper.green, l.paper.blue, 1f)
        for ((name, v) in l.fixed) if (v.size == 3) GLES20.glUniform3f(p.at(name), v[0], v[1], v[2]) else GLES20.glUniform1f(p.at(name), v[0])
        val parts = it.parts
        if (parts == null) fill(0, 0, w, h) else for (r in parts) fill(r.left, h - r.bottom, r.width, r.height)
        if (!keeps) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val copy = program(3)
        GLES20.glUseProgram(copy.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, keptTexture)
        GLES20.glUniform1i(copy.at("kept"), 2)
        GLES20.glUniform2f(copy.at("size"), w.toFloat(), h.toFloat())
        fill(0, 0, w, h)
    }

    /** Draws over a box of it, from its bottom left (the shaders go by the pixel, wherever the box is). */
    private fun fill(x: Int, y: Int, bw: Int, bh: Int) {
        GLES20.glViewport(x, y, bw, bh)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}

/**
 * The panel shaders of ScreenSim, line for line in GLSL ES 1.0 (what depends on the ink and the paper alone comes worked out). `content.eval(p)` reads the content texture at the
 * pixel p (top-left origin, as AGSL), the values exactly as RuntimeShader sees them (8-bit, premultiplied).
 */
internal object GlShaders {
    const val VERTEX = """
attribute vec2 pos;
varying vec2 vPos;
void main() { vPos = pos; gl_Position = vec4(pos, 0.0, 1.0); }
"""
    /** The last result as it is. */
    const val COPY = """#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D kept;
uniform vec2 size;
void main() { gl_FragColor = texture2D(kept, gl_FragCoord.xy / size); }
"""
    const val HEADER = """#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform samplerExternalOES content;
uniform sampler2D toner;
uniform mat4 texMatrix;
uniform vec2 size;
uniform float cell;
uniform float mode;
uniform float colour;
uniform vec4 ink;
uniform vec4 paper;
// (of the ink and the paper alone: LegacyLook.fixed)
uniform vec3 gi;
uniform vec3 gp;
uniform vec3 dd;
uniform float li;
uniform float lp;
uniform float invSpan;
uniform float invDD;
uniform vec3 panelWhite;
uniform vec3 panelInk;
varying vec2 vPos;
// (the values as they are: RuntimeShader's working space here is the window's sRGB, measured to match it exactly)
vec4 eval(vec2 p) {
    vec2 uv = vec2(p.x / size.x, 1.0 - p.y / size.y);
    return texture2D(content, (texMatrix * vec4(uv, 0.0, 1.0)).xy);
}
float tonerA(vec2 p) { return texture2D(toner, (mod(floor(p), 96.0) + 0.5) / 96.0).a; }
vec3 toG(vec3 c) { return pow(max(c, vec3(0.0)), vec3(1.0 / 2.2)); }
vec3 toL(vec3 c) { return pow(max(c, vec3(0.0)), vec3(2.2)); }
float bayer2(vec2 a) { a = floor(a); return fract(a.x * 0.5 + a.y * a.y * 0.75); }
float bayer4(vec2 a) { return bayer2(0.5 * a) * 0.25 + bayer2(a); }
bool marked(float a) { return a > 0.9863 && a < 0.9984; }
bool isZero(float a) { return a < 0.5 / 255.0; }
bool isOne(float a) { return a > 254.5 / 255.0; }
bool samePaper(vec3 c) { return all(lessThan(abs(c - paper.rgb), vec3(0.5 / 255.0))); }
vec2 pixel() { return vec2(gl_FragCoord.x, size.y - gl_FragCoord.y); }
"""
    const val SIM = """
vec3 over(vec4 c) { return c.rgb + paper.rgb * (1.0 - c.a); }
float dithG(vec3 g, float b) {
    float t = clamp(dot(g - gi, dd) * invDD, 0.0, 1.0);
    return distance(g, gi + dd * t) < 0.06 ? 0.5 : b;
}
void main() {
    vec2 p = pixel();
    vec3 Y = vec3(0.299, 0.587, 0.114);
    if (mode < 0.5) {
        vec4 c0 = eval(p);
        if (marked(c0.a)) { gl_FragColor = vec4(over(c0), 1.0); return; }
        vec2 cap = floor(p / 2.0);
        float grain = fract(sin(dot(cap, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
        if (isZero(c0.a) || (isOne(c0.a) && samePaper(c0.rgb))) { gl_FragColor = vec4(toL(clamp(panelWhite + grain * 0.032, 0.0, 1.0)), 1.0); return; }
        vec3 og = toG(over(c0));
        float t = clamp((dot(og, Y) - li) * invSpan, 0.0, 1.0);
        float q = clamp(floor(t * 15.0 + dithG(og, bayer4(p))) / 15.0, 0.0, 1.0);
        vec3 g = mix(panelInk, panelWhite, q) + grain * (0.01 + 0.022 * q);
        gl_FragColor = vec4(toL(clamp(g, 0.0, 1.0)), 1.0);
        return;
    }
    vec2 id = floor(p / cell);
    vec2 f = p / cell - id;
    vec4 h0 = eval((id + 0.5) * cell);
    vec3 c = over(h0);
    vec3 cg = toG(c);
    float best = clamp((dot(cg, Y) - li) * invSpan, 0.0, 1.0);
    for (int k = 0; k < 4; k++) {
        vec2 o = vec2(k == 1 || k == 3 ? 0.8 : 0.2, k >= 2 ? 0.8 : 0.2);
        vec4 hsm = eval((id + o) * cell);
        if (hsm != h0) {
            vec3 sm = over(hsm);
            vec3 smg = toG(sm);
            float r = clamp((dot(smg, Y) - li) * invSpan, 0.0, 1.0);
            if (r < best - 0.04) { best = r; c = sm; cg = smg; }
        }
    }
    if (mode < 1.5) {
        float b = dithG(cg, bayer4(id));
        vec3 col;
        if (colour > 0.5 && b != 0.5) {
            vec3 g = clamp(floor(cg * 6.0 + vec3(b)) / 6.0, 0.0, 1.0);
            col = toL(mix(g, g * gp, 0.3));
        } else {
            float q = clamp(floor(best * 7.0 + b) / 7.0, 0.0, 1.0);
            col = toL(mix(gi, gp, q));
        }
        if (cell >= 3.0 && (f.x > 1.0 - 1.0 / cell || f.y > 1.0 - 1.0 / cell)) col = mix(col, paper.rgb, 0.25);
        gl_FragColor = vec4(col, 1.0);
        return;
    }
    vec3 g = cg;
    if (distance(g, gp) > 0.04 && distance(g, gi) > 0.04) {
        float b = dithG(cg, bayer4(id));
        if (b == 0.5) { float t = clamp(dot(g - gi, dd) * invDD, 0.0, 1.0); g = gi + dd * (floor(t * 4.0 + 0.5) / 4.0); }
        else g = clamp(floor(g * 4.0 + vec3(b)) / 4.0, 0.0, 1.0);
    }
    float d = length(f - 0.5);
    float m = clamp((0.44 - d) * cell + 0.5, 0.0, 1.0);
    vec3 base = toL(gp * 0.94);
    gl_FragColor = vec4(mix(base, toL(g), m), 1.0);
}
"""
    const val INK = """
float lumG(vec3 c) { return dot(pow(max(c, vec3(0.0)), vec3(1.0 / 2.2)), vec3(0.299, 0.587, 0.114)); }
void main() {
    vec2 p = pixel();
    vec4 c = eval(p);
    if (isZero(c.a)) { gl_FragColor = vec4(paper.rgb, 1.0); return; }
    if (marked(c.a)) { gl_FragColor = vec4(c.rgb + paper.rgb * (1.0 - c.a), 1.0); return; }
    if (isOne(c.a) && samePaper(c.rgb)) { gl_FragColor = vec4(paper.rgb, 1.0); return; }
    vec3 col = c.rgb + paper.rgb * (1.0 - c.a);
    float d = clamp(1.0 - lumG(col) / max(lp, 0.001), 0.0, 1.0);
    if (d <= 0.03) { gl_FragColor = vec4(col, 1.0); return; }
    float n = tonerA(p);
    float k = mix(1.0, n, smoothstep(0.03, 0.4, d) * (0.75 + 0.25 * smoothstep(0.3, 0.7, d)));
    gl_FragColor = vec4(mix(paper.rgb, col, k), 1.0);
}
"""
    const val SIM_INK = """
void main() {
    vec2 p = pixel();
    vec4 c = eval(p);
    if (marked(c.a)) { gl_FragColor = vec4(c.rgb + paper.rgb * (1.0 - c.a), 1.0); return; }
    vec3 Y = vec3(0.299, 0.587, 0.114);
    vec2 cap = floor(p / 2.0);
    float grain = fract(sin(dot(cap, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
    if (isZero(c.a) || (isOne(c.a) && samePaper(c.rgb))) { gl_FragColor = vec4(toL(clamp(panelWhite + grain * 0.032, 0.0, 1.0)), 1.0); return; }
    vec3 col = c.rgb + paper.rgb * (1.0 - c.a);
    vec3 cg = toG(col);
    float d = clamp(1.0 - dot(cg, Y) / max(lp, 0.001), 0.0, 1.0);
    if (d > 0.03) {
        float n = tonerA(p);
        float k = mix(1.0, n, smoothstep(0.03, 0.4, d) * (0.75 + 0.25 * smoothstep(0.3, 0.7, d)));
        col = floor(clamp(mix(paper.rgb, col, k), 0.0, 1.0) * 255.0 + 0.5) / 255.0;
        cg = toG(col);
    } else if (c.a < 1.0) {
        col = floor(clamp(col, 0.0, 1.0) * 255.0 + 0.5) / 255.0;
        cg = toG(col);
    }
    float t = clamp((dot(cg, Y) - li) * invSpan, 0.0, 1.0);
    float dt = clamp(dot(cg - gi, dd) * invDD, 0.0, 1.0);
    float b = distance(cg, gi + dd * dt) < 0.06 ? 0.5 : bayer4(p);
    float q = clamp(floor(t * 15.0 + b) / 15.0, 0.0, 1.0);
    vec3 res = mix(panelInk, panelWhite, q) + grain * (0.01 + 0.022 * q);
    gl_FragColor = vec4(toL(clamp(res, 0.0, 1.0)), 1.0);
}
"""
}
