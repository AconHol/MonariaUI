package ink.music.ui

import ink.music.ui.theme.AmbientShaders
import ink.music.ui.theme.MorphShaders
import ink.music.ui.theme.PANEL_FADE_SKSL
import ink.music.ui.theme.glslOf
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The shaders as OpenGL gets them on Android 10 to 12 (see GlEffects): the same text in GLSL ES 3.0. */
class GlslTest {
    private val all: Map<String, String> = buildMap {
        put("wash", AmbientShaders.washSksl); put("corona", AmbientShaders.coronaSksl); put("sweep", AmbientShaders.sweepSksl)
        for (v in MorphShaders.Variant.entries) put("morph_${v.name}", MorphShaders.buildSksl(v.hasParts, v.hasMotion))
        put("panel_fade", PANEL_FADE_SKSL); put("dither", DITHER)
        for (soft in listOf(false, true)) for (sand in listOf(false, true)) for (mark in listOf(false, true)) put("erosion_${soft}_${sand}_$mark", glErosion(soft, sand, mark))
    }

    @Test fun `nothing of AGSL is left`() {
        for ((name, agsl) in all) {
            val s = glslOf(agsl)
            assertTrue(name, s.startsWith("#version 300 es\n"))
            assertFalse(name, Regex("""\b(half[234]?|float[234](x[234])?|uniform shader|layout)\b""").containsMatchIn(s))
            assertFalse("$name reads a shader", Regex("""\.eval\(""").containsMatchIn(s))
            assertTrue("$name is plain text", s.all { it.code in 9..126 })
            assertEquals(name, 1, Regex("""\bvec4 fxMain\(vec2 """).findAll(s).count())
        }
    }

    /** An array read with a counter of its own loop crashed the software renderer of Android's emulator (see glslOf). */
    @Test fun `counters of loops over uniform arrays have a value from the start`() {
        var seen = 0
        for ((name, agsl) in all) {
            val s = glslOf(agsl)
            if (!Regex("""uniform \w+ \w+\[""").containsMatchIn(s)) continue
            seen++
            assertFalse(name, s.contains("for (int "))
            val used = Regex("""\b(\w+)\[(\w+)]""").findAll(s.substringAfter("vec4 fxMain(")).map { it.groupValues[2] }.toSet()
            assertTrue("$name $used", used.isNotEmpty() && used.all { s.contains("int $it = 0;") })
        }
        assertEquals(2, seen)
    }

    /** By the GLSL compiler that comes with the Android emulator (skipped without one). */
    @Test fun `they compile`() {
        val tool = listOfNotNull(System.getenv("ANDROID_HOME"), System.getProperty("user.home") + "/Android/sdk")
            .map { File(it, "emulator/lib64/vulkan/glslangValidator") }.firstOrNull { it.isFile }
        assumeTrue("no glslangValidator", tool != null)
        val dir = File(System.getProperty("java.io.tmpdir"), "ink-glsl").apply { mkdirs() }
        // (the SDK's own copy is not marked as a program)
        val own = File(dir, "glslang").apply { if (!canExecute()) { tool!!.copyTo(this, true); setExecutable(true) } }
        for ((name, agsl) in all) {
            val f = File(dir, "$name.frag").apply { writeText(glslOf(agsl)) }
            val p = ProcessBuilder(own.path, f.path).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            assertTrue(name, p.waitFor(30, TimeUnit.SECONDS)); assertEquals("$name: $out", 0, p.exitValue())
        }
    }
}
