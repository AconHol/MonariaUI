package ink.music.playback.usb

import android.media.AudioDeviceInfo
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import java.nio.ByteBuffer

/**
 * Sends the music the normal way ([shared]) or to a USB DAC of its own. For that there are two sinks: [exact] hands on
 * every bit, but plays high resolution at its own speed only; [plain] is in 16 bits, and plays at any.
 *
 * Which way is settled when the player starts from rest; between the two for USB it changes as the music plays.
 */
@OptIn(UnstableApi::class)
internal class RoutedAudioSink(private val shared: AudioSink, private val exact: AudioSink, private val plain: AudioSink, private val usb: UsbOutput) : AudioSink {
    private val all = listOf(shared, exact, plain)
    /** The one in use, null at rest. */
    private var current: AudioSink? = null
    /** The one that takes over once [current] has played what it has. */
    private var next: AudioSink? = null
    private var config: AudioSinkConfig? = null
    private var playing = false
    /** [current] is halfway through a buffer. */
    private var half = false

    private val now get() = current ?: if (usb.wanted) exact else shared

    private fun fitting(format: Format, speed: PlaybackParameters): AudioSink {
        val fine = format.pcmEncoding != C.ENCODING_PCM_16BIT && format.pcmEncoding != C.ENCODING_PCM_8BIT
        return if (fine && speed != PlaybackParameters.DEFAULT) plain else exact
    }

    override fun configure(audioSinkConfig: AudioSinkConfig) {
        val format = audioSinkConfig.format
        config = audioSinkConfig
        val sink = current ?: (if (usb.take(format.sampleRate, format.channelCount)) fitting(format, exact.playbackParameters) else shared).also {
            current = it
            if (playing) it.play()
        }
        if (sink !== shared) {
            next = fitting(format, exact.playbackParameters).takeIf { it !== sink }
            // (it is set up when it takes over; until then the one in use keeps what it was set up for)
            if (next != null) return
        }
        sink.configure(audioSinkConfig)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val from = current ?: shared
        val to = next
        if (to != null && !half) {
            from.playToEndOfStream()
            if (!from.isEnded) return false
            from.flush()
            change(from, to)
        }
        return (current ?: shared).handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { half = !it }
    }

    private fun change(from: AudioSink, to: AudioSink) {
        from.pause()
        current = to; next = null; half = false
        config?.let(to::configure)
        if (playing) to.play()
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        all.forEach { it.playbackParameters = playbackParameters }
        val sink = current; val format = config?.format
        if (sink != null && sink !== shared && format != null) next = fitting(format, exact.playbackParameters).takeIf { it !== sink }
    }
    override fun getPlaybackParameters(): PlaybackParameters = now.playbackParameters

    override fun flush() {
        val from = current
        half = false
        if (from == null) { all.forEach(AudioSink::flush); return }
        from.flush()
        next?.let { change(from, it) }
    }

    override fun reset() {
        all.forEach(AudioSink::reset)
        current = null; next = null; config = null; playing = false; half = false
    }

    override fun release() { all.forEach(AudioSink::release); usb.release() }

    override fun play() { playing = true; now.play() }
    override fun pause() { playing = false; now.pause() }

    override fun supportsFormat(format: Format) = now.supportsFormat(format)
    override fun getFormatSupport(format: Format) = now.getFormatSupport(format)
    override fun getFormatOffloadSupport(format: Format) = now.getFormatOffloadSupport(format)
    override fun getCurrentPositionUs(sourceEnded: Boolean) = now.getCurrentPositionUs(sourceEnded)
    override fun handleDiscontinuity() = now.handleDiscontinuity()
    override fun playToEndOfStream() = now.playToEndOfStream()
    override fun isEnded() = now.isEnded
    override fun hasPendingData() = now.hasPendingData()
    override fun getAudioTrackBufferSizeUs() = now.audioTrackBufferSizeUs
    override fun getSkipSilenceEnabled() = now.skipSilenceEnabled
    override fun getAudioAttributes(): AudioAttributes? = now.audioAttributes
    override fun getAudioCapabilities() = now.audioCapabilities

    override fun setListener(listener: AudioSink.Listener) = all.forEach { it.setListener(listener) }
    override fun setPlayerId(playerId: PlayerId?) = all.forEach { it.setPlayerId(playerId) }
    override fun setClock(clock: Clock) = all.forEach { it.setClock(clock) }
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = all.forEach { it.skipSilenceEnabled = skipSilenceEnabled }
    override fun setAudioAttributes(audioAttributes: AudioAttributes) = all.forEach { it.setAudioAttributes(audioAttributes) }
    override fun setAudioSessionId(audioSessionId: Int) = all.forEach { it.setAudioSessionId(audioSessionId) }
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = all.forEach { it.setAuxEffectInfo(auxEffectInfo) }
    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = shared.setPreferredDevice(audioDeviceInfo)
    override fun setVirtualDeviceId(virtualDeviceId: Int) = shared.setVirtualDeviceId(virtualDeviceId)
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) = all.forEach { it.setOutputStreamOffsetUs(outputStreamOffsetUs) }
    override fun enableTunnelingV21() = shared.enableTunnelingV21()
    override fun disableTunneling() = all.forEach(AudioSink::disableTunneling)
    override fun setOffloadMode(offloadMode: Int) { if (android.os.Build.VERSION.SDK_INT >= 29) shared.setOffloadMode(offloadMode) }
    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) { if (android.os.Build.VERSION.SDK_INT >= 29) shared.setOffloadDelayPadding(delayInFrames, paddingInFrames) }
    override fun setVolume(volume: Float) = all.forEach { it.setVolume(volume) }
}
