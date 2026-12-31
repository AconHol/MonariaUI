package ink.music.playback

import android.media.AudioDeviceInfo.*
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 扬声器播放优化: songs that come to the rate the phone mixes at, in the player's own chain of processors. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MixerRateTest {
    @Test fun whichRateASongIsPlayedAt() {
        val speaker = listOf(TYPE_BUILTIN_EARPIECE, TYPE_BUILTIN_SPEAKER, TYPE_TELEPHONY)
        assertEquals(48_000, mixerRate(44_100, 48_000, speaker))
        assertEquals(48_000, mixerRate(192_000, 48_000, speaker))
        assertEquals(48_000, mixerRate(48_000, 48_000, speaker))
        assertEquals("headphones on a wire: raised", 48_000, mixerRate(44_100, 48_000, speaker + TYPE_WIRED_HEADPHONES))
        assertEquals("but never lowered", 96_000, mixerRate(96_000, 48_000, speaker + TYPE_WIRED_HEADSET))
        for (other in listOf(TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_SCO, TYPE_BLE_HEADSET, TYPE_USB_DEVICE, TYPE_USB_HEADSET, TYPE_HDMI, TYPE_HEARING_AID, TYPE_REMOTE_SUBMIX))
            assertEquals(44_100, mixerRate(44_100, 48_000, speaker + other))
        assertEquals("nothing known", 44_100, mixerRate(44_100, 48_000, emptyList()))
        assertEquals(44_100, mixerRate(44_100, 0, speaker))
        assertEquals("a filter too large for it", 44_056, mixerRate(44_056, 47_999, speaker))
    }

    /** The player's chain, in which only this one processor works. */
    private class Chain(target: Int, first: List<AudioProcessor> = emptyList()) {
        val rate = MixerRate { target }
        val line = AudioProcessingPipeline(ImmutableList.copyOf(first + rate))
        val out = ArrayList<Short>()
        var format: AudioFormat = AudioFormat.NOT_SET
        fun song(from: Int, channels: Int = 2) { format = line.configure(AudioFormat(from, channels, C.ENCODING_PCM_16BIT)); line.flush(AudioProcessor.StreamMetadata.DEFAULT) }
        private fun take(random: Random?) {
            val b = line.output
            // the output takes only part of it at times
            var n = b.remaining() / 2
            if (random != null) n = random.nextInt(n + 1)
            repeat(n) { out += b.getShort() }
        }
        fun feed(pcm: ShortArray, channels: Int = 2, random: Random? = null) {
            var at = 0
            while (at < pcm.size) {
                val n = minOf((random?.nextInt(1, 3000) ?: 1024) * channels, pcm.size - at)
                val b = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
                for (i in 0 until n) b.putShort(pcm[at + i])
                b.flip()
                while (b.hasRemaining()) { line.queueInput(b); take(random) }
                at += n
            }
        }
        /** Over, while there may still be something to be taken. */
        fun end(random: Random? = null) { line.queueEndOfStream(); var tries = 0; while (!line.isEnded) { take(random); check(++tries < 10_000) } }
    }
    private fun tone(rate: Int, from: Int, frames: Int, hz: Double = 997.0, level: Double = 0.5) = ShortArray(frames * 2) {
        val t = (from + it / 2).toDouble() / rate
        (sin(2 * PI * hz * t + if (it % 2 == 0) 0.0 else 1.0) * level * 32767).roundToInt().toShort()
    }
    private fun off(out: List<Short>, rate: Int, at: Int, hz: Double = 997.0, level: Double = 0.5) =
        out[at] - sin(2 * PI * hz * (at / 2) / rate + if (at % 2 == 0) 0.0 else 1.0) * level * 32767

    @Test fun aSongKeepsItsLengthAndSoundHoweverItIsCutUp() {
        for ((from, to) in listOf(44_100 to 48_000, 96_000 to 48_000, 48_000 to 44_100, 192_000 to 48_000)) {
            val whole = Chain(to).apply { song(from); feed(tone(from, 0, from / 2)); end() }
            assertEquals(AudioFormat(to, 2, C.ENCODING_PCM_16BIT), whole.format)
            assertEquals(((from / 2).toLong() * to + from - 1) / from * 2, whole.out.size.toLong())
            for (seed in 1..3) {
                val random = Random(seed)
                val pieces = Chain(to).apply { song(from); feed(tone(from, 0, from / 2), random = random); end(random) }
                assertEquals("$from to $to", whole.out, pieces.out)
            }
            var sum = 0.0
            for (i in 400 until whole.out.size - 400) sum += off(whole.out, to, i).let { it * it }
            val noise = sqrt(sum / whole.out.size)
            assertTrue("$from to $to: $noise of the last bit", noise < 0.75)   // rounding with dither alone is 0.5
        }
    }

    @Test fun songsThatRunIntoEachOtherStaySo() {
        // one tone, cut in the middle of a wave into two songs, as on a live album
        val cut = 22_050 + 13
        val chain = Chain(48_000).apply { song(44_100); feed(tone(44_100, 0, cut)); end() }
        val seam = chain.out.size
        chain.song(44_100); chain.feed(tone(44_100, cut, 22_050)); chain.end()
        var worst = 0.0
        for (i in seam - 400 until seam + 400) {
            // the second song begins on a whole sample, up to one sample after the place where the first one ends
            val near = listOf(0.0, 0.5, 1.0).minOf { shift ->
                val t = (i / 2 - if (i >= seam) shift else 0.0) / 48_000
                abs(chain.out[i] - sin(2 * PI * 997 * t + if (i % 2 == 0) 0.0 else 1.0) * 16_383)
            }
            worst = maxOf(worst, near)
        }
        assertTrue("$worst", worst < 16_383 * 0.05)
    }

    @Test fun silenceStaysSilent() {
        val chain = Chain(48_000).apply { song(44_100); feed(ShortArray(20_000)); end() }
        assertTrue(chain.out.isNotEmpty() && chain.out.all { it == 0.toShort() })
    }

    @Test fun theLoudestIsNotTurnedOver() {
        val loud = ShortArray(20_000) { if (it / 2 / 20 % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
        val chain = Chain(48_000).apply { song(44_100); feed(loud); end() }
        for (i in 2 until chain.out.size) if (abs(chain.out[i].toInt()) > 32_000 && abs(chain.out[i - 2].toInt()) > 32_000)
            assertEquals(chain.out[i - 2] > 0, chain.out[i] > 0)
    }

    @Test fun afterASeekItBeginsAnew() {
        val chain = Chain(48_000).apply { song(44_100); feed(tone(44_100, 0, 5_000)) }
        chain.line.flush(AudioProcessor.StreamMetadata.DEFAULT); chain.out.clear()
        chain.feed(tone(44_100, 0, 5_000)); chain.end()
        assertEquals((5_000L * 48_000 + 44_099) / 44_100 * 2, chain.out.size.toLong())
        for (i in 0 until chain.out.size) assertTrue(abs(off(chain.out, 48_000, i)) < 16_383 * 0.02)
    }

    @Test fun songsAtTheRightRateAndOtherFormatsPassUntouched() {
        val rate = MixerRate { 48_000 }
        assertEquals(AudioFormat.NOT_SET, rate.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))); assertFalse(rate.isActive)
        assertEquals(AudioFormat.NOT_SET, rate.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT))); assertFalse(rate.isActive)
        rate.configure(AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT)); assertTrue(rate.isActive)
    }

    @Test fun costsLittle() {
        val song = tone(44_100, 0, 44_100 * 10)
        Chain(48_000).apply { song(44_100); feed(song); end() }
        val chain = Chain(48_000)
        val from = System.nanoTime()
        chain.song(44_100); chain.feed(song); chain.end()
        val ms = (System.nanoTime() - from) / 1e6
        println("ten seconds of music: $ms ms")
        assertTrue("$ms ms", ms < 2_000)
    }
}
