package ink.music.core.model

import java.text.Normalizer

/**
 * Looks for words in lyrics the way people remember them: capitals, accents, punctuation, spaces and the end of a line do not
 * count, and a traditional character is the same as its simplified one.
 */
class LyricWords(words: String) {
    private val whole = fold(words).text
    /** Words with spaces between them may also stand apart. */
    val parts: List<String> = words.split(Regex("\\s+")).map { fold(it).text }.filter(String::isNotEmpty).distinct()
    val asOne: String get() = whole
    val isEmpty: Boolean get() = whole.isEmpty()

    enum class Match { NONE, APART, WHOLE }

    fun match(plain: String): Match = when {
        isEmpty -> Match.NONE
        whole in plain -> Match.WHOLE
        parts.size > 1 && parts.all { it in plain } -> Match.APART
        else -> Match.NONE
    }

    /** The line to show for a song that has the words: the one with most of them. */
    fun line(lines: List<String>): FoundLine? {
        if (isEmpty) return null
        val folded = lines.map(::fold)
        folded.indexOfFirst { whole in it.text }.takeIf { it >= 0 }?.let { return folded[it].marked(lines[it], listOf(whole)) }
        // from one line into the next
        val at = folded.joinToString("") { it.text }.indexOf(whole)
        if (at >= 0) {
            var start = 0
            val shares = folded.map { line ->
                val share = maxOf(at - start, 0)..minOf(at + whole.length - start, line.text.length) - 1
                start += line.text.length
                share
            }
            val best = shares.indices.maxBy { shares[it].run { last - first } }
            return FoundLine(lines[best], listOf(folded[best].place(lines[best], shares[best])))
        }
        val best = folded.indices.maxByOrNull { i -> parts.count { it in folded[i].text } } ?: return null
        return folded[best].marked(lines[best], parts).takeIf { it.marks.isNotEmpty() }
    }

    /** [from]: where each character was in the text. */
    private class Folded(val text: String, val from: IntArray) {
        fun place(line: String, at: IntRange) = from[at.first] until from[at.last].let { it + Character.charCount(line.codePointAt(it)) }

        fun marked(line: String, wanted: List<String>): FoundLine {
            val on = BooleanArray(line.length)
            for (word in wanted) {
                var at = text.indexOf(word)
                while (at >= 0) {
                    place(line, at until at + word.length).forEach { on[it] = true }
                    at = text.indexOf(word, at + word.length)
                }
            }
            val marks = ArrayList<IntRange>()
            for (i in on.indices) if (on[i]) if (marks.lastOrNull()?.last == i - 1) marks[marks.lastIndex] = marks.last().first..i else marks += i..i
            return FoundLine(line, marks)
        }
    }

    companion object {
        /** Traditional characters to simplified ones, where the system knows them (Android 10). Used when the length stays. */
        @Volatile var simplify: (String) -> String = { it }

        /** What a song is found by: its lines and their translation. */
        fun linesOf(lyrics: Lyrics): List<String> = (lyrics.lines + lyrics.translation.orEmpty()).map { it.text }.filter(String::isNotBlank)
        fun plain(lyrics: Lyrics): String = fold(linesOf(lyrics).joinToString("\n")).text

        private fun fold(text: String): Folded {
            val same = simplify(text).takeIf { it.length == text.length } ?: text
            val out = StringBuilder(same.length)
            var from = IntArray(same.length + 8)
            fun add(c: Char, at: Int) {
                if (out.length == from.size) from = from.copyOf(from.size * 2)
                from[out.length] = at; out.append(c)
            }
            var i = 0
            while (i < same.length) {
                val code = same.codePointAt(i)
                if (Character.isLetterOrDigit(code)) when {
                    code < 0x80 -> add(Character.toLowerCase(code).toChar(), i)
                    code in 0x3040..0x9FFF -> add(code.toChar(), i)
                    // (a letter and its accent become two, and only the letter counts; other scripts keep their marks)
                    else -> for (c in Normalizer.normalize(String(Character.toChars(code)), if (code < 0x0E00) Normalizer.Form.NFKD else Normalizer.Form.NFKC).lowercase())
                        if (c.isLetterOrDigit() || c.isSurrogate()) add(c, i)
                }
                i += Character.charCount(code)
            }
            return Folded(out.toString(), from)
        }
    }
}
