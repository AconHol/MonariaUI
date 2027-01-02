package ink.music.playback

import android.net.Uri
import android.os.HandlerThread
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import ink.music.core.model.*
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** 音量均衡: which level a song gets, where it comes from, and how it is found out beforehand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LevellingTest {
    private val context = RuntimeEnvironment.getApplication()
    private val file = File.createTempFile("loudness", "", context.cacheDir).also(File::delete)
    private val asked = ArrayList<String>()
    private fun track(id: Long, seconds: Int = 200) = Track(id, "$id", emptyList(), AlbumRef(1, "b", null), seconds * 1000L, Fee.FREE, Quality.EXHIGH, true, null)
    private val audio = ResolvedAudio("https://example.com/a", Quality.EXHIGH, DataSource.Factory { ByteArrayDataSource(ByteArray(1)) })
    private fun levelling() = Levelling(file, CoroutineScope(Dispatchers.Unconfined)) { id, _, _ -> asked += id }.also { Thread.sleep(50) }
    private fun meter(db: Double, seconds: Int, peak: Float = 0f) = LoudnessMeter(48_000, 2).apply {
        start(0)
        add(ByteBuffer.allocate(seconds * 48_000 * 8).order(ByteOrder.nativeOrder()).apply { for (f in 0 until seconds * 48_000) repeat(2) { putFloat(if (f == 700) peak else (sin(2 * PI * 1000 * f / 48_000) * 10.0.pow(db / 20)).toFloat()) }; flip() })
    }

    @Test fun nothingIsMadeSoLoudThatItClips() {
        assertEquals("softer without a question", -5f, safeGain(-5f, null), 0f)
        assertEquals("louder only if the peaks are known", 0f, safeGain(4f, null), 0f)
        assertEquals(4f, safeGain(4f, 0.3f), 0f)
        assertEquals("up to 1 dB below full scale", 5.02f, safeGain(8f, 0.5f), 0.01f)
        assertEquals(0f, safeGain(8f, 0.95f), 0f)
        assertEquals("peaks beyond it are brought down to it", -2f, safeGain(-0.5f, 1.2589f), 0.01f)
        assertEquals(-4.5f, Loudness(-9.5f, 1f, true).gain, 0f)
        assertEquals("parts of a song say nothing of its peaks", 0f, Loudness(-20f, 0.1f, false).gain, 0f)
        assertEquals(6f, Loudness(-20f, 0.1f, true).gain, 0f)
    }

    @Test fun tagsSayItForTheSongOrTheAlbum() {
        val tags = ReplayGain(trackDb = -9f, trackPeak = .9f, albumDb = -7f, albumPeak = 1f)
        assertEquals(-5f, tags.gain(GainMode.TRACK)!!, 0f); assertEquals(-3f, tags.gain(GainMode.ALBUM)!!, 0f)
        assertEquals("only one of them", -3f, ReplayGain(albumDb = -7f).gain(GainMode.TRACK)!!, 0f)
        assertEquals(-5f, ReplayGain(trackDb = -9f).gain(GainMode.ALBUM)!!, 0f)
        assertNull(ReplayGain().gain(GainMode.TRACK))
    }

    @Test fun whatIsKnownBestCounts() {
        val levels = levelling()
        levels.about("x", track(1), audio)
        assertEquals("switched off, nothing happens", 0f, levels.gain("x"), 0f); assertNull(levels.meter("x", 48_000, 2)); assertTrue(asked.isEmpty())
        levels.mode = GainMode.TRACK
        assertEquals("the song at hand is asked about at once", listOf("x"), asked)
        assertEquals("until then as most songs are", -4.5f, levels.gain("x"), 0f)
        levels.found("x", Loudness(-8f, .9f, false))
        assertEquals(-6f, levels.gain("x"), 0f); assertEquals("slowly, as it plays", 1f, levels.pace, 0f)
        levels.about("y", track(1), audio)
        assertEquals("the same song again in the queue", -6f, levels.gain("y"), 0f); assertEquals(listOf("x"), asked)
        // heard in part, then in full
        levels.heard("y", meter(-20.0, 20), 200_000_000); assertEquals(-6f, levels.gain("y"), 0f)
        assertNotNull(levels.meter("y", 48_000, 2))
        levels.heard("y", meter(-20.0, 200, peak = .2f), 200_000_000); assertEquals(6f, levels.gain("y"), 0.1f)
        assertNull("no need to measure it again", levels.meter("y", 48_000, 2))
        levels.found("y", Loudness(-3f, 1f, false)); assertEquals("parts do not replace the whole", 6f, levels.gain("y"), 0.1f)
        levels.tags = mapOf(1L to LocalInfo(gain = ReplayGain(trackDb = -10f)))
        assertEquals("tags before all", -6f, levels.gain("x"), 0f)
        levels.mode = GainMode.OFF; assertEquals(0f, levels.gain("x"), 0f)
    }

    @Test fun itIsRememberedButNotForAnotherFile() {
        levelling().apply { mode = GainMode.TRACK; about("x", track(1), audio); found("x", Loudness(-12f, .5f, false)); found("x", Loudness(-12.5f, .5f, true)); about("z", track(2), audio) }
        Thread.sleep(100)
        file.appendText("damaged line\n7:200 x y 1\n")
        asked.clear()
        val later = levelling().apply { mode = GainMode.TRACK; about("x", track(1), audio) }
        assertEquals(-1.5f, later.gain("x"), 0f); assertTrue(asked.isEmpty())
        later.about("w", track(1).copy(name = "another"), audio); assertEquals(listOf("w"), asked)
        later.about("t", track(1), audio.copy(trial = ink.music.data.cloud.TrialWindow(0, 30))); assertEquals("a preview is another thing", listOf("w", "t"), asked)
    }

    /** A song of three parts at three levels. */
    private fun wav(seconds: Int): ByteArray {
        val rate = 44_100; val size = seconds * rate * 4
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(size).apply {
                for (f in 0 until seconds * rate) { val v = (sin(2 * PI * 997 * f / rate) * doubleArrayOf(.1, .4, .25)[f * 3L.toInt() / (seconds * rate) % 3] * 32767).roundToInt().toShort(); putShort(v); putShort(v) }
            }.array()
    }
    private fun scout(song: ResolvedAudio, seconds: Int, near: Boolean, wanted: () -> Boolean = { true }, enough: (List<Loudness>) -> Boolean) =
        scouts(song, seconds, near, wanted) { _, found -> enough(found.map { it.second }) }.map { it.second }
    private fun scouts(song: ResolvedAudio, seconds: Int, near: Boolean, wanted: () -> Boolean = { true }, enough: (LoudnessScout, List<Pair<String, Loudness>>) -> Boolean): List<Pair<String, Loudness>> {
        val found = java.util.Collections.synchronizedList(ArrayList<Pair<String, Loudness>>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val scout = LoudnessScout(context, scope, { near }, { -1 }, { _, _ -> wanted() }, { false }) { id, it -> found += id to it }
        scout.ask("s", song, seconds * 1000L)
        var tries = 0
        while (!enough(scout, found.toList()) && tries++ < 4_000) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(10)); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(1)
            Thread.getAllStackTraces().keys.filterIsInstance<HandlerThread>().firstOrNull { it.name == "loudness" }?.looper?.let { shadowOf(it).idle() }
        }
        scope.cancel(); shadowOf(Looper.getMainLooper()).idle()
        return found.toList()
    }

    @Test fun aFileIsHeardInPlacesAndThenInFull() {
        val pcm = wav(60); val song = File(context.cacheDir, "song.wav").apply { writeBytes(pcm) }
        val found = scout(ResolvedAudio(Uri.fromFile(song).toString(), Quality.LOSSLESS, DefaultDataSource.Factory(context)), 60, near = true) { it.size == 2 }
        val whole = LoudnessMeter(44_100, 2).apply {
            start(0); val shorts = ByteBuffer.wrap(pcm, 44, pcm.size - 44).order(ByteOrder.LITTLE_ENDIAN)
            add(ByteBuffer.allocate((pcm.size - 44) * 2).order(ByteOrder.nativeOrder()).apply { while (shorts.hasRemaining()) putFloat(shorts.getShort() / 32768f); flip() })
        }.result(60_000_000)!!
        assertEquals(listOf(false, true), found.map(Loudness::whole))
        assertEquals(whole.lufs, found[0].lufs, 1f); assertEquals(whole.lufs, found[1].lufs, 0.02f); assertEquals(whole.peak, found[1].peak, 0.001f)
    }

    @Test fun theNextSongDoesNotWaitForTheWholeOfThisOne() {
        val song = ResolvedAudio(Uri.fromFile(File(context.cacheDir, "song.wav").apply { writeBytes(wav(40)) }).toString(), Quality.LOSSLESS, DefaultDataSource.Factory(context))
        var asked = false
        val found = scouts(song, 40, near = true) { scout, found -> if (found.size == 1 && !asked) { asked = true; scout.ask("next", song, 40_000) }; found.size == 4 }
        assertEquals(listOf("s" to false, "next" to false, "s" to true, "next" to true), found.map { it.first to it.second.whole })
    }

    @Test fun whatIsUnknownIsLookedFor() {
        val it = levelling(); it.about("x", track(1), audio)
        assertFalse("switched off", it.wants("x", false)); it.mode = GainMode.TRACK
        assertTrue(it.wants("x", false)); assertTrue(it.wants("x", true)); assertFalse("gone", it.wants("y", false))
        it.found("x", Loudness(-12f, .5f, false)); assertFalse(it.wants("x", false)); assertTrue(it.wants("x", true))
        it.found("x", Loudness(-12f, .5f, true)); assertFalse(it.wants("x", true))
    }

    private class Server(private val file: ByteArray, private val ranges: Boolean = true) : Dispatcher() {
        @Volatile var sent = 0L
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range")?.removePrefix("bytes=")?.split('-')
            if (!ranges || range == null) { sent += file.size; return MockResponse().setBody(Buffer().write(file)) }
            val from = range[0].toInt(); val to = minOf(range[1].toIntOrNull() ?: Int.MAX_VALUE, file.size - 1)
            sent += to - from + 1
            return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/${file.size}").setBody(Buffer().write(file, from, to - from + 1))
        }
    }

    @Test fun ofAStreamOnlyAFewPlacesAreFetched() {
        val pcm = wav(240); val server = Server(pcm)
        MockWebServer().use { web ->
            web.dispatcher = server; web.start()
            val song = ResolvedAudio(web.url("/a.wav").toString(), Quality.LOSSLESS, OkHttpDataSource.Factory(OkHttpClient()))
            val found = scout(song, 240, near = false) { it.isNotEmpty() }
            assertEquals(1, found.size); assertFalse(found[0].whole)
            println("fetched ${server.sent / 1024} of ${pcm.size / 1024} KB: ${found[0]}")
            assertTrue("${server.sent}", server.sent < pcm.size / 7)   // (16 of 240 seconds are heard; what is loaded ahead depends on the threads)
            assertEquals("the song was skipped: nothing is fetched", 0, server.sent.also { server.sent = 0 }.let { scout(song, 240, near = false, wanted = { false }) { false }; server.sent })
        }
    }

    @Test fun itIsTheDecodersWorkToUnpack() {
        val sink = FineSink(context, Silence())
        for (packed in listOf("audio/mpeg", "audio/flac", "audio/mp4a-latm", "audio/opus")) assertFalse(packed, sink.supportsFormat(Format.Builder().setSampleMimeType(packed).setSampleRate(44_100).setChannelCount(2).build()))
        assertTrue(sink.supportsFormat(Format.Builder().setSampleMimeType("audio/raw").setPcmEncoding(C.ENCODING_PCM_24BIT).setSampleRate(44_100).setChannelCount(2).build()))
    }

    @Test fun piecesAreTheFile() {
        val bytes = Random(3).nextBytes(1_000_000)
        fun read(source: DataSource, from: Long): ByteArray {
            val out = Buffer(); val some = ByteArray(7_000)
            assertEquals(bytes.size - from, source.open(DataSpec.Builder().setUri("http://x/").setPosition(from).build()))
            while (true) { val n = source.read(some, 0, some.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(some, 0, n) }
            source.close()
            return out.readByteArray()
        }
        for (from in listOf(0L, 32_768L, 777_777L, 999_999L)) assertArrayEquals(bytes.copyOfRange(from.toInt(), bytes.size), read(Sips(ByteArrayDataSource(bytes), bytes.size.toLong()), from))
        MockWebServer().use { web ->
            web.dispatcher = Server(bytes); web.start()
            val source = Sips(OkHttpDataSource.Factory(OkHttpClient()).createDataSource(), -1)
            source.open(DataSpec(Uri.parse(web.url("/a").toString()), 5_000, C.LENGTH_UNSET.toLong())).let { assertEquals(995_000L, it) }
            source.close()
            web.dispatcher = Server(bytes, ranges = false)
            assertThrows(IOException::class.java) { source.open(DataSpec(Uri.parse(web.url("/a").toString()))) }
            source.close()
        }
    }
}
