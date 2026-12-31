package ink.music.playback.usb

import ink.music.playback.PcmResampler
import ink.music.playback.usb.qiny.UsbAudioOutputFormat
import ink.music.playback.usb.qiny.UsbAudioSyncType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

internal fun dacFormat(bits: Int = 24, slot: Int = (bits + 7) / 8, channels: Int = 2, rates: List<Int> = listOf(44_100, 48_000, 96_000), alt: Int = 1) =
    UsbAudioOutputFormat(1, alt, 1, 1024, 1, UsbAudioSyncType.ASYNCHRONOUS, 0x81, 4, 1, channels, slot, bits, false, 0, 0, rates, false, 0, 0)

class PcmPackerTest {
    private fun bytes(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun sample(from: ByteBuffer, slot: Int): Int {
        var value = 0
        repeat(slot) { value = value or ((from.get().toInt() and 0xFF) shl (8 * (4 - slot + it))) }
        return value
    }

    @Test fun everyBitOfA24BitSampleArrives() {
        val values = IntArray(4000) { if (it < 4) intArrayOf(-0x800000, 0x7FFFFF, -1, 0)[it] else Random(it).nextInt(-0x800000, 0x800000) }
        val source = bytes(values.size * 4).apply { values.forEach { putFloat(it / 8388608f) }; flip() }
        for ((bits, slot) in listOf(24 to 3, 24 to 4, 32 to 4)) {
            val packer = PcmPacker(true, 2, 96_000, dacFormat(bits, slot), 96_000)
            val out = bytes(packer.room(2000))
            packer.pack(source.duplicate(), 2000, out); out.flip()
            assertEquals(values.size * slot, out.remaining())
            values.forEach { assertEquals(it shl 8, sample(out, slot)) }
        }
    }

    @Test fun a16BitSampleIsOnlyWidened() {
        val source = bytes(65536 * 2).apply { for (v in -32768..32767) putShort(v.toShort()); flip() }
        for ((bits, slot) in listOf(16 to 2, 24 to 3, 32 to 4)) {
            val packer = PcmPacker(false, 2, 44_100, dacFormat(bits, slot), 44_100)
            val out = bytes(packer.room(32768))
            packer.pack(source.duplicate(), 32768, out); out.flip()
            for (v in -32768..32767) assertEquals(v shl 16, sample(out, slot))
        }
    }

    @Test fun fewerBitsAreRoundedWithoutClippingOrBias() {
        val packer = PcmPacker(true, 2, 48_000, dacFormat(16), 48_000)
        val source = bytes(20_000 * 8).apply { repeat(20_000) { putFloat(1f); putFloat(0.25f / 32768) }; flip() }
        val out = bytes(packer.room(20_000))
        packer.pack(source, 20_000, out); out.flip()
        var sum = 0.0
        repeat(20_000) { assertTrue(sample(out, 2) shr 16 >= 32766); sum += sample(out, 2) shr 16 }
        // a quarter of the last bit is kept in the average, where plain rounding loses it
        assertEquals(0.25, sum / 20_000, 0.03)
    }

    @Test fun channelsOfTheSongGoToThoseOfTheDac() {
        fun pack(channels: Int, to: Int, frame: FloatArray): List<Float> {
            val packer = PcmPacker(true, channels, 48_000, dacFormat(24, 3, to), 48_000)
            val out = bytes(packer.room(1))
            packer.pack(bytes(channels * 4).apply { frame.forEach(::putFloat); flip() }, 1, out); out.flip()
            return List(to) { sample(out, 3) / 2147483648f }
        }
        assertEquals(listOf(0.5f, 0.5f), pack(1, 2, floatArrayOf(0.5f)))
        assertEquals(listOf(0.5f, -0.25f, 0f, 0f), pack(2, 4, floatArrayOf(0.5f, -0.25f)))
        assertEquals(listOf(0.125f), pack(2, 1, floatArrayOf(0.5f, -0.25f)))
        // 5.1 at full scale everywhere does not clip; the low-frequency channel is left out
        pack(6, 2, FloatArray(6) { 0.5f }).forEach { assertEquals(0.5f, it, 1e-5f) }
        assertEquals(listOf(0f, 0f), pack(6, 2, floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f)))
        val left = pack(6, 2, floatArrayOf(0f, 0f, 0f, 0f, 0.5f, 0f))
        assertTrue(left[0] > 0.1f); assertEquals(0f, left[1], 0f)
    }

    private fun convert(from: Int, to: Int, tone: Double, seconds: Double = 0.25): DoubleArray {
        val frames = (from * seconds).toInt()
        val sampler = PcmResampler(from, to, 1)
        val out = ArrayList<Double>()
        var n = 0
        while (n < frames) {
            repeat(minOf(997, frames - n)) { sampler.put(0, sin(2 * PI * tone * n / from)); sampler.next(); n++ }
            sampler.take { out += it }
        }
        sampler.finish { out += it }
        assertEquals("as long as the song", (frames.toLong() * to + from - 1) / from, out.size.toLong())
        return out.toDoubleArray()
    }

    /** What is left of [out] once the tone it should be is taken away, in dB. */
    private fun residue(out: DoubleArray, rate: Int, tone: Double): Double {
        val edge = out.size / 8
        var worst = 0.0
        for (i in edge until out.size - edge) worst = maxOf(worst, abs(out[i] - sin(2 * PI * tone * i / rate)))
        return 20 * log10(worst + 1e-12)
    }

    @Test fun otherSamplingRatesKeepTheToneAndItsPlaceInTime() {
        for ((from, to) in listOf(44_100 to 48_000, 48_000 to 44_100, 96_000 to 48_000, 88_200 to 48_000, 192_000 to 44_100, 44_100 to 96_000, 22_050 to 48_000)) {
            assertTrue("$from to $to", residue(convert(from, to, 1_000.0), to, 1_000.0) < -100)
        }
        assertTrue(residue(convert(44_100, 48_000, 19_000.0), 48_000, 19_000.0) < -100)
    }

    @Test fun whatTheNewRateCannotHoldDoesNotFoldBack() {
        for ((from, to, tone) in listOf(Triple(96_000, 48_000, 30_000.0), Triple(192_000, 44_100, 25_000.0), Triple(88_200, 48_000, 28_000.0))) {
            val out = convert(from, to, tone)
            val edge = out.size / 8
            val loudest = out.copyOfRange(edge, out.size - edge).maxOf(::abs)
            assertTrue("$from to $to: ${20 * log10(loudest)} dB", 20 * log10(loudest) < -100)
        }
    }

    @Test fun volumeSteps() {
        assertEquals(0f, usbLevel(0), 0f); assertEquals(1f, usbLevel(VOLUME_STEPS), 0f)
        for (s in 1..VOLUME_STEPS) assertTrue(usbLevel(s) > usbLevel(s - 1))
        // a DAC not known yet: never above −20 dB, whatever the phone stood at
        for (db in listOf(0f, -3f, -20f, -60f, Float.NEGATIVE_INFINITY, Float.NaN)) assertTrue(usbLevel(gentleStep(db)) in 0.004f..0.101f)
    }
}
