package ink.music.data.repo

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/**
 * What an audio file says about itself: ID3v2 (MP3, WAV, AIFF, in front of FLAC), Vorbis comments (FLAC, Ogg, Opus),
 * MP4 atoms, APEv2, and the technical figures in the headers. Only the parts needed are read, and never the pictures.
 * [fields] has the names of [canon]; [lyrics] every lyric text found.
 */
internal class AudioTags {
    val fields = LinkedHashMap<String, MutableList<String>>()
    val lyrics = ArrayList<String>()
    var codec: String? = null
    var sampleRate = 0
    var bits = 0
    var channels = 0

    fun add(name: String, value: String) {
        val text = value.trim { it.isWhitespace() || it == '\u0000' || it == '\uFEFF' }
        if (text.isEmpty()) return
        val plain = name.uppercase().filter { it.isLetterOrDigit() || it == '©' }
        // ("lyrics-eng": some programs put the language behind)
        val key = canon[plain] ?: LYRICS.takeIf { plain.length == 9 && plain.startsWith(LYRICS) } ?: return
        if (key == LYRICS) { if (text !in lyrics) lyrics += text; return }
        val list = fields.getOrPut(key) { mutableListOf() }
        if (text !in list && list.size < 16) list += text.take(500)
    }

    fun first(name: String) = fields[name]?.firstOrNull()
    fun all(name: String) = fields[name].orEmpty()
    /** "3" of "3/12", or the 12. */
    fun number(name: String, part: Int = 0) = first(name)?.split('/')?.getOrNull(part)?.trim()?.takeWhile(Char::isDigit)?.toIntOrNull()?.takeIf { it > 0 }

    companion object {
        const val LYRICS = "LYRICS"
        /** Every name a tag goes by → one. Letters and digits only, upper case. */
        private val canon = buildMap<String, String> {
            fun known(key: String, vararg names: String) { for (n in names) put(n, key) }
            known("TITLE", "TITLE", "TIT2", "TT2", "©NAM", "INAM")
            known("ARTIST", "ARTIST", "TPE1", "TP1", "©ART", "IART")
            known("ARTISTS", "ARTISTS")
            known("ALBUMARTIST", "ALBUMARTIST", "TPE2", "TP2", "AART")
            known("ALBUM", "ALBUM", "TALB", "TAL", "©ALB", "IPRD")
            known("TRACK", "TRACKNUMBER", "TRACK", "TRCK", "TRK", "TRKN", "ITRK", "IPRT")
            known("TRACKS", "TRACKTOTAL", "TOTALTRACKS")
            known("DISC", "DISCNUMBER", "DISC", "TPOS", "TPA", "DISK")
            known("DATE", "DATE", "YEAR", "TDRC", "TYER", "TYE", "©DAY", "ICRD")
            known("GENRE", "GENRE", "TCON", "TCO", "©GEN", "IGNR")
            known("COMPOSER", "COMPOSER", "TCOM", "TCM", "©WRT")
            known("LYRICIST", "LYRICIST", "WRITER", "TEXT", "TXT")
            known("ARRANGER", "ARRANGER")
            known("LABEL", "LABEL", "ORGANIZATION", "PUBLISHER", "TPUB", "TPB")
            known("COPYRIGHT", "COPYRIGHT", "TCOP", "TCR", "CPRT", "ICOP")
            known("ISRC", "ISRC", "TSRC", "TRC")
            known("BPM", "BPM", "TBPM", "TBP", "TMPO", "TEMPO")
            known("LANGUAGE", "LANGUAGE", "TLAN", "TLA")
            known("COMMENT", "COMMENT", "COMMENTS", "DESCRIPTION", "©CMT", "ICMT")
            known("TRACKGAIN", "REPLAYGAINTRACKGAIN"); known("TRACKPEAK", "REPLAYGAINTRACKPEAK")
            known("ALBUMGAIN", "REPLAYGAINALBUMGAIN"); known("ALBUMPEAK", "REPLAYGAINALBUMPEAK")
            known("R128TRACK", "R128TRACKGAIN"); known("R128ALBUM", "R128ALBUMGAIN")
            known(LYRICS, "LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS", "UNSYNCHRONISEDLYRICS", "SYNCHRONISEDLYRICS", "LYRIC", "©LYR", "USLT", "SYLT")
        }
    }
}

