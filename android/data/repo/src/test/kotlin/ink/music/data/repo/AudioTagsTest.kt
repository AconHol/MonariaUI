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

    @Test fun brokenFilesGiveWhatTheyHave() {
        val whole = id3(4, "TIT2" to bytes(3) + text("Title"), "TALB" to bytes(3) + text("Album"))
        for (n in whole.indices step 3) read(whole.copyOf(n))
        assertTrue(read(ByteArray(0)).fields.isEmpty())
        assertTrue(read(ByteArray(3000) { (it * 37).toByte() }).fields.isEmpty())
        assertEquals("Café", legacyText("Café".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("中文", legacyText("中文".toByteArray(charset("GB18030"))))
    }
}
