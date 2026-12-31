package ink.music.playback.usb

import android.media.AudioDeviceInfo
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import ink.music.playback.AudioPulseSink
import ink.music.playback.usb.qiny.UsbOutputPlan
import ink.music.playback.usb.qiny.planUsbOutput
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Opens the DAC to play on, null if it cannot be had. Each time one is plugged in it is another object. */
internal fun interface UsbSource { fun open(): UsbDac? }

/**
 * The DAC as Media3 plays on it. Everything here runs on the playback thread, [source] alone is set from outside:
 * what is set there is used from the next time the player starts from rest.
 *
 * The DAC and its stream outlast the outputs that Media3 takes and drops at every jump: it hears silence in between.
 */
@OptIn(UnstableApi::class)
internal class UsbOutput(private val tell: (UsbSource, Event) -> Unit, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) : AudioOutputProvider {
    sealed interface Event {
        /** The DAC is this app's own now, and gets this. */
        data class Playing(val bits: Int, val rate: Int) : Event
        /** It does not answer, or could not be had. */
        data object Lost : Event
        data object GivenBack : Event
    }

    @Volatile var source: UsbSource? = null
    private var held: UsbSource? = null
    private var refused: UsbSource? = null
    private var dac: UsbDac? = null
    private var plan: UsbOutputPlan? = null
    private var stream: UsbStream? = null
    private val plans = HashMap<Pair<Int, Int>, UsbOutputPlan?>()
    /** The volume keys. */
    var level = 0f
        set(value) { field = value; applyGain() }
    private var volume = 1f

    val wanted get() = source.let { it != null && it !== refused }

    /** Takes the DAC over if there is one. False: the music goes the normal way. */
    fun take(rate: Int, channels: Int): Boolean {
        val from = source
        if (from !== held) giveBack()
        if (from == null || from === refused) return false
        if (dac == null) {
            dac = from.open()
            if (dac == null) return refuse(from)
            held = from
        }
        return planFor(rate, channels) != null || refuse(from)
    }

    private fun refuse(from: UsbSource): Boolean {
        refused = from
        giveBack()
        tell(from, Event.Lost)
        return false
    }

    /** The system has it again. */
    fun giveBack() {
        val from = held ?: return
        closeStream(settle = true)
        dac?.close()
        dac = null; held = null; plans.clear()
        tell(from, Event.GivenBack)
    }

    private fun closeStream(settle: Boolean) {
        stream?.close(settle)
        stream = null; plan = null
    }

    /** The song's own sampling rate before all else, then 24 bits or more: then every bit of it arrives, whatever it is. */
    private fun planFor(rate: Int, channels: Int): UsbOutputPlan? = plans.getOrPut(rate to channels) {
        val dac = dac ?: return null
        val formats = dac.formats.filter { it.formatTag == 1 && it.subslotBytes in 2..4 && it.bitResolution in 16..it.subslotBytes * 8 && it.channels in 1..32 }
        val layouts = (listOf(channels, 2) + formats.map { it.channels }.sorted()).distinct()
        val possible = layouts.asSequence().flatMap { c -> sequenceOf(24, 16).mapNotNull { bits ->
            planUsbOutput(rate, c, bits, formats, dac.rates, hardwareVolumeControlled = true)
        } }
        possible.firstOrNull { it.outputSampleRate == rate } ?: possible.firstOrNull()
    }

    override fun getFormatSupport(formatConfig: FormatConfig): FormatSupport {
        val format = formatConfig.format
        val fits = (format.pcmEncoding == C.ENCODING_PCM_16BIT || format.pcmEncoding == C.ENCODING_PCM_FLOAT) &&
            format.sampleRate in 4_000..768_000 && format.channelCount in 1..8
        return if (fits) FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build() else FormatSupport.UNSUPPORTED
    }

    override fun getOutputConfig(formatConfig: FormatConfig): OutputConfig {
        val format = formatConfig.format
        if (getFormatSupport(formatConfig).supportLevel == AudioOutputProvider.FORMAT_UNSUPPORTED) throw AudioOutputProvider.ConfigurationException("$format")
        return OutputConfig.Builder().setEncoding(format.pcmEncoding).setSampleRate(format.sampleRate)
            .setChannelMask(Util.getAudioTrackChannelConfig(format.channelCount))
            .setBufferSize(format.sampleRate * RING_MS / 1000 * Util.getPcmFrameSize(format.pcmEncoding, format.channelCount))
            .setAudioAttributes(formatConfig.audioAttributes).setAudioSessionId(formatConfig.audioSessionId).build()
    }

    override fun getAudioOutput(config: OutputConfig): AudioOutput {
        val channels = Integer.bitCount(config.channelMask)
        if (dac == null) take(config.sampleRate, channels)   // given back while the player stood at the end
        val next = planFor(config.sampleRate, channels)
        if (next == null || stream == null || next != plan) {
            closeStream(settle = true)
            if (next != null) stream = start(next) ?: start(next)
            if (stream == null) lost() else plan = next
        }
        val to = next ?: UsbOutputPlan(SILENT, config.sampleRate)
        return Output(config, stream, PcmPacker(config.encoding == C.ENCODING_PCM_FLOAT, channels, config.sampleRate, to.format, to.outputSampleRate), to)
    }

    private fun start(next: UsbOutputPlan): UsbStream? {
        val dac = dac ?: return null
        if (!dac.prepare(next.format, next.outputSampleRate)) return null
        // the volume keys are the only volume; the DAC's own stands at 0 dB, or as near as it gets
        dac.volumeRange?.let { dac.setVolume(it.max.coerceAtMost(0)) }
        return dac.open(next.format, next.outputSampleRate, next.outputSampleRate * RING_MS / 1000, level * volume)?.also {
            it.setPaused(true)
            held?.let { from -> tell(from, Event.Playing(next.format.bitResolution, next.outputSampleRate)) }
        }
    }

