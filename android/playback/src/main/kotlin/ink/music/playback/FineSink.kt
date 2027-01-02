package ink.music.playback

import android.content.Context
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.google.common.primitives.ImmutableIntArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Media3's sink in floating point from end to end, with [between] on the way, and with the speed changed in it as well.
 *
 * Media3 itself keeps its processors for sound of 16 bits: anything finer is cut down to that, or else goes past all of
 * them, at one speed only. So finer sound comes to it here as sound of 16 bits with more channels, which is the same
 * bytes, and the first processor, [Widen], reads them as what they are. Decoders are asked for all the bits they have, from Android 10 on.
 */
@OptIn(UnstableApi::class)
internal class FineSink private constructor(sink: AudioSink, private val chain: Chain) : ForwardingAudioSink(sink) {
    constructor(context: Context, output: AudioOutputProvider?, vararg between: AudioProcessor) : this(context, output, Chain(between))
    private constructor(context: Context, output: AudioOutputProvider?, chain: Chain) : this(
        DefaultAudioSink.Builder(context).setAudioProcessorChain(chain).apply { if (output != null) setAudioOutputProvider(output) }.build(), chain)

    private var config: AudioSinkConfig? = null
    /** 24 bits that Media3 cannot be told of in that way: they come to it as 32. */
    private var stretch = false
    private var stretched: ByteBuffer? = null

    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatSupport(format: Format): Int {
        if (sizeOf(format) == 0) return super.getFormatSupport(format)
        val plain = super.getFormatSupport(format.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build())
        // Media3 asks decoders for floating point if that is supported directly. Before Android 10 they bring the app down
        // with it, as soon as a song is not in their usual format (ACodec::onOutputFormatChanged loses its converter).
        val asked = format.pcmEncoding == C.ENCODING_PCM_FLOAT && Build.VERSION.SDK_INT >= 29
        return if (plain == AudioSink.SINK_FORMAT_UNSUPPORTED || asked) plain else AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
    }

    override fun configure(audioSinkConfig: AudioSinkConfig) {
        config = audioSinkConfig
        val format = audioSinkConfig.format; val channels = format.channelCount
        val map = audioSinkConfig.outputChannelMapping
        val size = sizeOf(format)
        if (size == 0) { stretch = false; chain.widen.next = C.ENCODING_PCM_16BIT; super.configure(audioSinkConfig); return }
        stretch = size == 3 && (channels % 2 == 1 || map != null)
        chain.widen.next = if (stretch) C.ENCODING_PCM_32BIT else format.pcmEncoding
        val halves = (if (stretch) 4 else size) * channels / 2
        super.configure(AudioSinkConfig.Builder(format.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(halves).build())
            .setOutputChannelMapping(map?.let { m -> ImmutableIntArray.copyOf(IntArray(m.length() * 2) { m[it / 2] * 2 + it % 2 }) })
            .setTimeline(audioSinkConfig.timeline).setMediaPeriodId(audioSinkConfig.mediaPeriodId).build())
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val given = if (stretch) stretched ?: to32(buffer).also { stretched = it } else buffer
        return try {
            super.handleBuffer(given, presentationTimeUs, encodedAccessUnitCount).also { if (it && stretch) { stretched = null; buffer.position(buffer.limit()) } }
        } catch (failure: AudioSink.InitializationException) {
            // a phone that does not take floating point: 16 bits from now on
            if (chain.narrow.on) throw failure
            chain.narrow.on = true
            super.flush()
            config?.let(::configure)
            false
        }
    }

    override fun flush() { stretched = null; super.flush() }
    override fun reset() { stretched = null; super.reset() }

    private fun to32(from: ByteBuffer): ByteBuffer {
        val to = ByteBuffer.allocateDirect(from.remaining() / 3 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in from.position() until from.limit() step 3) { to.put(0); to.put(from[i]); to.put(from[i + 1]); to.put(from[i + 2]) }
        return to.apply { flip() }
    }

    /** The bytes of one sample that is finer than 16 bits, 0 for all others. */
    private fun sizeOf(format: Format) = if (format.sampleMimeType != MimeTypes.AUDIO_RAW) 0 else when (format.pcmEncoding) {
        C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
        C.ENCODING_PCM_24BIT -> 3
        else -> 0
    }

    private class Chain(between: Array<out AudioProcessor>) : AudioProcessorChain {
        val widen = Widen()
        val narrow = Narrow()
        private val sonic = SonicAudioProcessor()
        private val all = arrayOf(widen, *between, sonic, narrow)
        override fun getAudioProcessors(): Array<AudioProcessor> = all
        override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
            sonic.setSpeed(playbackParameters.speed); sonic.setPitch(playbackParameters.pitch)
            return playbackParameters
        }
        override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = false
        override fun getMediaDuration(playoutDuration: Long) = if (sonic.isActive) sonic.getMediaDuration(playoutDuration) else playoutDuration
        override fun getSkippedOutputFrameCount() = 0L
    }

    /** Every value of up to 24 bits has one of its own in floating point. */
    private class Widen : BaseAudioProcessor() {
        /** What the sound of the format set next really is. */
        var next = C.ENCODING_PCM_16BIT
        private var now = C.ENCODING_PCM_16BIT
        override fun onConfigure(inputAudioFormat: AudioFormat) =
            AudioFormat(inputAudioFormat.sampleRate, inputAudioFormat.channelCount * 2 / Util.getByteDepth(next), C.ENCODING_PCM_FLOAT)
        override fun onFlush(streamMetadata: StreamMetadata) { now = next }
        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            val size = Util.getByteDepth(now)
            val out = replaceOutputBuffer(inputBuffer.remaining() / size * 4)
            val from = inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
            when (now) {
                C.ENCODING_PCM_16BIT -> while (from.hasRemaining()) out.putFloat(from.getShort() / 32768f)
                C.ENCODING_PCM_24BIT -> while (from.hasRemaining())
                    out.putFloat((from.get().toInt() and 0xFF or (from.get().toInt() and 0xFF shl 8) or (from.get().toInt() shl 16)) / 8388608f)
                C.ENCODING_PCM_32BIT -> while (from.hasRemaining()) out.putFloat(from.getInt() / 2147483648f)
                else -> out.put(from)
            }
            out.flip()
        }
    }

    /** Back to 16 bits, for phones that take nothing else. Whole values, silence above all, stay as they are. */
    private class Narrow : BaseAudioProcessor() {
        var on = false
        private val dither = Dither()
        override fun onConfigure(inputAudioFormat: AudioFormat) =
            if (on) AudioFormat(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, C.ENCODING_PCM_16BIT) else AudioFormat.NOT_SET
        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            val out = replaceOutputBuffer(inputBuffer.remaining() / 2)
            val from = inputBuffer.order(ByteOrder.nativeOrder())
            while (from.hasRemaining()) {
                val value = from.getFloat() * 32768.0; val whole = floor(value)
                out.putShort((if (whole == value) whole else floor(value + 0.5 + dither.next() / 65536.0)).coerceIn(-32768.0, 32767.0).toInt().toShort())
            }
            out.flip()
        }
    }
}