/** The lyric texts and pictures of a tag may be large, everything else is not. */
private const val MAX_TEXT = 1 shl 20
private const val MAX_BLOCK = 4 shl 20

private class Bytes(private val channel: SeekableByteChannel) {
    val size = channel.size()
    /** [n] bytes at [at], or null where the file has fewer. */
    fun read(at: Long, n: Int): ByteArray? {
        if (at < 0 || n < 0 || at + n > size) return null
        val buffer = ByteBuffer.allocate(n)
        channel.position(at)
        while (buffer.hasRemaining()) if (channel.read(buffer) <= 0) return null
        return buffer.array()
    }
}

private fun ByteArray.at(i: Int) = this[i].toInt() and 255
private fun ByteArray.be(i: Int, n: Int = 4): Long { var v = 0L; for (k in 0 until n) v = v shl 8 or at(i + k).toLong(); return v }
private fun ByteArray.le(i: Int, n: Int = 4): Long { var v = 0L; for (k in n - 1 downTo 0) v = v shl 8 or at(i + k).toLong(); return v }
private fun ByteArray.syncSafe(i: Int): Long { var v = 0L; for (k in 0 until 4) v = v shl 7 or (at(i + k) and 127).toLong(); return v }
private fun ByteArray.tag(i: Int, n: Int = 4) = if (i + n <= size) String(this, i, n, Charsets.ISO_8859_1) else ""

internal fun readTags(channel: SeekableByteChannel): AudioTags {
    val file = Bytes(channel); val out = AudioTags()
    runCatching {
        val start = id3(file, 0, out)
        val head = file.read(start, 16) ?: return@runCatching
        when {
            head.tag(0) == "fLaC" -> flac(file, start + 4, out)
            head.tag(0) == "OggS" -> ogg(file, start, out)
            head.tag(0) == "RIFF" && head.tag(8) == "WAVE" -> chunks(file, start + 12, false, out)
            head.tag(0) == "FORM" && head.tag(8) in setOf("AIFF", "AIFC") -> chunks(file, start + 12, true, out)
            head.tag(4) == "ftyp" -> mp4(file, out)
            head.tag(0) == "MAC " -> out.codec = "APE"
            head.tag(0) == "wvpk" -> out.codec = "WavPack"
            else -> mpeg(file, start, out)
        }
    }
    runCatching { ape(file, out) }
    return out
}

/** Old tags give no encoding. Pairs of high bytes in the range of the Chinese characters are read as Chinese. */
internal fun legacyText(bytes: ByteArray): String {
    if (bytes.all { it >= 0 }) return String(bytes, Charsets.ISO_8859_1)
    try { return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() } catch (_: CharacterCodingException) { }
    var i = 0; var pairs = 0
    while (i < bytes.size) {
        if (bytes[i] >= 0) { i++; continue }
        if (i + 1 >= bytes.size || bytes.at(i) !in 0xA1..0xF7 || bytes.at(i + 1) < 0xA1) return String(bytes, Charsets.ISO_8859_1)
        i += 2; pairs++
    }
    return String(bytes, if (pairs > 0) Charset.forName("GB18030") else Charsets.ISO_8859_1)
}

// ---------- ID3v2 ----------

private fun textOf(encoding: Int, bytes: ByteArray): String = when (encoding) {
    1 -> if (bytes.size >= 2 && bytes.at(0) == 0xFF && bytes.at(1) == 0xFE) String(bytes, Charsets.UTF_16LE) else String(bytes, Charsets.UTF_16)
    2 -> String(bytes, Charsets.UTF_16BE)
    3 -> String(bytes, Charsets.UTF_8)
    else -> legacyText(bytes)
}
private fun clean(text: String) = text.trim('\uFEFF', '\u0000')

