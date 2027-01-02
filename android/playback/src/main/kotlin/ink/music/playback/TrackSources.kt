package ink.music.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.*
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.model.*
import ink.music.data.cloud.TrialWindow
import ink.music.data.repo.DownloadedAudioLookup
import ink.music.data.repo.MediaHttp
import ink.music.data.repo.Unreached
import ink.music.data.repo.VersionResolver
import ink.music.data.repo.SettingsStorage
import ink.music.playback.codec.LosslessExtractors
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*

internal class SourceFailure(val error: AppError) : IOException()

/** A song kept whole needs no address any more, but the player wants one. */
private const val KEPT = "https://cache.invalid/"

internal data class ResolvedAudio(
    val uri: String, val quality: Quality, val dataSource: DataSource.Factory,
    val key: String? = null, val trial: TrialWindow? = null, val lxSource: String? = null,
    val version: SongVersion? = null,
) {
    /** The phone's own file (a local song, a download), not a stream. */
    val file: Boolean get() = !uri.startsWith("http")
}

@Singleton
@OptIn(UnstableApi::class)
internal class TrackResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsStorage, private val cache: StreamCache, private val mediaHttp: MediaHttp,
    private val lx: ink.music.data.lx.LxSources, val versions: VersionResolver,
    private val downloads: Set<@JvmSuppressWildcards DownloadedAudioLookup>,
) {
    /** All of it is on the phone. */
    fun near(audio: ResolvedAudio) = audio.file || audio.key?.let(cache::complete) == true
    /** In bytes, -1 if it is not known. */
    fun length(audio: ResolvedAudio) = audio.key?.let(cache::length) ?: -1L

    suspend fun resolve(track: Track): ResolvedAudio {
        val config = settings.current()
        suspend fun play(version: SongVersion): ResolvedAudio? {
            val song = version.song
            val script = lx.scripts.value.find { it.id == version.source }
            val media = when {
                script?.type == SourceType.LX -> {
                    val stream = lx.resolve(song,config.streamQuality,mediaHttp.sourceInfo(song),script.id)
                        ?: return null
                    ResolvedAudio(stream.url,stream.quality,OkHttpDataSource.Factory(mediaHttp.open),lxSource = stream.name)
                }
                song.platform == Platform.LOCAL -> {
                    val uri = song.ref?.let(android.net.Uri::parse)
                    if (uri?.scheme != "content" || uri.authority != "media") return null
                    ResolvedAudio(uri.toString(),song.maxQuality,DefaultDataSource.Factory(context))
                }
                else -> {
                    val file = downloads.firstNotNullOfOrNull { it.find(song.id) }
                    if (file != null) ResolvedAudio(file.uri,file.quality,DefaultDataSource.Factory(context))
                    else pluginAudio(song,config)
                }
            }
            return if (media.trial != null) null else media.copy(version = version)
        }
        return try {
            versions.resolve(track, config) { version ->
                try { play(version) } catch (error: SourceFailure) { if (error.error == AppError.Offline) throw error else null }
            }
        } catch (_: Unreached) { throw SourceFailure(AppError.Offline) }
            ?: throw SourceFailure(AppError.NotAvailable(track.unavailable ?: Unavailable.REMOVED))
    }

    private suspend fun pluginAudio(track: Track, config: AppSettings): ResolvedAudio {
        val access = mediaHttp.access(track)
        val upstream = OkHttpDataSource.Factory(access.client)
        fun cached(quality: Quality): ResolvedAudio? {
            val key = "stream:${track.id}:${quality.name}"
            return if (cache.complete(key)) ResolvedAudio(KEPT, quality, cache.kept(), key) else null
        }

        var failure: AppError = AppError.NotAvailable(track.unavailable ?: Unavailable.NO_COPYRIGHT)
        val qualities = Quality.entries.take(minOf(config.streamQuality,Quality.LOSSLESS).ordinal + 1).asReversed()
        for ((index, quality) in qualities.withIndex()) {
            cached(quality)?.let { return it }
            when (val result = access.stream(quality)) {
                is Outcome.Success -> {
                    val url = result.value
                    if (url.trial != null || url.durationMs?.isShortPreview(track.durationMs) == true)
                        throw SourceFailure(AppError.NotAvailable(Unavailable.VIP_ONLY))
                    if (url.headers.isNotEmpty()) upstream.setDefaultRequestProperties(url.headers)
                    val key = "stream:${track.id}:${url.quality.name}"
                    return ResolvedAudio(url.url, url.quality, cache.wrap(upstream, config.cacheWhilePlaying && config.cacheLimitMb > 0), key)
                }
                is Outcome.Failure -> {
                    failure = result.error
                    if (failure == AppError.Offline) {
                        qualities.drop(index + 1).firstNotNullOfOrNull(::cached)?.let { return it }
                    }
                    if (failure !is AppError.NotAvailable) break
                }
            }
        }
        throw SourceFailure(failure)
    }
}

