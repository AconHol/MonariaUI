package ink.music.ui.theme

import androidx.compose.ui.graphics.Color
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The panel's shaders as OpenGL gets them on Android 10 to 12 (see LegacyScreen). */
class PanelShaderTest {
    private val all = mapOf("sim" to GlShaders.SIM, "ink" to GlShaders.INK, "sim_ink" to GlShaders.SIM_INK).mapValues { GlShaders.HEADER + it.value }
    private fun look(ink: Color, paper: Color) = LegacyLook(sim = true, tex = true, mode = 0, cell = 1, ink = ink, paper = paper, colour = false)

    /** What is worked out once for a pair of colours is what the shaders used to work out for every pixel. */
    @Test fun `the numbers of the ink and the paper`() {
        for ((ink, paper) in listOf(Color(0xFF1A1A18) to Color(0xFFECEAE4), Color(0xFFECEAE4) to Color(0xFF1A1A18), Color(0xFF222B22) to Color(0xFFC3C6B4), Color.Black to Color.Black)) {
            fun g(c: Color) = listOf(c.red, c.green, c.blue).map { it.pow(1f / 2.2f) }
            fun lum(c: List<Float>) = .299f * c[0] + .587f * c[1] + .114f * c[2]
            val gi = g(ink); val gp = g(paper); val dd = gp.zip(gi) { a, b -> a - b }
            val want = mapOf("gi" to gi, "gp" to gp, "dd" to dd, "li" to listOf(lum(gi)), "lp" to listOf(lum(gp)),
                "invSpan" to listOf(1f / maxOf(lum(gp) - lum(gi), .001f)), "invDD" to listOf(1f / maxOf(dd.map { it * it }.sum(), .0001f)),
                "panelWhite" to listOf(gp[0] * .93f + .012f, gp[1] * .93f + .012f, gp[2] * .93f + .02f), "panelInk" to gi.map { it + (.3f - it) * .35f })
            val got = look(ink, paper).fixed
            assertEquals(want.keys, got.keys)
            for ((name, v) in want) { assertEquals(name, v.size, got.getValue(name).size); v.forEachIndexed { i, x -> assertEquals("$name[$i]", x, got.getValue(name)[i], maxOf(1e-5f, x * 1e-4f)) } }
        }
        // each is there under its own name, and as large
        for ((name, v) in look(Color.Black, Color.White).fixed) assertTrue(name, GlShaders.HEADER.contains("uniform ${if (v.size == 3) "vec3" else "float"} $name;"))
    }

    /** By the GLSL compiler that comes with the Android emulator (skipped without one). */
    @Test fun `they compile`() {
        val tool = listOfNotNull(System.getenv("ANDROID_HOME"), System.getProperty("user.home") + "/Android/sdk")
            .map { File(it, "emulator/lib64/vulkan/glslangValidator") }.firstOrNull { it.isFile }
        assumeTrue("no glslangValidator", tool != null)
        val dir = File(System.getProperty("java.io.tmpdir"), "ink-panel-glsl").apply { mkdirs() }
        // (the SDK's own copy is not marked as a program)
        val own = File(dir, "glslang").apply { if (!canExecute()) { tool!!.copyTo(this, true); setExecutable(true) } }
        for ((name, text) in all) {
            val f = File(dir, "$name.frag").apply { writeText(text) }
            val p = ProcessBuilder(own.path, f.path).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            assertTrue(name, p.waitFor(30, TimeUnit.SECONDS)); assertEquals("$name: $out", 0, p.exitValue())
        }
    }
}
