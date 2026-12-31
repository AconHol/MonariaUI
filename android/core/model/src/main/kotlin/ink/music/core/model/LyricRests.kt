package ink.music.core.model

/**
 * A stretch in which nobody sings, up to the start of line [next]: the intro (before line 0) or an interlude.
 * Its three-dot count-in ([step]) belongs to the end of it: the dots light 3, 2 and 1 seconds before the line starts,
 * so the beat after the third dot is the first word, however long the stretch is.
 */
data class LyricRest(val next: Int, val fromMs: Long, val toMs: Long) {
    /** How many dots are lit: 0 while there is still time, then 1, 2, 3. A stretch shorter than four beats has shorter beats. */
    fun step(ms: Long): Int {
        val beat = minOf(BEAT_MS, (toMs - fromMs) / 4).coerceAtLeast(1)
        return (3 - (toMs - ms - 1).coerceAtLeast(0) / beat).coerceIn(0, 3).toInt()
    }
    operator fun contains(ms: Long) = ms in fromMs until toMs

    companion object { const val BEAT_MS = 1_000L }
}

/** The shortest interlude that gets a count-in: the line just sung stays a moment, then the dots need their three seconds. */
private const val SHORTEST = 6_000L
/** The same where the end of the line is only worked out from its length. */
private const val SHORTEST_GUESSED = 8_000L
/** The line just sung stays this long after its last word, before the interlude begins. */
private const val LINGER = 1_500L

/** Before the first line, if it does not start at once. */
val Lyrics.intro: LyricRest? get() = lines.firstOrNull()?.takeIf { it.startMs > 0 }?.let { LyricRest(0, 0, it.startMs) }

/** The interlude between line [i] and the next one, when it is long enough for a count-in. */
fun Lyrics.interludeAfter(i: Int): LyricRest? {
    val line = lines.getOrNull(i) ?: return null
    val next = lines.getOrNull(i + 1)?.startMs ?: return null
    val given = !line.words.isNullOrEmpty() || line.startMs + line.durationMs < next - 50
    // (another voice may still hold the line before)
    val end = if (given) (maxOf(0, i - 2)..i).maxOf { lines[it].sungUntil(next) } else line.startMs + singingTime(line.text)
    if (next - end < if (given) SHORTEST else SHORTEST_GUESSED) return null
    return LyricRest(i + 1, end + LINGER, next)
}

private fun LyricLine.sungUntil(next: Long): Long {
    val w = words
    return if (!w.isNullOrEmpty()) w.maxOf { it.startMs + it.durationMs }
    else (startMs + durationMs).let { if (it >= next - 50) startMs + singingTime(text) else it }
}

/** A generous time to sing [text], for lines whose only known end is the next line's start. */
private fun singingTime(text: String): Long {
    var units = 0; var inWord = false
    for (c in text) {
        val wide = c.code >= 0x2E80
        if (wide) units++ else if (c.isLetterOrDigit()) { if (!inWord) units++ }
        inWord = !wide && c.isLetterOrDigit()
    }
    return maxOf(5_000L, 2_000L + units * 500L)
}

/** The intro or interlude that [ms] falls into, or null while a line is being sung (or there is nothing to count in). */
fun Lyrics.restAt(ms: Long): LyricRest? {
    if (lines.isEmpty()) return null
    if (ms < lines[0].startMs) return intro
    return interludeAfter(lines.indexOfLast { it.startMs <= ms })?.takeIf { ms in it }
}