private fun synced(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(bytes.size)
    var i = 0
    while (i < bytes.size) { out.write(bytes[i].toInt()); if (bytes.at(i) == 0xFF && i + 1 < bytes.size && bytes[i + 1].toInt() == 0) i++; i++ }
    return out.toByteArray()
}

/** Reads the tag at [at] and gives the place behind it ([at] itself when there is none). */
private fun id3(file: Bytes, at: Long, out: AudioTags): Long {
    val head = file.read(at, 10) ?: return at
    if (head.tag(0, 3) != "ID3" || head.at(3) !in 2..4) return at
    val version = head.at(3); val flags = head.at(5)
    val end = at + 10 + head.syncSafe(6)
    // before 2.4 the whole tag is stuffed, and has to be read whole to find the frames
    val whole = if (version < 4 && flags and 0x80 != 0) file.read(at + 10, minOf(end - at - 10, file.size - at - 10, MAX_BLOCK.toLong() * 2).toInt())?.let(::synced) else null
    fun part(from: Long, n: Int) = if (whole == null) file.read(from, n) else (from - at - 10).toInt().let { if (it + n <= whole.size) whole.copyOfRange(it, it + n) else null }
    val limit = minOf(if (whole == null) end else at + 10 + whole.size, file.size)
    var p = at + 10
    if (version > 2 && flags and 0x40 != 0) part(p, 4)?.let { p += if (version == 4) it.syncSafe(0) else it.be(0) + 4 }
    val wide = if (version == 2) 6 else 10
    while (p + wide <= limit) {
        val frame = part(p, wide) ?: break
        val id = frame.tag(0, if (version == 2) 3 else 4)
        if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
        val size = when (version) { 2 -> frame.be(3, 3); 4 -> frame.syncSafe(4); else -> frame.be(4) }
        p += wide
        if (size <= 0 || p + size > limit) break
        val kind = if (version == 2) mapOf("ULT" to "USLT", "SLT" to "SYLT", "COM" to "COMM", "TXX" to "TXXX")[id] ?: id else id
        val wanted = kind[0] == 'T' || kind == "USLT" || kind == "SYLT" || kind == "COMM"
        val marks = if (version == 2) 0 else frame.at(9)
        val packed = if (version == 4) marks and 0x0C else if (version == 3) marks and 0xC0 else 0
        if (wanted && packed == 0 && size in 2..MAX_TEXT) part(p, size.toInt())?.let { raw ->
            var body = if (version == 4 && marks and 1 != 0 && raw.size > 4) raw.copyOfRange(4, raw.size) else raw
            if (version == 4 && (marks and 2 != 0 || flags and 0x80 != 0)) body = synced(body)
            runCatching { frame(kind, body, out) }
        }
        p += size
    }
    return end
}

private fun frame(kind: String, body: ByteArray, out: AudioTags) {
    val encoding = body.at(0)
    when (kind) {
        "TXXX" -> textOf(encoding, body.copyOfRange(1, body.size)).split('\u0000').map(::clean).let { cells ->
            cells.drop(1).forEach { out.add(cells[0], it) }
        }
        "COMM", "USLT" -> if (body.size > 4) {
            val text = textOf(encoding, body.copyOfRange(4, body.size))
            val about = clean(text.substringBefore('\u0000', ""))
            val value = clean(if ('\u0000' in text) text.substringAfter('\u0000') else text).replace("\r\n", "\n").replace('\r', '\n')
            if (kind == "USLT") out.add(AudioTags.LYRICS, value)
            else if (!about.startsWith("iTun") && about.none { it.code < 32 }) out.add("COMMENT", value)
        }
        "SYLT" -> if (body.size > 6 && body.at(4) == 2 && body.at(5) in 0..2) out.add(AudioTags.LYRICS, timed(encoding, body.copyOfRange(6, body.size)))
        // more than one value: a zero between them
        else -> textOf(encoding, body.copyOfRange(1, body.size)).split('\u0000').forEach { out.add(kind, clean(it)) }
    }
}

