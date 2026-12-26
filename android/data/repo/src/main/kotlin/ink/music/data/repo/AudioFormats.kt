package ink.music.data.repo

// The less common kinds of audio files: WMA, Matroska and WebM, DSD, and those with nothing but a header of their own
// (what they say of the song is in an ID3 or APEv2 tag, which every file is searched for).

/** Reads [file] if it is one of the kinds here ([head]: its first bytes, at [at]). */
internal fun otherFormat(file: Bytes, at: Long, head: ByteArray, out: AudioTags): Boolean {
    when {
        head.be(0) == 0x3026B275L -> asf(file, at, out)
        head.be(0) == 0x1A45DFA3L -> matroska(file, at, out)
        head.tag(0) == "DSD " -> dsf(file, at, out)
        head.tag(0) == "FRM8" -> dff(file, at + 16, file.size, out)
        head.tag(0) == "MAC " -> monkeys(file, at, out)
        head.tag(0) == "wvpk" -> wavPack(file, at, out)
        head.tag(0) == "TTA1" -> { out.codec = "TTA"; out.channels = head.le(6, 2).toInt(); out.bits = head.le(8, 2).toInt(); out.sampleRate = head.le(10).toInt(); file.read(at + 14, 4)?.let { out.lasts(it.le(0)) } }
        head.tag(0) == "TTA2" -> out.codec = "TTA"
        head.tag(0) == "tBaK" -> out.codec = "TAK"
        head.tag(0) == "MPCK" || head.tag(0, 3) == "MP+" -> out.codec = "Musepack"
        head.tag(0) == "OFR " -> out.codec = "OptimFROG"
        head.tag(0, 5) == "#!AMR" -> { out.codec = "AMR"; out.channels = 1; out.sampleRate = if (head.tag(5, 3) == "-WB") 16_000 else 8_000 }
        head.tag(0) == "MThd" -> out.codec = "MIDI"
        head.be(0, 2) == 0x0B77L -> { out.codec = "AC-3"; out.sampleRate = intArrayOf(48_000, 44_100, 32_000, 0)[head.at(4) shr 6] }
        else -> return false
    }
    return true
}

private fun monkeys(file: Bytes, at: Long, out: AudioTags) {
    out.codec = "APE"
    val head = file.read(at, 32) ?: return
    if (head.le(4, 2) >= 3980) {
        val info = file.read(at + head.le(8), 24) ?: return
        out.bits = info.le(16, 2).toInt(); out.channels = info.le(18, 2).toInt(); out.sampleRate = info.le(20).toInt()
        out.lasts((info.le(12) - 1) * info.le(4) + info.le(8))
    } else {
        out.channels = head.le(10, 2).toInt(); out.sampleRate = head.le(12).toInt()
        out.bits = when { head.at(8) and 1 != 0 -> 8; head.at(8) and 8 != 0 -> 24; else -> 16 }
    }
}

private val wavPackRates = intArrayOf(6000, 8000, 9600, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000, 64_000, 88_200, 96_000, 192_000)
private fun wavPack(file: Bytes, at: Long, out: AudioTags) {
    out.codec = "WavPack"
    val head = file.read(at, 28) ?: return
    val flags = head.le(24)
    out.bits = ((flags and 3) * 8 + 8 - (flags shr 13 and 31)).toInt()
    out.channels = if (flags and 4 != 0L) 1 else 2
    out.sampleRate = wavPackRates.getOrElse((flags shr 23 and 15).toInt()) { 0 }
    if (head.le(12) != 0xFFFFFFFFL) out.lasts(head.le(12))
}

// ---------- DSD ----------

private fun dsf(file: Bytes, at: Long, out: AudioTags) {
    out.codec = "DSD"
    val head = file.read(at, 72) ?: return
    if (head.tag(28) == "fmt ") { out.channels = head.le(52).toInt(); out.sampleRate = head.le(56).toInt(); out.bits = 1; out.lasts(head.le(64, 8)) }
    val tag = head.le(20, 8)
    if (tag > 0) id3(file, at + tag, out)
}

private fun dff(file: Bytes, from: Long, to: Long, out: AudioTags) {
    out.codec = "DSD"; out.bits = 1
    var at = from
    while (at + 12 <= to) {
        val head = file.read(at, 12) ?: return
        val size = head.be(4, 8); val body = at + 12
        if (size < 0) return
        when (head.tag(0)) {
            "PROP", "DIIN" -> dff(file, body + if (head.tag(0) == "PROP") 4 else 0, minOf(body + size, to), out)
            "FS  " -> out.sampleRate = file.read(body, 4)?.be(0)?.toInt() ?: 0
            "CHNL" -> out.channels = file.read(body, 2)?.be(0, 2)?.toInt() ?: 0
            // the artist and the title: a length and the text
            "DIAR", "DITI" -> if (size in 5..MAX_TEXT) file.read(body + 4, size.toInt() - 4)?.let { out.legacy(if (head.tag(0) == "DIAR") "ARTIST" else "TITLE", it) }
            "ID3 " -> id3(file, body, out)
        }
        at = body + size + size % 2
    }
}

