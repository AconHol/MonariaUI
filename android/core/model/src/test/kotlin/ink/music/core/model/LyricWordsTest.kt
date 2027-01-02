package ink.music.core.model

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class LyricWordsTest {
    private val lines = listOf("The quiet river, it runs", "Café lights — don’t go", "远处的灯，亮了一夜", "风吹过 没有人的街", "ＡＢＣ 123")
    private val plain = LyricWords.plain(Lyrics(lines.map { LyricLine(0, 0, it, null) }, listOf(LyricLine(0, 0, "安静的河", null)), listOf("作词：某人"), false))
    private fun marked(words: String, from: List<String> = lines) = LyricWords(words).line(from)?.let { l -> l.text.withIndex().joinToString("") { (i, c) -> if (l.marks.any { i in it }) "[$c]" else "$c" }.replace("][", "") }

    @After fun clean() { LyricWords.simplify = { it } }

    @Test fun asRemembered() {
        for (words in listOf("QUIET river", "river it runs", "cafe", "dont go", "don't go", "远处的灯亮了", "远处的灯, 亮了", "安静的河", "abc123", "没有人", "街ABC"))
            assertEquals(words, LyricWords.Match.WHOLE, LyricWords(words).match(plain))
        assertEquals("on into the next line", LyricWords.Match.WHOLE, LyricWords("亮了一夜，风吹过").match(plain))
        assertEquals(LyricWords.Match.APART, LyricWords("街 远处").match(plain))
        for (words in listOf("街 海", "海", "作词", "quiet lights")) assertTrue(words, LyricWords(words).match(plain) != LyricWords.Match.WHOLE)
        assertEquals(LyricWords.Match.NONE, LyricWords("街 海").match(plain))
        for (nothing in listOf("", "  ", "，。!")) { assertTrue(LyricWords(nothing).isEmpty); assertEquals(LyricWords.Match.NONE, LyricWords(nothing).match(plain)); assertNull(LyricWords(nothing).line(lines)) }
    }

    @Test fun theLineAndItsWords() {
        assertEquals("The [quiet river, it] runs", marked("quiet river it"))
        assertEquals("[Café] lights — don’t go", marked("cafe"))
        assertEquals("Café lights — [don’t] go", marked("dont"))
        assertEquals("远处的[灯，亮]了一夜", marked("灯亮"))
        assertEquals("most of it is in this line", "远处的灯，[亮了一夜]", marked("亮了一夜风吹"))
        assertEquals("the line with more of them", "[风吹]过 没有人的[街]", marked("远处 风吹 街"))
        assertEquals("every time", "[la] [la] and [la]", marked("la", listOf("la la and la")))
        assertEquals("[ＡＢ]Ｃ 123", marked("ab"))
        assertNull(marked("海"))
        // (characters of two parts)
        assertEquals("x[𠮷]y", marked("𠮷", listOf("x𠮷y")))
    }

    @Test fun traditionalIsSimplified() {
        LyricWords.simplify = { it.replace('風', '风').replace('過', '过') }
        assertEquals("[風吹過]", marked("风吹过", listOf("風吹過")))
        assertEquals("[风]", marked("風", listOf("风")))
        LyricWords.simplify = { it + "!" }
        assertEquals("one that changes the length is not used", "[风]", marked("风", listOf("风")))
    }
}
