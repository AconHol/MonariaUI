package ink.music.playback.codec

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The formats of Media3, and behind them (only for files that none of those knows) APE and AIFF. */
@OptIn(UnstableApi::class)
internal class LosslessExtractors : ExtractorsFactory {
    private val usual = DefaultExtractorsFactory()
    override fun createExtractors(): Array<Extractor> = arrayOf(*usual.createExtractors(), ApeExtractor(), AiffExtractor())
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        arrayOf(*usual.createExtractors(uri, responseHeaders), ApeExtractor(), AiffExtractor())
}

/** The type of the pieces that [ApeExtractor] makes and [ApeStream] takes. */
internal const val APE_FRAMES = "audio/x-monaria-ape"

private fun ByteArray.tag(at: Int, size: Int = 4) = String(this, at, size, Charsets.ISO_8859_1)

/** The length of the ID3 tags in front of the file. Only peeks. */
@OptIn(UnstableApi::class)
private fun ExtractorInput.tagsInFront(): Int {
    val head = ByteArray(10)
    var at = 0
    while (true) {
        resetPeekPosition(); advancePeekPosition(at)
        if (!peekFully(head, 0, 10, true) || head.tag(0, 3) != "ID3") break
        val size = (6..9).fold(0) { all, i -> all shl 7 or (head[i].toInt() and 0x7F) }
        at += 10 + size + if (head[3].toInt() == 4 && head[5].toInt() and 0x10 != 0) 10 else 0
    }
    resetPeekPosition()
    return at
}

/**
 * Monkey's Audio from version 3.99 on. A frame is long (1.7 to 27 seconds), so it goes out in pieces of about a quarter
 * of a second: 12 bytes (its samples per channel, only in the first piece; how many of them are to be out after this
 * piece; whether it is the last one, and how many bytes come before the frame), then its share of the bytes.
 */
