package ink.music.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi

/**
 * What a shader is given by name, whichever way it runs: a RuntimeShader's own uniforms (Android 13 and up, [AgslInputs])
 * or OpenGL's ([GlInputs], see GlEffects). Named as RuntimeShader's, so the code that sets them reads the same.
 */
interface ShaderInputs {
    fun setFloatUniform(name: String, a: Float)
    fun setFloatUniform(name: String, a: Float, b: Float)
    fun setFloatUniform(name: String, a: Float, b: Float, c: Float)
    fun setFloatUniform(name: String, a: Float, b: Float, c: Float, d: Float)
    fun setFloatUniform(name: String, v: FloatArray)
    fun setColorUniform(name: String, argb: Int)
    fun setPicture(name: String, picture: ShaderPicture)
}

/**
 * A picture a shader reads: the shader's point (x, y) is (x * [sx] + [tx], y * [sy] + [ty]) in [bitmap]'s pixels; past its
 * edges the edge goes on, or with [repeat] the picture starts again. [raw]: a table of numbers, not a picture. [make]: the
 * same as an Android shader (Android 13 and up).
 */
class ShaderPicture(
    val bitmap: Bitmap, val sx: Float = 1f, val sy: Float = 1f, val tx: Float = 0f, val ty: Float = 0f,
    val repeat: Boolean = false, val smooth: Boolean = true, val raw: Boolean = false, make: () -> Shader,
) {
    val shader: Shader by lazy(LazyThreadSafetyMode.NONE, make)
}

@RequiresApi(33)
class AgslInputs(val shader: RuntimeShader) : ShaderInputs {
    override fun setFloatUniform(name: String, a: Float) = shader.setFloatUniform(name, a)
    override fun setFloatUniform(name: String, a: Float, b: Float) = shader.setFloatUniform(name, a, b)
    override fun setFloatUniform(name: String, a: Float, b: Float, c: Float) = shader.setFloatUniform(name, a, b, c)
    override fun setFloatUniform(name: String, a: Float, b: Float, c: Float, d: Float) = shader.setFloatUniform(name, a, b, c, d)
    override fun setFloatUniform(name: String, v: FloatArray) = shader.setFloatUniform(name, v)
    override fun setColorUniform(name: String, argb: Int) = shader.setColorUniform(name, argb)
    override fun setPicture(name: String, picture: ShaderPicture) =
        if (picture.raw) shader.setInputBuffer(name, picture.shader as BitmapShader) else shader.setInputShader(name, picture.shader)
}

/** The same values, kept until OpenGL's thread draws with them. Its arrays are used again from one frame to the next. */
class GlInputs : ShaderInputs {
    val values = HashMap<String, FloatArray>()
    val pictures = HashMap<String, ShaderPicture>()
    private fun room(name: String, n: Int): FloatArray = values[name]?.takeIf { it.size == n } ?: FloatArray(n).also { values[name] = it }
    override fun setFloatUniform(name: String, a: Float) { room(name, 1)[0] = a }
    override fun setFloatUniform(name: String, a: Float, b: Float) { val v = room(name, 2); v[0] = a; v[1] = b }
    override fun setFloatUniform(name: String, a: Float, b: Float, c: Float) { val v = room(name, 3); v[0] = a; v[1] = b; v[2] = c }
    override fun setFloatUniform(name: String, a: Float, b: Float, c: Float, d: Float) { val v = room(name, 4); v[0] = a; v[1] = b; v[2] = c; v[3] = d }
    override fun setFloatUniform(name: String, v: FloatArray) { v.copyInto(room(name, v.size)) }
    override fun setColorUniform(name: String, argb: Int) =
        setFloatUniform(name, (argb ushr 16 and 255) / 255f, (argb ushr 8 and 255) / 255f, (argb and 255) / 255f, (argb ushr 24) / 255f)
    override fun setPicture(name: String, picture: ShaderPicture) { pictures[name] = picture }
    /** Whether [o] is the same, but for what is named in [but]. */
    fun same(o: GlInputs, but: Set<String> = emptySet()): Boolean =
        values.size == o.values.size && pictures == o.pictures && values.all { (k, v) -> k in but || o.values[k]?.contentEquals(v) == true }
    fun copyTo(o: GlInputs) {
        for ((k, v) in values) o.setFloatUniform(k, v)
        o.pictures.clear(); o.pictures.putAll(pictures)
    }
}

private val SHADER_IN = Regex("""uniform shader (\w+);""")
private val TYPE = Regex("""\b(?:half|float)([234]x[234]|[234])?\b""")
private val UNIFORM_ARRAY = Regex("""\buniform\s+\w+\s+\w+\[""")
/** A loop with its own counter; its body in braces. */
private val LOOP = Regex("""\bfor \(int (\w+) = """)
private val COMMENT = Regex("""//[^\n]*""")

/**
 * [agsl], a shader written for Android 13, in GLSL ES 3.0: the same text with GLSL's names for its types, reading its
 * pictures from textures. Its points are pixels from the top left, as in AGSL; all numbers in full precision.
 *
 * fxView: where its picture lies in the buffer it is drawn into (xy), that buffer's height (z), points a pixel (w);
 * fxFrom: the point at its top left. NAME_at: from points to a picture's texture coordinates (scale xy, offset zw);
 * NAME_in: as far as it is read.
 */
@androidx.annotation.VisibleForTesting
fun glslOf(agsl: String): String {
    var s = COMMENT.replace(agsl, "")
    val shaders = SHADER_IN.findAll(s).map { it.groupValues[1] }.toList()
    s = SHADER_IN.replace(s, "").replace("layout(color) ", "")
    for (n in shaders) s = Regex("\\b$n\\.eval\\(").replace(s, "eval_$n(")
    s = TYPE.replace(s) { m ->
        val n = m.groupValues[1]
        when { n.isEmpty() -> "float"; 'x' in n -> "mat" + n[0]; else -> "vec$n" }
    }
    s = Regex("""\bvec4\s+main\(""").replace(s, "vec4 fxMain(")
    // Counters of loops over uniform arrays become globals that start at 0. The software renderer of Android's emulator
    // runs four pixels at once and indexes an array by the first one's counter, in the loop or not: one that had never
    // been set read any address, and took the whole emulator down.
    var loops = 0
    if (UNIFORM_ARRAY.containsMatchIn(s)) while (true) {
        val m = LOOP.find(s) ?: break
        var end = s.indexOf('{', m.range.last); var open = 0
        do { if (s[end] == '{') open++ else if (s[end] == '}') open--; end++ } while (open > 0)
        s = s.substring(0, m.range.first) + Regex("\\b${m.groupValues[1]}\\b").replace(s.substring(m.range.first, end), "fxLoop$loops").replaceFirst("(int ", "(") + s.substring(end)
        loops++
    }
    return buildString {
        append("#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\n")
        append("uniform vec4 fxView;\nuniform vec2 fxFrom;\nout vec4 fxColour;\n")
        for (n in shaders) append("uniform sampler2D $n;\nuniform vec4 ${n}_at;\nuniform vec4 ${n}_in;\n" +
            "vec4 eval_$n(vec2 p) { return texture($n, clamp(p * ${n}_at.xy + ${n}_at.zw, ${n}_in.xy, ${n}_in.zw)); }\n")
        for (i in 0 until loops) append("int fxLoop$i = 0;\n")
        append(s.trim()).append('\n')
        append("void main() { fxColour = fxMain((vec2(gl_FragCoord.x, fxView.z - gl_FragCoord.y) - fxView.xy) * fxView.w + fxFrom); }\n")
    }
}
