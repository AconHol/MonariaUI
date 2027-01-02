package ink.music.playback

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/** How loud a song is as a whole, in LUFS, and its highest peak between the samples too (1 = full scale). [whole]: from all of it, not from parts. */
internal data class Loudness(val lufs: Float, val peak: Float, val whole: Boolean)

/**
 * Measures a song by ITU-R BS.1770: every tenth of a second on its own, so that it may be heard in any order, in parts,
 * or some of it twice.
 */
internal class LoudnessMeter(private val rate: Int, private val channels: Int) {
    private val tenth = (rate / 10).coerceAtLeast(1)
    /** The energy of each tenth of a second, below 0 where nothing was heard. */
    private var tenths = FloatArray(0)
    private var frame = 0L
    private var sum = 0.0
    private var full = false
    private var highest = 0f
    private val ears = Array(channels) { Ear(rate, weight(it)) }

    /** One channel stands for two speakers; the surrounds count more, the subwoofer not at all. */
    private fun weight(channel: Int) = when { channels == 1 -> 2.0; channels < 5 || channel < 3 -> 1.0; channels >= 6 && channel == 3 -> 0.0; else -> 1.41 }

    /** What comes next is the song from [frame] on. */
    fun start(frame: Long) {
        this.frame = frame.coerceAtLeast(0)
        sum = 0.0; full = this.frame % tenth == 0L
        ears.forEach(Ear::rest)
    }

    /** Takes what there is in [pcm], which is left as it is: floating point, a sample of every channel after the other. */
    fun add(pcm: ByteBuffer) {
        var at = pcm.position(); val end = pcm.limit() - 4 * channels
        while (at <= end) {
            for (ear in ears) { sum += ear.hear(pcm.getFloat(at)); at += 4 }
            if (++frame % tenth == 0L) { if (full) keep((frame / tenth - 1).toInt(), (sum / tenth).toFloat()); sum = 0.0; full = true }
        }
    }

    private fun keep(index: Int, energy: Float) {
        if (index >= MOST) return
        if (index >= tenths.size) { val old = tenths.size; tenths = tenths.copyOf(maxOf(index + 1, old * 2, 3_000)); tenths.fill(-1f, old) }
        tenths[index] = energy
        for (ear in ears) highest = maxOf(highest, ear.peak)
    }

    /** Null: nothing but silence so far. [lengthUs]: of the whole song, 0 if it is not known. */
    fun result(lengthUs: Long): Loudness? {
        var heard = 0; var run = 0
        val blocks = ArrayList<Double>()
        for (i in tenths.indices) {
            if (tenths[i] < 0) { run = 0; continue }
            heard++
            if (++run >= 4) blocks += (tenths[i].toDouble() + tenths[i - 1] + tenths[i - 2] + tenths[i - 3]) / 4
        }
        fun louderThan(energy: Double) = blocks.filter { it > energy }.takeIf { it.isNotEmpty() }?.average()
        val rough = louderThan(10.0.pow((-70 + OFFSET) / 10)) ?: return null
        val energy = louderThan(maxOf(rough / 10, 10.0.pow((-70 + OFFSET) / 10))) ?: return null
        return Loudness((10 * log10(energy) - OFFSET).toFloat(), highest, whole = lengthUs > 0 && heard * 100_000L >= lengthUs * 95 / 100)
    }

    /** One channel: the two filters of the standard, which make up for how a head hears, and the peaks. */
    private class Ear(rate: Int, private val weight: Double) {
        private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
        private val c1: Double; private val c2: Double
        init {
            var k = tan(PI * 1681.974450955533 / rate); var q = 0.7071752369554196
            val high = 10.0.pow(3.999843853973347 / 20); val band = high.pow(0.4996667741545416)
            var a0 = 1 + k / q + k * k
            b0 = (high + band * k / q + k * k) / a0; b1 = 2 * (k * k - high) / a0; b2 = (high - band * k / q + k * k) / a0
            a1 = 2 * (k * k - 1) / a0; a2 = (1 - k / q + k * k) / a0
            k = tan(PI * 38.13547087602444 / rate); q = 0.5003270373238773
            a0 = 1 + k / q + k * k
            c1 = 2 * (k * k - 1) / a0; c2 = (1 - k / q + k * k) / a0
        }
        private var s1 = 0.0; private var s2 = 0.0; private var t1 = 0.0; private var t2 = 0.0
        private val last = FloatArray(TAPS * 2)
        private var at = 0
        private var missing = TAPS
        var peak = 0f

        fun rest() { s1 = 0.0; s2 = 0.0; t1 = 0.0; t2 = 0.0; missing = TAPS }

        /** The energy of a sample. */
        fun hear(sample: Float): Double {
            peaks(sample)
            val x = sample.toDouble()
            val y = b0 * x + s1; s1 = b1 * x - a1 * y + s2; s2 = b2 * x - a2 * y
            val z = y + t1; t1 = -2 * y - c1 * z + t2; t2 = y - c2 * z
            return z * z * weight
        }

        private fun peaks(sample: Float) {
            last[at] = sample; last[at + TAPS] = sample
            at = (at + 1) % TAPS
            peak = maxOf(peak, abs(sample))
            if (missing > 1) { missing--; return }   // the leap into the middle of a song is not a peak of it
            for (row in BETWEEN) { var v = 0f; for (t in 0 until TAPS) v += row[t] * last[at + t]; peak = maxOf(peak, abs(v)) }
        }
    }

    private companion object {
        const val OFFSET = 0.691
        /** Three hours. */
        const val MOST = 108_000
        const val TAPS = 12
        /** What lies a quarter, half and three quarters of the way between the two samples in the middle. */
        val BETWEEN = Array(3) { part ->
            val row = DoubleArray(TAPS) { t ->
                val x = t - (TAPS / 2 - 1) - (part + 1) / 4.0
                sin(PI * x) / (PI * x) * (0.5 + 0.5 * kotlin.math.cos(PI * x / (TAPS / 2 + 0.25)))
            }
            FloatArray(TAPS) { (row[it] / row.sum()).toFloat() }
        }
    }
}
