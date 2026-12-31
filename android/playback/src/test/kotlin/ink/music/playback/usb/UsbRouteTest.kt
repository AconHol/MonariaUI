package ink.music.playback.usb

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import ink.music.core.model.AppSettings
import ink.music.core.testing.FakeBackend
import ink.music.playback.usb.qiny.HardwareVolumeRange
import ink.music.playback.usb.qiny.UsbAudioOutputFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** A whole player on its way to a DAC and back again. Time stands still but for [run]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsbRouteTest {
    private val context = RuntimeEnvironment.getApplication()

    /** It plays what it has as time passes, on whichever thread. */
    private class Dac : UsbDac {
        override val key = "1:2"
        override val formats = listOf(dacFormat(24))
        override val rates: List<Int> = emptyList()
        override val volumeRange: HardwareVolumeRange? = null
        override fun setVolume(value: Int) = false
        override fun prepare(format: UsbAudioOutputFormat, rate: Int) = true
        override fun open(format: UsbAudioOutputFormat, rate: Int, ringFrames: Int, gain: Float) = Stream(rate, ringFrames, format.frameBytes).also { it.level = gain; stream = it }
        @Volatile var stream: Stream? = null
        @Volatile var closed = false
        override fun close() { closed = true }
    }
    private class Stream(val rate: Int, val room: Int, val frameBytes: Int) : UsbStream {
        private var queued = 0L; private var played = 0L; private var paused = false
        @Volatile var gone = false
        @Volatile var level = 0f
        var total = 0L
        @Synchronized override fun write(pcm: ByteBuffer): Int {
            if (gone) return -1
            val n = minOf(pcm.remaining().toLong(), (room - queued) * frameBytes).toInt()
            pcm.position(pcm.position() + n); queued += n / frameBytes
            return n
        }
        @Synchronized override fun setPaused(paused: Boolean) { this.paused = paused }
        override fun setGain(gain: Float) { level = gain }
        @Synchronized override fun flush() { queued = 0; played = 0 }
        @Synchronized override fun stats(out: LongArray) { out[0] = played; out[1] = queued; out[2] = 0 }
        override fun close(settle: Boolean) { gone = true }
        @Synchronized fun run(ms: Long) { if (!paused && !gone) { val n = minOf(queued, rate * ms / 1000); queued -= n; played += n; total += n } }
    }

    /** PCM as it is: the JVM has no codecs. */
    private class PcmRenderer(handler: Handler, listener: AudioRendererEventListener, sink: AudioSink) : DecoderAudioRenderer<PcmDecoder>(handler, listener, sink) {
        override fun getName() = "PcmRenderer"
        override fun supportsFormatInternal(format: Format) = if (format.sampleMimeType == MimeTypes.AUDIO_RAW) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE
        override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) = PcmDecoder(format)
        override fun getOutputFormat(decoder: PcmDecoder) = decoder.format
    }
    private class PcmDecoder(val format: Format) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>(arrayOfNulls(4), arrayOfNulls(4)) {
        init { setInitialInputBufferSize(1 shl 16) }
        override fun getName() = "pcm"
        override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
        override fun createOutputBuffer() = SimpleDecoderOutputBuffer(::releaseOutputBuffer)
        override fun createUnexpectedDecodeException(error: Throwable) = DecoderException("", error)
        override fun decode(input: DecoderInputBuffer, output: SimpleDecoderOutputBuffer, reset: Boolean): DecoderException? {
            val data = input.data!!
            output.init(input.timeUs, data.remaining()).put(data).flip()
            return null
        }
    }

    private val backend = FakeBackend()
    private lateinit var exclusive: UsbExclusive
    private lateinit var player: ExoPlayer
    private lateinit var route: UsbRoute
    private var volume: Int? = null
    private var pauseWhenGone = true
    private var there = true
    private var dac: Dac? = null
    private var opened = 0

    private fun song(seconds: Int): Uri {
        val rate = 44_100; val size = seconds * rate * 4
        val file = File.createTempFile("song", ".wav", context.cacheDir)
        file.writeBytes(ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(size).array())
        return Uri.fromFile(file)
    }

    @Before fun set() {
        runBlocking { backend.settings.update { it: AppSettings -> it.copy(usbExclusive = true) } }
        exclusive = UsbExclusive(context, backend.settings)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(exclusive.on)
        val main = Handler(Looper.getMainLooper())
        val output = UsbOutput({ from, event -> main.post { route.on(from, event) } })
        fun own(float: Boolean) = DefaultAudioSink.Builder(context).setEnableFloatOutput(float).setAudioOutputProvider(output).build()
        val sink = RoutedAudioSink(DefaultAudioSink.Builder(context).build(), own(true), own(false), output)
        player = ExoPlayer.Builder(context, RenderersFactory { handler, _, audio, _, _ -> arrayOf(PcmRenderer(handler, audio, sink)) }).build()
        route = UsbRoute(context, player, output, exclusive, { pauseWhenGone }, { volume = it }, { there })
        player.setMediaItems(listOf(MediaItem.fromUri(song(40)), MediaItem.fromUri(song(40))))
        player.prepare()
    }

    @After fun end() { route.close(); player.release() }

    private fun run(ms: Long) {
        repeat((ms / 10).toInt()) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            dac?.stream?.run(10)
            shadowOf(player.playbackLooper).idle()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
    private fun until(what: String, limitMs: Long = 20_000, done: () -> Boolean) {
        var spent = 0L
        while (!done()) { check(spent < limitMs) { "never: $what; state ${player.playbackState} ${player.playerError}" }; run(10); Thread.sleep(1); spent += 10 }
    }
    private fun plugIn() { dac = Dac(); route.use(UsbTarget("1:2") { opened++; dac }) }
    private fun startOnDac() {
        plugIn()
        player.prepare(); player.play()   // (as the app plays from rest)
        until("the DAC plays") { route.held && player.isPlaying && player.currentPosition > 1_000 }
    }

    @Test fun pluggedInWhileMusicPlaysItGoesOnThere() {
        player.play()
        until("the normal way") { player.playbackState == Player.STATE_READY }
        assertFalse(route.held); assertNull(volume)
        player.seekTo(20_000)
        plugIn()
        until("the DAC plays") { route.held && player.isPlaying && player.currentPosition > 21_000 }
        assertEquals(1, opened)
        assertTrue("it starts gently", dac!!.stream!!.level in 0.004f..0.1f)
        // the volume keys
        val before = volume!!
        route.volumeUp(); run(20)
        assertEquals(before + 1, volume); assertEquals(usbLevel(before + 1), dac!!.stream!!.level, 0f)
    }

    @Test fun pulledOutItPausesAndTheNextPlayIsTheNormalWay() {
        startOnDac()
        val at = player.currentPosition
        dac!!.stream!!.gone = true
        route.use(null); run(100)
        assertFalse(player.playWhenReady); assertFalse(route.held); assertNull(volume)
        assertEquals(at.toDouble(), player.currentPosition.toDouble(), 300.0)
        player.prepare(); player.play(); run(200)
        assertNull(player.playerError); assertEquals(1, opened)
    }

    @Test fun pulledOutItGoesOnIfTheSettingSaysSo() {
        pauseWhenGone = false
        startOnDac()
        there = false
        dac!!.stream!!.gone = true
        run(50)
        route.use(null)
        until("the normal way") { player.playbackState == Player.STATE_READY && !route.held }
        assertTrue(player.playWhenReady)
    }

    @Test fun aMinuteOfRestGivesTheDacBack() {
        startOnDac()
        val first = dac!!
        player.pause(); run(100)
        val at = player.currentPosition
        run(55_000); assertTrue(route.held); assertFalse(first.closed)
        until("given back") { first.closed }
        run(50)
        assertFalse(route.held); assertEquals(at.toDouble(), player.currentPosition.toDouble(), 30.0)
        dac = Dac()
        player.prepare(); player.play()
        until("taken again") { route.held && player.isPlaying && player.currentPosition > at + 500 }
        assertEquals(2, opened)
    }

    @Test fun silentForAMomentItIsTriedOnceMoreThenLeft() {
        startOnDac()
        val first = dac!!
        val next = Dac()
        first.stream!!.gone = true
        dac = next
        until("the second try") { next.stream != null && route.held && player.isPlaying }
        assertTrue(first.closed); assertEquals(2, opened)
        run(1_000)
        next.stream!!.gone = true
        until("the normal way") { !route.held && player.playbackState == Player.STATE_READY }
        run(500)
        assertEquals("no third", 2, opened); assertTrue(player.playWhenReady)
    }

    @Test fun theWholeQueuePlaysToItsEnd() {
        startOnDac()
        player.seekTo(1, 38_000)
        until("the end") { player.playbackState == Player.STATE_ENDED }
        val first = dac!!
        until("given back", 70_000) { first.closed }
        dac = Dac()
        player.seekTo(0, 0)
        until("once more") { route.held && player.isPlaying && player.currentPosition > 500 }
    }
}
