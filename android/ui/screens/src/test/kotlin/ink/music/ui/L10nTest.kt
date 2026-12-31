package ink.music.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every tx("...") / txf("...") in the UI sources must have an English entry. */
class L10nTest {
    @Test fun everyStringHasEnglish() {
        val dir = File("src/main/kotlin/ink/music/ui")
        val keys = dir.listFiles { f -> f.extension == "kt" && f.name !in listOf("L10n.kt", "L10nLocal.kt") }!!.flatMap { f ->
            Regex("""\btxf?\("((?:[^"\\]|\\.)*)"""").findAll(f.readText()).map { it.groupValues[1].replace("\\$", "$") }.toList()
        }.toSet()
        val missing = keys.filter { it !in EN && it !in EN_LOCAL }
        assertTrue("missing English for: $missing", missing.isEmpty())
        assertTrue("suspiciously few keys: ${keys.size}", keys.size > 100)
    }
}
