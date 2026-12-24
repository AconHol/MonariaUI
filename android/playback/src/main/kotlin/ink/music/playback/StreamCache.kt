package ink.music.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.*
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.data.repo.BackendScope
import ink.music.data.repo.SettingsStorage
import ink.music.data.repo.StreamCacheControl
import java.io.File
import java.util.TreeSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
@OptIn(UnstableApi::class)
internal class StreamCache @Inject constructor(
    @ApplicationContext context: Context,
    settings: SettingsStorage,
    @BackendScope scope: CoroutineScope,
) : StreamCacheControl {
    private val evictor = AdjustableCacheEvictor()
    private val instance = lazy {
        SimpleCache(File(context.cacheDir, "audio_streams"), evictor, StandaloneDatabaseProvider(context))
    }

    init {
        scope.launch {
            settings.flow.map { it.cacheLimitMb }.distinctUntilChanged().collect { limit ->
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

    fun complete(key: String): Boolean {
        val cache = instance.value
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length > 0 && cache.isCached(key, 0, length)
    }

    override suspend fun sizeBytes(): Long = withContext(Dispatchers.IO) { instance.value.cacheSpace }

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            val cache = instance.value
            synchronized(cache) { cache.keys.forEach(cache::removeResource) }
        }
    }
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
