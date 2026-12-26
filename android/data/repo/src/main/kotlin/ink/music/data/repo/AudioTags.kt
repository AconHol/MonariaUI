package ink.music.data.repo

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.InflaterInputStream

/**
 * What an audio file says about itself: ID3 (MP3, AAC, WAV, AIFF, DSD, in front of FLAC), Vorbis comments (FLAC, Ogg, Opus),
 * MP4 atoms, APEv2, and the kinds in AudioFormats.kt, with the technical figures in the headers. Only the parts needed are
 * read, and the pictures only when [pictures] are asked for.
 * [fields] has the names of [canon]; [lyrics] every lyric text found.
 */
internal class AudioTags(val pictures: Pictures? = null) {
    val fields = LinkedHashMap<String, MutableList<String>>()
    val lyrics = ArrayList<String>()
    var codec: String? = null
    var sampleRate = 0
    var bits = 0
    var channels = 0
    /** How long it is, for the kinds the system gives no length of. */
    var durationMs = 0L
    fun lasts(samples: Long) { if (samples > 0 && sampleRate > 0) durationMs = samples * 1000 / sampleRate }
    /** The title, artist or album is in an encoding the file does not name. */
    var guessed = false

    /** [bytes] of an old tag, which does not say how they are encoded. */
    fun legacy(name: String, bytes: ByteArray) {
        if (canon[name] in naming && bytes.unnamed()) guessed = true
        add(name, legacyText(bytes))
    }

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
        private val naming = setOf("TITLE", "ARTIST", "ALBUM")
        /** Every name a tag goes by → one. Letters and digits only, upper case. */
        private val canon = buildMap<String, String> {
            fun known(key: String, vararg names: String) { for (n in names) put(n, key) }
            known("TITLE", "TITLE", "TIT2", "TT2", "©NAM", "INAM", "NAME")
            known("ARTIST", "ARTIST", "TPE1", "TP1", "©ART", "IART", "AUTHOR", "AUTH")
            known("ARTISTS", "ARTISTS")
            known("ALBUMARTIST", "ALBUMARTIST", "TPE2", "TP2", "AART")
            known("ALBUM", "ALBUM", "TALB", "TAL", "©ALB", "IPRD", "ALBUMTITLE")
            known("TRACK", "TRACKNUMBER", "TRACK", "TRCK", "TRK", "TRKN", "ITRK", "IPRT", "PARTNUMBER")
            known("TRACKS", "TRACKTOTAL", "TOTALTRACKS", "TOTALPARTS")
            known("DISC", "DISCNUMBER", "DISC", "TPOS", "TPA", "DISK", "PARTOFSET")
            known("DATE", "DATE", "YEAR", "TDRC", "TYER", "TYE", "©DAY", "ICRD", "DATERELEASED", "DATERECORDED")
            known("GENRE", "GENRE", "TCON", "TCO", "©GEN", "IGNR")
            known("COMPOSER", "COMPOSER", "TCOM", "TCM", "©WRT")
            known("LYRICIST", "LYRICIST", "WRITER", "TEXT", "TXT")
            known("ARRANGER", "ARRANGER")
            known("LABEL", "LABEL", "ORGANIZATION", "PUBLISHER", "TPUB", "TPB")
            known("COPYRIGHT", "COPYRIGHT", "TCOP", "TCR", "CPRT", "ICOP")
            known("ISRC", "ISRC", "TSRC", "TRC")
            known("BPM", "BPM", "TBPM", "TBP", "TMPO", "TEMPO", "BEATSPERMINUTE")
            known("LANGUAGE", "LANGUAGE", "TLAN", "TLA")
            known("COMMENT", "COMMENT", "COMMENTS", "DESCRIPTION", "©CMT", "ICMT", "ANNO")
            known("TRACKGAIN", "REPLAYGAINTRACKGAIN"); known("TRACKPEAK", "REPLAYGAINTRACKPEAK")
            known("ALBUMGAIN", "REPLAYGAINALBUMGAIN"); known("ALBUMPEAK", "REPLAYGAINALBUMPEAK")
            known("R128TRACK", "R128TRACKGAIN"); known("R128ALBUM", "R128ALBUMGAIN")
            known(LYRICS, "LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS", "UNSYNCHRONISEDLYRICS", "SYNCHRONISEDLYRICS", "LYRIC", "©LYR", "USLT", "SYLT")
        }
    }
}

