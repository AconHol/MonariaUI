package ink.music.data.cloud

import ink.music.core.model.LyricLine
import ink.music.core.model.Lyrics
import kotlin.math.abs

internal object LyricParser {
    private val timestamp = Regex("""\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offset = Regex("""(?i)\[offset:([+-]?\d+)]""")
    private val credits = Regex("""^\s*(?:作[词曲]|编曲|演唱|制作人?|混音|录音|母带|和声|词|曲|Lyrics?|Composer|Arranger)\s*[:：]""", RegexOption.IGNORE_CASE)
    private val instrumental = Regex("""^\s*(?:纯音乐[，, ]*请欣赏|纯音乐|Instrumental)\s*$""", RegexOption.IGNORE_CASE)

    fun parse(text: String, translation: String?): Lyrics {
        val source = lrc(text.removePrefix("\uFEFF"))
        val information = source.map(LyricLine::text).filter { credits.containsMatchIn(it) }.distinct()
        val musical = source.filterNot { credits.containsMatchIn(it.text) || instrumental.matches(it.text) }
        val lines = withDurations(musical)
        val translated = lrc(translation.orEmpty().removePrefix("\uFEFF"))
        val alignment = translated.mapNotNull { line ->
            val match = lines.binarySearchBy(line.startMs, selector = LyricLine::startMs)
            val insertion = if (match < 0) -match - 1 else match
            val nearest = listOfNotNull(lines.getOrNull(insertion), lines.getOrNull(insertion - 1))
                .minByOrNull { abs(it.startMs - line.startMs) }
            nearest?.takeIf { abs(it.startMs - line.startMs) <= 1_000 }?.let {
                line.copy(startMs = it.startMs, durationMs = it.durationMs)
            }
        }.distinctBy(LyricLine::startMs).sortedBy(LyricLine::startMs)
        return Lyrics(lines, alignment.ifEmpty { null }, information, lines.isEmpty() &&
            (instrumental.matches(text.trim()) || source.any { instrumental.matches(it.text) }))
    }

    private fun lrc(raw: String): List<LyricLine> {
        val shift = offset.find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return raw.lineSequence().flatMap { row ->
            val times = timestamp.findAll(row).takeWhile { it.range.first == 0 || row[it.range.first - 1] == ']' }.toList()
            val text = row.substring((times.lastOrNull()?.range?.last ?: -1) + 1).trim()
            if (text.isEmpty()) emptySequence() else times.asSequence().mapNotNull {
                val minutes = it.groupValues[1].toLongOrNull()?.takeIf { value -> value <= Long.MAX_VALUE / 60_001 }
                    ?: return@mapNotNull null
                val time = minutes * 60_000 + it.groupValues[2].toLong() * 1000 +
                    it.groupValues[3].padEnd(3, '0').toLong()
                LyricLine((time + shift).coerceAtLeast(0), 0, text, null)
            }
        }.sortedBy(LyricLine::startMs).toList()
    }

    private fun withDurations(lines: List<LyricLine>) = lines.mapIndexed { index, line ->
        if (line.durationMs > 0) line else line.copy(durationMs = lines.getOrNull(index + 1)
            ?.let { it.startMs - line.startMs } ?: 0L)
    }
}

/** The LRC entry point for device files and catalogs. */
fun parseLrc(text: String, translation: String? = null): Lyrics = LyricParser.parse(text, translation)