    /** Nothing more goes to it: whoever set [source] decides how the music goes on. */
    private fun lost() {
        val from = held ?: return
        closeStream(settle = false)
        dac?.close()
        dac = null; held = null; plans.clear()
        refused = from
        tell(from, Event.Lost)
    }

    private fun applyGain() { stream?.setGain(level * volume) }

    override fun addListener(listener: AudioOutputProvider.Listener) = Unit
    override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
    override fun release() = giveBack()

    private inner class Output(private val config: OutputConfig, private val stream: UsbStream?, private val packer: PcmPacker, private val to: UsbOutputPlan) : AudioOutput {
        private val listeners = LinkedHashSet<AudioOutput.Listener>()
        private val chunk = config.sampleRate / 50
        private var packed = room(packer.room(chunk))
        private val stats = LongArray(3)
        private var written = 0L
        private var emptySince = 0L
        private var stopped = false
        private var released = false
        private var advancing = false
        private var dry = 0L

        /** (a dropped output has no say any more, and a lost stream takes nothing) */
        private val alive get() = !released && stream != null && stream === this@UsbOutput.stream

        private fun room(bytes: Int) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }

        init { AudioPulseSink.flush(config.sampleRate, Integer.bitCount(config.channelMask), config.encoding) }

        override fun play() { if (alive) { stream!!.setPaused(false); pump() } }
        override fun pause() { if (alive) stream!!.setPaused(true) }

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            while (buffer.hasRemaining()) {
                if (!pump()) return false
                val frames = minOf(chunk, buffer.remaining() / packer.inFrameBytes)
                if (frames == 0) { buffer.position(buffer.limit()); break }
                val part = buffer.duplicate().apply { limit(position() + frames * packer.inFrameBytes) }
                AudioPulseSink.handle(part, AHEAD_NS)
                packed.clear()
                packer.pack(part, frames, packed)
                packed.flip()
                buffer.position(buffer.position() + frames * packer.inFrameBytes)
                written += frames
            }
            pump()
            return true
        }

        /** Hands on what is ready; true when all of it went. */
        private fun pump(): Boolean {
            if (!alive) return false
            if (packed.hasRemaining() && stream!!.write(packed) < 0) { lost(); return false }
            return !packed.hasRemaining()
        }

        override fun stop() {
            if (stopped) return
            stopped = true
            val left = packed.remaining()
            val more = room(left + packer.roomToFinish())
            more.clear(); more.put(packed); packer.finish(more); more.flip()
            packed = more
            pump()
        }

        override fun getPositionUs(): Long {
            if (!alive) return last
            pump()
            if (!alive) return last
            stream!!.stats(stats)
            if (stats[2] > dry) { dry = stats[2]; if (!stopped) listeners.toList().forEach(AudioOutput.Listener::onUnderrun) }
            val all = Util.sampleCountToDurationUs(written, config.sampleRate)
            var at = Util.sampleCountToDurationUs(stats[0], to.outputSampleRate)
            if (at > 0 && !advancing) { advancing = true; listeners.toList().forEach { it.onPositionAdvancing(System.currentTimeMillis() - at / 1000) } }
            // The end does not rest on the count alone: what the bus lost on the way is never reported as played.
            if (stopped && !packed.hasRemaining() && stats[1] == 0L) {
                if (emptySince == 0L) emptySince = now()
                if (now() - emptySince > REST_MS) at = all + 1_000
            } else emptySince = 0L
            last = maxOf(last, minOf(at, all + 1_000))
            return last
        }
        private var last = 0L

        override fun flush() {
            if (alive) stream!!.flush()
            packed.limit(0)
            written = 0; last = 0; emptySince = 0; stopped = false; advancing = false
        }

        override fun release() {
            if (released) return
            if (alive) { stream!!.setPaused(true); stream.flush() }
            released = true
            AudioPulseSink.flush(config.sampleRate, Integer.bitCount(config.channelMask), config.encoding)
            listeners.toList().forEach(AudioOutput.Listener::onReleased)
        }

        override fun setVolume(volume: Float) { if (alive) { this@UsbOutput.volume = volume; applyGain() } }
        override fun isOffloadedPlayback() = false
        override fun getAudioSessionId() = config.audioSessionId
        override fun getSampleRate() = config.sampleRate
        override fun getBufferSizeInFrames() = (config.sampleRate * RING_MS / 1000).toLong()
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun isStalled() = false
        override fun addListener(listener: AudioOutput.Listener) { listeners += listener }
        override fun removeListener(listener: AudioOutput.Listener) { listeners -= listener }
        override fun setPlaybackParameters(playbackParams: PlaybackParameters) = Unit
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setOffloadEndOfStream() = Unit
        override fun attachAuxEffect(effectId: Int) = Unit
        override fun setAuxEffectSendLevel(level: Float) = Unit
        override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) = Unit
    }

    private companion object {
        const val RING_MS = 500
        /** What is on its way when the buffer is empty (usb_bridge.cpp: 128 ms), and a little more. */
        const val REST_MS = 170L
        /** From here to the ear, at the start. */
        const val AHEAD_NS = 130_000_000L
        /** Stands in where there is no DAC any more: nothing is ever sent in it. */
        val SILENT = ink.music.playback.usb.qiny.UsbAudioOutputFormat(0, 0, 0, 0, 1, ink.music.playback.usb.qiny.UsbAudioSyncType.entries.first(),
            0, 0, 1, 2, 2, 16, false, 0, 0, emptyList(), false, 0, 0)
    }
}
