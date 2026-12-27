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
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 兼容渲染 (debug setting, before Android 13): the true screen and the e-paper toner with the very same shaders as on
 * Android 13 and up, run by OpenGL ES 2.0 instead of RuntimeShader. The content draws into an off-screen surface
 * (a hardware canvas, so it renders as usual), a GL thread runs the panel shader over it into a TextureView shown in
 * its place. Touch and layout are untouched: the content stays where it is, only its pixels go the long way round.
 */
val legacyScreenAvailable: Boolean get() = Build.VERSION.SDK_INT in 26..32 || forceLegacyScreen

/** For trying the older path on a newer device: `setprop debug.ink.legacy_screen 1` (read once, at start). */
internal val forceLegacyScreen: Boolean by lazy {
    runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.ink.legacy_screen") == "1" }.getOrDefault(false)
}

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
internal class LegacyLook(val sim: Boolean, val tex: Boolean, val mode: Int, val cell: Int, val ink: Color, val paper: Color, val colour: Boolean)

@Composable
internal fun LegacyScreenHost(look: LegacyLook, modifier: Modifier, content: @Composable () -> Unit) {
    val parent = rememberCompositionContext()
    val current = rememberUpdatedState(content)
    AndroidView(modifier = modifier, factory = { ctx ->
        GlScreenLayout(ctx).also { host ->
            host.content.setParentCompositionContext(parent)
            host.content.setContent { current.value() }
        }
    }, update = { it.setLook(look) }, onRelease = { it.release() })
}

@SuppressLint("ViewConstructor")
private class GlScreenLayout(context: Context) : FrameLayout(context) {
    val content = ComposeView(context)
    private val output = TextureView(context)
    private val gl = GlPanel()
    private var redirect = false

    init {
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(output, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        output.isOpaque = true
        output.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                gl.start(st, w, h) { post { redirect = true; invalidate() } }
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = gl.resize(w, h)
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { redirect = false; gl.stop(); return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    fun setLook(look: LegacyLook) = gl.setLook(look)

    // the content is not part of this view's own drawing, so a change inside it must redraw this view (which draws
    // it into the GL input again); Compose reports every layer change here, property-only ones included
    override fun onDescendantInvalidated(child: View, target: View) { super.onDescendantInvalidated(child, target); if (redirect) invalidate() }

    // the content draws into the GL input surface instead of the window; everything else (the output) as usual
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child !== content) return super.drawChild(canvas, child, drawingTime)
        val s = gl.input
        if (!redirect || s == null) {
            // not ready yet: the content shows as it is (the output view is still blank)
            return super.drawChild(canvas, child, drawingTime)
        }
        val c = try { s.lockHardwareCanvas() } catch (_: Exception) { return super.drawChild(canvas, child, drawingTime) }
        try {
            c.drawColor(0, PorterDuff.Mode.CLEAR)
            super.drawChild(c, child, drawingTime)
        } finally { s.unlockCanvasAndPost(c) }
        return false
    }

    fun release() { redirect = false; gl.stop() }
}

/** The GL side: one thread, the content as an external texture, the panel shader drawn into the TextureView. */
private class GlPanel {
    @Volatile var input: Surface? = null; private set
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var inputTexture: SurfaceTexture? = null
    private var oes = 0; private var toner = 0
    private var programs = HashMap<Int, Int>()
    private var w = 1; private var h = 1
    @Volatile private var look: LegacyLook? = null
    private val matrix = FloatArray(16)
    private val quad: java.nio.FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    fun setLook(l: LegacyLook) { look = l; handler?.post { draw() } }

    fun start(out: SurfaceTexture, width: Int, height: Int, ready: () -> Unit) {
        stop()
        val t = HandlerThread("ink-gl").also { it.start() }
        thread = t; handler = Handler(t.looper)
        w = width; h = height
        handler?.post {
            if (!setUp(out)) return@post
            val st = SurfaceTexture(oes).apply { setDefaultBufferSize(w, h); setOnFrameAvailableListener({ draw() }, handler) }
            inputTexture = st
            input = Surface(st)
            ready()
        }
    }

    fun resize(width: Int, height: Int) { handler?.post { w = width; h = height; inputTexture?.setDefaultBufferSize(w, h) } }

    fun stop() {
        val hd = handler ?: return
        input = null
        hd.post {
            inputTexture?.release(); inputTexture = null
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
                EGL14.eglDestroyContext(display, context); EGL14.eglTerminate(display)
            }
            display = EGL14.EGL_NO_DISPLAY; context = EGL14.EGL_NO_CONTEXT; window = EGL14.EGL_NO_SURFACE
            programs.clear(); oes = 0; toner = 0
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
        val tex = IntArray(2); GLES20.glGenTextures(2, tex, 0); oes = tex[0]; toner = tex[1]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        // the toner tile (96 px, not a power of two: wrapped in the shader, clamped here)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, toner)
        for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, freshInkTile().asAndroidBitmap(), 0)
        return true
    }

