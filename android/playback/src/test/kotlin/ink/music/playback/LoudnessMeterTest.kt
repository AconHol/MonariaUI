package ink.music.playback

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The loudness of a song, against what the standard says (EBU Tech 3341) and against ffmpeg. */
class LoudnessMeterTest {
    private fun pcm(frames: Int, channels: Int, sample: (frame: Int, channel: Int) -> Double) = ByteBuffer.allocate(frames * channels * 4).order(ByteOrder.nativeOrder()).apply {
        for (f in 0 until frames) for (c in 0 until channels) putFloat(sample(f, c).toFloat())
        flip()
    }
    private fun tone(rate: Int, seconds: Double, db: Double, hz: Double = 1000.0, channels: Int = 2) =
        pcm((rate * seconds).toInt(), channels) { f, _ -> sin(2 * PI * hz * f / rate) * 10.0.pow(db / 20) }
    private fun db(peak: Float) = 20 * log10(peak)

    @Test fun tonesHaveTheLoudnessTheyShould() {
        for (rate in listOf(44_100, 48_000, 96_000, 192_000)) for (level in listOf(-23.0, -33.0)) {
            val found = LoudnessMeter(rate, 2).apply { start(0); add(tone(rate, 20.0, level)) }.result(20_000_000)!!
            assertEquals("$rate Hz", level, found.lufs.toDouble(), 0.1)
            assertEquals(level, db(found.peak).toDouble(), 0.1)
            assertTrue(found.whole)
        }
    }

    @Test fun quietPartsDoNotCount() {
        // the standard's own cases: 10 s, 60 s and 10 s; and five levels one after the other
        fun song(vararg parts: Pair<Double, Double>) = LoudnessMeter(48_000, 2).apply { start(0); for ((level, seconds) in parts) add(tone(48_000, seconds, level)) }.result(0)!!.lufs.toDouble()
        assertEquals(-23.0, song(-36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0), 0.1)
        assertEquals(-23.0, song(-72.0 to 10.0, -36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0, -72.0 to 10.0), 0.1)
        assertEquals(-23.0, song(-26.0 to 20.0, -20.0 to 20.1, -26.0 to 20.0), 0.1)
        assertNull("nothing but silence", LoudnessMeter(48_000, 2).apply { start(0); add(pcm(96_000, 2) { _, _ -> 0.0 }) }.result(2_000_000))
    }

    @Test fun peaksBetweenTheSamplesAreSeen() {
        // a quarter of the sampling rate, met 45 degrees off its peaks: every sample is 3 dB below them
        val found = LoudnessMeter(48_000, 2).apply { start(0); add(pcm(48_000, 2) { f, _ -> sin(PI / 2 * f + PI / 4) * 0.5 }) }.result(0)!!
        assertEquals(-6.0, db(found.peak).toDouble(), 0.3)
    }

    @Test fun oneChannelIsHeardOnBothSides() {
        val one = LoudnessMeter(48_000, 1).apply { start(0); add(tone(48_000, 5.0, -20.0, channels = 1)) }.result(0)!!
        assertEquals(-20.0, one.lufs.toDouble(), 0.1)
    }

    @Test fun partsInAnyOrderAreTheWhole() {
        val random = Random(4); val rate = 44_100
        val song = pcm(rate * 30, 2) { f, _ -> random.nextDouble(-1.0, 1.0) * if (f / rate % 7 < 3) 0.4 else 0.1 }
        fun part(from: Int, to: Int) = song.duplicate().order(ByteOrder.nativeOrder()).apply { position(from * 8); limit(to * 8) }
        val whole = LoudnessMeter(rate, 2).apply { start(0); add(song) }.result(30_000_000)!!
        val parts = LoudnessMeter(rate, 2).apply {
            for ((from, to) in listOf(20 to 30, 0 to 8, 5 to 21)) { start(from * rate.toLong()); add(part(from * rate, from * rate + 777)); add(part(from * rate + 777, to * rate)) }
        }.result(30_000_000)!!
        assertEquals(whole.lufs, parts.lufs, 0.05f); assertEquals(whole.peak, parts.peak, 0.02f); assertTrue(parts.whole)
        val half = LoudnessMeter(rate, 2).apply { start(0); add(part(0, 15 * rate)) }.result(30_000_000)!!
        assertFalse(half.whole)
    }

    /** Real songs, which are not part of the repository: raw floating point at 48 kHz next to what ffmpeg says of it. */
    @Test fun agreesWithFfmpeg() {
        val folder = System.getenv("LOUDNESS_SONGS")?.let(::File)
        assumeTrue(folder?.isDirectory == true)
        for (file in folder!!.listFiles { f -> f.extension == "f32" }!!.sorted()) {
            val (lufs, peak) = File(file.path.removeSuffix("f32") + "txt").readText().trim().split(' ').map(String::toDouble)
            val song = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN); val frames = song.limit() / 8
            val from = System.nanoTime()
            val whole = LoudnessMeter(48_000, 2).apply { start(0); add(song) }.result(frames * 1_000_000L / 48_000)!!
            val ms = (System.nanoTime() - from) / 1_000_000
            val places = LoudnessMeter(48_000, 2).apply { for (i in 0 until 8) {
                val at = frames.toLong() * (2 * i + 1) / 16 - 48_000; start(at); add(song.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { position((at * 8).toInt()); limit(position() + 96_000 * 8) })
            } }.result(0)!!
            println("${file.name}: %.2f LUFS, ffmpeg %.1f; peak %.2f dB, ffmpeg %.1f; eight places %+.2f; %d ms".format(whole.lufs, lufs, db(whole.peak), peak, places.lufs - whole.lufs, ms))
            assertEquals(lufs, whole.lufs.toDouble(), 0.1); assertEquals(peak, db(whole.peak).toDouble(), 0.35)
            assertTrue(abs(places.lufs - whole.lufs) < 1.5)
        }
    }
}
