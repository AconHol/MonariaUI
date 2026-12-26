package ink.music.data.repo

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** What is written into a song that leaves the app. Null leaves what the file has. */
class SongTags(val title: String, val artists: List<String>, val album: String?, val lyrics: String?, val cover: ByteArray?) {
    // (the way ID3 joins several names, and one that [splitArtists] takes apart again)
    internal val artist get() = artists.joinToString("/")
}

enum class AudioKind(val extension: String, val mime: String) {
    MP3("mp3", "audio/mpeg"), FLAC("flac", "audio/flac"), M4A("m4a", "audio/mp4"), AAC("aac", "audio/aac"), OGG("ogg", "audio/ogg"),
    WAV("wav", "audio/x-wav"), APE("ape", "audio/x-ape"), MATROSKA("mka", "audio/x-matroska"),
}

/**
 * A song's file, to be written out again with tags of its own: ID3v2 (MP3, AAC), Vorbis comments (FLAC), MP4 atoms (M4A).
 * The sound is copied byte for byte, and so are the tags that are not ours to set. Any other kind is copied as it is.
 */
class SongFile(file: File) : Closeable {
    private val channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)
    private val bytes = Bytes(channel)

    /** One part of a tag: what is in an ID3 frame or a FLAC block, or an MP4 atom with its head. */
    private class Part(val name: String, val data: ByteArray)

    private val frames = ArrayList<Part>()
    /** Where the file goes on behind the ID3 tags. */
    private val start = id3()
    private var sound = start
    private val blocks: List<Part>
    private val moov: Box?
    val kind: AudioKind
    /** The file brings a picture of its own. */
    val hasCover: Boolean

    init {
        try {
            kind = kindOf()
            blocks = if (kind == AudioKind.FLAC) flac() else emptyList()
            moov = if (kind == AudioKind.M4A) movie() else null
            hasCover = when (kind) {
                AudioKind.FLAC -> blocks.any { it.name == PICTURE }
                AudioKind.M4A -> moov?.let { children(load(it)).items() }.orEmpty().any { it.name == "covr" }
                AudioKind.MP3, AudioKind.AAC -> frames.any { it.name == "APIC" }
                else -> false
            }
        } catch (error: Throwable) { channel.close(); throw error }
    }

    override fun close() = channel.close()

    /** [check] is asked now and then whether to go on; it throws to stop. */
    fun write(tags: SongTags, out: OutputStream, check: () -> Unit = {}) {
        when (kind) {
            AudioKind.MP3, AudioKind.AAC -> { out.write(id3(tags)); copy(start, bytes.size, out, check) }
            AudioKind.FLAC -> { out.write(flac(tags)); copy(sound, bytes.size, out, check) }
            AudioKind.M4A -> {
                val old = moov; val fresh = old?.let { movie(it, tags) }
                if (old == null || fresh == null) copy(0, bytes.size, out, check)
                else { copy(0, old.from, out, check); out.write(fresh); copy(old.to, bytes.size, out, check) }
            }
            else -> copy(0, bytes.size, out, check)
        }
    }

    private fun copy(from: Long, to: Long, out: OutputStream, check: () -> Unit) {
        val buffer = ByteBuffer.allocate(1 shl 16)
        var at = from
        while (at < to) {
            check()
            buffer.clear(); buffer.limit(minOf(buffer.capacity().toLong(), to - at).toInt())
            val n = channel.read(buffer, at)
            if (n <= 0) throw IOException("The file ends early")
            out.write(buffer.array(), 0, n); at += n
        }
    }

    private fun kindOf(): AudioKind {
        val head = bytes.read(start, 16) ?: throw IOException("Not a song")
        return when {
            head.tag(0) == "fLaC" -> AudioKind.FLAC
            head.tag(0) == "OggS" -> AudioKind.OGG
            head.tag(0) == "RIFF" -> AudioKind.WAV
            head.tag(0) == "MAC " -> AudioKind.APE
            head.tag(4) == "ftyp" -> AudioKind.M4A
            head.be(0) == 0x1A45DFA3L -> AudioKind.MATROSKA
            head.at(0) == 0xFF && head.at(1) and 0xF6 == 0xF0 -> AudioKind.AAC
            else -> AudioKind.MP3
        }
    }

    // ---------- ID3v2 ----------

    // Written as version 2.4 with every text in UTF-8. A title like "25°C" in two-byte text (what 2.3 has) is taken by
    // Android for one-byte text of some old Chinese code, and the other texts of the song with it.

    /** Takes the frames of the tag in front, gives the place behind it. A tag of an old or unusual make is not kept. */
    private fun id3(): Long {
        var at = 0L
        while (true) {
            val head = bytes.read(at, 10) ?: return at
            if (head.tag(0, 3) != "ID3") return at
            val size = head.syncSafe(6); val flags = head.at(5)
            if (at == 0L && head.at(3) in 3..4 && flags == 0 && size <= LARGEST) bytes.read(10, size.toInt())?.let { body ->
                val old = head.at(3) == 3
                var p = 0
                while (p + 10 <= body.size) {
                    val name = body.tag(p)
                    if (!name.all { it in 'A'..'Z' || it in '0'..'9' }) break
                    val n = if (old) body.be(p + 4) else body.syncSafe(p + 4)
                    if (n <= 0 || p + 10 + n > body.size) break
                    val end = p + 10 + n.toInt()
                    // packed, locked or stuffed ones are left behind
                    if (body.at(p + 9) and (if (old) 0xE0 else 0x4F) == 0) (if (old) renamed(name) else name)?.let {
                        val data = body.copyOfRange(p + 10, end)
                        frames += Part(it, if (it[0] == 'T') utf8(data) else data)
                    }
                    p = end
                }
            }
            at += 10 + size + if (head.at(3) == 4 && flags and 0x10 != 0) 10 else 0
        }
    }

    /** What 2.4 calls a frame of 2.3, null for one it has no more. */
    private fun renamed(name: String) = when (name) {
        "TYER" -> "TDRC"; "TORY" -> "TDOR"; "IPLS" -> "TIPL"
        "TDAT", "TIME", "TRDA", "TSIZ", "EQUA", "RVAD" -> null
        else -> name
    }
    private fun utf8(text: ByteArray) = if (text[0] == UTF8) text else
        byteArrayOf(UTF8) + textOf(text.at(0), text.copyOfRange(1, text.size)).replace("\uFEFF", "").trimEnd('\u0000').toByteArray()

    private fun id3(tags: SongTags): ByteArray {
        val ours = listOfNotNull(
            text("TIT2", tags.title), text("TPE1", tags.artist), tags.album?.let { text("TALB", it) },
            // the language, and nothing to say what it is
            tags.lyrics?.let { Part("USLT", byteArrayOf(UTF8) + "und".toByteArray() + byteArrayOf(0) + it.toByteArray()) },
            tags.cover?.let { Part("APIC", byteArrayOf(0) + mime(it).toByteArray() + byteArrayOf(0, FRONT, 0) + it) })
        val replaced = ours.mapTo(HashSet(), Part::name)
        val body = (frames.filter { it.name !in replaced } + ours).fold(ByteArrayOutputStream()) { all, part ->
            all.apply { write(part.name.toByteArray()); write(safe(part.data.size)); write(ByteArray(2)); write(part.data) }
        }
        // some room for a program that changes the tag later
        body.write(ByteArray(1024))
        return "ID3".toByteArray() + byteArrayOf(4, 0, 0) + safe(body.size()) + body.toByteArray()
    }
    private fun text(name: String, value: String) = Part(name, byteArrayOf(UTF8) + value.toByteArray())

    // ---------- FLAC ----------

    private fun flac(): List<Part> {
        val found = ArrayList<Part>()
        var at = start + 4
        while (true) {
            val head = bytes.read(at, 4) ?: throw IOException("Broken FLAC")
            val size = head.be(1, 3).toInt()
            found += Part((head.at(0) and 127).toString(), bytes.read(at + 4, size) ?: throw IOException("Broken FLAC"))
            at += 4 + size
            if (head.at(0) and 128 != 0) break
        }
        sound = at
        return found
    }

    private fun flac(tags: SongTags): ByteArray {
        val old = blocks.find { it.name == COMMENTS }?.data
        val kept = blocks.filter { it.name != COMMENTS && it.name != PADDING && (it.name != PICTURE || tags.cover == null) }
        val all = kept + Part(COMMENTS, comments(old, tags)) +
            listOfNotNull(tags.cover?.takeIf { it.size < 0xFFFF00 }?.let { Part(PICTURE, picture(it)) }) + Part(PADDING, ByteArray(1024))
        return ByteArrayOutputStream().apply {
            write("fLaC".toByteArray())
            all.forEachIndexed { i, part ->
                write(part.name.toInt() or if (i == all.lastIndex) 128 else 0); write(be(part.data.size, 3)); write(part.data)
            }
        }.toByteArray()
    }

    private fun comments(old: ByteArray?, tags: SongTags): ByteArray {
        var maker = "Monaria".toByteArray()
        val fields = ArrayList<ByteArray>()
        val ours = buildList {
            add("TITLE" to tags.title); tags.artists.forEach { add("ARTIST" to it) }
            tags.album?.let { add("ALBUM" to it) }; tags.lyrics?.let { add("LYRICS" to it) }
        }
        val replaced = ours.mapTo(HashSet()) { it.first }.apply { if ("LYRICS" in this) add("UNSYNCEDLYRICS") }
        if (old != null) runCatching {
            var at = 4 + old.le(0).toInt()
            maker = old.copyOfRange(4, at)
            val count = old.le(at); at += 4
            for (i in 0 until count) {
                val size = old.le(at).toInt(); at += 4
                val field = old.copyOfRange(at, at + size); at += size
                if (String(field, 0, minOf(size, 64), Charsets.ISO_8859_1).substringBefore('=').uppercase() !in replaced) fields += field
            }
        }
        ours.mapTo(fields) { (name, value) -> "$name=$value".toByteArray() }
        return ByteArrayOutputStream().apply {
            write(le(maker.size)); write(maker); write(le(fields.size))
            for (field in fields) { write(le(field.size)); write(field) }
        }.toByteArray()
    }

    private fun picture(cover: ByteArray): ByteArray {
        val mime = mime(cover).toByteArray(); val (width, height) = sizeOf(cover)
        return be(FRONT.toInt()) + be(mime.size) + mime + be(0) + be(width) + be(height) + be(24) + be(0) + be(cover.size) + cover
    }

    // ---------- MP4 ----------

    private class Box(val name: String, val from: Long, val to: Long)

    /** The atom with the tags, or null where the places of the sound could not be put right afterwards. */
    private fun movie(): Box? {
        val top = ArrayList<Box>()
        var at = 0L
        while (at + 8 <= bytes.size) {
            val head = bytes.read(at, 8) ?: break
            val size = when (val n = head.be(0)) { 0L -> bytes.size - at; 1L -> bytes.read(at + 8, 8)?.be(0, 8) ?: return null; else -> n }
            if (size < 8 || at + size > bytes.size) return null
            top += Box(head.tag(4), at, at + size); at += size
        }
        // in pieces, each with places of its own
        if (top.any { it.name == "moof" }) return null
        return top.singleOrNull { it.name == "moov" }?.takeIf { it.to - it.from <= LARGEST }
    }

    private fun load(box: Box) = bytes.read(box.from, (box.to - box.from).toInt()) ?: throw IOException("Broken MP4")

    private fun children(box: ByteArray, skip: Int = 8): List<Part> {
        val found = ArrayList<Part>()
        var at = skip
        while (at + 8 <= box.size) {
            val size = box.be(at)
            if (size < 8 || at + size > box.size) break
            found += Part(box.tag(at + 4), box.copyOfRange(at, at + size.toInt())); at += size.toInt()
        }
        return found
    }
    /** (QuickTime writes this one without the four bytes of version and flags.) */
    private fun inMeta(meta: ByteArray) = children(meta, if (meta.tag(12) == "hdlr") 8 else 12)
    private fun List<Part>.items() = find { it.name == "udta" }?.let { children(it.data) }?.find { it.name == "meta" }
        ?.let { inMeta(it.data) }?.find { it.name == "ilst" }?.let { children(it.data) }.orEmpty()

    private fun box(name: String, vararg inside: ByteArray): ByteArray =
        be(8 + inside.sumOf { it.size }) + name.toByteArray(Charsets.ISO_8859_1) + inside.fold(ByteArrayOutputStream()) { all, part -> all.apply { write(part) } }.toByteArray()
    private fun box(name: String, parts: List<Part>, vararg first: ByteArray) = box(name, *first, *parts.map(Part::data).toTypedArray())
    private fun item(name: String, type: Int, value: ByteArray) = Part(name, box(name, box("data", be(type), be(0), value)))

    private fun movie(old: Box, tags: SongTags): ByteArray? {
        val all = children(load(old))
        if (all.none { it.name == "trak" }) return null
        val ours = listOfNotNull(
            item("©nam", 1, tags.title.toByteArray()), item("©ART", 1, tags.artist.toByteArray()),
            tags.album?.let { item("©alb", 1, it.toByteArray()) }, tags.lyrics?.let { item("©lyr", 1, it.toByteArray()) },
            tags.cover?.let { item("covr", if (mime(it) == "image/png") 14 else 13, it) })
        val replaced = ours.mapTo(HashSet(), Part::name)
        val list = box("ilst", all.items().filter { it.name !in replaced } + ours)
        val data = all.find { it.name == "udta" }?.let { children(it.data) }.orEmpty()
        val handler = box("hdlr", be(0), be(0), "mdirappl".toByteArray(), ByteArray(9))
        val meta = data.find { it.name == "meta" }?.let { inMeta(it.data) }.orEmpty().filter { it.name != "ilst" && it.name != "free" && it.name != "hdlr" }
        val fresh = box("moov", all.filter { it.name != "udta" } +
            Part("udta", box("udta", data.filter { it.name != "meta" } + Part("meta", box("meta", be(0), handler, *meta.map(Part::data).toTypedArray(), list)))))
        // the sound behind this atom has moved by as much as it has grown
        val moved = fresh.size - (old.to - old.from)
        return if (moveChunks(fresh, 8, fresh.size, old.from, moved)) fresh else null
    }

    private fun moveChunks(box: ByteArray, from: Int, to: Int, behind: Long, by: Long): Boolean {
        var at = from
        while (at + 8 <= to) {
            val size = box.be(at).toInt()
            if (size < 8 || at + size > to) return false
            when (val name = box.tag(at + 4)) {
                "trak", "mdia", "minf", "stbl" -> if (!moveChunks(box, at + 8, at + size, behind, by)) return false
                "stco", "co64" -> {
                    val wide = if (name == "co64") 8 else 4
                    val count = box.be(at + 12)
                    if (16 + count * wide > size) return false
                    for (i in 0 until count.toInt()) {
                        val place = at + 16 + i * wide; val old = box.be(place, wide)
                        if (old <= behind) continue
                        val new = old + by
                        if (wide == 4 && new > 0xFFFFFFFFL) return false
                        for (k in 0 until wide) box[place + k] = (new shr (wide - 1 - k) * 8).toByte()
                    }
                }
            }
            at += size
        }
        return true
    }

    private companion object {
        const val COMMENTS = "4"
        const val PICTURE = "6"
        const val PADDING = "1"
        const val FRONT: Byte = 3
        const val UTF8: Byte = 3
        const val LARGEST = 64L shl 20

        fun be(n: Int, size: Int = 4) = ByteArray(size) { (n shr (size - 1 - it) * 8).toByte() }
        fun le(n: Int) = be(n).reversedArray()
        fun safe(n: Int) = ByteArray(4) { (n shr (3 - it) * 7 and 127).toByte() }
        fun mime(cover: ByteArray) = if (cover.tag(1, 3) == "PNG") "image/png" else "image/jpeg"

        /** Width and height out of the head of a PNG or JPEG. */
        fun sizeOf(cover: ByteArray): Pair<Int, Int> = runCatching {
            if (cover.tag(1, 3) == "PNG") return@runCatching cover.be(16).toInt() to cover.be(20).toInt()
            var at = 2
            while (cover.at(at) == 0xFF) {
                val mark = cover.at(at + 1)
                // a frame's head: every C0…CF but the three that are tables
                if (mark in 0xC0..0xCF && mark != 0xC4 && mark != 0xC8 && mark != 0xCC) return@runCatching cover.be(at + 7, 2).toInt() to cover.be(at + 5, 2).toInt()
                at += 2 + cover.be(at + 2, 2).toInt()
            }
            0 to 0
        }.getOrDefault(0 to 0)
    }
}