/** The pictures of a file: what each one shows (by the numbers of ID3), and how to get it while the file is open. */
internal class Pictures {
    private val found = ArrayList<Pair<Int, () -> ByteArray?>>()
    fun add(shows: Int, load: () -> ByteArray?) { if (found.size < 64) found += shows to load }

    /** The front first, then one that does not say what it is, then the others, and the small icons last. */
    fun inOrder(): Sequence<ByteArray> = found.sortedBy { (shows) -> when (shows) { FRONT -> 0; 0 -> 1; 1, 2 -> 3; else -> 2 } }.asSequence()
        .mapNotNull { (_, load) -> runCatching { load()?.fromImage() }.getOrNull() }

    /** Some programs count the text in front of a picture wrongly: it starts where an image does. */
    private fun ByteArray.fromImage(): ByteArray? {
        val start = (0..minOf(size - 12, 64)).firstOrNull { i ->
            be(i, 3) == 0xFFD8FFL || be(i) == 0x89504E47L || tag(i) == "GIF8" || tag(i) == "RIFF" && tag(i + 8) == "WEBP" || tag(i + 4) == "ftyp" || i == 0 && tag(0, 2) == "BM"
        } ?: return null
        return if (start == 0) this else copyOfRange(start, size)
    }

    companion object { const val FRONT = 3 }
}

/** A text in a tag is not large; a block of one may be, with a picture in it. */
internal const val MAX_TEXT = 1 shl 20
internal const val MAX_BLOCK = 32 shl 20

internal class Bytes(private val channel: SeekableByteChannel) {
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

internal fun ByteArray.at(i: Int) = this[i].toInt() and 255
internal fun ByteArray.be(i: Int, n: Int = 4): Long { var v = 0L; for (k in 0 until n) v = v shl 8 or at(i + k).toLong(); return v }
internal fun ByteArray.le(i: Int, n: Int = 4): Long { var v = 0L; for (k in n - 1 downTo 0) v = v shl 8 or at(i + k).toLong(); return v }
internal fun ByteArray.syncSafe(i: Int): Long { var v = 0L; for (k in 0 until 4) v = v shl 7 or (at(i + k) and 127).toLong(); return v }
internal fun ByteArray.tag(i: Int, n: Int = 4) = if (i + n <= size) String(this, i, n, Charsets.ISO_8859_1) else ""

internal fun readTags(channel: SeekableByteChannel, pictures: Pictures? = null): AudioTags {
    val file = Bytes(channel); val out = AudioTags(pictures)
    runCatching {
        var start = 0L
        // (a careless program puts its tag in front of the one that is there)
        for (i in 0 until 4) { val next = id3(file, start, out); if (next == start) break; start = next }
        val head = file.read(start, 16) ?: return@runCatching
        when {
            head.tag(0) == "fLaC" -> flac(file, start + 4, out)
            head.tag(0) == "OggS" -> ogg(file, start, out)
            head.tag(0) in setOf("RIFF", "RF64", "BW64") && head.tag(8) == "WAVE" -> chunks(file, start + 12, false, out)
            head.tag(0) == "FORM" && head.tag(8) in setOf("AIFF", "AIFC") -> chunks(file, start + 12, true, out)
            head.tag(4) in setOf("ftyp", "moov", "mdat", "free", "skip", "wide") -> mp4(file, out)
            else -> if (!otherFormat(file, start, head, out)) mpeg(file, start, out)
        }
    }
    runCatching { ape(file, out) }
    runCatching { id3v1(file, out) }
    return out
}

/** Neither plain ASCII nor UTF-8: how it is encoded can only be guessed. */
private fun ByteArray.unnamed() = any { it < 0 } && utf8(this) == null
private fun utf8(bytes: ByteArray) = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() } catch (_: CharacterCodingException) { null }

/** Old tags give no encoding. Pairs of high bytes in the range of the Chinese characters are read as Chinese. */
internal fun legacyText(bytes: ByteArray): String {
    if (bytes.all { it >= 0 }) return String(bytes, Charsets.ISO_8859_1)
    utf8(bytes)?.let { return it }
    var i = 0; var pairs = 0
    while (i < bytes.size) {
        if (bytes[i] >= 0) { i++; continue }
        if (i + 1 >= bytes.size || bytes.at(i) !in 0xA1..0xF7 || bytes.at(i + 1) < 0xA1) return String(bytes, Charsets.ISO_8859_1)
        i += 2; pairs++
    }
    return String(bytes, if (pairs > 0) Charset.forName("GB18030") else Charsets.ISO_8859_1)
}

