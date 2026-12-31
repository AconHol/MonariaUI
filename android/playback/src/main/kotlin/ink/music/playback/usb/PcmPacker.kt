package ink.music.playback.usb

import ink.music.playback.Dither
import ink.music.playback.PcmResampler
import ink.music.playback.usb.qiny.UsbAudioOutputFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/**
 * Turns the player's PCM (16-bit or floating point) into the samples of a DAC: its channels, its sampling rate, its
 * width. Where the DAC can take every bit, every bit arrives as it was.
 */
internal class PcmPacker(private val float: Boolean, private val channels: Int, private val rate: Int, private val to: UsbAudioOutputFormat, private val outRate: Int) {
    val inFrameBytes = channels * if (float) 4 else 2
    private val out = to.channels
    private val resampler = if (rate == outRate) null else PcmResampler(rate, outRate, out)
    private val bits = to.bitResolution
    private val frame = DoubleArray(channels)
    private val dither = Dither()

    /** Room for the outcome of [frames], in bytes. */
    fun room(frames: Int) = (if (resampler == null) frames else resampler.most(frames)) * to.frameBytes

    /** Takes [frames] from [source], writes to [target]. */
    fun pack(source: ByteBuffer, frames: Int, target: ByteBuffer) {
        val from = source.order(ByteOrder.LITTLE_ENDIAN)
        if (resampler == null && channels == out) {
            repeat(frames * channels) { put(target, if (float) from.getFloat().toDouble() * FULL else from.getShort() * 65536.0) }
            return
        }
        repeat(frames) {
            for (c in 0 until channels) frame[c] = if (float) from.getFloat().toDouble() * FULL else from.getShort() * 65536.0
            for (c in 0 until out) mixed(c).let { if (resampler == null) put(target, it) else resampler.put(c, it) }
            resampler?.next()
        }
        if (resampler != null) resampler.take { put(target, it) }
    }

    /** What the resampler still holds at the end of a song. */
    fun finish(target: ByteBuffer) { resampler?.finish { put(target, it) } }
    fun roomToFinish() = if (resampler == null) 0 else resampler.most(resampler.taps) * to.frameBytes

    /** One channel for the DAC out of the frame at hand. Channels beyond the first two stay silent when there is nothing for them. */
    private fun mixed(c: Int): Double = when {
        channels == out -> frame[c]
        channels == 1 -> if (c < 2) frame[0] else 0.0
        channels == 2 -> if (out == 1) (frame[0] + frame[1]) / 2 else if (c < 2) frame[c] else 0.0
        else -> {
            // front left and right, the centre and the surrounds of their side 3 dB down (the order is the one of WAVE files)
            fun side(s: Int): Double {
                var sum = frame[s]; var weight = 1.0
                if (channels != 4) { sum += frame[2] * HALF; weight += HALF }
                var at = if (channels == 4) 2 + s else if (channels >= 6) 4 + s else 3 + s
                while (at < channels) { sum += frame[at] * HALF; weight += HALF; at += 2 }
                return sum / weight
            }
            if (out == 1) (side(0) + side(1)) / 2 else if (c < 2) side(c) else 0.0
        }
    }

    /** [value]: 32 bits full scale. */
    private fun put(target: ByteBuffer, value: Double) {
        val whole = value.roundToLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
        val spare = 32 - bits
        val unit = 1L shl spare
        val sample = if (spare == 0 || whole and (unit - 1) == 0L) whole
            else Math.floorDiv(whole + unit / 2 + (if (bits <= 16) dither.next() * unit shr 16 else 0L), unit).coerceIn(Int.MIN_VALUE.toLong() shr spare, Int.MAX_VALUE.toLong() shr spare) shl spare
        val slot = to.subslotBytes
        for (b in 4 - slot until 4) target.put((sample shr (8 * b)).toByte())
    }

    private companion object {
        const val FULL = 2147483648.0
        const val HALF = 0.7071067811865476
    }
}
