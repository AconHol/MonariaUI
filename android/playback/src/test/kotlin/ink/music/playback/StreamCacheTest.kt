package ink.music.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StreamCacheTest {
    private val bytes = Random(7).nextBytes(300_000)
    private fun spec(at: Long = 0) = DataSpec.Builder().setUri(Uri.parse("https://cache.invalid/")).setKey("song").setPosition(at).build()
    private fun DataSource.all(at: Long = 0): ByteArray = try {
        open(spec(at))
        val out = ByteArrayOutputStream()
        val part = ByteArray(8192)
        while (true) { val n = read(part, 0, part.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(part, 0, n) }
        out.toByteArray()
    } finally { close() }

    @Test fun aSongThatWentFromTheCacheIsNotLookedForOnTheNetwork() = runBlocking {
        val cache = StreamCache(RuntimeEnvironment.getApplication(), flowOf(100), CoroutineScope(Dispatchers.IO))
        assertFalse(cache.complete("song"))
        assertArrayEquals(bytes, cache.wrap({ ByteArrayDataSource(bytes) }, true).createDataSource().all())
        assertTrue(cache.complete("song"))
        assertArrayEquals(bytes, cache.kept().createDataSource().all())
        assertArrayEquals(bytes.copyOfRange(200_000, 300_000), cache.kept().createDataSource().all(200_000))
        cache.clear()
        assertFalse(cache.complete("song"))
        val gone = assertThrows(CacheGone::class.java) { cache.kept().createDataSource().all(200_000) }
        val load = LoadErrorHandlingPolicy.LoadErrorInfo(LoadEventInfo(1, spec(), 0), MediaLoadData(C.DATA_TYPE_MEDIA), gone, 1)
        assertEquals("told at once, not after three tries", C.TIME_UNSET, DefaultLoadErrorHandlingPolicy().getRetryDelayMsFor(load))
    }
}