// ---------- ID3v2 ----------

internal fun textOf(encoding: Int, bytes: ByteArray): String = when (encoding) {
    1 -> String(bytes, when {
        bytes.size >= 2 && bytes.at(0) == 0xFF && bytes.at(1) == 0xFE -> Charsets.UTF_16LE
        bytes.size >= 2 && bytes.at(0) == 0xFE && bytes.at(1) == 0xFF -> Charsets.UTF_16
        // the mark is missing: the zeros of the Latin letters tell
        else -> if (bytes.indices.count { it % 2 == 1 && bytes[it].toInt() == 0 } > bytes.indices.count { it % 2 == 0 && bytes[it].toInt() == 0 }) Charsets.UTF_16LE else Charsets.UTF_16BE
    })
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
internal fun id3(file: Bytes, at: Long, out: AudioTags): Long {
    val head = file.read(at, 10) ?: return at
    if (head.tag(0, 3) != "ID3" || head.at(3) !in 2..4) return at
    val version = head.at(3); val flags = head.at(5)
    val end = at + 10 + head.syncSafe(6)
    // before 2.4 the whole tag is stuffed, and has to be read whole to find the frames
    val whole = if (version < 4 && flags and 0x80 != 0) file.read(at + 10, minOf(end - at - 10, file.size - at - 10, MAX_BLOCK.toLong()).toInt())?.let(::synced) else null
    fun part(from: Long, n: Int) = if (whole == null) file.read(from, n) else (from - at - 10).toInt().let { if (it + n <= whole.size) whole.copyOfRange(it, it + n) else null }
    val limit = minOf(if (whole == null) end else at + 10 + whole.size, file.size)
    /** A frame, the padding or the end is at [to]. */
    fun follows(to: Long) = to <= limit && part(to, 4).let { it == null || it.be(0) == 0L || it.tag(0).all { c -> c in 'A'..'Z' || c in '0'..'9' } }
    var p = at + 10
    if (version > 2 && flags and 0x40 != 0) part(p, 4)?.let { p += if (version == 4) it.syncSafe(0) else it.be(0) + 4 }
    val wide = if (version == 2) 6 else 10
    while (p + wide <= limit) {
        val frame = part(p, wide) ?: break
        val id = frame.tag(0, if (version == 2) 3 else 4)
        if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
        p += wide
        var size = when (version) { 2 -> frame.be(3, 3); 4 -> frame.syncSafe(4); else -> frame.be(4) }
        // (an old iTunes wrote the sizes of 2.4 as those of 2.3)
        if (version == 4 && frame.be(4) > 127 && ((4..7).any { frame.at(it) > 127 } || !follows(p + size)) && follows(p + frame.be(4))) size = frame.be(4)
        if (size == 0L) continue
        if (p + size > limit) break
        val kind = if (version == 2) mapOf("ULT" to "USLT", "SLT" to "SYLT", "COM" to "COMM", "TXX" to "TXXX", "PIC" to "APIC")[id] ?: id else id
        val from = p; val marks = if (version == 2) 0 else frame.at(9)
        fun body(): ByteArray? {
            val raw = part(from, size.toInt()) ?: return null
            // its group, how long it is unpacked; an encrypted one is no use
            val skip = when (version) {
                4 -> if (marks and 4 != 0) return null else (if (marks and 0x40 != 0) 1 else 0) + (if (marks and 1 != 0) 4 else 0)
                3 -> if (marks and 0x40 != 0) return null else (if (marks and 0x80 != 0) 4 else 0) + (if (marks and 0x20 != 0) 1 else 0)
                else -> 0
            }
            var body = if (skip == 0) raw else raw.copyOfRange(minOf(skip, raw.size), raw.size)
            if (version == 4 && (marks and 2 != 0 || flags and 0x80 != 0)) body = synced(body)
            if (version == 4 && marks and 8 != 0 || version == 3 && marks and 0x80 != 0)
                body = InflaterInputStream(body.inputStream()).use { zip -> ByteArrayOutputStream().also { out ->
                    val buffer = ByteArray(8192)
                    while (out.size() < MAX_BLOCK) { val n = zip.read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
                }.toByteArray() }
            return body
        }
        if (kind[0] == 'T' || kind == "USLT" || kind == "SYLT" || kind == "COMM") {
            if (size in 2..MAX_TEXT) runCatching { body()?.let { frame(kind, it, out) } }
        } else if (kind == "APIC" && out.pictures != null && size in 16..MAX_BLOCK) {
            val plain = marks == 0 && flags and 0x80 == 0
            val shows = (if (plain) part(from, minOf(size, 512L).toInt()) else body())?.let { apic(it, version == 2) }
            if (shows?.first != LINK) out.pictures.add(shows?.first ?: 0) { body()?.let { b -> b.copyOfRange(apic(b, version == 2)?.second ?: 0, b.size) } }
        }
        p += size
    }
    // (a second head may stand at the end)
    return end + if (version == 4 && flags and 0x10 != 0) 10 else 0
}

private const val LINK = -1
/** What a picture frame shows, and where in it the picture starts: behind its type and a text about it. */
private fun apic(body: ByteArray, old: Boolean): Pair<Int, Int>? {
    fun end(from: Int, wide: Boolean): Int? {
        var i = from
        while (i < body.size) { if (body[i].toInt() == 0 && (!wide || i + 1 < body.size && body[i + 1].toInt() == 0)) return i + if (wide) 2 else 1; i += if (wide) 2 else 1 }
        return null
    }
    val kind = if (old) 4 else end(1, false) ?: return null
    if (body.tag(1, 3) == "-->") return LINK to 0       // only the address of one
    if (kind >= body.size) return null
    return body.at(kind) to (end(kind + 1, body.at(0) in 1..2) ?: return null)
}

/** The oldest tag, of 128 bytes at the end: for what nothing else says. */
private fun id3v1(file: Bytes, out: AudioTags) {
    val tag = file.read(file.size - 128, 128)?.takeIf { it.tag(0, 3) == "TAG" } ?: return
    fun text(name: String, from: Int, n: Int) {
        if (out.first(name) != null) return
        var bytes = tag.copyOfRange(from, from + n).takeWhile { it.toInt() != 0 }.toByteArray().dropLastWhile { it.toInt() == 32 }.toByteArray()
        // a text that fills its place may have lost half a character
        if (bytes.size == n && bytes.last() < 0) (0..2).map { bytes.copyOf(n - it) }.firstOrNull { utf8(it) != null || legacyText(it).any { c -> c.code > 255 } }?.let { bytes = it }
        out.legacy(name, bytes)
    }
    text("TITLE", 3, 30); text("ARTIST", 33, 30); text("ALBUM", 63, 30); text("DATE", 93, 4); text("COMMENT", 97, 28)
    if (tag.at(125) == 0 && tag.at(126) != 0 && out.first("TRACK") == null) out.add("TRACK", "${tag.at(126)}")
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
        else -> body.copyOfRange(1, body.size).let { bytes ->
            if (encoding == 0 && '\u0000' !in String(bytes, Charsets.ISO_8859_1).trimEnd('\u0000')) out.legacy(kind, bytes)
            else textOf(encoding, bytes).split('\u0000').forEach { out.add(kind, clean(it)) }
        }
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

private fun streamInfo(info: ByteArray, out: AudioTags) {
    val packed = info.be(10, 8)
    out.sampleRate = (packed ushr 44).toInt(); out.channels = (packed ushr 41 and 7).toInt() + 1; out.bits = (packed ushr 36 and 31).toInt() + 1
    out.lasts(packed and (1L shl 36) - 1)
}

private fun flac(file: Bytes, from: Long, out: AudioTags) {
    out.codec = "FLAC"
    var at = from
    while (true) {
        val head = file.read(at, 4) ?: return
        val size = head.be(1, 3).toInt()
        when (head.at(0) and 127) {
            0 -> file.read(at + 4, 18)?.let { streamInfo(it, out) }
            4 -> file.read(at + 4, size)?.let { comments(it, 0, out) }
            6 -> if (out.pictures != null) { val from = at + 4; picture(out.pictures, size.toLong()) { skip, n -> file.read(from + skip, n) } }
        }
        if (head.at(0) and 128 != 0) return
        at += 4 + size
    }
}

/** FLAC's block with a picture, which the comments of other formats carry too. [read] gives a part of its [size] bytes. */
private fun picture(out: Pictures, size: Long, read: (Long, Int) -> ByteArray?) {
    val head = read(0, 8) ?: return
    val type = head.be(4)
    if (type == 3L && read(8, 3)?.tag(0, 3) == "-->") return
    val at = 8 + type + 4 + (read(8 + type, 4) ?: return).be(0) + 16
    // (a picture too large for a block has only its low bits in the block's size)
    val length = minOf((read(at, 4) ?: return).be(0), size - at - 4)
    if (length in 1..MAX_BLOCK) out.add(head.be(0).toInt()) { read(at + 4, length.toInt()) }
}

internal fun comments(block: ByteArray, from: Int, out: AudioTags) {
    var at = from + 4 + block.le(from).toInt()
    if (at + 4 > block.size) return
    val count = block.le(at); at += 4
    for (i in 0 until count) {
        if (at + 4 > block.size) return
        val size = block.le(at); at += 4
        if (size < 0 || at + size > block.size) return
        // the name first: a picture is not worth decoding
        val cut = (at until at + minOf(size, 64L).toInt()).firstOrNull { block[it] == '='.code.toByte() }
        if (cut != null) {
            val name = String(block, at, cut - at, Charsets.US_ASCII); val end = at + size.toInt()
            if (!name.contains("PICTURE", true) && !name.contains("COVERART", true)) { if (size <= MAX_TEXT) out.add(name, String(block, cut + 1, end - cut - 1, Charsets.UTF_8)) }
            else if (out.pictures != null) runCatching {
                val data = Base64.getMimeDecoder().decode(block.copyOfRange(cut + 1, end))
                if (name.equals("METADATA_BLOCK_PICTURE", true)) picture(out.pictures, data.size.toLong()) { skip, n -> if (skip + n <= data.size) data.copyOfRange(skip.toInt(), skip.toInt() + n) else null }
                else if (name.equals("COVERART", true)) out.pictures.add(0) { data }
            }
        }
        at += size.toInt()
    }
}

private fun ogg(file: Bytes, from: Long, out: AudioTags) {
    // the second packet holds the comments; it may go over many pages, and other streams' pages may stand between.
    // FLAC has its blocks in the packets behind it, and says how many
    val packets = ArrayList<ByteArrayOutputStream>().apply { add(ByteArrayOutputStream()) }
    var wanted = 2
    var at = from; var serial: Long? = null
    pages@ while (packets.size <= wanted && packets.last().size() < MAX_BLOCK) {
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
                if (n < 255) {
                    if (packets.size == 1) packets[0].toByteArray().let { if (it.tag(1, 4) == "FLAC" && it.size > 8) wanted = 1 + it.be(7, 2).toInt().coerceIn(1, 32) }
                    packets.add(ByteArrayOutputStream())
                    if (packets.size > wanted) break@pages
                }
            }
        }
        at = body + length
    }
    val first = packets[0].toByteArray(); val second = packets.getOrNull(1)?.toByteArray() ?: return
    val ahead = if (first.tag(0, 8) == "OpusHead" && first.size >= 12) first.le(10, 2) else 0
    when {
        first.tag(0, 8) == "OpusHead" -> { out.codec = "Opus"; out.channels = first.at(9); out.sampleRate = 48_000; if (second.tag(0, 8) == "OpusTags") comments(second, 8, out) }
        first.tag(1, 6) == "vorbis" -> { out.codec = "Vorbis"; out.channels = first.at(11); out.sampleRate = first.le(12).toInt(); if (second.tag(1, 6) == "vorbis") comments(second, 7, out) }
        first.tag(0, 8) == "Speex   " -> { out.codec = "Speex"; if (first.size >= 52) { out.sampleRate = first.le(36).toInt(); out.channels = first.le(48).toInt() }; comments(second, 0, out) }
        first.tag(1, 4) == "FLAC" -> {
            out.codec = "FLAC"
            if (first.size >= 35) streamInfo(first.copyOfRange(17, 35), out)
            for (packet in packets.drop(1)) packet.toByteArray().let { block ->
                if (block.size > 8) when (block.at(0) and 127) {
                    4 -> comments(block, 4, out)
                    6 -> if (out.pictures != null) picture(out.pictures, block.size - 4L) { skip, n -> if (4 + skip + n <= block.size) block.copyOfRange(4 + skip.toInt(), 4 + skip.toInt() + n) else null }
                }
            }
        }
    }
    // the last page says how many samples there are up to its end
    val tail = minOf(file.size - from, 1L shl 16).toInt()
    file.read(file.size - tail, tail)?.let { end ->
        for (i in end.size - 27 downTo 0) if (end.at(i) == 0x4F && end.tag(i) == "OggS" && end.le(i + 14) == serial) { out.lasts(end.le(i + 6, 8) - ahead); break }
    }
}

// ---------- WAV and AIFF ----------

private fun chunks(file: Bytes, from: Long, big: Boolean, out: AudioTags) {
    out.codec = if (big) "AIFF" else "WAV"
    var at = from; var long = 0L; var second = 0L
    while (true) {
        var head = file.read(at, 8) ?: return
        // (some programs leave out the byte that makes a chunk even)
        if (at > from && head.at(0) !in 32..126) file.read(at - 1, 8)?.takeIf { it.at(0) in 33..126 && it.tag(0).all { c -> c.code in 32..126 } }?.let { head = it; at-- }
        var size = if (big) head.be(4) else head.le(4)
        when (head.tag(0)) {
            // the sizes that do not fit into 32 bits
            "ds64" -> file.read(at + 16, 8)?.let { long = it.le(0, 8) }
            "data" -> { if (size == 0xFFFFFFFFL && long > 0) size = long; if (second > 0) out.durationMs = minOf(size, file.size - at - 8) * 1000 / second }
            "fmt " -> file.read(at + 8, 16)?.let { out.channels = it.le(2, 2).toInt(); out.sampleRate = it.le(4).toInt(); second = it.le(8); out.bits = it.le(14, 2).toInt() }
            "COMM" -> if (big) file.read(at + 8, 18)?.let {
                out.channels = it.be(0, 2).toInt(); out.bits = it.be(6, 2).toInt()
                // an 80-bit float: exponent, then the number itself
                out.sampleRate = (it.be(10, 8) ushr (16383 + 63 - (it.be(8, 2).toInt() and 0x7FFF)).coerceIn(0, 63)).toInt()
                out.lasts(it.be(2))
            }
            "id3 ", "ID3 " -> id3(file, at + 8, out)
            "NAME", "AUTH", "ANNO" -> if (big && size in 1..MAX_TEXT) file.read(at + 8, size.toInt())?.let { out.legacy(head.tag(0), it) }
            "LIST" -> if (!big && size in 4..MAX_TEXT) file.read(at + 8, size.toInt())?.takeIf { it.tag(0) == "INFO" }?.let { info ->
                var p = 4
                while (p + 8 <= info.size) {
                    val n = info.le(p + 4).toInt()
                    if (n < 0 || p + 8 + n > info.size) break
                    out.legacy(info.tag(p), info.copyOfRange(p + 8, p + 8 + n).dropLastWhile { it.toInt() == 0 }.toByteArray())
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
            if (name == "covr") { if (type == "data" && z - a in 9..MAX_BLOCK) out.pictures?.add(Pictures.FRONT) { file.read(a + 8, (z - a - 8).toInt()) } }
            else if (z - a in 5..MAX_TEXT.toLong()) {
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
    // (QuickTime's own has no version in front)
    fun meta(from: Long, to: Long) = boxes(if (file.read(from + 4, 4)?.tag(0) == "hdlr") from else from + 4, to) { type, a, z -> if (type == "ilst") boxes(a, z) { name, b, y -> item(name, b, y) } }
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
    if (data.size > 7 && data.at(0) == 0xFF && data.at(1) and 0xF6 == 0xF0) {
        out.codec = "AAC"
        out.sampleRate = intArrayOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350).getOrElse(data.at(2) shr 2 and 15) { 0 }
        out.channels = (data.at(2) and 1 shl 2) or (data.at(3) shr 6)
        return
    }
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
        val end = file.size - behind - 32
        var at = file.size - behind - size
        if (size < 32 || at < 0) return
        while (at + 8 < end) {
            val head = file.read(at, minOf(end - at, 264L).toInt()) ?: return
            val n = head.le(0); val flags = head.le(4)
            val stop = (8 until head.size).firstOrNull { head[it].toInt() == 0 } ?: return
            val name = String(head, 8, stop - 8, Charsets.ISO_8859_1)
            val from = at + stop + 1
            if (from + n > end) return
            if (flags shr 1 and 3 == 0L) {
                if (n in 1..MAX_TEXT) file.read(from, n.toInt())?.let { String(it, Charsets.UTF_8) }?.let { text ->
                    if (name.contains("lyric", true)) out.add(name, text) else text.split('\u0000').forEach { out.add(name, it) }
                }
            } else if (out.pictures != null && name.startsWith("Cover Art", true) && n in 16..MAX_BLOCK)
                // the name of its file stands in front
                out.pictures.add(if (name.contains("front", true)) Pictures.FRONT else 4) { file.read(from, n.toInt())?.let { b -> b.copyOfRange(b.indexOf(0) + 1, b.size) } }
            at = from + n
        }
        return
    }
}
