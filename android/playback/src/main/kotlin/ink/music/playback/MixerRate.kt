package ink.music.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * 扬声器播放优化: the phone mixes everything at one sampling rate, and converts songs of another one with a filter made
 * to be cheap. Here a song comes to that rate with [PcmResampler] before the system gets it, so there is nothing left
 * for the system to convert. (The idea is Qiny's.) [target]: the rate to play a song of the given one at; asked at the
 * beginning of every song.
 */
@OptIn(UnstableApi::class)
internal class MixerRate(private val target: (song: Int) -> Int) : BaseAudioProcessor() {
    private var sampler: PcmResampler? = null
    private var made = AudioFormat.NOT_SET to AudioFormat.NOT_SET
    private val dither = Dither()
    private var rest = false

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioFormat.NOT_SET
        val rate = target(inputAudioFormat.sampleRate)
        return if (rate == inputAudioFormat.sampleRate) AudioFormat.NOT_SET else AudioFormat(rate, inputAudioFormat.channelCount, C.ENCODING_PCM_16BIT)
    }

    override fun onFlush(streamMetadata: StreamMetadata) {
        rest = false
        if (!isActive) { sampler = null; return }
        val now = inputAudioFormat to outputAudioFormat
        if (sampler == null || made != now) { sampler = PcmResampler(now.first.sampleRate, now.second.sampleRate, now.first.channelCount); made = now }
        else sampler?.restart()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val sampler = sampler ?: return
        val channels = inputAudioFormat.channelCount
        val frames = inputBuffer.remaining() / (2 * channels)
        if (frames == 0) return
        val from = inputBuffer.order(ByteOrder.nativeOrder())
        repeat(frames) { for (c in 0 until channels) sampler.put(c, from.getShort().toDouble()); sampler.next() }
        val out = replaceOutputBuffer(sampler.most(frames) * 2 * channels)
        sampler.take { out.putShort(rounded(it)) }
        out.flip()
        rest = true
    }

    /** What the filter still holds comes once the song is over; what it gave before that has been taken by then. */
    override fun getOutput(): ByteBuffer {
        val sampler = sampler
        if (rest && sampler != null && super.isEnded()) {
            rest = false
            val out = replaceOutputBuffer(sampler.most(sampler.taps) * 2 * inputAudioFormat.channelCount)
            sampler.finish { out.putShort(rounded(it)) }
            out.flip()
        }
        return super.getOutput()
    }
    override fun isEnded() = super.isEnded() && !rest

    override fun onReset() { sampler = null; rest = false }

    /** Whole values, silence above all, stay as they are. */
    private fun rounded(value: Double): Short {
        val whole = floor(value)
        return (if (whole == value) whole else floor(value + 0.5 + dither.next() / 65536.0)).coerceIn(-32768.0, 32767.0).toInt().toShort()
    }
}

/** At which rate songs should reach the system now. */
internal class SystemRate(context: Context, private val on: () -> Boolean) : (Int) -> Int {
    private val audio = context.getSystemService(AudioManager::class.java)

    override fun invoke(song: Int): Int {
        if (!on()) return song
        return runCatching { mixerRate(song, mixer(), outputs()) }.getOrDefault(song)
    }

    private fun mixer(): Int = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 }
        ?: audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0

    /** What music plays on; before Android 13, which does not say, all there is. */
    private fun outputs(): List<Int> =
        (if (Build.VERSION.SDK_INT >= 33) audio.getAudioDevicesForAttributes(OutputWatch.MUSIC) else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).asList()).map { it.type }
}

/**
 * The rate for a [song] on a phone that mixes at [mixer] and plays on [outputs] (types of [AudioDeviceInfo]). On the
 * speaker always the mixer's. Headphones on a wire may have a better way of their own for high rates, so only lower ones
 * are raised for them. All else, Bluetooth, USB and screens, is left to the system.
 */
internal fun mixerRate(song: Int, mixer: Int, outputs: Collection<Int>): Int {
    if (song !in 8_000..384_000 || mixer !in 32_000..192_000 || outputs.isEmpty()) return song
    var a = song; var b = mixer
    while (b != 0) { val r = a % b; a = b; b = r }
    if (mixer / a > 1_000) return song   // an odd rate: its filter would be huge
    val outside = outputs.filterNot(PHONE::contains)
    return if (outside.isEmpty() || (song < mixer && outside.all(HEADPHONES::contains))) mixer else song
}

private val PHONE = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_TELEPHONY)
private val HEADPHONES = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
