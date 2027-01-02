package ink.music.core.model

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.InflaterInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Reads lyrics in any format the app knows; the text itself says which one it is.
 *  - by line: LRC, Lyricify Lines
 *  - by word: LRC with word times (`<mm:ss.xx>`, or `[mm:ss.xx]` between the words: enhanced LRC, SPL), LX (`<offset,length>`),
 *    YRC, QRC (also in its XML), KRC, Lyricify Syllable, TTML (Apple Music, AMLL), ASS karaoke, LRCLIB's Lyricsfile
 *
 * [translation] is a second text timed like the first. Without one, a second line at the same time, or a line without a
 * time right below, is taken as the translation, as SPL says and most bilingual LRC files do.
 * A text without any times gives no lines.
 */
fun parseLyrics(text: String, translation: String? = null): Lyrics {
    val sheet = LyricFormats.read(text)
    val given = translation?.takeIf { it.isNotBlank() }?.let(LyricFormats::read)?.lines.orEmpty()
    return LyricFormats.build(sheet, given).let { if (it.lines.isEmpty() && LyricFormats.isInstrumental(text)) it.copy(isPureMusic = true) else it }
}

private const val NO_BREAK = "\u00A0\u2007\u202F"

/**
 * With ordinary spaces between its words. Many lyrics, online and in files, have no-break ones throughout, and a line too
 * long for the screen then found no place to break but inside a word. One that holds a mark to its word stays ("Quoi ?").
 * Every character keeps its place, so the words' times still fit.
 */
fun String.breakable(): String = if (none { it in NO_BREAK }) this else String(CharArray(length) { i ->
    if (this[i] in NO_BREAK && getOrElse(i + 1) { ' ' } !in "!?:;%»›" && getOrElse(i - 1) { ' ' } !in "«‹") ' ' else this[i]
})

fun LyricLine.breakable() = copy(text = text.breakable(), words = words?.map { it.copy(text = it.text.breakable()) })

/** The text of a lyric file: KRC is unpacked, and what is not UTF-8 or UTF-16 is read as GB18030, as many older files are. */
fun lyricText(bytes: ByteArray): String {
    fun starts(vararg head: Int) = bytes.size >= head.size && head.indices.all { bytes[it].toInt() and 255 == head[it] }
    return when {
        starts(0x6B, 0x72, 0x63, 0x31) -> unpackKrc(bytes)     // "krc1"
        starts(0xFF, 0xFE) || starts(0xFE, 0xFF) -> String(bytes, Charsets.UTF_16)
        else -> try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) { String(bytes, Charset.forName("GB18030")) }
    }.removePrefix("\uFEFF")
}

private fun unpackKrc(bytes: ByteArray): String {
    val mask = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
    val input = ByteArray(bytes.size - 4) { (bytes[4 + it].toInt() xor mask[it % 16]).toByte() }
    return inflateLyrics(input)
}

/** zlib, up to 2 MB of text. */
fun inflateLyrics(input: ByteArray): String = InflaterInputStream(input.inputStream()).use { stream ->
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val n = stream.read(chunk)
        if (n < 0) break
        require(out.size() + n <= 2 * 1024 * 1024)
        out.write(chunk, 0, n)
    }
    out.toString("UTF-8")
}

object LyricFormats {
    /**
     * What a text holds, before the credits are taken out. [extras] are lines that may be translations: for the index of a
     * line, the texts found at its time or right below it.
     */
    class Sheet(
        val lines: List<LyricLine>, val translation: List<LyricLine> = emptyList(), val credits: List<String> = emptyList(),
        val pure: Boolean = false, internal val extras: Map<Int, List<String>> = emptyMap(), internal val loose: Boolean = false,
    )

    private val creditLine = Regex("""^\s*(?:作[词曲]|编曲|演唱|制作人?|混音|录音|母带|和声|词|曲|词曲|Lyrics?|Composer|Arranger|(?:Lyrics?|Music|Written|Composed|Arranged|Produced)\s+by)\s*[:：]""", RegexOption.IGNORE_CASE)
    private val instrumental = Regex("""^\s*(?:(?:此歌曲为|该歌曲为|本歌曲为)?(?:没有填词的)?纯音乐[，, ]*(?:请您?欣赏)?|Instrumental)\s*$""", RegexOption.IGNORE_CASE)
    private val offsetTag = Regex("""(?im)^\s*\[offset:\s*([+-]?\d+)\s*]""")

