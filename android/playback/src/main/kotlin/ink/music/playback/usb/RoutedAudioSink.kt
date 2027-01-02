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
 * Sends the music the normal way ([shared]) or to a USB DAC of its own ([own]). Which way is settled when the player
 * starts from rest.
 */
@OptIn(UnstableApi::class)
internal class RoutedAudioSink(private val shared: AudioSink, private val own: AudioSink, private val usb: UsbOutput) : AudioSink {
    private val all = listOf(shared, own)
    /** The one in use, null at rest. */
    private var current: AudioSink? = null
    private var playing = false

    private val now get() = current ?: if (usb.wanted) own else shared

    override fun configure(audioSinkConfig: AudioSinkConfig) {
        val format = audioSinkConfig.format
        val sink = current ?: (if (usb.take(format.sampleRate, format.channelCount)) own else shared).also {
            current = it
            if (playing) it.play()
        }
        sink.configure(audioSinkConfig)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int) =
        (current ?: shared).handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = all.forEach { it.playbackParameters = playbackParameters }
    override fun getPlaybackParameters(): PlaybackParameters = now.playbackParameters

    override fun flush() { current?.flush() ?: all.forEach(AudioSink::flush) }

    override fun reset() {
        all.forEach(AudioSink::reset)
        current = null; playing = false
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
