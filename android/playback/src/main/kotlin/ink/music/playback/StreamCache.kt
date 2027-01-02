package ink.music.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.*
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.data.repo.BackendScope
import ink.music.data.repo.SettingsStorage
import ink.music.data.repo.StreamCacheControl
import java.io.File
import java.io.FileNotFoundException
import java.util.TreeSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
@OptIn(UnstableApi::class)
internal class StreamCache(context: Context, limitMb: Flow<Int>, scope: CoroutineScope) : StreamCacheControl {
    @Inject constructor(@ApplicationContext context: Context, settings: SettingsStorage, @BackendScope scope: CoroutineScope) :
        this(context, settings.flow.map { it.cacheLimitMb }, scope)

    private val evictor = AdjustableCacheEvictor()
    private val instance = lazy {
        SimpleCache(File(context.cacheDir, "audio_streams"), evictor, StandaloneDatabaseProvider(context))
    }

    init {
        scope.launch {
            limitMb.distinctUntilChanged().collect { limit ->
                evictor.limit = limit.coerceAtLeast(0).toLong() * 1024 * 1024
                if (instance.isInitialized()) synchronized(instance.value) { evictor.trim(instance.value) }
            }
        }
    }

    fun wrap(upstream: DataSource.Factory, allowWrites: Boolean): DataSource.Factory {
        val cache = CacheDataSource.Factory().setCache(instance.value).setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        if (!allowWrites) cache.setCacheWriteDataSinkFactory(null)
        return cache
    }

    /** For a song kept whole: what is in the cache and nothing else, for there is no address behind it. */
    fun kept(): DataSource.Factory = wrap({ Nowhere }, false)

    fun complete(key: String): Boolean {
        val length = length(key)
        return length > 0 && instance.value.isCached(key, 0, length)
    }

    /** Of the whole song, as the server said, -1 if it has not yet. */
    fun length(key: String): Long = ContentMetadata.getContentLength(instance.value.getContentMetadata(key))

    override suspend fun sizeBytes(): Long = withContext(Dispatchers.IO) { instance.value.cacheSpace }

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            val cache = instance.value
            synchronized(cache) { cache.keys.forEach(cache::removeResource) }
        }
    }
}

/** What was kept of a song went while it played: the cache was cleared, or made room. (Of this kind, as the player asks for no missing file twice.) */
internal class CacheGone : FileNotFoundException()

@OptIn(UnstableApi::class)
private object Nowhere : DataSource {
    override fun addTransferListener(transferListener: TransferListener) = Unit
    override fun open(dataSpec: DataSpec): Long = throw CacheGone()
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw CacheGone()
    override fun getUri() = null
    override fun close() = Unit
}

@OptIn(UnstableApi::class)
private class AdjustableCacheEvictor : CacheEvictor {
    @Volatile var limit: Long = 2048L * 1024 * 1024
    private var bytes = 0L
    private val spans = TreeSet(compareBy<CacheSpan>(CacheSpan::lastTouchTimestamp).thenBy(CacheSpan::key).thenBy(CacheSpan::position))

    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        trim(cache, length.coerceAtLeast(0))
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        if (spans.add(span)) bytes += span.length
        trim(cache)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        if (spans.remove(span)) bytes -= span.length
    }

    override fun onSpanTouched(cache: Cache, previous: CacheSpan, current: CacheSpan) {
        onSpanRemoved(cache, previous)
        onSpanAdded(cache, current)
    }

    fun trim(cache: Cache, incoming: Long = 0) {
        val target = (limit - incoming).coerceAtLeast(0)
        while (bytes > target && spans.isNotEmpty()) {
            val span = spans.first()
            cache.removeSpan(span)
            if (spans.contains(span)) break
        }
    }
}
