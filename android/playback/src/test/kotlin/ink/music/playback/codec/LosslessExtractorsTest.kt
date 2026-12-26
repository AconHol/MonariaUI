package ink.music.playback.codec

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LosslessExtractorsTest {
    private class Sample(val timeUs: Long, val key: Boolean, val data: ByteArray)

    /** Reads a file from memory the way the player does, places to go to included. */
    private class Reading(val file: ByteArray, val extractor: Extractor) : ExtractorOutput, TrackOutput {
        val samples = ArrayList<Sample>(); var format: Format? = null; var map: SeekMap? = null
        private var bytes = ByteArrayOutputStream()
        init { extractor.init(this) }
        private fun input(at: Long): DefaultExtractorInput {
            var from = at.toInt()
            return DefaultExtractorInput(DataReader { target, offset, length ->
                // short reads, as from a network
                if (from >= file.size) C.RESULT_END_OF_INPUT else minOf(length, file.size - from, 1000).also { file.copyInto(target, offset, from, from + it); from += it }
            }, at, file.size.toLong())
        }
        fun sniff() = try { extractor.sniff(input(0)) } catch (_: java.io.EOFException) { false }
        fun run(at: Long = 0, most: Int = Int.MAX_VALUE) {
            var input = input(at); val holder = PositionHolder()
            while (samples.size < most) when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> return
                Extractor.RESULT_SEEK -> input = input(holder.position)
            }
        }
        fun goTo(timeUs: Long) { samples.clear(); val at = map!!.getSeekPoints(timeUs).first.position; extractor.seek(at, timeUs); run(at) }
        override fun track(id: Int, type: Int) = this
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { map = seekMap }
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("not used")
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { ByteArray(length).also { data.readBytes(it, 0, length); bytes.write(it) } }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            assertEquals(size, bytes.size()); samples += Sample(timeUs, flags and C.BUFFER_FLAG_KEY_FRAME != 0, bytes.toByteArray()); bytes = ByteArrayOutputStream()
        }
    }

    // ---------- APE ----------

    private class ApeFile(val bytes: ByteArray, val starts: List<Int>, val end: Int)

    /** A file with [sizes] bytes of noise as its frames, [blocks] samples each and [last] in the last one. */
    private fun ape(sizes: List<Int>, blocks: Int = 73_728, last: Int = 5000, front: ByteArray = ByteArray(0), version: Int = 3990, level: Int = 2000, flags: Int = 0, bits: Int = 16, tail: Int = 0): ApeFile {
        val head = ByteBuffer.allocate(76 + sizes.size * 4 + 44).order(ByteOrder.LITTLE_ENDIAN)
        head.put("MAC ".toByteArray()).putShort(version.toShort()).putShort(0).putInt(52).putInt(24).putInt(sizes.size * 4).putInt(44).putInt(sizes.sum()).putInt(0).putInt(tail)
        head.position(52)
        head.putShort(level.toShort()).putShort(flags.toShort()).putInt(blocks).putInt(last).putInt(sizes.size).putShort(bits.toShort()).putShort(2).putInt(44_100)
        val starts = sizes.runningFold(head.capacity()) { at, n -> at + n }
        starts.dropLast(1).forEach(head::putInt)
        val all = front + head.array() + Random(7).nextBytes(sizes.sum()) + ByteArray(tail)
        return ApeFile(all, starts.dropLast(1).map { it + front.size }, front.size + starts.last())
    }

    private fun check(file: ApeFile, reading: Reading, firstFrame: Int, blocks: Int = 73_728, last: Int = 5000) {
        val frames = ArrayList<MutableList<Sample>>()
        for (s in reading.samples) { if (s.key) frames += ArrayList<Sample>(); frames.last() += s }
        assertEquals(file.starts.size - firstFrame, frames.size)
        frames.forEachIndexed { i, pieces ->
            val frame = i + firstFrame; val own = if (frame == file.starts.lastIndex) last else blocks
            val skip = (file.starts[frame] - file.starts[0]) and 3
            var told = 0
            val data = pieces.flatMapIndexed { n, piece ->
                val b = ByteBuffer.wrap(piece.data).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(if (n == 0) own else 0, b.getInt())
                assertEquals((frame * blocks.toLong() + told) * 1_000_000 / 44_100, piece.timeUs)
                val target = b.getInt(); assertTrue(target in told..own); told = target
                assertEquals((if (n == pieces.lastIndex) 1 else 0) or (skip shl 1), b.getInt())
                assertTrue(piece.data.size <= reading.format!!.maxInputSize)
                piece.data.drop(12)
            }.toByteArray()
            assertEquals(own, told)
            // from the word in which the frame starts to past the word in which it ends
            val from = file.starts[frame] - skip
            val end = file.starts.getOrNull(frame + 1) ?: file.end
            assertArrayEquals(file.bytes.copyOfRange(from, from + data.size), data)
            assertTrue("frame $frame", from + data.size >= end && (from + data.size == file.end || from + data.size >= end + 4))
        }
    }

    @Test
    fun apeFramesComeOutWholeInPieces() {
        val id3 = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 2, 5) + ByteArray(261)
        for (front in listOf(ByteArray(0), id3)) for (sizes in listOf(listOf(150_001, 149_998, 90_003, 20_000), listOf(13, 9, 14, 11, 40_000, 9), listOf(70_000))) {
            val file = ape(sizes, front = front, tail = 200)
            val reading = Reading(file.bytes, ApeExtractor())
            assertTrue(reading.sniff())
            reading.run()
            assertEquals(APE_FRAMES, reading.format!!.sampleMimeType)
            assertEquals(((sizes.size - 1L) * 73_728 + 5000) * 1_000_000 / 44_100, reading.map!!.durationUs)
            check(file, reading, 0)
            // to every frame, from anywhere
            for (frame in sizes.indices.reversed()) {
                reading.goTo((frame * 73_728L + 4000) * 1_000_000 / 44_100)
                check(file, reading, frame)
            }
        }
    }

    @Test
    fun longApeFramesAreCutIntoQuarterSeconds() {
        val file = ape(listOf(300, 2_000_000, 300), blocks = 1_179_648, level = 5000)
        val reading = Reading(file.bytes, ApeExtractor()).apply { run() }
        check(file, reading, 0, 1_179_648)
        val times = reading.samples.map { it.timeUs }
        assertTrue(times.zipWithNext().all { (a, b) -> b - a in 0..251_000 })
    }

    @Test
    fun aCutOffApeFileEndsQuietly() {
        val file = ape(listOf(100_000, 100_000))
        val reading = Reading(file.bytes.copyOf(150_000), ApeExtractor()).apply { run() }
        assertEquals(2, reading.samples.count { it.key })
    }

    @Test
    fun unknownKindsOfApeAreLeftAlone() {
        for (file in listOf(ape(listOf(100), version = 3970), ape(listOf(100), flags = 1 shl 12), ape(listOf(100), level = 6000), ape(listOf(100), last = 80_000), ape(listOf(100), bits = 20)))
            assertFalse(Reading(file.bytes, ApeExtractor()).sniff())
        assertNull(ApeHeader.unpack(ByteArray(3)))
        val h = checkNotNull(ApeHeader.of(3990, ape(listOf(100)).bytes.copyOfRange(52, 76)))
        assertArrayEquals(h.pack(), checkNotNull(ApeHeader.unpack(h.pack())).pack())
    }

    // ---------- AIFF ----------

    private fun aiff(type: String?, bits: Int, channels: Int, rate: Int, frames: Int, data: ByteArray, told: Int = data.size, before: ByteArray = ByteArray(0)): ByteArray {
        val comm = ByteBuffer.allocate(if (type == null) 18 else 24).putShort(channels.toShort()).putInt(frames).putShort(bits.toShort())
            .putShort((16383 + 31 - Integer.numberOfLeadingZeros(rate)).toShort()).putLong(rate.toLong() shl (32 + Integer.numberOfLeadingZeros(rate)))
        if (type != null) comm.put(type.toByteArray())
        fun chunk(name: String, body: ByteArray, size: Int = body.size) = name.toByteArray() + ByteBuffer.allocate(4).putInt(size).array() + body + ByteArray(body.size and 1)
        return "FORM".toByteArray() + ByteArray(4) + (if (type == null) "AIFF" else "AIFC").toByteArray() + before + chunk("COMM", comm.array()) +
            chunk("NAME", "abc".toByteArray()) + chunk("SSND", ByteArray(8) + data, told + 8)
    }

    private fun Reading.all() = samples.fold(ByteArray(0)) { all, s -> all + s.data }
    private fun le(vararg v: Short) = ByteBuffer.allocate(v.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach(b::putShort) }.array()

    @Test
    fun aiffSamplesComeOutAsPcm() {
        val noise = Random(3).nextBytes(48_000)
        fun swapped(n: Int) = noise.asList().chunked(n).flatMap { it.reversed() }.toByteArray()
        fun read(type: String?, bits: Int, channels: Int, data: ByteArray): Reading {
            val size = when (type) { "ulaw", "alaw", "raw " -> 1; "fl64" -> 8; "fl32" -> 4; else -> (bits + 7) / 8 }
            return Reading(aiff(type, bits, channels, 44_100, data.size / size / channels, data), AiffExtractor()).apply { assertTrue(sniff()); run() }
        }
        for ((kind, want) in listOf(
            Triple(null as String?, 16, 2) to swapped(2), Triple("NONE", 24, 2) to swapped(3), Triple("in24", 24, 1) to swapped(3), Triple(null, 32, 2) to swapped(4), Triple("twos", 16, 1) to swapped(2),
            Triple("sowt", 16, 2) to noise, Triple("fl32", 32, 2) to swapped(4), Triple("FL32", 32, 1) to swapped(4),
        )) assertArrayEquals("$kind", want, read(kind.first, kind.second, kind.third, noise).all())
        assertEquals(C.ENCODING_PCM_FLOAT, read("fl32", 32, 2, noise).format!!.pcmEncoding)
        assertEquals(C.ENCODING_PCM_24BIT, read(null, 20, 2, noise).format!!.pcmEncoding)
        assertArrayEquals(le(0x7F00, -0x8000, 0x100), read(null, 8, 1, byteArrayOf(127, -128, 1)).all())
        assertArrayEquals(le(-0x8000, 0, 0x7F00), read("raw ", 8, 1, byteArrayOf(0, -128, -1)).all())
        // the ends and the middle of both curves (G.711)
        assertArrayEquals(le(-32124, 0, 32124, 0, -8), read("ulaw", 16, 1, byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte(), 0x7E)).all())
        assertArrayEquals(le(-32256, 32256, -8, 8), read("alaw", 16, 1, byteArrayOf(0x2A, 0xAA.toByte(), 0x55, 0xD5.toByte())).all())
        val double = ByteBuffer.allocate(16).putDouble(0.5).putDouble(-1.0).array()
        assertArrayEquals(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(.5f).putFloat(-1f).array(), read("fl64", 64, 1, double).all())
    }

    @Test
    fun aiffGoesToAnyPlaceAndStopsAtTheEnd() {
        val noise = Random(3).nextBytes(400_000)
        val reading = Reading(aiff(null, 16, 2, 44_100, 100_000, noise), AiffExtractor()).apply { run() }
        assertEquals(100_000L * 1_000_000 / 44_100, reading.map!!.durationUs)
        reading.goTo(1_000_000)
        assertEquals(1_000_000L, reading.samples[0].timeUs)
        reading.goTo(345_678); assertEquals(345_678L, reading.samples[0].timeUs); assertEquals((100_000 - 15_244) * 4, reading.all().size)
        reading.goTo(1_000_000)
        assertEquals((100_000 - 44_100) * 4, reading.all().size)
        // a file that was cut off, and one that says nothing of its length
        assertEquals(100_000, Reading(aiff(null, 16, 2, 44_100, 100_000, noise.copyOf(100_002), noise.size), AiffExtractor()).apply { run() }.all().size)
        assertEquals(400_000, Reading(aiff(null, 16, 2, 44_100, 0, noise, -8), AiffExtractor()).apply { run() }.all().size)
    }

    // ---------- the others ----------

    @Test
    fun knownFormatsStayWithTheirOwnReaders() {
        val usual = DefaultExtractorsFactory(); val ours = LosslessExtractors()
        for (name in listOf("a.mp3", "a.flac", "a.m4a", "a.wav", "a", "a.ape")) {
            val uri = Uri.parse("file:///$name")
            val then = usual.createExtractors(uri, emptyMap()).map { it.javaClass }
            assertEquals(then + listOf(ApeExtractor::class.java, AiffExtractor::class.java), ours.createExtractors(uri, emptyMap()).map { it.javaClass })
        }
        for (head in listOf("RIFF\u0000\u0000\u0000\u0000WAVEfmt ", "fLaC", "OggS", "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0001 \u00FF\u00FB", "FORM\u0000\u0000\u0000\u00008SVX", ""))
            for (e in listOf(ApeExtractor(), AiffExtractor())) assertFalse(Reading(head.toByteArray(Charsets.ISO_8859_1) + ByteArray(if (head == "") 0 else 100), e).sniff())
    }

    @Test
    fun alacNumbers() {
        val plain = ByteBuffer.allocate(24).putInt(4096).put(0).put(24).put(40).put(10).put(14).put(6).putShort(255).putInt(0).putInt(0).putInt(96_000).array()
        val boxed = ByteArray(24) { if (it in 4..7) "frma"[it - 4].code.toByte() else if (it in 16..19) "alac"[it - 16].code.toByte() else 0 } + plain
        for (data in listOf(plain, boxed)) assertNotNull(AlacHeader.of(data)!!.takeIf { it.frameLength == 4096 && it.bits == 24 && it.channels == 6 && it.rate == 96_000 && it.kb == 14 })
        for ((at, value) in listOf(4 to 1, 5 to 28, 8 to 0, 9 to 9, 0 to 1)) assertNull(AlacHeader.of(plain.copyOf().also { it[at] = value.toByte() }))
        assertNull(AlacHeader.of(plain.copyOf(20)))
        assertEquals(MimeTypes.AUDIO_ALAC, "audio/alac")
    }
}
