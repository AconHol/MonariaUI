package ink.music.playback

import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.*
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.google.common.primitives.ImmutableIntArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** The player's own sink up to an output that writes down what comes: nothing is lost, and every song has its level. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FineSinkTest {
    private val heard = ArrayList<Float>()
    private val opened = ArrayList<Pair<Int, Int>>()

    private inner class Recorder(private val refuses: Int = C.ENCODING_INVALID) : AudioOutputProvider {
        override fun getFormatSupport(formatConfig: FormatConfig): FormatSupport = FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
        override fun getOutputConfig(formatConfig: FormatConfig): OutputConfig = formatConfig.format.let {
            OutputConfig.Builder().setEncoding(it.pcmEncoding).setSampleRate(it.sampleRate).setChannelMask(Util.getAudioTrackChannelConfig(it.channelCount)).setBufferSize(1 shl 16).build()
        }
        override fun getAudioOutput(config: OutputConfig): AudioOutput {
            if (config.encoding == refuses) throw InitializationException()
            opened += config.encoding to config.sampleRate
            return object : PlainOutput(config) {
                private var frames = 0L
                override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
                    buffer.order(ByteOrder.nativeOrder())
                    frames += buffer.remaining() / Util.getPcmFrameSize(config.encoding, Integer.bitCount(config.channelMask))
                    while (buffer.hasRemaining()) heard += if (config.encoding == C.ENCODING_PCM_FLOAT) buffer.getFloat() else buffer.getShort() / 32768f
                    return true
                }
                override fun getPositionUs() = frames * 1_000_000 / config.sampleRate
                override fun getBufferSizeInFrames() = 1_000L
                override fun play() = Unit
                override fun pause() = Unit
                override fun stop() = Unit
                override fun flush() { frames = 0 }
                override fun release() = tell(AudioOutput.Listener::onReleased)
            }
        }
        override fun addListener(listener: AudioOutputProvider.Listener) = Unit
        override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
        override fun release() = Unit
    }

    private fun format(encoding: Int, rate: Int = 48_000, channels: Int = 2) =
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding).setSampleRate(rate).setChannelCount(channels).build()
    private fun song(name: String): Pair<Timeline, MediaPeriodId> {
        val timeline = SinglePeriodTimeline(10_000_000, true, false, false, null, MediaItem.Builder().setMediaId(name).setUri("a://$name").build())
        return timeline to MediaPeriodId(timeline.getUidOfPeriod(0))
    }
    private fun AudioSink.set(format: Format, name: String? = null, map: IntArray? = null) = configure(AudioSinkConfig.Builder(format).apply {
        if (map != null) setOutputChannelMapping(ImmutableIntArray.copyOf(map))
        if (name != null) song(name).let { (timeline, id) -> setTimeline(timeline); setMediaPeriodId(id) }
    }.build())
    private fun AudioSink.give(pcm: ByteArray, frameBytes: Int, rate: Int = 48_000, fromUs: Long = 0) {
        for (at in pcm.indices step 1000 * frameBytes) {
            val n = minOf(1000 * frameBytes, pcm.size - at)
            val buffer = ByteBuffer.allocateDirect(n).order(ByteOrder.LITTLE_ENDIAN).put(pcm, at, n).apply { flip() }
            var tries = 0
            while (!handleBuffer(buffer, fromUs + at / frameBytes * 1_000_000L / rate, 1)) { ShadowSystemClock.advanceBy(Duration.ofMillis(10)); check(++tries < 2_000) { "stuck" } }
            assertFalse(buffer.hasRemaining())
        }
    }
    private fun AudioSink.finish() { var tries = 0; while (!isEnded) { playToEndOfStream(); check(++tries < 100) } }
    private fun noise(samples: Int, bytes: Int, seed: Int = 1) = ByteArray(samples * bytes).also { Random(seed).nextBytes(it) }
    /** Little-endian whole numbers as parts of full scale. */
    private fun values(pcm: ByteArray, bytes: Int) = List(pcm.size / bytes) { i ->
        var v = 0; for (b in 0 until bytes) v = v or ((pcm[i * bytes + b].toInt() and 0xFF) shl (8 * (4 - bytes + b)))
        (v / 2147483648.0).toFloat()
    }

    @Test fun everyBitOfEveryFormatArrives() {
        for ((encoding, bytes) in listOf(C.ENCODING_PCM_16BIT to 2, C.ENCODING_PCM_24BIT to 3, C.ENCODING_PCM_32BIT to 4)) for (channels in listOf(1, 2, 6)) {
            heard.clear(); opened.clear()
            val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder(), SongLevel(Levels()))
            assertTrue(sink.supportsFormat(format(encoding, channels = channels)))
            val pcm = noise(6_000 * channels, bytes)
            sink.set(format(encoding, channels = channels)); sink.play(); sink.give(pcm, bytes * channels); sink.finish()
            assertSame("$encoding in $channels", values(pcm, bytes), 960 * channels)
            assertEquals(listOf(C.ENCODING_PCM_FLOAT to 48_000), opened)
        }
        heard.clear()
        val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder())
        assertEquals("decoders are asked for it", AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format(C.ENCODING_PCM_FLOAT)))
        // Android 8 and 9 crash on it: 16 bits come from their decoders, and what is in floating point itself still plays
        try {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 28)
            assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(format(C.ENCODING_PCM_FLOAT)))
        } finally { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 35) }
        val random = Random(2); val floats = List(8_000) { random.nextFloat() * 2.4f - 1.2f }
        sink.set(format(C.ENCODING_PCM_FLOAT)); sink.play()
        sink.give(ByteBuffer.allocate(32_000).order(ByteOrder.LITTLE_ENDIAN).apply { floats.forEach(::putFloat) }.array(), 8); sink.finish()
        assertSame("beyond full scale as well", floats)
    }

    @Test fun songsOfAllKindsFollowEachOtherOnOneOutput() {
        val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder(), MixerRate { 48_000 })
        val one = noise(4_000, 2); val two = noise(4_000, 3); val three = noise(3_002, 3, 7)
        sink.set(format(C.ENCODING_PCM_16BIT)); sink.play(); sink.give(one, 4)
        sink.set(format(C.ENCODING_PCM_24BIT)); sink.handleDiscontinuity(); sink.give(two, 6, fromUs = 2_000_000)
        sink.set(format(C.ENCODING_PCM_24BIT, channels = 1)); sink.handleDiscontinuity()
        sink.give(three, 3, fromUs = 3_000_000); sink.finish()
        assertSame("one after the other", values(one, 2) + values(two, 3) + List(960) { heard[8_000 + it] } + values(three, 3).drop(960))
        assertEquals("one channel is another output", 2, opened.size)
        opened.clear(); heard.clear(); sink.reset()
        sink.set(format(C.ENCODING_PCM_16BIT, 44_100)); sink.play(); sink.give(noise(44_100, 2), 4, 44_100)
        sink.set(format(C.ENCODING_PCM_24BIT, 96_000)); sink.handleDiscontinuity(); sink.give(noise(96_000, 3), 6, 96_000, 2_000_000); sink.finish()
        assertEquals("they are brought to the same rate", 1, opened.size)
        assertEquals(96_000.0, heard.size.toDouble(), 4.0)
    }

    @Test fun channelsAreChosenAsTheDecoderSays() {
        for ((encoding, bytes) in listOf(C.ENCODING_PCM_16BIT to 2, C.ENCODING_PCM_24BIT to 3, C.ENCODING_PCM_32BIT to 4)) {
            heard.clear()
            val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder()); val pcm = noise(6_000, bytes)
            sink.set(format(encoding, channels = 3), map = intArrayOf(2, 0)); sink.play(); sink.give(pcm, bytes * 3); sink.finish()
            val all = values(pcm, bytes)
            assertSame("$encoding", List(4_000) { all[it / 2 * 3 + if (it % 2 == 0) 2 else 0] })
        }
    }

    @Test fun fineSoundHasOtherSpeedsToo() {
        val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder())
        sink.set(format(C.ENCODING_PCM_24BIT)); sink.play()
        sink.playbackParameters = PlaybackParameters(2f)
        sink.give(noise(192_000, 3), 6); sink.finish()
        assertEquals(96_000.0, heard.size.toDouble(), 6_000.0)
        assertEquals(2_000_000.0, sink.getCurrentPositionUs(true).toDouble(), 50_000.0)
        assertEquals(1, opened.size)
    }

    @Test fun aPhoneWithoutFloatingPointGets16Bits() {
        val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder(refuses = C.ENCODING_PCM_FLOAT))
        val cd = noise(8_000, 2)
        sink.set(format(C.ENCODING_PCM_16BIT)); sink.play(); sink.give(cd, 4)
        assertSame("these are the same", values(cd, 2))
        heard.clear()
        val fine = noise(8_000, 3)
        sink.set(format(C.ENCODING_PCM_24BIT)); sink.handleDiscontinuity(); sink.give(fine, 6, fromUs = 1_000_000); sink.finish()
        assertEquals(listOf(C.ENCODING_PCM_16BIT to 48_000), opened)
        values(fine, 3).zip(heard).forEach { (was, now) -> assertTrue(abs(was - now) <= 2 / 32768f) }
    }

    private class Levels(private val of: Map<String, Float> = emptyMap()) : SongLevels {
        var late: Float? = null
        val meters = LinkedHashMap<String, LoudnessMeter>()
        val said = ArrayList<String>()
        override fun gain(id: String?) = late ?: of[id] ?: 0f
        override var pace = 20f
        override fun meter(id: String, rate: Int, channels: Int) = LoudnessMeter(rate, channels).also { meters[id] = it }
        override fun heard(id: String, meter: LoudnessMeter, lengthUs: Long) { assertSame(meters[id], meter); assertEquals(10_000_000, lengthUs); if (said.lastOrNull() != id) said += id }
    }
    private fun steady(frames: Int) = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(frames * 2) { putShort(8192) } }.array()
    /** But for the 20 ms that the player fades in at each start. */
    private fun assertSame(what: String, song: List<Float>, from: Int = 1_920) {
        assertEquals(what, song.size, heard.size)
        for (i in from until song.size) assertEquals("$what at $i", song[i], heard[i], 0f)
    }
    private fun db(db: Double) = (0.25 * 10.0.pow(db / 20)).toFloat()

    @Test fun everySongHasItsLevelFromItsFirstSampleOn() {
        val levels = Levels(mapOf("a" to -6f, "b" to 3f, "c" to 0f))
        val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder(), SongLevel(levels))
        sink.set(format(C.ENCODING_PCM_16BIT), "a"); sink.play(); sink.give(steady(48_000), 4)
        sink.set(format(C.ENCODING_PCM_16BIT), "b"); sink.handleDiscontinuity(); sink.give(steady(48_000), 4, fromUs = 10_000_000)
        sink.set(format(C.ENCODING_PCM_16BIT), "c"); sink.handleDiscontinuity(); sink.give(steady(5_000), 4, fromUs = 20_000_000); sink.finish()
        assertSame("levels", List(96_000) { db(-6.0) } + List(96_000) { db(3.0) } + List(10_000) { 0.25f })
        assertEquals(listOf("a", "b", "c"), levels.said)
        // measured as it is, not as it is played
        assertEquals(levels.meters.getValue("a").result(0)!!.peak, levels.meters.getValue("b").result(0)!!.peak, 0f)
    }

    @Test fun whatBecomesKnownLaterComesGently() {
        val levels = Levels(mapOf("a" to -4f))
        val sink = FineSink(RuntimeEnvironment.getApplication(), Recorder(), SongLevel(levels))
        sink.set(format(C.ENCODING_PCM_16BIT), "a"); sink.play(); sink.give(steady(10_000), 4)
        levels.late = -6f; levels.pace = 1f
        sink.give(steady(144_000), 4, fromUs = 208_333)
        sink.finish()
        assertEquals(db(-4.0), heard[20_000], 1e-4f); assertEquals(db(-5.0), heard[20_000 + 96_000], 1e-4f)
        assertEquals("two decibels in two seconds", db(-6.0), heard[20_000 + 192_200], 1e-6f); assertEquals(db(-6.0), heard.last(), 0f)
        for (i in 2_000 until heard.size) assertTrue(abs(heard[i] - heard[i - 2]) < 1e-5f)
    }
}
