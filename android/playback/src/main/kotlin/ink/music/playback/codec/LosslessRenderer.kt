package ink.music.playback.codec

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Plays APE, which Android does not know, and ALAC, which only some phones know (and some that claim to fail on it).
 * Every other format is left to the renderers of Media3.
 */
@OptIn(UnstableApi::class)
internal class LosslessRenderer(handler: Handler, listener: AudioRendererEventListener, sink: AudioSink) :
    DecoderAudioRenderer<LosslessDecoder>(handler, listener, sink) {
    override fun getName() = "LosslessRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        if (format.sampleMimeType != APE_FRAMES && format.sampleMimeType != MimeTypes.AUDIO_ALAC) return C.FORMAT_UNSUPPORTED_TYPE
        val pcm = kindOf(format)?.format ?: return C.FORMAT_UNSUPPORTED_SUBTYPE
        return if (NativeLossless.available && sinkSupportsFormat(pcm)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) =
        LosslessDecoder(checkNotNull(kindOf(format)).open())

    override fun getOutputFormat(decoder: LosslessDecoder) = decoder.stream.format

    private fun kindOf(format: Format): Kind? {
        val data = format.initializationData.firstOrNull() ?: return null
        return if (format.sampleMimeType == APE_FRAMES) ApeHeader.unpack(data)?.let { Kind(it.rate, it.channels, it.bits) { ApeStream(it) } }
        else AlacHeader.of(data)?.let { Kind(it.rate, it.channels, it.bits) { AlacStream(it) } }
    }

    private class Kind(rate: Int, channels: Int, bits: Int, val open: () -> LosslessStream) { val format = pcm(rate, channels, bits) }
}

@OptIn(UnstableApi::class)
private fun pcm(rate: Int, channels: Int, bits: Int): Format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
    .setSampleRate(rate).setChannelCount(channels).setPcmEncoding(encodingOf(bits)).build()

internal class LosslessException(message: String, cause: Throwable? = null) : DecoderException(message, cause)

/** Turns the packets of one format into PCM. */
@OptIn(UnstableApi::class)
internal abstract class LosslessStream(rate: Int, channels: Int, bits: Int) {
    val format = pcm(rate, channels, bits)
    val frameBytes = channels * bytesOf(bits)

    /** The time of the first sample that the last [take] made ready. */
    var timeUs = 0L
        protected set
    /** Takes a packet, gives the most samples per channel that [write] may write for it. */
    abstract fun take(data: ByteBuffer, timeUs: Long): Int
    /** Writes the samples to the start of [out], gives their number. */
    abstract fun write(out: ByteBuffer): Int
    abstract fun reset()
    abstract fun close()
}

@OptIn(UnstableApi::class)
internal class ApeStream(private val header: ApeHeader) : LosslessStream(header.rate, header.channels, header.bits) {
    private val handle = NativeLossless.apeOpen(header.version, header.level, header.flags, header.rate, header.channels, header.bits, header.blocks)
        .also { if (it == 0L) throw LosslessException("APE ${header.version} ${header.level}") }
    private var open = false
    private var frameUs = 0L
    private var given = 0
    private var target = 0
    private var last = false

    override fun take(data: ByteBuffer, timeUs: Long): Int {
        val head = data.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val blocks = head.getInt(); target = head.getInt()
        val more = head.getInt(); last = more and 1 != 0
        if (blocks > 0) {
            open = NativeLossless.apeBegin(handle, blocks, more shr 1)
            frameUs = timeUs; given = 0
        }
        this.timeUs = if (open) frameUs + header.timeOf(given.toLong()) else timeUs
        if (!open || !NativeLossless.apeAppend(handle, data, head.position(), head.remaining())) return 0
        return NativeLossless.apePending(handle, target, last)
    }

    override fun write(out: ByteBuffer) = NativeLossless.apeDecode(handle, target, last, out).also { given += it }
    override fun reset() { open = false }
    override fun close() = NativeLossless.apeClose(handle)
}

@OptIn(UnstableApi::class)
internal class AlacStream(private val header: AlacHeader) : LosslessStream(header.rate, header.channels, header.bits) {
    private val handle = NativeLossless.alacOpen(header.frameLength, header.bits, header.pb, header.mb, header.kb, header.channels)
    private var samples = 0

    override fun take(data: ByteBuffer, timeUs: Long): Int {
        this.timeUs = timeUs
        samples = NativeLossless.alacDecode(handle, data, data.position(), data.remaining())
        return if (samples > 0) samples else header.frameLength
    }

    override fun write(out: ByteBuffer): Int {
        if (samples > 0) { NativeLossless.alacWrite(handle, out); return samples }
        // a damaged packet: silence in its place
        while (out.hasRemaining()) out.put(0)
        return header.frameLength
    }

    override fun reset() {}
    override fun close() = NativeLossless.alacClose(handle)
}

/** Decodes on a thread of its own, up to [AHEAD] packets ahead of what is played. */
@OptIn(UnstableApi::class)
internal class LosslessDecoder(val stream: LosslessStream) :
    SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, LosslessException>(arrayOfNulls(AHEAD), arrayOfNulls(AHEAD)) {
    private var first = false

    override fun getName() = "monaria_codec"
    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
    override fun createOutputBuffer() = SimpleDecoderOutputBuffer(::releaseOutputBuffer)
    override fun createUnexpectedDecodeException(error: Throwable) = LosslessException("Unexpected", error)

    override fun decode(input: DecoderInputBuffer, output: SimpleDecoderOutputBuffer, reset: Boolean): LosslessException? {
        if (reset) stream.reset()
        val most = maxOf(stream.take(checkNotNull(input.data), input.timeUs), 0)
        val at = stream.timeUs
        val out = output.init(at, most * stream.frameBytes)
        val count = if (most > 0) stream.write(out) else 0
        val early = early(at, count)
        out.position(early * stream.frameBytes).limit(count * stream.frameBytes)
        output.timeUs = at + timeOf(early)
        // A packet that gives nothing yet goes on as an empty buffer: one left out would make the player set its clock again.
        output.shouldBeSkipped = if (count == 0) !started(at) else early == count
        // the mark of a new song must not get lost with the part before the place the player was sent to
        if (output.shouldBeSkipped) first = first || input.isFirstSample
        else if (first) { output.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE); first = false }
        return null
    }

    private fun timeOf(sample: Int) = sample * 1_000_000L / stream.format.sampleRate

    /** The samples before the place the player was sent to: a song goes on exactly there. */
    private fun early(timeUs: Long, count: Int): Int {
        var low = 0; var high = count
        if (started(timeUs)) return 0
        while (low < high) {
            val middle = (low + high) / 2
            if (started(timeUs + timeOf(middle))) high = middle else low = middle + 1
        }
        return low
    }

    /** (The times are rounded down, twice.) */
    private fun started(timeUs: Long) = isAtLeastOutputStartTimeUs(timeUs + 2)

    override fun release() { super.release(); stream.close() }

    private companion object { const val AHEAD = 16 }
}