// ---------- WMA ----------

private fun asf(file: Bytes, at: Long, out: AudioTags) {
    out.codec = "WMA"
    fun text(bytes: ByteArray) = String(bytes, Charsets.UTF_16LE).trimEnd('\u0000')
    fun value(name: String, type: Int, bytes: ByteArray) {
        val plain = name.removePrefix("WM/")
        when {
            name == "WM/Picture" -> if (out.pictures != null && bytes.size > 9) {
                // what it shows, its length, then its type and a text about it, each with a zero behind
                var p = 5
                repeat(2) { while (p + 1 < bytes.size && bytes.be(p, 2) != 0L) p += 2; p += 2 }
                val from = minOf(p, bytes.size)
                out.pictures.add(bytes.at(0)) { bytes.copyOfRange(from, bytes.size) }
            }
            type == 0 -> out.add(plain, text(bytes))
            type in 3..5 && bytes.size in 2..8 -> out.add(plain, "${bytes.le(0, bytes.size)}")
        }
    }
    fun objects(from: Long, to: Long) {
        var p = from
        while (p + 24 <= to) {
            val head = file.read(p, 24) ?: return
            val size = head.le(16, 8)
            if (size < 24 || p + size > file.size) return
            val body = p + 24
            fun whole() = file.read(body, minOf(size - 24, MAX_BLOCK.toLong()).toInt())
            runCatching {
                when (head.be(0)) {
                    0x3326B275L -> whole()?.let { b ->      // title, artist, copyright, about, rating
                        var i = 10
                        for ((k, name) in listOf("TITLE", "ARTIST", "COPYRIGHT", "COMMENT").withIndex()) { val n = b.le(k * 2, 2).toInt(); out.add(name, text(b.copyOfRange(i, i + n))); i += n }
                    }
                    0x40A4D0D2L -> whole()?.let { b ->
                        var i = 2
                        repeat(b.le(0, 2).toInt()) {
                            val name = b.le(i, 2).toInt(); val type = b.le(i + 2 + name, 2).toInt(); val n = b.le(i + 4 + name, 2).toInt()
                            value(text(b.copyOfRange(i + 2, i + 2 + name)), type, b.copyOfRange(i + 6 + name, i + 6 + name + n)); i += 6 + name + n
                        }
                    }
                    // the length in 100 ns, with what is loaded ahead of it
                    0xA1DCAB8CL -> file.read(body, 64)?.let { out.durationMs = (it.le(40, 8) / 10_000 - it.le(56, 8)).coerceAtLeast(0) }
                    0xB503BF5FL -> objects(body + 22, p + size)
                    0x941C2344L, 0xEACBF8C5L -> whole()?.let { b ->
                        var i = 2
                        repeat(b.le(0, 2).toInt()) {
                            val name = b.le(i + 4, 2).toInt(); val type = b.le(i + 6, 2).toInt(); val n = b.le(i + 8).toInt()
                            value(text(b.copyOfRange(i + 12, i + 12 + name)), type, b.copyOfRange(i + 12 + name, i + 12 + name + n)); i += 12 + name + n
                        }
                    }
                    0x9107DCB7L -> file.read(body, 70)?.takeIf { it.be(0) == 0x409E69F8L }?.let { b ->     // the sound
                        out.codec = when (b.le(54, 2).toInt()) { 0x162 -> "WMA Pro"; 0x163 -> "WMA Lossless"; else -> "WMA" }
                        out.channels = b.le(56, 2).toInt(); out.sampleRate = b.le(58).toInt(); out.bits = b.le(68, 2).toInt()
                    }
                }
            }
            p += size
        }
    }
    val head = file.read(at, 30) ?: return
    objects(at + 30, at + head.le(16, 8))
}

// ---------- Matroska, WebM ----------

private val matroskaCodecs = listOf("A_OPUS" to "Opus", "A_VORBIS" to "Vorbis", "A_FLAC" to "FLAC", "A_AAC" to "AAC", "A_ALAC" to "ALAC", "A_MPEG/L3" to "MP3",
    "A_AC3" to "AC-3", "A_EAC3" to "E-AC-3", "A_DTS" to "DTS", "A_TRUEHD" to "TrueHD", "A_PCM" to "PCM", "A_TTA" to "TTA", "A_WAVPACK" to "WavPack")