@OptIn(UnstableApi::class)
internal class ApeExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var header: ApeHeader? = null
    private var starts = LongArray(0)
    private var end = 0L
    private var frame = 0
    private var piece = 0
    /** The last bytes read: the first ones of the next frame are among them. */
    private var recent = ByteArray(0)

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun sniff(input: ExtractorInput): Boolean {
        val at = input.tagsInFront()
        val head = ByteArray(DESCRIPTOR)
        input.advancePeekPosition(at)
        if (!input.peekFully(head, 0, DESCRIPTOR, true) || head.tag(0) != "MAC ") return false
        val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val more = b.getInt(8) - DESCRIPTOR
        if (more !in 0..MOST_HEADER || b.getInt(12) < HEADER) return false
        input.advancePeekPosition(more)
        val info = ByteArray(HEADER)
        input.peekFully(info, 0, HEADER)
        return ApeHeader.of(b.getShort(4).toInt() and 0xFFFF, info) != null
    }

    override fun seek(position: Long, timeUs: Long) {
        frame = header?.let { frameAt(it, timeUs) } ?: 0
        piece = 0
        recent = ByteArray(0)
    }

    override fun release() {}

    private fun frameAt(h: ApeHeader, timeUs: Long) = (timeUs * h.rate / 1_000_000 / h.blocks).coerceIn(0, h.frames - 1L).toInt()

    /** Frames start on any byte, but their bytes are kept in words counted from the first frame. */
    private fun skipOf(frame: Int) = ((starts[frame] - starts[0]) and 3).toInt()
    private fun from(frame: Int) = starts[frame] - skipOf(frame)
    private fun to(frame: Int) = if (frame + 1 >= starts.size) end else minOf(starts[0] + ((starts[frame + 1] - starts[0] + 3) and 3L.inv()) + 4, end)

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val h = header ?: run { start(input); return Extractor.RESULT_CONTINUE }
        if (frame >= h.frames) return Extractor.RESULT_END_OF_INPUT
        val from = from(frame); val size = to(frame) - from
        if (size !in 1..MOST_FRAME) return Extractor.RESULT_END_OF_INPUT
        val blocks = if (frame == h.frames - 1) h.lastBlocks else h.blocks
        val pieces = maxOf((size + PIECE - 1) / PIECE, (blocks + h.rate / 4L - 1) / maxOf(h.rate / 4, 1), 1)
        val a = from + size * piece / pieces; val z = from + size * (piece + 1) / pieces
        val known = (input.position - a).toInt()
        if (input.position < a || known > recent.size) {
            recent = ByteArray(0)
            if (a - input.position in 1..NEAR) { input.skipFully((a - input.position).toInt()); return Extractor.RESULT_CONTINUE }
            seekPosition.position = a
            return Extractor.RESULT_SEEK
        }
        val out = ByteArray(12 + (z - a).toInt())
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(if (piece == 0) blocks else 0).putInt((blocks * (piece + 1L) / pieces).toInt())
            .putInt((if (piece + 1L == pieces) 1 else 0) or (skipOf(frame) shl 1))
        val old = minOf(known, out.size - 12)
        recent.copyInto(out, 12, recent.size - known, recent.size - known + old)
        try { input.readFully(out, 12 + old, out.size - 12 - old) } catch (_: EOFException) { return Extractor.RESULT_END_OF_INPUT }
        recent = (recent + out.copyOfRange(maxOf(12 + old, out.size - KEPT), out.size)).let { it.copyOfRange(maxOf(it.size - KEPT, 0), it.size) }
        track.sampleData(ParsableByteArray(out), out.size)
        track.sampleMetadata(h.timeOf(frame.toLong() * h.blocks + blocks.toLong() * piece / pieces), if (piece == 0) C.BUFFER_FLAG_KEY_FRAME else 0, out.size, 0, null)
        if (++piece >= pieces) { piece = 0; frame++ }
        return Extractor.RESULT_CONTINUE
    }

    private fun start(input: ExtractorInput) {
        val at = input.tagsInFront()
        input.skipFully(at)
        fun read(size: Int) = ByteArray(size).also { input.readFully(it, 0, size) }.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
        fun ByteBuffer.long(i: Int) = getInt(i).toLong() and 0xFFFFFFFFL
        val b = read(DESCRIPTOR)
        val descriptor = b.long(8); val headerBytes = b.long(12); val table = b.long(16)
        if (descriptor - DESCRIPTOR !in 0..MOST_HEADER || headerBytes !in HEADER..MOST_HEADER) throw ParserException.createForMalformedContainer("APE header", null)
        input.skipFully((descriptor - DESCRIPTOR).toInt())
        val h = ApeHeader.of(b.getShort(4).toInt() and 0xFFFF, read(HEADER).array()) ?: throw ParserException.createForUnsupportedContainerFeature("APE kind")
        if (table / 4 < h.frames) throw ParserException.createForMalformedContainer("APE seek table", null)
        input.skipFully((headerBytes - HEADER).toInt())
        val places = read(h.frames * 4)
        var high = 0L
        starts = LongArray(h.frames)
        for (i in 0 until h.frames) {
            // the table has 32 bits per place: past 4 GB they start again
            if (i > 0 && places.long(i * 4) + high < starts[i - 1] - at) high += 1L shl 32
            starts[i] = at + places.long(i * 4) + high
        }
        end = at + descriptor + headerBytes + table + b.long(20) + (b.long(28) shl 32 or b.long(24))
        if (input.length != C.LENGTH_UNSET.toLong()) end = minOf(end, input.length)
        header = h
        val seconds = maxOf(h.total / h.rate, 1)
        track.format(Format.Builder().setContainerMimeType("audio/x-ape").setSampleMimeType(APE_FRAMES).setSampleRate(h.rate).setChannelCount(h.channels)
            .setAverageBitrate(((end - starts[0]) * 8 / seconds).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
            .setMaxInputSize(PIECE + 64).setInitializationData(listOf(h.pack())).build())
        output.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = h.timeOf(h.total)
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val i = frameAt(h, timeUs)
                val here = SeekPoint(h.timeOf(i.toLong() * h.blocks), from(i))
                return if (here.timeUs >= timeUs || i + 1 >= h.frames) SeekMap.SeekPoints(here)
                else SeekMap.SeekPoints(here, SeekPoint(h.timeOf((i + 1L) * h.blocks), from(i + 1)))
            }
        })
    }

    private companion object {
        const val DESCRIPTOR = 52
        const val HEADER = 24
        const val MOST_HEADER = 1 shl 16
        const val MOST_FRAME = 48L shl 20
        const val PIECE = 32 shl 10
        const val NEAR = 1L shl 18
        const val KEPT = 16
    }
}