    private fun program(kind: Int): Int = programs.getOrPut(kind) {
        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
            val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) android.util.Log.w("LegacyScreen", GLES20.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, GlShaders.VERTEX))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, GlShaders.HEADER + when (kind) { 0 -> GlShaders.SIM; 1 -> GlShaders.INK; else -> GlShaders.SIM_INK }))
        GLES20.glBindAttribLocation(p, 0, "pos")
        GLES20.glLinkProgram(p)
        p
    }

    private fun draw() {
        val st = inputTexture ?: return
        val l = look ?: return
        if (window == EGL14.EGL_NO_SURFACE) return
        runCatching { st.updateTexImage() }.onFailure { return }
        st.getTransformMatrix(matrix)
        val kind = if (l.sim && l.tex && l.mode == 0) 2 else if (l.sim) 0 else 1
        val p = program(kind)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "content"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, toner)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "toner"), 1)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "texMatrix"), 1, false, matrix, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "size"), w.toFloat(), h.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "cell"), l.cell.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "mode"), l.mode.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "colour"), if (l.colour) 1f else 0f)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(p, "ink"), l.ink.red, l.ink.green, l.ink.blue, 1f)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(p, "paper"), l.paper.red, l.paper.green, l.paper.blue, 1f)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGL14.eglSwapBuffers(display, window)
    }
}

/**
 * The panel shaders of ScreenSim, line for line in GLSL ES 1.0. `content.eval(p)` reads the content texture at the
 * pixel p (top-left origin, as AGSL), the values exactly as RuntimeShader sees them (8-bit, premultiplied).
 */
internal object GlShaders {
    const val VERTEX = """
attribute vec2 pos;
varying vec2 vPos;
void main() { vPos = pos; gl_Position = vec4(pos, 0.0, 1.0); }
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
float dithG(vec3 g, vec3 gi, vec3 dd, float invDD, float b) {
    float t = clamp(dot(g - gi, dd) * invDD, 0.0, 1.0);
    return distance(g, gi + dd * t) < 0.06 ? 0.5 : b;
}
void main() {
    vec2 p = pixel();
    vec3 Y = vec3(0.299, 0.587, 0.114);
    if (mode < 0.5) {
        vec4 c0 = eval(p);
        if (marked(c0.a)) { gl_FragColor = vec4(over(c0), 1.0); return; }
        vec3 gp = toG(paper.rgb);
        vec2 cap = floor(p / 2.0);
        float grain = fract(sin(dot(cap, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
        vec3 panelWhite = gp * 0.93 + vec3(0.012, 0.012, 0.02);
        if (isZero(c0.a) || (isOne(c0.a) && samePaper(c0.rgb))) { gl_FragColor = vec4(toL(clamp(panelWhite + grain * 0.032, 0.0, 1.0)), 1.0); return; }
        vec3 gi = toG(ink.rgb);
        float li = dot(gi, Y);
        float lp = dot(gp, Y);
        float invSpan = 1.0 / max(lp - li, 0.001);
        vec3 dd = gp - gi;
        float invDD = 1.0 / max(dot(dd, dd), 0.0001);
        vec3 og = toG(over(c0));
        float t = clamp((dot(og, Y) - li) * invSpan, 0.0, 1.0);
        float q = clamp(floor(t * 15.0 + dithG(og, gi, dd, invDD, bayer4(p))) / 15.0, 0.0, 1.0);
        vec3 panelInk = mix(gi, vec3(0.3), 0.35);
        vec3 g = mix(panelInk, panelWhite, q) + grain * (0.01 + 0.022 * q);
        gl_FragColor = vec4(toL(clamp(g, 0.0, 1.0)), 1.0);
        return;
    }
    vec3 gi = toG(ink.rgb);
    vec3 gp = toG(paper.rgb);
    float li = dot(gi, Y);
    float lp = dot(gp, Y);
    float invSpan = 1.0 / max(lp - li, 0.001);
    vec3 dd = gp - gi;
    float invDD = 1.0 / max(dot(dd, dd), 0.0001);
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
        float b = dithG(cg, gi, dd, invDD, bayer4(id));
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
        float b = dithG(cg, gi, dd, invDD, bayer4(id));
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
    float d = clamp(1.0 - lumG(col) / max(lumG(paper.rgb), 0.001), 0.0, 1.0);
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
    vec3 gp = toG(paper.rgb);
    vec2 cap = floor(p / 2.0);
    float grain = fract(sin(dot(cap, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
    vec3 panelWhite = gp * 0.93 + vec3(0.012, 0.012, 0.02);
    if (isZero(c.a) || (isOne(c.a) && samePaper(c.rgb))) { gl_FragColor = vec4(toL(clamp(panelWhite + grain * 0.032, 0.0, 1.0)), 1.0); return; }
    vec3 col = c.rgb + paper.rgb * (1.0 - c.a);
    float lp = dot(gp, Y);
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
    vec3 gi = toG(ink.rgb);
    float li = dot(gi, Y);
    float t = clamp((dot(cg, Y) - li) / max(lp - li, 0.001), 0.0, 1.0);
    vec3 dd = gp - gi;
    float dt = clamp(dot(cg - gi, dd) / max(dot(dd, dd), 0.0001), 0.0, 1.0);
    float b = distance(cg, gi + dd * dt) < 0.06 ? 0.5 : bayer4(p);
    float q = clamp(floor(t * 15.0 + b) / 15.0, 0.0, 1.0);
    vec3 panelInk = mix(gi, vec3(0.3), 0.35);
    vec3 res = mix(panelInk, panelWhite, q) + grain * (0.01 + 0.022 * q);
    gl_FragColor = vec4(toL(clamp(res, 0.0, 1.0)), 1.0);
}
"""
}