    fun read(raw: String): Sheet {
        val text = raw.removePrefix("\uFEFF").trimStart()
        return when {
            text.isBlank() -> Sheet(emptyList())
            text.startsWith("<") && "LyricContent=\"" in text -> rows(qrcBody(text))
            text.startsWith("<") && Regex("""<(?:\w+:)?tt[\s>]""").containsMatchIn(text) -> ttml(text)
            Regex("""(?m)^\[(?:Script Info|Events|V4\+? Styles)]""").containsMatchIn(text) -> ass(text)
            text.startsWith("version:") && Regex("""(?m)^(?:lines|plain|metadata):""").containsMatchIn(text) -> lyricsfile(text)
            else -> rows(text)
        }
    }

    /** Not text for the reader's eyes, should no lines be found in it. */
    fun isMarkup(text: String) = text.removePrefix("\uFEFF").trimStart().let { it.startsWith("<") || it.startsWith("version:") || it.startsWith("[Script Info]") }

    /** The lyrics of a sheet: credits apart, translations lined up, and lines without an end lasting until the next one. */
    fun build(sheet: Sheet, given: List<LyricLine> = emptyList(), credits: List<String> = emptyList()): Lyrics {
        var source = sheet.lines
        var second = given.ifEmpty { sheet.translation }
        if (second.isEmpty() && sheet.extras.isNotEmpty()) {
            // Some files have two different lines at one time now and then. Only when it is the way of the file is the second a translation.
            if (sheet.extras.size * 5 >= source.size) second = sheet.extras.map { (i, texts) -> source[i].copy(text = texts.first(), words = null) }
            else if (sheet.loose) source = source.flatMapIndexed { i, line ->
                listOf(line) + sheet.extras[i].orEmpty().map { LyricLine(line.startMs, line.durationMs, it, null) }
            }
        }
        val information = (credits + sheet.credits + source.map(LyricLine::text).filter { creditLine.containsMatchIn(it) }).distinct()
        val lines = timed(source.filterNot { creditLine.containsMatchIn(it.text) || instrumental.matches(it.text) })
        val aligned = second.mapNotNull { line ->
            if (line.text.isBlank()) return@mapNotNull null
            val match = lines.binarySearchBy(line.startMs, selector = LyricLine::startMs)
            val insertion = if (match < 0) -match - 1 else match
            val nearest = listOfNotNull(lines.getOrNull(insertion), lines.getOrNull(insertion - 1)).minByOrNull { abs(it.startMs - line.startMs) }
            nearest?.takeIf { abs(it.startMs - line.startMs) <= 1_000 }?.let { LyricLine(it.startMs, it.durationMs, line.text.trim(), null) }
        }.distinctBy(LyricLine::startMs).sortedBy(LyricLine::startMs)
        // (a title may stand above "纯音乐，请欣赏")
        val pure = sheet.pure || source.any { instrumental.matches(it.text) } && lines.size <= 2
        return Lyrics(if (pure) emptyList() else lines.map(LyricLine::breakable),
            aligned.takeIf { !pure && it.isNotEmpty() }?.map(LyricLine::breakable), information, pure)
    }

    /**
     * [lyrics] as an LRC file: a translation below its line with the same time, the credits first. With [words] every
     * word has its time in front (enhanced LRC), which other players may show as text. [read] takes it back.
     */
    fun write(lyrics: Lyrics, words: Boolean): String {
        if (lyrics.isPureMusic || lyrics.lines.isEmpty()) return ""
        // a text without times is one line that lasts the whole song
        lyrics.lines.singleOrNull()?.takeIf { '\n' in it.text }?.let { return it.text }
        fun time(ms: Long) = "%02d:%02d.%02d".format(java.util.Locale.ROOT, ms / 60_000, ms / 1000 % 60, ms % 1000 / 10)
        val second = lyrics.translation.orEmpty().associateBy(LyricLine::startMs)
        return buildString {
            for (credit in lyrics.credits.filter(::isCredit)) append("[00:00.00]").append(credit.replace('\n', ' ')).append('\n')
            for (line in lyrics.lines) {
                append('[').append(time(line.startMs)).append(']')
                val timed = line.words?.takeIf { words && it.isNotEmpty() }
                if (timed == null) append(line.text.replace('\n', ' ')) else {
                    for (word in timed) append('<').append(time(word.startMs)).append('>').append(word.text)
                    append('<').append(time(timed.last().let { it.startMs + it.durationMs })).append('>')
                }
                append('\n')
                second[line.startMs]?.let { append('[').append(time(line.startMs)).append(']').append(it.text.replace('\n', ' ')).append('\n') }
            }
        }
    }