/** SYLT: texts with a time behind each; a line break in front of a text starts a line. Written out as LRC with word times. */
private fun timed(encoding: Int, body: ByteArray): String {
    val wide = if (encoding == 1 || encoding == 2) 2 else 1
    val cells = ArrayList<Pair<String, Long>>()
    var at = 0; var order = encoding
    fun next(): String? {
        var end = at
        while (end + wide <= body.size && !(body[end].toInt() == 0 && (wide == 1 || body[end + 1].toInt() == 0))) end += wide
        if (end + wide > body.size) return null
        val raw = body.copyOfRange(at, end)
        // (only the first text need have the mark of the byte order)
        if (encoding == 1 && raw.size >= 2 && raw.at(0) == 0xFE && raw.at(1) == 0xFF) order = 2 else if (encoding == 1 && raw.size >= 2 && raw.at(0) == 0xFF && raw.at(1) == 0xFE) order = 9
        at = end + wide
        return if (order == 9) String(raw, Charsets.UTF_16LE).trimStart('\uFEFF') else textOf(order, raw).trimStart('\uFEFF')
    }
    next() ?: return ""         // what it is about
    while (at < body.size) {
        val text = next() ?: break
        if (at + 4 > body.size) break
        cells += text to body.be(at); at += 4
    }
    fun time(ms: Long) = "%02d:%02d.%03d".format(java.util.Locale.ROOT, ms / 60_000, ms / 1000 % 60, ms % 1000)
    val broken = cells.any { '\n' in it.first || '\r' in it.first }
    return buildString {
        for ((i, cell) in cells.withIndex()) {
            val (text, ms) = cell
            val fresh = i == 0 || !broken || text.startsWith('\n') || text.startsWith('\r') || cells[i - 1].first.endsWith('\n')
            if (fresh) { if (isNotEmpty()) append('\n'); append('[').append(time(ms)).append(']') } else append('<').append(time(ms)).append('>')
            append(text.replace("\n", "").replace("\r", ""))
        }
    }
}

// ---------- Vorbis comments: FLAC, Ogg ----------

private fun flac(file: Bytes, from: Long, out: AudioTags) {
    out.codec = "FLAC"
    var at = from
    while (true) {
        val head = file.read(at, 4) ?: return
        val size = head.be(1, 3).toInt()
        when (head.at(0) and 127) {
            0 -> file.read(at + 4, 18)?.let { info ->
                val packed = info.be(10, 8)
                out.sampleRate = (packed ushr 44).toInt(); out.channels = (packed ushr 41 and 7).toInt() + 1; out.bits = (packed ushr 36 and 31).toInt() + 1
            }
            4 -> file.read(at + 4, minOf(size, MAX_BLOCK))?.let { comments(it, 0, out) }
        }
        if (head.at(0) and 128 != 0) return
        at += 4 + size
    }
}

private fun comments(block: ByteArray, from: Int, out: AudioTags) {
    var at = from + 4 + block.le(from).toInt()
    if (at + 4 > block.size) return
    val count = block.le(at); at += 4
    for (i in 0 until count) {
        if (at + 4 > block.size) return
        val size = block.le(at); at += 4
        if (size < 0 || at + size > block.size) return
        // the name first: a picture is not worth decoding
        val cut = (at until at + minOf(size, 64L).toInt()).firstOrNull { block[it] == '='.code.toByte() }
        if (cut != null && size <= MAX_TEXT) {
            val name = String(block, at, cut - at, Charsets.US_ASCII)
            if (!name.contains("PICTURE", true) && !name.contains("COVERART", true)) out.add(name, String(block, cut + 1, at + size.toInt() - cut - 1, Charsets.UTF_8))
        }
        at += size.toInt()
    }
}

