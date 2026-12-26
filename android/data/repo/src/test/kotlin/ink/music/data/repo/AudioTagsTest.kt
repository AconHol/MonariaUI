package ink.music.data.repo

import java.io.ByteArrayOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioTagsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun read(bytes: ByteArray): AudioTags {
        val file = folder.newFile().apply { writeBytes(bytes) }
        return FileChannel.open(file.toPath(), StandardOpenOption.READ).use(::readTags)
    }
    private fun be(n: Int, size: Int = 4) = ByteArray(size) { (n shr (size - 1 - it) * 8).toByte() }
    private fun le(n: Int, size: Int = 4) = be(n, size).reversedArray()
    private fun safe(n: Int) = ByteArray(4) { (n shr (3 - it) * 7 and 127).toByte() }
    private fun text(s: String) = s.toByteArray()
    private fun bytes(vararg n: Int) = ByteArray(n.size) { n[it].toByte() }

    private fun id3(version: Int, vararg frames: Pair<String, ByteArray>, flags: Int = 0, change: (ByteArray) -> ByteArray = { it }): ByteArray {
        val body = change(frames.fold(byteArrayOf()) { all, (id, data) ->
            all + text(id) + (if (version == 2) be(data.size, 3) else (if (version == 4) safe(data.size) else be(data.size)) + bytes(0, 0)) + data
        } + ByteArray(20))
        return text("ID3") + bytes(version, 0, flags) + safe(body.size) + body
    }
    private fun comments(vararg fields: String) = le(4) + text("test") + le(fields.size) + fields.fold(byteArrayOf()) { all, f -> all + le(text(f).size) + text(f) }

    @Test fun id3Version4WithSeveralValues() {
        val tags = read(id3(4, "TPE1" to bytes(3) + text("甲\u0000乙"), "TPE2" to bytes(3) + text("合辑"), "TRCK" to bytes(3) + text("3/12"), "TPOS" to bytes(0) + text("2/2"),
            "TDRC" to bytes(3) + text("2023-05-01"), "TCON" to bytes(3) + text("(13)流行\u0000摇滚"), "TBPM" to bytes(0) + text("128"),
            "TXXX" to bytes(3) + text("REPLAYGAIN_TRACK_GAIN\u0000-6.50 dB"), "TXXX" to bytes(3) + text("replaygain_track_peak\u00000.988"),
            "TXXX" to bytes(3) + text("Something else\u0000x"), "TXXX" to bytes(3) + text("USLT\u0000[00:01.00]词"), "TXXX" to bytes(3) + text("lyrics-eng\u0000Word"), "COMM" to bytes(3) + text("engiTunNORM\u0000 0000"), "APIC" to ByteArray(5000)) +
            bytes(0xFF, 0xFB, 0x90, 0x00) + ByteArray(400))
        val stored = tags.stored()
        assertEquals(listOf("甲", "乙"), stored.artists); assertEquals("合辑", stored.albumArtist)
        assertEquals(3, stored.number); assertEquals(12, stored.total); assertEquals(2, stored.disc)
        assertEquals("2023-05-01", stored.date); assertEquals(listOf("流行", "摇滚"), stored.genres); assertEquals(128, stored.bpm)
        assertEquals(listOf(-6.5f, .988f, null, null), stored.gain)
        assertNull(stored.comment); assertEquals(listOf("[00:01.00]词", "Word"), tags.lyrics)
        assertEquals("MP3", stored.codec); assertEquals(44_100, stored.rate); assertEquals(2, stored.channels)
    }

    @Test fun id3Version3InUtf16AndUnsynchronised() {
        val utf16 = bytes(1, 0xFF, 0xFE) + "歌名".toByteArray(Charsets.UTF_16LE)
        // every FF is followed by an extra zero
        val tag = id3(3, "TIT2" to utf16, "TCOM" to bytes(0) + "作曲者".toByteArray(charset("GB18030")), flags = 0x80) { raw ->
            raw.fold(ByteArrayOutputStream()) { out, b -> out.write(b.toInt()); if (b == 0xFF.toByte()) out.write(0); out }.toByteArray()
        }
        val stored = read(tag + ByteArray(64)).stored()
        assertEquals("歌名", stored.title); assertEquals("作曲者", stored.composer)
    }

    @Test fun id3Version2AndLyrics() {
        val tags = read(id3(2, "TT2" to bytes(0) + text("Old"), "TRK" to bytes(0) + text("7"), "ULT" to bytes(0) + text("eng\u0000[00:01.00]One")))
        assertEquals("Old", tags.first("TITLE")); assertEquals(7, tags.number("TRACK")); assertEquals(listOf("[00:01.00]One"), tags.lyrics)
    }

    @Test fun lyricsWithTheTimesOfTheirWords() {
        val cells = listOf("\nFirst " to 1000, "line" to 1400, "\nSecond" to 3000).fold(byteArrayOf()) { all, (t, ms) -> all + text(t) + bytes(0) + be(ms) }
        val tags = read(id3(3, "SYLT" to bytes(3) + text("eng") + bytes(2, 1) + bytes(0) + cells))
        val lyrics = bestLyrics(tags.lyrics, 10_000)!!
        assertEquals(listOf("First line", "Second"), lyrics.lines.map { it.text })
        assertEquals(listOf(1000L, 1400L), lyrics.lines[0].words!!.map { it.startMs })
        assertEquals(3000L, lyrics.lines[1].startMs)
    }

    @Test fun flac() {
        // 96 kHz, 2 channels, 24 bits
        val info = ByteArray(10) + be(96_000 shl 12 or (1 shl 9) or (23 shl 4)) + ByteArray(20)
        val note = comments("TITLE=曲", "ARTIST=甲", "ARTIST=乙", "ALBUM ARTIST=众人", "TRACKNUMBER=04", "TRACKTOTAL=9", "GENRE=Jazz", "REPLAYGAIN_ALBUM_GAIN=+1.20 dB",
            "LYRICS=[00:01.00]词", "METADATA_BLOCK_PICTURE=" + "A".repeat(3000))
        val tags = read(text("fLaC") + bytes(0) + be(info.size, 3) + info + bytes(6) + be(9000, 3) + ByteArray(9000) + bytes(0x84) + be(note.size, 3) + note)
        val stored = tags.stored()
        assertEquals(listOf("甲", "乙"), stored.artists); assertEquals("众人", stored.albumArtist); assertEquals(4, stored.number); assertEquals(9, stored.total)
        assertEquals(96_000, stored.rate); assertEquals(24, stored.bits); assertEquals(2, stored.channels); assertEquals("FLAC", stored.codec)
        assertEquals(1.2f, stored.gain!![2]!!, .001f)
        assertEquals(listOf("[00:01.00]词"), tags.lyrics)
    }

    private fun page(serial: Int, vararg packets: ByteArray, open: Boolean = false): ByteArray {
        val laces = ArrayList<Int>()
        packets.forEachIndexed { i, p -> repeat(p.size / 255) { laces += 255 }; if (!(open && i == packets.lastIndex)) laces += p.size % 255 }
        return text("OggS") + bytes(0, 0) + ByteArray(8) + le(serial) + ByteArray(8) + bytes(laces.size) + ByteArray(laces.size) { laces[it].toByte() } + packets.fold(byteArrayOf()) { a, b -> a + b }
    }

    @Test fun opusOverSeveralPages() {
        val head = text("OpusHead") + bytes(1, 2) + ByteArray(9)
        val tags = text("OpusTags") + comments("TITLE=" + "长".repeat(400), "R128_TRACK_GAIN=-512", "DATE=1999")
        val whole = page(1, head) + page(1, tags.copyOf(255 * 3), open = true) + page(9, ByteArray(40)) + page(1, tags.copyOfRange(255 * 3, tags.size))
        val stored = read(whole).stored()
        assertEquals("长".repeat(400), stored.title); assertEquals("Opus", stored.codec); assertEquals("1999", stored.date)
        assertEquals(3f, stored.gain!![0]!!, .001f)
    }

    private fun box(name: ByteArray, vararg inner: ByteArray) = inner.fold(byteArrayOf()) { a, b -> a + b }.let { be(it.size + 8) + name + it }
    private fun box(name: String, vararg inner: ByteArray) = box(name.toByteArray(Charsets.ISO_8859_1), *inner)
    private fun data(type: Int, value: ByteArray) = box("data", be(type), be(0), value)

    @Test fun mp4() {
        val alac = box("alac", ByteArray(8) + ByteArray(8) + be(2, 2) + be(16, 2) + ByteArray(4) + be(44_100, 2) + be(0, 2),
            box("alac", ByteArray(4) + ByteArray(5) + bytes(24) + ByteArray(3) + bytes(2) + ByteArray(10) + be(96_000)))
        val list = box("ilst", box("©nam", data(1, text("名"))), box("trkn", data(0, be(0, 2) + be(5, 2) + be(11, 2) + be(0, 2))), box("tmpo", data(21, be(96, 2))),
            box("©lyr", data(1, text("[00:02.00]词"))), box("----", box("mean", be(0) + text("com.apple.iTunes")), box("name", be(0) + text("LYRICIST")), data(1, text("词人"))),
            box("covr", data(13, ByteArray(9000))))
        val file = box("ftyp", text("M4A ")) + box("mdat", ByteArray(500)) +
            box("moov", box("trak", box("mdia", box("minf", box("stbl", box("stsd", be(0), be(1), alac))))), box("udta", box("meta", be(0), box("hdlr", ByteArray(25)), list)))
        val tags = read(file); val stored = tags.stored()
        assertEquals("名", stored.title); assertEquals(5, stored.number); assertEquals(11, stored.total); assertEquals(96, stored.bpm); assertEquals("词人", stored.lyricist)
        assertEquals(listOf("[00:02.00]词"), tags.lyrics)
        assertEquals("ALAC", stored.codec); assertEquals(96_000, stored.rate); assertEquals(24, stored.bits); assertEquals(2, stored.channels)
    }

    @Test fun apeAndWave() {
        fun item(name: String, value: ByteArray, flags: Int = 0) = le(value.size) + le(flags) + text(name) + bytes(0) + value
        val items = item("Artist", text("甲\u0000乙")) + item("Cover Art (Front)", ByteArray(700), 2) + item("Lyrics", text("[00:03.00]词")) + item("Track", text("2/8"))
        val foot = text("APETAGEX") + le(2000) + le(items.size + 32) + le(4) + le(0) + ByteArray(8)
        val ape = read(text("MAC ") + ByteArray(300) + items + foot + text("TAG") + ByteArray(125))
        assertEquals(listOf("甲", "乙"), ape.stored().artists); assertEquals(2, ape.stored().number); assertEquals(listOf("[00:03.00]词"), ape.lyrics); assertEquals("APE", ape.codec)

        val info = text("INFO") + text("INAM") + le(3) + text("One") + bytes(0) + text("IART") + le(4) + text("Two\u0000")
        val wave = read(text("RIFF") + le(0) + text("WAVE") + text("fmt ") + le(16) + le(1, 2) + le(2, 2) + le(48_000) + le(192_000) + le(4, 2) + le(16, 2) +
            text("data") + le(100) + ByteArray(100) + text("LIST") + le(info.size) + info)
        assertEquals("One", wave.first("TITLE")); assertEquals("Two", wave.first("ARTIST")); assertEquals(48_000, wave.sampleRate); assertEquals("WAV", wave.codec)
    }

    // ---------- pictures, and the less common kinds ----------

    private val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(300) { (it * 7).toByte() }
    private val png = bytes(0x89, 0x50, 0x4E, 0x47) + ByteArray(260) { (it * 5).toByte() }
    private fun covers(bytes: ByteArray): List<ByteArray> {
        val file = folder.newFile().apply { writeBytes(bytes) }
        return FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel -> Pictures().also { readTags(channel, it) }.inOrder().toList() }
    }
    private fun assertCovers(file: ByteArray, vararg expected: ByteArray) {
        val found = covers(file)
        assertEquals(expected.size, found.size)
        for ((a, b) in expected.zip(found)) assertArrayEquals(a, b)
    }
    private fun utf16(s: String) = s.toByteArray(Charsets.UTF_16LE)
    private fun block(kind: Int, image: ByteArray, type: String = "image/jpeg") = be(kind) + be(type.length) + text(type) + be(0) + ByteArray(16) + be(image.size) + image

    @Test fun theFrontCoverOfAnId3Tag() {
        val back = "APIC" to bytes(0) + text("image/png\u0000") + bytes(4, 0) + png
        // a text in UTF-16 has two zeros behind it, some programs write one
        val front = "APIC" to bytes(1) + text("image/jpeg\u0000") + bytes(3, 0xFF, 0xFE) + utf16("封面") + bytes(0, 0) + jpeg
        val careless = "APIC" to bytes(1) + text("image/jpeg\u0000") + bytes(3, 0) + jpeg
        val link = "APIC" to bytes(0) + text("-->\u0000") + bytes(3, 0) + text("http://localhost/a-cover-that-is-elsewhere.jpg")
        assertCovers(id3(3, back, link, front), jpeg, png)
        assertCovers(id3(4, careless), jpeg)
        assertCovers(id3(2, "PIC" to bytes(0) + text("JPG") + bytes(3) + text("front") + bytes(0) + jpeg), jpeg)
        // every FF is followed by a zero in an unsynchronised tag
        assertCovers(id3(3, front, flags = 0x80) { raw ->
            raw.fold(ByteArrayOutputStream()) { out, b -> out.write(b.toInt()); if (b == 0xFF.toByte()) out.write(0); out }.toByteArray()
        }, jpeg)
    }

    @Test fun framesAreFoundBehindSizesOfTheOlderKind() {
        // an old iTunes: version 2.4, but the sizes in plain bytes
        fun frame(id: String, data: ByteArray) = text(id) + be(data.size) + bytes(0, 0) + data
        val body = frame("APIC", bytes(0) + text("image/jpeg\u0000") + bytes(3, 0) + jpeg) + frame("TIT2", bytes(3) + text("Behind")) + ByteArray(30)
        val file = text("ID3") + bytes(4, 0, 0) + safe(body.size) + body
        assertEquals("Behind", read(file).first("TITLE")); assertCovers(file, jpeg)
        // and packed frames, as 2.3 has them
        val packed = ByteArrayOutputStream().also { out -> java.util.zip.DeflaterOutputStream(out).use { it.write(bytes(3) + text("Packed")) } }.toByteArray()
        val zipped = text("TIT2") + be(packed.size + 4) + bytes(0, 0x80) + be(7) + packed
        assertEquals("Packed", read(text("ID3") + bytes(3, 0, 0) + safe(zipped.size) + zipped).first("TITLE"))
    }

    @Test fun coversOfFlacOggMp4AndApe() {
        val info = ByteArray(34); val one = block(3, jpeg); val two = block(4, png, "image/png")
        assertCovers(text("fLaC") + bytes(0) + be(34, 3) + info + bytes(6) + be(two.size, 3) + two + bytes(0x86) + be(one.size, 3) + one, jpeg, png)
        val base64 = java.util.Base64.getEncoder()
        val note = comments("TITLE=曲", "METADATA_BLOCK_PICTURE=" + base64.encodeToString(two), "METADATA_BLOCK_PICTURE=" + base64.encodeToString(one), "ARTIST=甲")
        val opus = page(1, text("OpusHead") + bytes(1, 2) + ByteArray(9)) + page(1, text("OpusTags") + note)
        assertCovers(opus, jpeg, png); assertEquals("甲", read(opus).first("ARTIST"))
        assertCovers(page(1, bytes(1) + text("vorbis") + ByteArray(23)) + page(1, bytes(3) + text("vorbis") + comments("COVERART=" + base64.encodeToString(png))), png)
        assertCovers(box("ftyp", text("M4A ")) + box("moov", box("udta", box("meta", be(0), box("ilst", box("covr", data(13, jpeg), data(14, png)))))), jpeg, png)
        fun item(name: String, value: ByteArray, flags: Int) = le(value.size) + le(flags) + text(name) + bytes(0) + value
        val items = item("Cover Art (Back)", text("b.png\u0000") + png, 2) + item("Cover Art (Front)", text("c.jpg\u0000") + jpeg, 2) + item("Title", text("名"), 0)
        val ape = text("TTA1") + le(1, 2) + le(2, 2) + le(24, 2) + le(96_000) + ByteArray(200) + items + text("APETAGEX") + le(2000) + le(items.size + 32) + le(3) + le(0) + ByteArray(8)
        assertCovers(ape, jpeg, png)
        read(ape).stored().let { assertEquals("名", it.title); assertEquals("TTA", it.codec); assertEquals(96_000, it.rate); assertEquals(24, it.bits) }
    }

    @Test fun windowsMedia() {
        fun guid(hex: String) = ByteArray(16).also { all -> hex.chunked(2).forEachIndexed { i, b -> all[i] = b.toInt(16).toByte() } }
        fun part(id: String, body: ByteArray) = guid(id) + le(body.size + 24) + le(0) + body
        fun z(s: String) = utf16(s + "\u0000")
        val plain = listOf("歌名", "歌手", "", "", "").map { if (it.isEmpty()) byteArrayOf() else z(it) }
        val described = part("3326B275", plain.fold(byteArrayOf()) { all, t -> all + le(t.size, 2) } + plain.fold(byteArrayOf()) { a, b -> a + b })
        fun entry(name: String, type: Int, value: ByteArray) = le(z(name).size, 2) + z(name) + le(type, 2) + le(value.size, 2) + value
        val more = part("40A4D0D2", le(4, 2) + entry("WM/AlbumTitle", 0, z("专辑")) + entry("WM/TrackNumber", 3, le(7)) + entry("WM/Year", 0, z("2009")) + entry("WM/Lyrics", 0, z("[00:01.00]词")))
        val picture = bytes(3) + le(jpeg.size) + z("image/jpeg") + z("front") + jpeg
        val library = part("941C2344", le(1, 2) + le(0, 4) + le(z("WM/Picture").size, 2) + le(1, 2) + le(picture.size) + z("WM/Picture") + picture)
        val extension = part("B503BF5F", ByteArray(18) + le(library.size) + library)
        val stream = part("9107DCB7", guid("409E69F8") + ByteArray(38) + le(0x163, 2) + le(2, 2) + le(44_100) + le(0) + le(4, 2) + le(16, 2))
        val parts = described + more + extension + stream
        val file = guid("3026B2758E66CF11") + le(parts.size + 30) + le(0) + le(4) + bytes(1, 2) + parts + ByteArray(100)
        val stored = read(file).also { assertEquals(listOf("[00:01.00]词"), it.lyrics) }.stored()
        assertEquals("歌名", stored.title); assertEquals(listOf("歌手"), stored.artists); assertEquals("专辑", stored.album); assertEquals(7, stored.number); assertEquals("2009", stored.date)
        assertEquals("WMA Lossless", stored.codec); assertEquals(44_100, stored.rate); assertEquals(2, stored.channels)
        assertCovers(file, jpeg)
    }

    @Test fun matroska() {
        fun element(id: Long, vararg inner: ByteArray): ByteArray {
            val body = inner.fold(byteArrayOf()) { a, b -> a + b }
            val name = (3 downTo 0).map { (id shr it * 8).toInt() and 255 }.dropWhile { it == 0 }.toIntArray()
            return bytes(*name) + be(body.size or (1 shl 28)) + body
        }
        fun tag(level: Int?, vararg values: Pair<String, String>) = element(0x7373, element(0x63C0, if (level == null) byteArrayOf() else element(0x68CA, bytes(level))),
            *values.map { (k, v) -> element(0x67C8, element(0x45A3, text(k)), element(0x4487, text(v))) }.toTypedArray())
        val tracks = element(0x1654AE6B, element(0xAE, element(0x83, bytes(2)), element(0x86, text("A_FLAC")), element(0xE1, element(0xB5, be(96_000f.toRawBits())), element(0x9F, bytes(2)), element(0x6264, bytes(24)))))
        val tags = element(0x1254C367, tag(50, "TITLE" to "专辑", "ARTIST" to "众人", "TOTAL_PARTS" to "9"), tag(30, "TITLE" to "歌名", "ARTIST" to "歌手", "PART_NUMBER" to "4", "DATE_RELEASED" to "2020-02-02"))
        val attached = element(0x1941A469, element(0x61A7, element(0x466E, text("small_cover.png")), element(0x4660, text("image/png")), element(0x465C, png)),
            element(0x61A7, element(0x466E, text("cover.jpg")), element(0x4660, text("image/jpeg")), element(0x465C, jpeg)))
        // the parts behind the sound, first with no list of where they are, then with one and a sound of unknown length
        val sound = element(0x1F43B675, ByteArray(500))
        fun list(at: Int) = element(0x114D9B74, element(0x4DBB, element(0x53AB, be(0x1254C367)), element(0x53AC, be(at))), element(0x4DBB, element(0x53AB, be(0x1941A469)), element(0x53AC, be(at + tags.size))))
        val open = bytes(0x1F, 0x43, 0xB6, 0x75, 0xFF) + ByteArray(500)
        val ahead = list(0).size + tracks.size + open.size
        for (segment in listOf(tracks + sound + sound + tags + attached, list(ahead) + tracks + open + tags + attached)) {
            val file = element(0x1A45DFA3, element(0x4282, text("matroska"))) + element(0x18538067, segment)
            val stored = read(file).stored()
            assertEquals("歌名", stored.title); assertEquals("专辑", stored.album); assertEquals("众人", stored.albumArtist); assertEquals(listOf("歌手"), stored.artists)
            assertEquals(4, stored.number); assertEquals(9, stored.total); assertEquals("2020-02-02", stored.date)
            assertEquals("FLAC", stored.codec); assertEquals(96_000, stored.rate); assertEquals(24, stored.bits)
            assertCovers(file, jpeg, png)
        }
    }

    @Test fun superAudioAndTheOldestTag() {
        val tag = id3(3, "TIT2" to bytes(3) + text("名"), "APIC" to bytes(0) + text("image/jpeg\u0000") + bytes(3, 0) + jpeg)
        val format = text("fmt ") + le(52) + le(0) + le(1) + le(0) + le(2) + le(2) + le(2_822_400) + le(1) + ByteArray(16)
        val dsf = text("DSD ") + le(28) + le(0) + ByteArray(8) + le(28 + format.size + 50) + le(0) + format + ByteArray(50) + tag
        read(dsf).stored().let { assertEquals("名", it.title); assertEquals("DSD", it.codec); assertEquals(2_822_400, it.rate); assertEquals(2, it.channels) }
        assertCovers(dsf, jpeg)
        fun long(n: Int) = be(0) + be(n)
        val sound = text("SND ") + text("FS  ") + long(4) + be(2_822_400) + text("CHNL") + long(2) + be(2, 2)
        val dff = text("FRM8") + long(0) + text("DSD ") + text("PROP") + long(sound.size) + sound + text("DSD ") + long(40) + ByteArray(40) + text("ID3 ") + long(tag.size) + tag
        read(dff).stored().let { assertEquals("名", it.title); assertEquals(2_822_400, it.rate); assertEquals(2, it.channels) }
        assertCovers(dff, jpeg)

        // 30 bytes are 15 Chinese characters; one more byte cuts the last in half
        fun field(s: String, n: Int) = s.toByteArray(charset("GB18030")).copyOf(n)
        val old = ByteArray(200) + text("TAG") + field("a" + "很长的歌名字一直写到放不下为止了", 30) + field("歌手", 30) + field("专辑", 30) + text("1999") + ByteArray(29) + bytes(6, 0xFF)
        read(old).stored().let {
            assertEquals("a很长的歌名字一直写到放不下为", it.title); assertEquals(listOf("歌手"), it.artists); assertEquals("专辑", it.album); assertEquals(6, it.number); assertEquals("1999", it.date)
            assertTrue(it.guessed)
        }
        assertFalse(read(id3(3, "TIT2" to bytes(0) + text("Plain"), "TCOM" to bytes(0) + "作曲者".toByteArray(charset("GB18030")))).guessed)
        // the newer tag goes first
        assertEquals("New", read(id3(4, "TIT2" to bytes(3) + text("New")) + old).first("TITLE"))
    }

    @Test fun brokenFilesGiveWhatTheyHave() {
        val whole = id3(4, "TIT2" to bytes(3) + text("Title"), "TALB" to bytes(3) + text("Album"))
        for (n in whole.indices step 3) read(whole.copyOf(n))
        // whatever a file begins with, noise behind it only means that nothing is found
        val starts = listOf("ID3\u0004\u0000\u0000", "fLaC", "OggS", "RIFFxxxxWAVE", "RF64xxxxWAVE", "FORMxxxxAIFF", "xxxxftyp", "DSD ", "FRM8", "MAC ", "wvpk", "TTA1", "MPCK", "#!AMR").map(::text) +
            listOf(bytes(0x30, 0x26, 0xB2, 0x75), bytes(0x1A, 0x45, 0xDF, 0xA3), bytes(0xFF, 0xF1), bytes(0x0B, 0x77))
        for ((k, start) in starts.withIndex()) for (seed in 1..20) { val noise = java.util.Random(k * 100L + seed).let { r -> ByteArray(2000).also(r::nextBytes) }; read(start + noise); covers(start + noise) }
        assertTrue(read(ByteArray(0)).fields.isEmpty())
        assertTrue(read(ByteArray(3000) { (it * 37).toByte() }).fields.isEmpty())
        assertEquals("Café", legacyText("Café".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("中文", legacyText("中文".toByteArray(charset("GB18030"))))
    }
}
