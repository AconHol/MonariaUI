package ink.music.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * To another sampling rate: a windowed sinc (Kaiser, 120 dB) that keeps everything up to 20 kHz. No delay: the first
 * sample out is the first sample in, and a song stays as long as it was. Before its first and after its last sample the
 * sound is carried on as its mirror image, so that songs that run into each other do so without a gap.
 */
internal class PcmResampler(inRate: Int, outRate: Int, private val channels: Int) {
    private val step: Int
    private val phases: Int
    val taps: Int
    private val table: DoubleArray

    init {
        var a = inRate; var b = outRate
        while (b != 0) { val r = a % b; a = b; b = r }
        step = inRate / a; phases = outRate / a
        val stop = minOf(inRate, outRate) / 2.0
        val pass = minOf(20_000.0, stop * 0.907)
        val beta = 0.1102 * (120 - 8.7)
        taps = (ceil((120 - 7.95) / (14.36 * (stop - pass) / inRate)).toInt() + 4) / 4 * 4
        val cut = (stop + pass) / 2 / inRate   // in cycles per sample in
        table = DoubleArray(phases * taps)
        for (phase in 0 until phases) {
            var sum = 0.0
            for (t in 0 until taps) {
                // the distance from the place between two samples that this phase stands for
                val x = t - (taps / 2 - 1) - phase.toDouble() / phases
                val inside = 1 - (x / (taps / 2)).let { it * it }
                val window = if (inside <= 0) 0.0 else bessel(beta * sqrt(inside)) / bessel(beta)
                val value = (if (abs(x) < 1e-12) 2 * cut else sin(2 * PI * cut * x) / (PI * x)) * window
                table[phase * taps + t] = value; sum += value
            }
            for (t in 0 until taps) table[phase * taps + t] /= sum
        }
    }

    private fun bessel(x: Double): Double {
        var sum = 1.0; var term = 1.0; var k = 1
        while (term > sum * 1e-15) { term *= (x / 2 / k) * (x / 2 / k); sum += term; k++ }
        return sum
    }

    // the samples that are still needed, with room for half a window before the song
    private var held = Array(channels) { DoubleArray(taps * 2 + 8192) }
    private var count = taps / 2 - 1
    private var phase = 0
    private var at = 0
    private var taken = 0L
    private var given = 0L

    /** At most this many frames come out for [frames] more. */
    fun most(frames: Int) = ((frames + taps).toLong() * phases / step + 2).toInt()

    fun put(channel: Int, value: Double) {
        if (count == held[channel].size) held[channel] = held[channel].copyOf(count * 2)
        held[channel][count] = value
    }
    fun next() { count++; taken++ }

    /** For another song at the same rates. */
    fun restart() { count = taps / 2 - 1; phase = 0; at = 0; taken = 0; given = 0 }

    inline fun take(give: (Double) -> Unit) = run(Long.MAX_VALUE, give)

    /** The rest, once the song is over: as long as the song was. */
    inline fun finish(give: (Double) -> Unit) {
        val end = (taken * phases + step - 1) / step
        if (taken == 0L) return
        val last = count - 1
        val known = minOf(taken - 1, last.toLong()).toInt()
        for (k in 1..taps / 2 + 1) { for (c in 0 until channels) put(c, held[c].let { 2 * it[last] - it[last - minOf(k, known)] }); count++ }
        run(end, give)
    }

    /** What comes before the song. */
    private fun lead() {
        val first = taps / 2 - 1
        for (line in held) for (k in 1..first) line[first - k] = 2 * line[first] - line[first + k]
    }

    private inline fun run(end: Long, give: (Double) -> Unit) {
        if (given == 0L && taps <= count) lead()
        while (at + taps <= count && given < end) {
            val row = phase * taps
            for (c in 0 until channels) {
                val line = held[c]
                // four sums side by side: the processor does not have to wait for one addition before the next
                var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0
                var a = row; var b = at; val stop = row + taps
                while (a < stop) {
                    s0 += table[a] * line[b]; s1 += table[a + 1] * line[b + 1]; s2 += table[a + 2] * line[b + 2]; s3 += table[a + 3] * line[b + 3]
                    a += 4; b += 4
                }
                give(s0 + s1 + (s2 + s3))
            }
            given++
            phase += step
            at += phase / phases; phase %= phases
        }
        if (at > 4096) {
            for (line in held) System.arraycopy(line, at, line, 0, count - at)
            count -= at; at = 0
        }
    }
}

/** Noise of a triangular spread: rounded with it, a sample's error is no longer tied to the music. */
internal class Dither {
    private var noise = 0x9E3779B9.toInt()
    private fun half(): Int {
        noise = noise xor (noise shl 13); noise = noise xor (noise ushr 17); noise = noise xor (noise shl 5)
        return noise and 0xFFFF
    }
    /** Up to one unit either way, 65536 being one. */
    fun next(): Long = half().toLong() - half()
}