private fun ogg(file: Bytes, from: Long, out: AudioTags) {
    // the second packet holds the comments; it may go over many pages, and other streams' pages may stand between
    val packets = ArrayList<ByteArrayOutputStream>().apply { add(ByteArrayOutputStream()) }
    var at = from; var serial: Long? = null
    pages@ while (packets.size <= 2 && packets.last().size() < MAX_BLOCK) {
        val head = file.read(at, 27) ?: break
        if (head.tag(0) != "OggS") break
        val laces = file.read(at + 27, head.at(26)) ?: break
        val length = laces.sumOf { it.toInt() and 255 }
        val body = at + 27 + laces.size
        if (serial == null) serial = head.le(14)
        if (head.le(14) == serial) {
            val data = file.read(body, length) ?: break
            var p = 0
            for (lace in laces) {
                val n = lace.toInt() and 255
                packets.last().write(data, p, n); p += n
                if (n < 255) { if (packets.size == 2) { packets.add(ByteArrayOutputStream()); break@pages }; packets.add(ByteArrayOutputStream()) }
            }
        }
        at = body + length
    }
    val first = packets[0].toByteArray(); val second = packets.getOrNull(1)?.toByteArray() ?: return
    when {
        first.tag(0, 8) == "OpusHead" -> { out.codec = "Opus"; out.channels = first.at(9); out.sampleRate = 48_000; if (second.tag(0, 8) == "OpusTags") comments(second, 8, out) }
        first.tag(1, 6) == "vorbis" -> { out.codec = "Vorbis"; out.channels = first.at(11); out.sampleRate = first.le(12).toInt(); if (second.tag(1, 6) == "vorbis") comments(second, 7, out) }
        first.tag(1, 4) == "FLAC" -> { out.codec = "FLAC"; if (second.size > 8) comments(second, 4, out) }
    }
}

// ---------- WAV and AIFF ----------

private fun chunks(file: Bytes, from: Long, big: Boolean, out: AudioTags) {
    out.codec = if (big) "AIFF" else "WAV"
    var at = from
    while (true) {
        val head = file.read(at, 8) ?: return
        val size = if (big) head.be(4) else head.le(4)
        when (head.tag(0)) {
            "fmt " -> file.read(at + 8, 16)?.let { out.channels = it.le(2, 2).toInt(); out.sampleRate = it.le(4).toInt(); out.bits = it.le(14, 2).toInt() }
            "COMM" -> if (big) file.read(at + 8, 18)?.let {
                out.channels = it.be(0, 2).toInt(); out.bits = it.be(6, 2).toInt()
                // an 80-bit float: exponent, then the number itself
                out.sampleRate = (it.be(10, 8) ushr (16383 + 63 - (it.be(8, 2).toInt() and 0x7FFF)).coerceIn(0, 63)).toInt()
            }
            "id3 ", "ID3 " -> id3(file, at + 8, out)
            "LIST" -> if (!big && size in 4..MAX_TEXT) file.read(at + 8, size.toInt())?.takeIf { it.tag(0) == "INFO" }?.let { info ->
                var p = 4
                while (p + 8 <= info.size) {
                    val n = info.le(p + 4).toInt()
                    if (n < 0 || p + 8 + n > info.size) break
                    out.add(info.tag(p), legacyText(info.copyOfRange(p + 8, p + 8 + n).dropLastWhile { it.toInt() == 0 }.toByteArray()))
                    p += 8 + n + n % 2
                }
            }
        }
        at += 8 + size + size % 2
    }
}

// ---------- MP4 ----------