@OptIn(UnstableApi::class)
internal class TrackSourceFactory(
    private val resolver: TrackResolver,
    private val scope: CoroutineScope,
    private val onResolved: (MediaItem, ResolvedAudio) -> Unit,
) : MediaSource.Factory {
    private var drm: DrmSessionManagerProvider? = null
    private var policy: LoadErrorHandlingPolicy? = null

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = apply { drm = provider }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = apply { this.policy = policy }
    override fun getSupportedTypes() = intArrayOf(C.CONTENT_TYPE_OTHER)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource = DeferredTrackSource(mediaItem, resolver, scope) { audio ->
        val progressive = ProgressiveMediaSource.Factory(audio.dataSource, LosslessExtractors())
        drm?.let(progressive::setDrmSessionManagerProvider)
        policy?.let(progressive::setLoadErrorHandlingPolicy)
        val child = progressive.createMediaSource(mediaItem.buildUpon().setUri(audio.uri).setCustomCacheKey(audio.key).build())
        onResolved(mediaItem, audio)
        val trial = audio.trial ?: return@DeferredTrackSource child
        ClippingMediaSource.Builder(child).setStartPositionMs(trial.start * 1000)
            .setEndPositionMs(trial.end * 1000).build()
    }
}

@OptIn(UnstableApi::class)
private class DeferredTrackSource(
    private val item: MediaItem,
    private val resolver: TrackResolver,
    private val scope: CoroutineScope,
    private val source: (ResolvedAudio) -> MediaSource,
) : CompositeMediaSource<Unit>() {
    private var preparation: Job? = null
    private var generation = 0
    private var child: MediaSource? = null
    private var versionTrack: Track? = null
    private var failure: IOException? = null

    override fun getMediaItem() = item

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val handler = Handler(checkNotNull(Looper.myLooper()))
        val version = ++generation
        preparation = scope.launch(Dispatchers.IO) {
            val resolved = try {
                val track = item.track() ?: throw SourceFailure(AppError.NotAvailable(Unavailable.REMOVED))
                Result.success(resolver.resolve(track))
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                Result.failure(error)
            } catch (_: RuntimeException) {
                Result.failure(SourceFailure(AppError.Unknown(null)))
            }
            handler.post {
                if (version != generation) return@post
                resolved.onSuccess { audio ->
                    try {
                        versionTrack = audio.version?.song
                        val media = source(audio)
                        child = media
                        prepareChildSource(Unit, media)
                    } catch (_: RuntimeException) {
                        failure = SourceFailure(AppError.Unknown(null))
                    }
                }.onFailure { failure = it as IOException }
            }
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        failure?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(id: Unit, mediaSource: MediaSource, timeline: Timeline) {
        // A source may omit preview fields. Reject a short file as soon as the extractor
        // supplies its duration, before exposing that timeline to the player.
        val expected = versionTrack?.durationMs
        if (expected != null && !timeline.isEmpty && timeline.getWindow(0, Timeline.Window()).durationMs.isShortPreview(expected)) {
            failure = SourceFailure(AppError.NotAvailable(Unavailable.VIP_ONLY))
            return
        }
        refreshSourceInfo(object : ForwardingTimeline(timeline) {
            override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
                return super.getWindow(windowIndex, window, defaultPositionProjectionUs).apply { mediaItem = item }
            }
        })
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long) =
        checkNotNull(child).createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) = checkNotNull(child).releasePeriod(mediaPeriod)

    override fun releaseSourceInternal() {
        generation++
        preparation?.cancel()
        preparation = null
        super.releaseSourceInternal()
        child = null
        failure = null
    }
}
