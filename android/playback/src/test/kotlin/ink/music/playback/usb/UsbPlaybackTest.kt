package ink.music.playback.usb

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import androidx.media3.exoplayer.audio.DefaultAudioSink
import ink.music.playback.usb.qiny.HardwareVolumeRange
import ink.music.playback.usb.qiny.UsbAudioOutputFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The player's audio chain with a pretended DAC at its end: what arrives there, and what the player believes of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsbPlaybackTest {
    private var clock = 1_000L

    private inner class Dac(override val formats: List<UsbAudioOutputFormat> = listOf(dacFormat(16, alt = 1), dacFormat(24, alt = 2))) : UsbDac {
        override val key = "1:2"
        override val rates: List<Int> = emptyList()
        override val volumeRange = HardwareVolumeRange(-60 * 256, 6 * 256, 256)
        var ownVolume: Int? = null
        override fun setVolume(value: Int) = true.also { ownVolume = value }
        val prepared = ArrayList<Pair<Int, Int>>()
        var deaf = false
        var closed = false
        lateinit var stream: Stream
        val opened = ArrayList<Stream>()
        override fun prepare(format: UsbAudioOutputFormat, rate: Int) = !deaf && prepared.add(format.bitResolution to rate)
        override fun open(format: UsbAudioOutputFormat, rate: Int, ringFrames: Int, gain: Float) = Stream(format.frameBytes, rate, ringFrames, gain).also { stream = it; opened += it }
        override fun close() { closed = true }
    }

    private inner class Stream(val frameBytes: Int, val rate: Int, val room: Int, var level: Float) : UsbStream {
        val heard = ByteArrayOutputStream()
        private val waiting = ArrayDeque<Byte>()
        private var paused = false
        private var played = 0L
        var gone = false
        /** Frames that get lost on the way: never reported as played. */
        var lose = 0L
        val queued get() = waiting.size / frameBytes
        override fun write(pcm: ByteBuffer): Int {
            if (gone) return -1
            val n = minOf(pcm.remaining(), room * frameBytes - waiting.size)
            repeat(n) { waiting += pcm.get() }
            return n
        }
        override fun setPaused(paused: Boolean) { this.paused = paused }
        override fun setGain(gain: Float) { level = gain }
        override fun flush() { waiting.clear(); played = 0 }
        override fun stats(out: LongArray) { out[0] = played; out[1] = queued.toLong(); out[2] = 0 }
        override fun close(settle: Boolean) { gone = true }
        fun run(ms: Long) {
            if (paused || gone) return
            val n = minOf(queued.toLong(), rate * ms / 1000)
            repeat((n * frameBytes).toInt()) { heard.write(waiting.removeFirst().toInt()) }
            val lost = minOf(lose, n); lose -= lost
            played += n - lost
        }
    }

    private val events = ArrayList<UsbOutput.Event>()
    private val usb = UsbOutput({ _, event -> events += event }) { clock }.apply { level = 0.5f }
    private val context = RuntimeEnvironment.getApplication()
    private fun own(float: Boolean) = DefaultAudioSink.Builder(context).setEnableFloatOutput(float).setAudioOutputProvider(usb).build()
    private val shared = Shared(DefaultAudioSink.Builder(context).build())
    private class Shared(sink: AudioSink) : androidx.media3.exoplayer.audio.ForwardingAudioSink(sink) {
        var used = false
        override fun configure(audioSinkConfig: AudioSinkConfig) { used = true; super.configure(audioSinkConfig) }
    }
    private val sink = RoutedAudioSink(shared, own(true), own(false), usb)

    private fun format(encoding: Int, rate: Int, channels: Int = 2) =
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding).setSampleRate(rate).setChannelCount(channels).build()
    private fun configure(encoding: Int, rate: Int) = sink.configure(AudioSinkConfig.Builder(format(encoding, rate)).build())

    private fun pass(ms: Long = 10) { clock += ms; dac?.opened?.lastOrNull()?.run(ms) }
    private var dac: Dac? = null
    private fun plugIn(it: Dac = Dac()) = it.also { d -> dac = d; usb.source = UsbSource { d } }

    /** Gives [pcm] to the player's sink in buffers, as a decoder does, while time passes; the position never goes back. */
    private fun feed(pcm: ByteArray, frameBytes: Int, rate: Int, fromUs: Long = 0, each: () -> Unit = {}) {
        var at = 0; var tries = 0
        var last = 0L
        while (at < pcm.size) {
            val n = minOf(4096 * frameBytes, pcm.size - at)
            val buffer = ByteBuffer.allocateDirect(n).order(ByteOrder.LITTLE_ENDIAN).put(pcm, at, n).apply { flip() }
            while (!sink.handleBuffer(buffer, fromUs + at / frameBytes * 1_000_000L / rate, 1)) {
                pass(); check(++tries < 5_000) { "stuck" }
                val now = sink.getCurrentPositionUs(false)
                if (now != AudioSink.CURRENT_POSITION_NOT_SET) { assertTrue("back from $last to $now", now >= last - 1); last = now }
            }
            at += n; each()
        }
    }
    private fun playOut(): Long {
        val from = clock
        while (!sink.isEnded) { sink.playToEndOfStream(); if (sink.isEnded) break; pass(); check(clock - from < 10_000) { "never ends" } }
        return clock - from
    }

    /** 24-bit noise, little-endian. */
    private fun noise(frames: Int, seed: Int = 1, bytes: Int = 3) = ByteArray(frames * 2 * bytes).also { kotlin.random.Random(seed).nextBytes(it) }
    /** Every bit is the same, but for the 20 ms that the player fades in at each start. */
    private fun assertSame(song: ByteArray, heard: ByteArray, rate: Int) {
        val from = rate / 50 * 6
        assertEquals(song.size, heard.size)
        assertArrayEquals(song.copyOfRange(from, song.size), heard.copyOfRange(from, heard.size))
    }
    private val heard get() = dac!!.stream.heard.toByteArray()

    @Test fun highResolutionArrivesBitForBit() {
        val dac = plugIn()
        val song = noise(96_000)
        configure(C.ENCODING_PCM_24BIT, 96_000); sink.play()
        feed(song, 6, 96_000); playOut()
        assertSame(song, heard, 96_000)
        assertEquals(listOf(24 to 96_000), dac.prepared)
        assertEquals(1_000_000L, sink.getCurrentPositionUs(true), 1)
        assertFalse(shared.used)
        assertEquals("its own volume stands at 0 dB", 0, dac.ownVolume)
        assertEquals(UsbOutput.Event.Playing(24, 96_000), events.single())
    }
    private fun assertEquals(a: Long, b: Long, by: Long) = assertEquals(a.toDouble(), b.toDouble(), by.toDouble())

    @Test fun cdQualityIsOnlyWidenedAndTheNextSongFollowsWithoutAGap() {
        val dac = plugIn()
        val one = noise(30_000, 1, 2); val two = noise(30_000, 2, 2)
        configure(C.ENCODING_PCM_16BIT, 44_100); sink.play()
        feed(one, 4, 44_100)
        configure(C.ENCODING_PCM_16BIT, 44_100)
        sink.handleDiscontinuity()
        feed(two, 4, 44_100, fromUs = 5_000_000); playOut()
        val both = one + two
        assertSame(ByteArray(both.size / 2 * 3) { if (it % 3 == 0) 0 else both[it / 3 * 2 + it % 3 - 1] }, heard, 44_100)
        assertEquals(1, dac.opened.size)
    }

    @Test fun aSongOfAnotherRateWaitsForTheOneBefore() {
        val dac = plugIn()
        configure(C.ENCODING_PCM_16BIT, 44_100); sink.play()
        feed(noise(20_000, 1, 2), 4, 44_100)
        configure(C.ENCODING_PCM_24BIT, 96_000)
        feed(noise(20_000), 6, 96_000); playOut()
        assertEquals(20_000 * 6, dac.opened[0].heard.size())
        assertEquals(20_000 * 6, dac.opened[1].heard.size())
        assertEquals(listOf(24 to 44_100, 24 to 96_000), dac.prepared)
    }

    @Test fun aRateTheDacDoesNotHaveIsConverted() {
        val dac = plugIn(Dac(listOf(dacFormat(24, rates = listOf(48_000)))))
        configure(C.ENCODING_PCM_16BIT, 44_100); sink.play()
        feed(noise(44_100, 1, 2), 4, 44_100); playOut()
        assertEquals(listOf(24 to 48_000), dac.prepared)
        assertEquals(48_000 * 6, dac.stream.heard.size())
        assertEquals(1_000_000L, sink.getCurrentPositionUs(true), 30)
    }

    @Test fun aJumpKeepsTheDacAndCountsFromTheNewPlace() {
        val dac = plugIn()
        configure(C.ENCODING_PCM_24BIT, 48_000); sink.play()
        feed(noise(48_000), 6, 48_000)
        sink.flush()
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, sink.getCurrentPositionUs(false))
        assertEquals("the old place is not heard any more", 0, dac.stream.queued)
        val before = heard.size
        val rest = noise(24_000, 3)
        feed(rest, 6, 48_000, fromUs = 60_000_000); playOut()
        assertSame(rest, heard.copyOfRange(before, heard.size), 48_000)
        assertEquals(60_500_000L, sink.getCurrentPositionUs(true), 30)
        assertEquals(1, dac.opened.size)
    }

    @Test fun pausedNothingMoves() {
        plugIn()
        configure(C.ENCODING_PCM_24BIT, 48_000); sink.play()
        feed(noise(24_000), 6, 48_000)
        sink.pause()
        val at = sink.getCurrentPositionUs(false); val size = heard.size
        repeat(50) { pass() }
        assertEquals(at, sink.getCurrentPositionUs(false)); assertEquals(size, heard.size)
        sink.play(); playOut()
        assertEquals(24_000 * 6, heard.size)
    }

    @Test fun speedChangesWithHighResolutionAndBack() {
        val dac = plugIn()
        configure(C.ENCODING_PCM_24BIT, 48_000); sink.play()
        feed(noise(48_000, 1), 6, 48_000)
        sink.playbackParameters = PlaybackParameters(2f)
        feed(noise(96_000, 2), 6, 48_000, fromUs = 1_000_000)
        sink.playbackParameters = PlaybackParameters.DEFAULT
        val last = noise(48_000, 3)
        feed(last, 6, 48_000, fromUs = 3_000_000); playOut()
        assertEquals("1 s, then 2 s at double speed, then 1 s", 3 * 48_000.0, heard.size / 6.0, 3_000.0)
        assertSame(last, heard.copyOfRange(heard.size - last.size, heard.size), 48_000)   // exact again
        assertEquals(4_000_000L, sink.getCurrentPositionUs(true), 30)
        assertEquals("the DAC never notices", 1, dac.opened.size)
    }

    @Test fun theEndIsReachedEvenIfPacketsWereLost() {
        val dac = plugIn()
        configure(C.ENCODING_PCM_24BIT, 48_000); sink.play()
        feed(noise(24_000), 6, 48_000)
        dac.stream.lose = 2_000
        assertTrue(playOut() < 1_000)
    }

    @Test fun pulledOutTheMusicGoesOnTheNormalWay() {
        val dac = plugIn()
        configure(C.ENCODING_PCM_24BIT, 48_000); sink.play()
        feed(noise(48_000), 6, 48_000)
        dac.stream.gone = true
        val buffer = ByteBuffer.allocateDirect(6000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(20) { assertFalse(sink.handleBuffer(buffer, 1_000_000, 1)); pass() }
        assertEquals(1, events.count { it == UsbOutput.Event.Lost })
        assertTrue(dac.closed)
        // what the service does then
        sink.reset(); usb.giveBack()
        configure(C.ENCODING_PCM_16BIT, 48_000)
        assertTrue(shared.used)
        // and with another DAC
        plugIn(); sink.reset(); usb.giveBack()
        configure(C.ENCODING_PCM_16BIT, 48_000); sink.play()
        feed(noise(1_000, 1, 2), 4, 48_000)
        assertEquals(1, this.dac!!.opened.size)
    }

    @Test fun aDacThatCannotBeHadLeavesTheNormalWay() {
        var asked = 0
        usb.source = UsbSource { asked++; null }
        repeat(3) { configure(C.ENCODING_PCM_16BIT, 44_100); sink.reset() }
        assertTrue(shared.used); assertEquals(1, asked); assertEquals(listOf<UsbOutput.Event>(UsbOutput.Event.Lost), events)
        // one that opens but does not take any format
        events.clear()
        plugIn().deaf = true
        configure(C.ENCODING_PCM_16BIT, 44_100); sink.play()
        val buffer = ByteBuffer.allocateDirect(4000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(3) { sink.handleBuffer(buffer, 0, 1) }
        assertEquals(listOf<UsbOutput.Event>(UsbOutput.Event.Lost), events)
    }

    @Test fun givenBackAtTheEndItIsTakenAgainForTheNextPlay() {
        val dac = plugIn()
        configure(C.ENCODING_PCM_16BIT, 44_100); sink.play()
        feed(noise(5_000, 1, 2), 4, 44_100); playOut()
        usb.giveBack()
        assertTrue(dac.closed)
        sink.flush()
        feed(noise(5_000, 1, 2), 4, 44_100); playOut()
        assertEquals(2, dac.opened.size)
        assertEquals(5_000 * 6, heard.size)
    }

    @Test fun volumeOfTheKeysAndOfTheSongMultiply() {
        val dac = plugIn()
        configure(C.ENCODING_PCM_16BIT, 44_100); sink.play()
        feed(noise(5_000, 1, 2), 4, 44_100)
        assertEquals(0.5f, dac.stream.level, 0f)
        sink.setVolume(0.5f); assertEquals(0.25f, dac.stream.level, 0f)
        usb.level = 1f; assertEquals(0.5f, dac.stream.level, 0f)
    }

    @Test fun withoutADacNothingIsDifferent() {
        assertEquals(shared.getFormatSupport(format(C.ENCODING_PCM_FLOAT, 96_000)), sink.getFormatSupport(format(C.ENCODING_PCM_FLOAT, 96_000)))
        configure(C.ENCODING_PCM_16BIT, 44_100)
        assertTrue(shared.used); assertTrue(events.isEmpty())
        // with one, decoders are asked for all they have
        plugIn()
        sink.reset()
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format(C.ENCODING_PCM_FLOAT, 96_000)))
    }
}