/** AIFF and AIFC with plain samples (also floating point and the two telephone curves), which come out as PCM. */
@OptIn(UnstableApi::class)
internal class AiffExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var kind: Kind? = null
    private var rate = 0
    private var frameBytes = 0
    private var data = 0L
    private var frames = 0L
    private var done = 0L
    /** The place the player was sent to, and its time: counting from there, the first samples are not too early for it. */
    private var from = 0L
    private var fromUs = 0L

    /** [size]: the bytes of a sample in the file; [encoding] and [outSize]: what comes out. */
    private enum class Kind(val size: Int, val encoding: Int, val outSize: Int) {
        BIG8(1, C.ENCODING_PCM_16BIT, 2), BIG16(2, C.ENCODING_PCM_16BIT, 2), BIG24(3, C.ENCODING_PCM_24BIT, 3), BIG32(4, C.ENCODING_PCM_32BIT, 4),
        LITTLE16(2, C.ENCODING_PCM_16BIT, 2), LITTLE24(3, C.ENCODING_PCM_24BIT, 3), LITTLE32(4, C.ENCODING_PCM_32BIT, 4),
        UNSIGNED8(1, C.ENCODING_PCM_16BIT, 2), FLOAT(4, C.ENCODING_PCM_FLOAT, 4), DOUBLE(8, C.ENCODING_PCM_FLOAT, 4),
        MU_LAW(1, C.ENCODING_PCM_16BIT, 2), A_LAW(1, C.ENCODING_PCM_16BIT, 2),
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun sniff(input: ExtractorInput): Boolean {
        val head = ByteArray(12)
        input.advancePeekPosition(input.tagsInFront())
        return input.peekFully(head, 0, 12, true) && head.tag(0) == "FORM" && (head.tag(8) == "AIFF" || head.tag(8) == "AIFC")
    }

    override fun seek(position: Long, timeUs: Long) {
        if (kind == null) return
        done = ((position - data) / frameBytes).coerceIn(0, frames)
        from = done; fromUs = if (done == 0L) 0 else timeUs
    }
    override fun release() {}

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val k = kind ?: run { start(input); return Extractor.RESULT_CONTINUE }
        if (done >= frames) return Extractor.RESULT_END_OF_INPUT
        val raw = ByteArray(minOf(frames - done, maxOf(rate / 10, 1).toLong()).toInt() * frameBytes)
        var got = 0
        while (got < raw.size) { val n = input.read(raw, got, raw.size - got); if (n == C.RESULT_END_OF_INPUT) break; got += n }
        val whole = got / frameBytes
        if (whole == 0) return Extractor.RESULT_END_OF_INPUT
        val out = convert(k, raw, whole * frameBytes / k.size)
        track.sampleData(ParsableByteArray(out), out.size)
        track.sampleMetadata(fromUs + (done - from) * 1_000_000 / rate, C.BUFFER_FLAG_KEY_FRAME, out.size, 0, null)
        done += whole
        return Extractor.RESULT_CONTINUE
    }

    private fun convert(kind: Kind, raw: ByteArray, samples: Int): ByteArray {
        val out = ByteArray(samples * kind.outSize)
        val to = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val from = ByteBuffer.wrap(raw)
        when (kind) {
            Kind.BIG8 -> repeat(samples) { to.putShort((raw[it].toInt() shl 8).toShort()) }
            Kind.UNSIGNED8 -> repeat(samples) { to.putShort((raw[it].toInt() xor 0x80 shl 8).toShort()) }
            Kind.BIG16 -> repeat(samples) { to.putShort(from.getShort()) }
            Kind.BIG24 -> for (i in 0 until samples * 3 step 3) { out[i] = raw[i + 2]; out[i + 1] = raw[i + 1]; out[i + 2] = raw[i] }
            Kind.BIG32, Kind.FLOAT -> repeat(samples) { to.putInt(from.getInt()) }
            Kind.LITTLE16, Kind.LITTLE24, Kind.LITTLE32 -> raw.copyInto(out, 0, 0, out.size)
            Kind.DOUBLE -> repeat(samples) { to.putFloat(from.getDouble().toFloat()) }
            Kind.MU_LAW -> repeat(samples) { to.putShort(muLaw(raw[it].toInt() and 0xFF)) }
            Kind.A_LAW -> repeat(samples) { to.putShort(aLaw(raw[it].toInt() and 0xFF)) }
        }
        return out
    }

    private fun muLaw(byte: Int): Short {
        val v = byte xor 0xFF
        val size = ((v and 0x0F shl 3) + 0x84 shl (v shr 4 and 7)) - 0x84
        return (if (v and 0x80 != 0) -size else size).toShort()
    }

    private fun aLaw(byte: Int): Short {
        val v = byte xor 0x55
        val step = v shr 4 and 7
        val size = (v and 0x0F shl 4) + 8 + if (step > 0) 0x100 else 0
        return (if (v and 0x80 != 0) size shl maxOf(step - 1, 0) else -(size shl maxOf(step - 1, 0))).toShort()
    }

    private fun start(input: ExtractorInput) {
        fun read(size: Int) = ByteArray(size).also { input.readFully(it, 0, size) }.let(ByteBuffer::wrap)
        fun skip(size: Long) { var left = size; while (left > 0) { val n = minOf(left, 1L shl 20).toInt(); input.skipFully(n); left -= n } }
        input.skipFully(input.tagsInFront() + 12)
        var known: Kind? = null
        var channels = 0; var told = 0L
        try {
            while (true) {
                val head = read(8)
                val name = head.array().tag(0); val size = head.getInt(4).toLong() and 0xFFFFFFFFL
                when (name) {
                    "COMM" -> {
                        if (size !in 18L..65_536L) throw ParserException.createForMalformedContainer("AIFF COMM", null)
                        val c = read(size.toInt())
                        channels = c.getShort(0).toInt(); told = c.getInt(2).toLong() and 0xFFFFFFFFL
                        // an 80-bit float: exponent, then the number itself
                        rate = (c.getLong(10) ushr (16383 + 63 - (c.getShort(8).toInt() and 0x7FFF)).coerceIn(0, 63)).toInt()
                        known = kindOf(if (size >= 22) c.array().tag(18) else "NONE", c.getShort(6).toInt())
                        if (known == null || channels !in 1..8 || rate !in 1..768_000) throw ParserException.createForUnsupportedContainerFeature("AIFF kind")
                        skip(size and 1)
                    }
                    "SSND" -> {
                        val k = known ?: throw ParserException.createForUnsupportedContainerFeature("AIFF without COMM in front")
                        val offset = read(8).getInt(0).toLong() and 0xFFFFFFFFL
                        skip(offset)
                        data = input.position; frameBytes = channels * k.size
                        val length = if (input.length == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else input.length - data
                        val room = minOf(if (size > 8 + offset) size - 8 - offset else Long.MAX_VALUE, length) / frameBytes
                        frames = if (told > 0) minOf(told, room) else room
                        break
                    }
                    else -> skip(size + (size and 1))
                }
            }
        } catch (_: EOFException) { throw ParserException.createForMalformedContainer("AIFF without samples", null) }
        val k = checkNotNull(known)
        val rate = rate; val frames = frames; val data = data; val frameBytes = frameBytes
        track.format(Format.Builder().setContainerMimeType("audio/x-aiff").setSampleMimeType(MimeTypes.AUDIO_RAW).setChannelCount(channels).setSampleRate(rate)
            .setPcmEncoding(k.encoding).setAverageBitrate(rate * frameBytes * 8).setMaxInputSize(maxOf(rate / 10, 1) * channels * k.outSize).build())
        output.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = if (frames > Long.MAX_VALUE / 1_000_000) C.TIME_UNSET else frames * 1_000_000 / rate
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val i = (timeUs * rate / 1_000_000).coerceIn(0, maxOf(frames - 1, 0))
                return SeekMap.SeekPoints(SeekPoint(i * 1_000_000 / rate, data + i * frameBytes))
            }
        })
        kind = k
    }

    private fun kindOf(name: String, bits: Int): Kind? = when (name.lowercase()) {
        "none", "twos", "in24", "in32" -> whole(bits, Kind.BIG8, Kind.BIG16, Kind.BIG24, Kind.BIG32)
        "sowt", "23ni", "42ni" -> whole(bits, Kind.BIG8, Kind.LITTLE16, Kind.LITTLE24, Kind.LITTLE32)
        "raw " -> Kind.UNSIGNED8.takeIf { bits <= 8 }
        "fl32" -> Kind.FLOAT
        "fl64" -> Kind.DOUBLE
        "ulaw" -> Kind.MU_LAW
        "alaw" -> Kind.A_LAW
        else -> null
    }

    private fun whole(bits: Int, vararg kinds: Kind) = kinds.getOrNull((bits + 7) / 8 - 1)
}