    fun isCredit(text: String) = creditLine.containsMatchIn(text)
    fun isInstrumental(text: String) = instrumental.matches(text.trim())

    private fun timed(lines: List<LyricLine>) = lines.mapIndexed { i, line ->
        val next = lines.getOrNull(i + 1)?.startMs
        val lasts = if (line.durationMs > 0) line.durationMs else next?.let { it - line.startMs } ?: 0L
        val last = line.words?.lastOrNull()
        // a last word whose end is not given: until the line's end, but no longer than a held note
        val words = if (last == null || last.durationMs > 0) line.words else {
            val end = if (lasts > 0) line.startMs + lasts else last.startMs + 1_000
            line.words.dropLast(1) + last.copy(durationMs = (end - last.startMs).coerceIn(200, 2_000))
        }
        line.copy(durationMs = if (lasts > 0 || words == null) lasts else words.maxOf { it.startMs + it.durationMs } - line.startMs, words = words)
    }

    // ---------- one line a row ----------

    private val msHead = Regex("""^\s*\[(\d{1,9}),(\d{1,9})](.*)$""")
    private val lysHead = Regex("""^\s*\[([0-8]?)](.*)$""")
    private val yrcMark = Regex("""\((\d{1,9}),(\d{1,9}),-?\d+\)""")
    private val qrcMark = Regex("""\((\d{1,9}),(\d{1,9})\)""")
    private val offsetMark = Regex("""<(\d{1,9}),(\d{1,9})(?:,-?\d+)?>""")       // KRC and LX: from the line's start
    private val yrcInfo = Regex(""""tx"\s*:\s*"((?:[^"\\]|\\.)*)"""")

    private fun rows(text: String): Sheet {
        val rows = text.lines()
        // a positive offset brings the lyrics forward
        val shift = -(offsetTag.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L)
        val info = rows.filter { it.startsWith("{\"t\"") }.map { row ->
            yrcInfo.findAll(row).joinToString("") { it.groupValues[1].replace("\\\"", "\"").replace("\\/", "/") }
        }.filter { isCredit(it) }
        return when {
            rows.any { msHead.matches(it) } -> msRows(text, rows, shift, info)
            rows.any { row -> lysHead.matchEntire(row)?.let { qrcMark.containsMatchIn(it.groupValues[2]) } == true } -> lys(rows, shift)
            else -> lrc(rows, shift)
        }
    }

    private fun msRows(text: String, rows: List<String>, shift: Long, info: List<String>): Sheet {
        val ends = Regex("""(?im)^\s*\[type:LyricifyLines]""").containsMatchIn(text)
        val lines = rows.mapNotNull { row ->
            val (a, b, content) = msHead.matchEntire(row.trimEnd())?.destructured ?: return@mapNotNull null
            val start = a.toLong()
            val words = when {
                offsetMark.containsMatchIn(content) -> marked(content, offsetMark, true, start)
                yrcMark.containsMatchIn(content) -> marked(content, yrcMark, true, 0)
                qrcMark.containsMatchIn(content) -> marked(content, qrcMark, false, 0)
                else -> emptyList()
            }
            line(start, if (ends) (b.toLong() - start).coerceAtLeast(0) else b.toLong(), words, content.trim()).moved(shift)
        }
        val second = krcTranslation(text)
        val translation = if (second.isEmpty()) emptyList() else lines.mapIndexedNotNull { i, l ->
            second.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { l.copy(text = it, words = null) }
        }
        return Sheet(lines.filter { it.text.isNotBlank() }.sortedBy(LyricLine::startMs), translation, info)
    }

    /** KRC keeps the translation, a row for each line, as JSON in base64. */
    private fun krcTranslation(text: String): List<String> = runCatching {
        val raw = text.substringAfter("[language:", "").substringBefore(']')
        if (raw.isEmpty()) return emptyList()
        Json.parseToJsonElement(Base64.getDecoder().decode(raw).decodeToString()).jsonObject.getValue("content").jsonArray
            .map { it.jsonObject }.first { it["type"]?.jsonPrimitive?.content == "1" }.getValue("lyricContent").jsonArray
            .map { row -> row.jsonArray.joinToString("") { it.jsonPrimitive.content } }
    }.getOrDefault(emptyList())

    /** QRC's words, with a number for the side and the backing voice instead of the line's times. */
    private fun lys(rows: List<String>, shift: Long): Sheet {
        val lines = ArrayList<LyricLine>()
        for (row in rows) {
            val (property, content) = lysHead.matchEntire(row.trimEnd())?.destructured ?: continue
            val words = marked(content, qrcMark, false, 0)
            if (words.isEmpty()) continue
            val read = line(words.minOf { it.startMs }, words.maxOf { it.startMs + it.durationMs } - words.minOf { it.startMs }, words, "").moved(shift)
            if (property in setOf("6", "7", "8") && lines.isNotEmpty()) lines[lines.lastIndex] = lines.last().backed(read) else lines += read
        }
        return Sheet(lines.filter { it.text.isNotBlank() }.sortedBy(LyricLine::startMs))
    }

    /** The backing voice goes behind the line it is sung with: two lines at once would fight for the place of the current one. */
    private fun LyricLine.backed(back: LyricLine): LyricLine {
        if (back.text.isBlank()) return this
        val open = if (back.text.first() in "(（") " " else " ("
        val close = if (back.text.first() in "(（") "" else ")"
        val more = back.words ?: listOf(LyricWord(back.startMs, back.durationMs, back.text))
        val words = words?.plus(more.mapIndexed { i, w ->
            w.copy(text = (if (i == 0) open else "") + w.text + (if (i == more.lastIndex) close else ""))
        })
        return copy(durationMs = maxOf(startMs + durationMs, back.startMs + back.durationMs) - startMs, text = text.trimEnd() + open + back.text + close, words = words)
            .let { if (words == null) it else it.copy(text = words.joinToString("") { w -> w.text }) }
    }

    /** The words between the marks: each behind its mark ([after]) or in front of it. */
    private fun marked(content: String, mark: Regex, after: Boolean, base: Long): List<LyricWord> {
        val marks = mark.findAll(content).toList()
        return marks.mapIndexedNotNull { i, m ->
            val text = if (after) content.substring(m.range.last + 1, marks.getOrNull(i + 1)?.range?.first ?: content.length)
                else content.substring(if (i == 0) 0 else marks[i - 1].range.last + 1, m.range.first) +
                    (if (i == marks.lastIndex) content.substring(m.range.last + 1) else "")
            if (text.isEmpty()) null else LyricWord(base + m.groupValues[1].toLong(), m.groupValues[2].toLong(), text)
        }
    }

    /** A line of words, or of plain text when there are none. No blanks at its ends and no double ones between two words. */
    private fun line(start: Long, lasts: Long, words: List<LyricWord>, plain: String): LyricLine {
        val tidy = ArrayList<LyricWord>()
        for (w in words) {
            val text = if (tidy.isEmpty() || tidy.last().text.last().isWhitespace()) w.text.trimStart() else w.text
            if (text.isNotEmpty()) tidy += w.copy(text = text)
        }
        while (tidy.isNotEmpty()) {
            val last = tidy.removeAt(tidy.lastIndex)
            val text = last.text.trimEnd()
            if (text.isNotEmpty()) { tidy += last.copy(text = text); break }
        }
        return LyricLine(start, lasts, if (tidy.isEmpty()) plain else tidy.joinToString("") { it.text }, tidy.takeIf { it.isNotEmpty() })
    }

    /** [lyrics] with every time [by] ms later, for what cannot be told of an offset (a file). */
    fun moved(lyrics: Lyrics, by: Long) = if (by == 0L) lyrics else
        lyrics.copy(lines = lyrics.lines.map { it.moved(by) }, translation = lyrics.translation?.map { it.moved(by) })

    private fun LyricLine.moved(by: Long) = if (by == 0L) this else copy(startMs = (startMs + by).coerceAtLeast(0),
        words = words?.map { it.copy(startMs = (it.startMs + by).coerceAtLeast(0)) })

    // ---------- LRC and what grew out of it ----------

    private val stamp = Regex("""\[(\d+):(\d{1,2})(?:[.:](\d{1,6}))?]""")
    private val anyStamp = Regex("""[\[<](\d+):(\d{1,2})(?:[.:](\d{1,6}))?[]>]""")
    private val tagRow = Regex("""^\s*\[[^\]]*]?.*$""")

    private fun MatchResult.ms(): Long? {
        val minutes = groupValues[1].toLongOrNull()?.takeIf { it <= Long.MAX_VALUE / 60_001 } ?: return null
        return minutes * 60_000 + groupValues[2].toLong() * 1000 + groupValues[3].padEnd(3, '0').take(3).toLong()
    }

    private fun lrc(rows: List<String>, shift: Long): Sheet {
        class Row(val line: LyricLine, val below: MutableList<String> = mutableListOf())
        val found = ArrayList<Row>()
        val stops = ArrayList<Long>()
        var above: List<Row> = emptyList()
        for (raw in rows) {
            val row = raw.trim()
            if (row.isEmpty()) continue
            val heads = stamp.findAll(row).takeWhile { it.range.first == 0 || row[it.range.first - 1] == ']' }.toList()
            if (heads.isEmpty()) {
                if (!tagRow.matches(row)) above.forEach { it.below += row }
                continue
            }
            val times = heads.mapNotNull { it.ms() }
            val content = row.substring(heads.last().range.last + 1)
            if (content.isBlank()) { stops += times; continue }       // a time alone ends the line before
            val lx = offsetMark.containsMatchIn(content)
            val marks = if (lx) emptyList() else anyStamp.findAll(content).mapNotNull { m -> m.ms()?.let { m to it } }.toList()
            // [a][b]text is one line sung twice, but not when the words' times go on from b: then b is the first word's
            val first = marks.firstOrNull()?.second
            val starts = if (first == null || times.size < 2) times else times.filter { it == times.min() || it > first }
            above = starts.map { start ->
                Row(when {
                    lx -> line(start, 0, marked(content, offsetMark, true, start), content.trim())
                    marks.isEmpty() -> LyricLine(start, 0, content.trim(), null)
                    else -> stamped(start, times.filter { it > start && it <= (first ?: 0) }.maxOrNull() ?: start, content, marks)
                })
            }.filter { it.line.text.isNotBlank() }
            found += above
        }
        val sorted = found.sortedBy { it.line.startMs }
        val lines = ArrayList<LyricLine>(); val extras = LinkedHashMap<Int, MutableList<String>>()
        for (row in sorted) {
            val same = lines.lastOrNull()?.startMs == row.line.startMs && !isCredit(row.line.text) && !isCredit(lines.last().text)
            if (same) extras.getOrPut(lines.lastIndex) { mutableListOf() } += row.line.text else lines += row.line
            if (row.below.isNotEmpty()) extras.getOrPut(lines.lastIndex) { mutableListOf() } += row.below
        }
        val untimed = found.any { it.below.isNotEmpty() }
        val ended = lines.mapIndexed { i, l ->
            val next = lines.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE
            val stop = if (l.durationMs > 0) null else stops.filter { it > l.startMs && it <= next }.minOrNull()
            if (stop == null) l else l.copy(durationMs = stop - l.startMs)
        }
        return Sheet(ended.map { it.moved(shift) }, extras = extras, loose = !untimed)
    }

    /** Words between times. One that goes back is no time of a word: its text belongs to the word before. */
    private fun stamped(start: Long, from: Long, content: String, marks: List<Pair<MatchResult, Long>>): LyricLine {
        val words = ArrayList<LyricWord>()
        var at = from
        var text = StringBuilder(content.substring(0, marks.first().first.range.first))
        var end = 0L
        for ((i, mark) in marks.withIndex()) {
            val (match, time) = mark
            val piece = content.substring(match.range.last + 1, marks.getOrNull(i + 1)?.first?.range?.first ?: content.length)
            if (time < at) { text.append(piece); continue }
            if (text.isNotEmpty()) words += LyricWord(at, time - at, text.toString())
            at = time; end = time; text = StringBuilder(piece)
        }
        if (text.isNotBlank()) { words += LyricWord(at, 0, text.toString()); end = 0 }
        val lasts = if (end > start) end - start else 0L
        val read = line(start, lasts, words, "")
        // one word from the line's start to its end says no more than the line does
        return if (read.words?.size == 1 && read.words.first().startMs == start) read.copy(words = null) else read
    }

    // ---------- QRC's XML, ASS, TTML ----------

    private fun qrcBody(text: String): String {
        val from = text.indexOf("LyricContent=\"") + 14
        val to = text.lastIndexOf("\"/>").takeIf { it > from } ?: text.indexOf('"', from).takeIf { it > from } ?: text.length
        return text.substring(from, to).replace("&#10;", "\n").replace("&#13;", "").replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    }

    private val assTag = Regex("""\{([^}]*)\}""")   // (Android takes no bare closing brace)
    private val assSyllable = Regex("""\\[kK][fo]?(\d+)""")
    private val assTime = Regex("""^(\d+):(\d{1,2}):(\d{1,2})[.:](\d{1,3})$""")

    private fun ass(text: String): Sheet {
        fun ms(value: String) = assTime.matchEntire(value.trim())?.destructured?.let { (h, m, s, f) ->
            h.toLong() * 3_600_000 + m.toLong() * 60_000 + s.toLong() * 1000 + f.padEnd(3, '0').toLong()
        }
        val lines = text.lineSequence().mapNotNull { row ->
            val kind = row.substringBefore(':').trim()
            if (kind != "Dialogue" && kind != "Comment") return@mapNotNull null
            val cells = row.substringAfter(':').split(',', limit = 10)
            if (cells.size < 10) return@mapNotNull null
            // a karaoke template's output repeats each syllable as its own event; the song it was made from is a comment
            val effect = cells[8].trim().lowercase()
            if (if (kind == "Comment") effect != "karaoke" else effect == "fx") return@mapNotNull null
            val start = ms(cells[1]) ?: return@mapNotNull null
            val end = ms(cells[2]) ?: return@mapNotNull null
            val content = cells[9].replace("\\N", " ").replace("\\n", " ").replace("\\h", " ")
            if (Regex("""\\p[1-9]""").containsMatchIn(content)) return@mapNotNull null      // a drawing
            val words = ArrayList<LyricWord>()
            var at = start; var until = start; var from = 0
            fun add(piece: String) { if (piece.isNotEmpty()) words += LyricWord(at, (until - at).coerceAtLeast(0), piece) }
            for (tag in assTag.findAll(content)) {
                val lasts = assSyllable.find(tag.value)?.groupValues?.get(1)?.toLongOrNull()?.times(10)
                if (lasts == null) continue
                add(content.substring(from, tag.range.first).replace(assTag, ""))
                at = until; until += lasts; from = tag.range.last + 1
            }
            if (from > 0) add(content.substring(from).replace(assTag, ""))
            line(start, (end - start).coerceAtLeast(0), words, content.replace(assTag, "").trim()).takeIf { it.text.isNotBlank() }
        }.sortedBy(LyricLine::startMs).toList()
        val kept = ArrayList<LyricLine>(); val extras = LinkedHashMap<Int, MutableList<String>>()
        for (l in lines) {
            val before = kept.lastOrNull()
            if (before?.startMs != l.startMs) { kept += l; continue }
            // the style with the word times is the song, whichever comes first
            val main = if (before.words == null && l.words != null) l else before
            kept[kept.lastIndex] = main
            extras.getOrPut(kept.lastIndex) { mutableListOf() } += (if (main === l) before else l).text
        }
        return Sheet(kept, extras = extras, loose = true)
    }

    private val clock = Regex("""^(?:(\d+):)?(?:(\d+):)?(\d+)(?:\.(\d+))?s?$""")
    private fun ttmlMs(value: String): Long? {
        if (value.endsWith("ms")) return value.dropLast(2).toDoubleOrNull()?.toLong()
        val (a, b, s, f) = clock.matchEntire(value.trim())?.destructured ?: return null
        val hours = if (b.isEmpty()) 0L else a.toLongOrNull() ?: 0L
        val minutes = (b.ifEmpty { a }).toLongOrNull() ?: 0L
        return ((hours * 60 + minutes) * 60 + (s.toLongOrNull() ?: return null)) * 1000 + f.padEnd(3, '0').take(3).toLong()
    }

    /** An attribute by its name without the prefix, which every tool chooses for itself. */
    private fun Element.at(name: String): String? = (0 until attributes.length).map(attributes::item)
        .firstOrNull { it.nodeName.substringAfter(':') == name }?.nodeValue
    private val Node.tag get() = nodeName.substringAfter(':')
    private fun Element.all(name: String): List<Element> = getElementsByTagName("*").let { list -> (0 until list.length).map { list.item(it) as Element } }.filter { it.tag == name }

    private fun ttml(text: String): Sheet {
        if ("<!DOCTYPE" in text || "<!ENTITY" in text) return Sheet(emptyList())
        val root = runCatching { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(text.byteInputStream()).documentElement }.getOrNull()
            ?: return Sheet(emptyList())
        class Voice { val words = ArrayList<LyricWord>(); val plain = StringBuilder() }
        val headed = root.all("translation").flatMap { it.all("text") }.mapNotNull { t -> t.at("for")?.let { it to t.textContent.trim() } }.toMap()
        val lines = ArrayList<LyricLine>(); val second = ArrayList<LyricLine>()
        for (p in root.all("p")) {
            val main = Voice(); val back = Voice()
            var translated = p.at("key")?.let(headed::get)
            fun walk(node: Node, voice: Voice) {
                for (i in 0 until node.childNodes.length) {
                    val child = node.childNodes.item(i)
                    if (child.nodeType == Node.TEXT_NODE || child.nodeType == Node.CDATA_SECTION_NODE) {
                        // (line breaks between the tags are the file's, not the song's)
                        val value = child.nodeValue.takeUnless { it.isBlank() && '\n' in it } ?: continue
                        voice.plain.append(value)
                        voice.words.lastOrNull()?.let { voice.words[voice.words.lastIndex] = it.copy(text = it.text + value) }
                    } else if (child is Element) {
                        val role = child.at("role")
                        val from = child.at("begin")?.let(::ttmlMs)
                        when {
                            role == "x-bg" -> walk(child, back)
                            role == "x-translation" -> if (translated == null) translated = child.textContent.trim()
                            role == "x-roman" || role == "x-romanization" -> Unit
                            child.tag == "br" -> voice.plain.append(' ')
                            from != null && child.all("span").none { it.at("begin") != null } -> {
                                val end = child.at("end")?.let(::ttmlMs) ?: from
                                voice.plain.append(child.textContent)
                                if (child.textContent.isNotEmpty()) voice.words += LyricWord(from, (end - from).coerceAtLeast(0), child.textContent)
                            }
                            else -> walk(child, voice)
                        }
                    }
                }
            }
            walk(p, main)
            fun Voice.read(start: Long, end: Long) = line(start, (end - start).coerceAtLeast(0), words, plain.toString().trim())
            val start = p.at("begin")?.let(::ttmlMs) ?: main.words.firstOrNull()?.startMs ?: continue
            val end = p.at("end")?.let(::ttmlMs) ?: main.words.lastOrNull()?.let { it.startMs + it.durationMs } ?: start
            var read = main.read(start, end)
            if (back.plain.isNotBlank()) {
                val from = back.words.firstOrNull()?.startMs ?: start
                val behind = back.read(from, back.words.lastOrNull()?.let { it.startMs + it.durationMs } ?: end)
                read = if (read.text.isBlank()) behind else read.backed(behind)
            }
            if (read.text.isBlank()) continue
            lines += read
            translated?.takeIf { it.isNotBlank() }?.let { second += read.copy(text = it, words = null) }
        }
        val writers = root.all("songwriter").map { it.textContent.trim() }.filter { it.isNotEmpty() }.distinct()
        return Sheet(lines.sortedBy(LyricLine::startMs), second, if (writers.isEmpty()) emptyList() else listOf("词曲：" + writers.joinToString(" / ")))
    }

    // ---------- LRCLIB's Lyricsfile ----------

    private fun lyricsfile(text: String): Sheet {
        val root = runCatching { Yaml(text).read() }.getOrNull() as? Map<*, *> ?: return Sheet(emptyList())
        fun Map<*, *>.ms(key: String) = (get(key) as? String)?.toLongOrNull()?.coerceAtLeast(0)
        val lines = (root["lines"] as? List<*>).orEmpty().mapNotNull { row ->
            val l = row as? Map<*, *> ?: return@mapNotNull null
            val start = l.ms("start_ms") ?: return@mapNotNull null
            val end = l.ms("end_ms")
            val cells = (l["words"] as? List<*>).orEmpty().mapNotNull { w -> (w as? Map<*, *>)?.let { c -> c.ms("start_ms")?.let { c to it } } }
            val words = cells.mapIndexed { i, (cell, from) ->
                val to = cell.ms("end_ms") ?: cells.getOrNull(i + 1)?.second ?: end ?: from
                LyricWord(from, (to - from).coerceAtLeast(0), (cell["text"] as? String).orEmpty())
            }
            line(start, ((end ?: start) - start).coerceAtLeast(0), words, (l["text"] as? String).orEmpty().trim()).takeIf { it.text.isNotBlank() }
        }
        return Sheet(lines.sortedBy(LyricLine::startMs), pure = (root["metadata"] as? Map<*, *>)?.get("instrumental") == "true")
    }

    /** As much YAML as a Lyricsfile has: maps, lists, and plain, quoted and block text. */
    private class Yaml(text: String) {
        private val rows = text.lines()
        private var at = 0
        private fun indent(row: String) = row.length - row.trimStart(' ').length
        private fun blank(row: String) = row.isBlank() || row.trimStart().startsWith("#")
        private fun peek(): String? { while (at < rows.size && blank(rows[at])) at++; return rows.getOrNull(at) }

        fun read(): Any? = peek()?.let { node(indent(it), null) }

        /** [inline] is a list item's first pair, already cut from its row and standing at [depth]. */
        private fun node(depth: Int, inline: String?): Any? {
            if (inline == null && peek()?.trimStart()?.let { it.startsWith("- ") || it == "-" } == true) return list(depth)
            val map = LinkedHashMap<String, Any?>()
            var pair = inline
            while (true) {
                if (pair == null) {
                    val row = peek() ?: break
                    if (indent(row) != depth || row.trimStart().startsWith("- ")) break
                    pair = row.trim(); at++
                }
                val cut = pair.indexOf(':').takeIf { it > 0 } ?: break
                map[pair.substring(0, cut)] = value(pair.substring(cut + 1).trim(), depth)
                pair = null
            }
            return map
        }

        private fun list(depth: Int): List<Any?> = buildList {
            while (true) {
                val row = peek() ?: break
                if (indent(row) != depth || !row.trimStart().startsWith("-")) break
                val item = row.trimStart().drop(1).trimStart()
                at++
                add(if (item.isEmpty()) peek()?.takeIf { indent(it) > depth }?.let { node(indent(it), null) }
                    else if (Regex("""^\w+:(\s|$)""").containsMatchIn(item)) node(row.indexOf(item, depth + 1), item) else value(item, depth))
            }
        }

        private fun value(text: String, depth: Int): Any? = when {
            text.isEmpty() -> peek()?.let { row ->
                // a list may stand under its key without being moved in
                val deep = indent(row)
                if (deep > depth || deep == depth && row.trimStart().startsWith("- ")) node(deep, null) else null
            }
            text == "[]" || text == "{}" || text == "~" || text == "null" -> null
            text[0] == '|' || text[0] == '>' -> block(text, depth)
            text[0] == '\'' -> quoted(text, '\'')
            text[0] == '"' -> quoted(text, '"')
            else -> text.substringBefore(" #").trim()
        }

        private fun block(head: String, depth: Int): String {
            val taken = ArrayList<String>()
            while (at < rows.size && (rows[at].isBlank() || indent(rows[at]) > depth)) taken += rows[at++]
            val cut = taken.filter { it.isNotBlank() }.minOfOrNull(::indent) ?: 0
            val body = taken.map { it.drop(cut) }.dropLastWhile { it.isBlank() }
            return body.joinToString(if (head[0] == '|') "\n" else " ") + if ('-' in head) "" else "\n"
        }

        private fun quoted(first: String, mark: Char): String {
            val out = StringBuilder()
            var row = first; var i = 1
            while (true) {
                if (i >= row.length) {          // goes on in the next row
                    if (at >= rows.size) return out.toString()
                    row = rows[at++].trim(); i = 0
                    out.append(' ')
                    continue
                }
                val c = row[i]
                if (c == mark) {
                    if (mark == '\'' && row.getOrNull(i + 1) == '\'') { out.append('\''); i += 2; continue }
                    return out.toString()
                }
                if (c == '\\' && mark == '"' && i + 1 < row.length) {
                    val next = row[i + 1]
                    val digits = when (next) { 'x' -> 2; 'u' -> 4; 'U' -> 8; else -> 0 }
                    if (digits > 0) {
                        row.substring(i + 2, minOf(row.length, i + 2 + digits)).toIntOrNull(16)?.let { out.appendCodePoint(it) }
                        i += 2 + digits
                    } else {
                        out.append(when (next) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; '0' -> '\u0000'; 'e' -> '\u001B'; else -> next })
                        i += 2
                    }
                    continue
                }
                out.append(c); i++
            }
        }
    }
}
