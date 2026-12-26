package ink.music.data.repo

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The songs are half-second tones made for this test. */
class SongFileTest {
    @get:Rule val folder = TemporaryFolder()

    private fun song(name: String) = folder.newFile().apply { writeBytes(SongFileTest::class.java.getResourceAsStream("/songs/$name")!!.readBytes()) }
    private val cover = SongFileTest::class.java.getResourceAsStream("/songs/cover.jpg")!!.readBytes()
    private val words = "[00:01.00]第一行\n[00:02.50]Second line\n"
    private fun tags(cover: ByteArray? = this.cover) = SongTags("新歌名", listOf("甲", "Second"), "专辑", words, cover)

    private fun write(file: File, tags: SongTags): File {
        val out = folder.newFile()
        SongFile(file).use { song -> out.outputStream().use { song.write(tags, it) } }
        return out
    }
    private fun read(file: File) = FileChannel.open(file.toPath(), StandardOpenOption.READ).use(::readTags)
    private fun File.has(part: ByteArray): Boolean { val all = readBytes(); return (0..all.size - part.size).any { i -> part.indices.all { all[i + it] == part[it] } } }

    private fun check(name: String, kind: AudioKind, comment: Boolean = true): File {
        val file = song(name)
        SongFile(file).use { assertEquals(kind, it.kind) }
        val out = write(file, tags())
        val stored = read(out)
        assertEquals("新歌名", stored.first("TITLE")); assertEquals(listOf("甲", "Second"), stored.stored().artists.flatMap(::splitArtists))
        assertEquals("专辑", stored.first("ALBUM")); assertEquals(listOf(words.trim()), stored.lyrics)
        if (comment) { assertEquals("Jazz", stored.first("GENRE")); assertEquals("Keep", stored.first("COMMENT")) }
        assertTrue("$name: cover", out.has(cover)); SongFile(out).use { assertTrue(it.hasCover) }
        // a second time over its own work: the same tags, no second picture
        val again = write(out, tags())
        assertEquals(stored.fields, read(again).fields); assertEquals(out.length(), again.length())
        return out
    }

    @Test fun mp3() {
        for (name in listOf("v23.mp3", "v24.mp3")) {
            val before = song(name).readBytes(); val after = check(name, AudioKind.MP3).readBytes()
            assertArrayEquals(sound(before), sound(after))
        }
        assertFalse(SongFile(song("v23.mp3")).use { it.hasCover }); assertTrue(SongFile(song("v24.mp3")).use { it.hasCover })
        // without a cover of ours the file's own stays
        assertTrue(write(song("v24.mp3"), tags(cover = null)).has(cover))
    }
    private fun sound(all: ByteArray) = all.copyOfRange(10 + all.syncSafe(6).toInt(), all.size)

    @Test fun olderTagsBecomeUtf8() {
        fun wide(text: String) = byteArrayOf(1, -1, -2) + text.toByteArray(Charsets.UTF_16LE)
        val frames = listOf("TYER" to wide("2019"), "TPE2" to wide("Beyoncé"), "TCOM" to byteArrayOf(0) + "作曲者".toByteArray(charset("GB18030")),
            "TDAT" to wide("0102"), "TXXX" to wide("Mood\u0000\uFEFFCafé"), "TIT2" to wide("Old"))
            .fold(byteArrayOf()) { all, (name, data) -> all + name.toByteArray() + byteArrayOf(0, 0, 0, data.size.toByte(), 0, 0) + data }
        val file = folder.newFile().apply { writeBytes("ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, (frames.size shr 7).toByte(), (frames.size and 127).toByte()) + frames + byteArrayOf(-1, -5, -112, 0) + ByteArray(40)) }
        val out = write(file, SongTags("25°C", listOf("万妮达"), null, null, null)); val all = out.readBytes(); val tags = read(out)
        assertEquals("25°C", tags.first("TITLE")); assertEquals("2019", tags.first("DATE")); assertEquals("Beyoncé", tags.first("ALBUMARTIST")); assertEquals("作曲者", tags.first("COMPOSER"))
        assertTrue(out.has("Mood\u0000Café".toByteArray())); assertFalse(out.has("TDAT".toByteArray()))
        // Android reads two-byte text wrongly when all of it fits one byte: there is none left
        assertEquals(4, all.at(3)); var at = 10
        while (all[at].toInt() != 0) { if (all[at] == 'T'.code.toByte()) assertEquals(3, all.at(at + 10)); at += 10 + all.syncSafe(at + 4).toInt() }
    }

    @Test fun mp3WithoutTags() {
        val bare = folder.newFile().apply { writeBytes(sound(song("v23.mp3").readBytes())) }
        val out = write(bare, SongTags("T", listOf("AC/DC"), null, null, null))
        assertArrayEquals(bare.readBytes(), sound(out.readBytes())); assertEquals("AC/DC", read(out).first("ARTIST")); assertTrue(read(out).lyrics.isEmpty())
    }

    @Test fun flac() {
        val out = check("plain.flac", AudioKind.FLAC)
        fun frames(all: ByteArray): ByteArray { var at = 4; while (true) { val last = all.at(at) and 128 != 0; at += 4 + all.be(at + 1, 3).toInt(); if (last) return all.copyOfRange(at, all.size) } }
        assertArrayEquals(frames(song("plain.flac").readBytes()), frames(out.readBytes()))
        // an ID3 tag in front of it is no part of a FLAC file, and goes
        val tagged = folder.newFile().apply { writeBytes("ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, 20) + ByteArray(20) + song("plain.flac").readBytes()) }
        assertEquals("fLaC", write(tagged, tags()).readBytes().tag(0))
    }

    /** Every piece of sound the file points at. */
    private fun pieces(all: ByteArray): List<List<Byte>> {
        var at = 0
        while (all.tag(at) != "stco") at++
        return (0 until all.be(at + 8).toInt()).map { i -> all.be(at + 12 + i * 4).toInt().let { all.copyOfRange(it, minOf(it + 64, all.size)).toList() } }
    }
    @Test fun m4a() {
        for (name in listOf("front.m4a", "end.m4a")) {
            val out = check(name, AudioKind.M4A, comment = name == "front.m4a")
            assertEquals(name, pieces(song(name).readBytes()), pieces(out.readBytes()))
        }
        // in pieces: copied as it is
        val split = song("front.m4a").readBytes() + byteArrayOf(0, 0, 0, 8) + "moof".toByteArray()
        assertArrayEquals(split, write(folder.newFile().apply { writeBytes(split) }, tags()).readBytes())
    }

    @Test fun otherKindsAreCopied() {
        val ogg = "OggS".toByteArray() + ByteArray(200_000) { it.toByte() }
        val file = folder.newFile().apply { writeBytes(ogg) }
        val out = ByteArrayOutputStream(); var asked = 0
        SongFile(file).use { assertEquals(AudioKind.OGG, it.kind); it.write(tags(), out) { asked++ } }
        assertArrayEquals(ogg, out.toByteArray()); assertTrue(asked > 1)
        assertTrue(runCatching { SongFile(folder.newFile()) }.isFailure)
    }
}
