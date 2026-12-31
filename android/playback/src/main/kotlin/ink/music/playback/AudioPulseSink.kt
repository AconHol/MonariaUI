package ink.music.playback

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import ink.music.core.model.AudioPulse
import ink.music.playback.codec.LosslessRenderer
import ink.music.playback.usb.RoutedAudioSink
import ink.music.playback.usb.UsbOutput
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Measures the PCM on its way to the speaker for [AudioPulse] (the 墨痕光团 background): loudness and the low end,
 * every ~23 ms block. Passes the audio through untouched, and does nothing while no one shows the pulse.
 */
@OptIn(UnstableApi::class)
internal object AudioPulseSink : TeeAudioProcessor.AudioBufferSink {
    private var rate = 44100
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var lowState = 0f
    // the output holds roughly this much audio between our tap and the speaker
    private const val AHEAD_NS = 220_000_000L

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = sampleRateHz.coerceAtLeast(1); channels = channelCount.coerceAtLeast(1); this.encoding = encoding
        lowState = 0f
        AudioPulse.reset()
    }

    override fun handleBuffer(buffer: ByteBuffer) = handle(buffer, AHEAD_NS)

    /** [aheadNs]: how long the output holds it before it is heard. */
    fun handle(buffer: ByteBuffer, aheadNs: Long) {
        if (!AudioPulse.wanted) return
        val b = buffer.duplicate().order(ByteOrder.nativeOrder())
        val bytes = when (encoding) { C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_FLOAT -> 4; else -> return }
        val frames = b.remaining() / (bytes * channels)
        if (frames <= 0) return
        // one-pole low-pass near 150 Hz for the bass
        val k = (2 * Math.PI * 150 / rate).toFloat().coerceAtMost(1f)
        var sum = 0.0; var lowSum = 0.0; var low = lowState
        // every other frame is plenty for a loudness figure
        var f = 0
        val step = 2
        while (f < frames) {
            var m = 0f
            val base = b.position() + f * bytes * channels
            for (c in 0 until channels) {
                val at = base + c * bytes
                m += if (bytes == 2) b.getShort(at) / 32768f else b.getFloat(at)
            }
            m /= channels
            low += (m - low) * k * step
            sum += m * m; lowSum += low * low
            f += step
        }
        lowState = low
        val n = (frames + step - 1) / step
        val rms = sqrt(sum / n).toFloat()
        val bass = sqrt(lowSum / n).toFloat()
        AudioPulse.feed((rms * 2.2f).coerceIn(0f, 1f), (bass * 3f).coerceIn(0f, 1f), frames * 1_000_000_000L / rate, aheadNs, System.nanoTime())
    }
}

/**
 * The default renderers, with [AudioPulseSink] tapped into the audio chain, and one in front for APE and ALAC. [usb]: the
 * other way out, for a DAC of its own. [rate]: see [MixerRate].
 */
@OptIn(UnstableApi::class)
internal class PulseRenderersFactory(context: Context, private val usb: UsbOutput, private val rate: (Int) -> Int) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        val shared = DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf(MixerRate(rate), TeeAudioProcessor(AudioPulseSink))).build()
        fun own(float: Boolean) = DefaultAudioSink.Builder(context).setEnableFloatOutput(float).setAudioOutputProvider(usb).build()
        return RoutedAudioSink(shared, own(float = true), own(float = false), usb)
    }

    override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>) {
        out += LosslessRenderer(eventHandler, eventListener, audioSink)
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
    }
}