private fun mp4(file: Bytes, out: AudioTags) {
    fun boxes(from: Long, to: Long, each: (String, Long, Long) -> Unit) {
        var at = from
        while (at + 8 <= to) {
            val head = file.read(at, 8) ?: return
            var size = head.be(0); var skip = 8
            if (size == 1L) { size = file.read(at + 8, 8)?.be(0, 8) ?: return; skip = 16 } else if (size == 0L) size = to - at
            if (size < skip || at + size > to) return
            each(head.tag(4), at + skip, at + size)
            at += size
        }
    }
    fun item(name: String, from: Long, to: Long) {
        var own = name
        boxes(from, to) { type, a, z ->
            if (z - a in 5..MAX_TEXT.toLong() && name != "covr") {
                val body = file.read(a, (z - a).toInt()) ?: return@boxes
                when (type) {
                    "name" -> own = String(body, 4, body.size - 4, Charsets.UTF_8)
                    "data" -> if (body.size > 8) when {
                        name == "trkn" || name == "disk" -> if (body.size >= 14) out.add(name, "${body.be(10, 2)}/${body.be(12, 2)}")
                        name == "tmpo" -> out.add(name, body.be(8, minOf(body.size - 8, 4)).toString())
                        body.be(0) == 1L -> out.add(own, String(body, 8, body.size - 8, Charsets.UTF_8))
                    }
                }
            }
        }
    }
    fun meta(from: Long, to: Long) = boxes(from + 4, to) { type, a, z -> if (type == "ilst") boxes(a, z) { name, b, y -> item(name, b, y) } }
    fun track(from: Long, to: Long) = boxes(from, to) { type, a, z ->
        if (type == "stsd") file.read(a + 8, minOf(z - a - 8, 72L).toInt())?.takeIf { it.size >= 36 }?.let { entry ->
            val kind = entry.tag(4)
            val name = mapOf("mp4a" to "AAC", "alac" to "ALAC", "fLaC" to "FLAC", "Opus" to "Opus", "ac-3" to "AC-3", "ec-3" to "E-AC-3")[kind] ?: return@let
            out.codec = name; out.channels = entry.be(24, 2).toInt(); out.sampleRate = entry.be(32, 2).toInt()
            if (name == "FLAC" || name == "ALAC") out.bits = entry.be(26, 2).toInt()
            if (kind == "alac" && entry.size >= 72 && entry.tag(40) == "alac") { out.bits = entry.at(53); out.channels = entry.at(57); out.sampleRate = entry.be(68).toInt() }
        }
    }
    fun down(from: Long, to: Long, path: List<String>) {
        if (path.isEmpty()) track(from, to) else boxes(from, to) { type, a, z -> if (type == path[0]) down(a, z, path.drop(1)) }
    }
    boxes(0, file.size) { type, a, z ->
        if (type == "moov") {
            boxes(a, z) { inner, b, y -> if (inner == "udta") boxes(b, y) { t, c, x -> if (t == "meta") meta(c, x) } else if (inner == "meta") meta(b, y) }
            down(a, z, listOf("trak", "mdia", "minf", "stbl"))
        }
    }
}

// ---------- MPEG audio, APEv2 ----------

private fun mpeg(file: Bytes, from: Long, out: AudioTags) {
    val data = file.read(from, minOf(file.size - from, 4096L).toInt()) ?: return
    for (i in 0 until data.size - 3) {
        val b = data.at(i + 1); val c = data.at(i + 2)
        if (data.at(i) != 0xFF || b and 0xE0 != 0xE0 || b shr 3 and 3 == 1 || b shr 1 and 3 != 1 || c shr 4 == 15 || c shr 4 == 0 || c shr 2 and 3 == 3) continue
        out.codec = "MP3"
        out.sampleRate = intArrayOf(44_100, 48_000, 32_000)[c shr 2 and 3] shr when (b shr 3 and 3) { 3 -> 0; 2 -> 1; else -> 2 }
        out.channels = if (data.at(i + 3) shr 6 == 3) 1 else 2
        return
    }
}

private fun ape(file: Bytes, out: AudioTags) {
    for (behind in longArrayOf(0, 128)) {       // an ID3v1 tag may stand behind it
        val foot = file.read(file.size - behind - 32, 32) ?: continue
        if (foot.tag(0, 8) != "APETAGEX") continue
        val size = foot.le(12)
        if (size !in 32..MAX_BLOCK.toLong()) return
        val body = file.read(file.size - behind - size, (size - 32).toInt()) ?: return
        var at = 0
        while (at + 8 < body.size) {
            val n = body.le(at); val flags = body.le(at + 4)
            var end = at + 8
            while (end < body.size && body[end].toInt() != 0) end++
            val name = String(body, at + 8, end - at - 8, Charsets.ISO_8859_1)
            at = end + 1
            if (n < 0 || at + n > body.size) return
            if (flags shr 1 and 3 == 0L && n <= MAX_TEXT) {
                val text = String(body, at, n.toInt(), Charsets.UTF_8)
                if (name.contains("lyric", true)) out.add(name, text) else text.split('\u0000').forEach { out.add(name, it) }
            }
            at += n.toInt()
        }
        return
    }
}