private fun matroska(file: Bytes, start: Long, out: AudioTags) {
    /** The elements from [from] to [to]; [each] gets the number of one and where its content is, and says whether to go on. */
    fun elements(from: Long, to: Long, each: (Long, Long, Long) -> Boolean) {
        var at = from
        while (at + 2 <= to) {
            val head = file.read(at, minOf(12L, file.size - at).toInt()) ?: return
            val n = Integer.numberOfLeadingZeros(head.at(0)) - 23
            if (n > 4 || n + 1 > head.size) return
            val m = Integer.numberOfLeadingZeros(head.at(n)) - 23
            if (m > 8 || n + m > head.size) return
            val size = head.be(n, m) and (1L shl 7 * m) - 1
            // (all ones: not known, it goes on to the end)
            val end = if (size == (1L shl 7 * m) - 1) to else at + n + m + size
            if (end > to || !each(head.be(0, n), at + n + m, end)) return
            at = end
        }
    }
    fun bytes(from: Long, to: Long) = if (to - from in 0..MAX_TEXT) file.read(from, (to - from).toInt()) ?: ByteArray(0) else ByteArray(0)
    fun text(from: Long, to: Long) = String(bytes(from, to), Charsets.UTF_8).trimEnd('\u0000')
    fun number(from: Long, to: Long) = if (to - from in 1..8) bytes(from, to).let { it.be(0, it.size) } else 0L
    fun float(from: Long, to: Long) = if (to - from == 4L) Float.fromBits(number(from, to).toInt()).toDouble() else Double.fromBits(number(from, to))
    var name: String? = null; var sound = false
    fun track(from: Long, to: Long) {
        var kind = 0L; var codec = ""; var rate = 0.0; var channels = 1; var bits = 0
        elements(from, to) { id, a, z ->
            when (id) {
                0x83L -> kind = number(a, z)
                0x86L -> codec = text(a, z)
                0xE1L -> elements(a, z) { inner, b, y ->
                    when (inner) {
                        0xB5L -> rate = float(b, y)
                        0x9FL -> channels = number(b, y).toInt(); 0x6264L -> bits = number(b, y).toInt()
                    }
                    true
                }
            }
            true
        }
        if (kind != 2L || sound) return
        sound = true
        out.codec = matroskaCodecs.firstOrNull { codec.startsWith(it.first) }?.second; out.sampleRate = rate.toInt(); out.channels = channels; out.bits = bits
    }
    fun tag(from: Long, to: Long) {
        var level = 0L
        elements(from, to) { id, a, z ->
            when (id) {
                0x63C0L -> elements(a, z) { inner, b, y -> if (inner == 0x68CAL) level = number(b, y); true }
                0x67C8L -> {
                    var key = ""; var value = ""
                    elements(a, z) { inner, b, y -> if (inner == 0x45A3L) key = text(b, y) else if (inner == 0x4487L) value = text(b, y); true }
                    // 50 is the album, 30 the song; many programs give no level and use the names of other formats
                    val plain = key.uppercase().filter(Char::isLetterOrDigit)
                    out.add(if (level != 50L) key else mapOf("TITLE" to "ALBUM", "ARTIST" to "ALBUMARTIST", "PARTNUMBER" to "DISC", "TOTALPARTS" to "TRACKTOTAL")[plain] ?: key, value)
                }
            }
            true
        }
    }
    fun attached(from: Long, to: Long) {
        var called = ""; var type = ""; var data: Pair<Long, Long>? = null
        elements(from, to) { id, a, z -> when (id) { 0x466EL -> called = text(a, z); 0x4660L -> type = text(a, z); 0x465CL -> data = a to z }; true }
        val (a, z) = data ?: return
        if (type.startsWith("image/") && z - a in 16..MAX_BLOCK) out.pictures?.add(if (called.startsWith("cover", true)) Pictures.FRONT else if (called.startsWith("small", true)) 1 else 0) { file.read(a, (z - a).toInt()) }
    }
    val done = HashSet<Long>(); val later = ArrayList<Long>()
    fun part(id: Long, a: Long, z: Long, base: Long) {
        if (!done.add(a)) return
        when (id) {
            // where the other parts are
            0x114D9B74L -> elements(a, z) { seek, b, y -> if (seek == 0x4DBBL) elements(b, y) { inner, c, x -> if (inner == 0x53ACL) later += base + number(c, x); true }; true }
            0x1549A966L -> {
                var unit = 1_000_000L; var length = 0.0
                elements(a, z) { inner, b, y -> when (inner) { 0x7BA9L -> name = text(b, y); 0x2AD7B1L -> unit = number(b, y); 0x4489L -> length = float(b, y) }; true }
                out.durationMs = (length * unit / 1_000_000).toLong()
            }
            0x1654AE6BL -> elements(a, z) { inner, b, y -> if (inner == 0xAEL) track(b, y); true }
            0x1254C367L -> elements(a, z) { inner, b, y -> if (inner == 0x7373L) tag(b, y); true }
            0x1941A469L -> elements(a, z) { inner, b, y -> if (inner == 0x61A7L) attached(b, y); true }
        }
    }
    elements(start, file.size) { id, a, z ->
        if (id == 0x18538067L) {
            elements(a, z) { inner, b, y -> part(inner, b, y, a); inner != 0x1F43B675L }      // up to the sound
            for (at in later) elements(at, z) { inner, b, y -> if (inner != 0x1F43B675L) part(inner, b, y, a); false }
            // without a list of the parts, all of them have to be gone through
            if (later.isEmpty()) elements(a, z) { inner, b, y -> part(inner, b, y, a); true }
            false
        } else true
    }
    if (out.first("TITLE") == null) name?.let { out.add("TITLE", it) }
}
