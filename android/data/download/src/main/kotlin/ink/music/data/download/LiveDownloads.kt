package ink.music.data.download

import android.content.Context
import androidx.work.*
import dagger.Binds
import dagger.Module
import dagger.hilt.migration.DisableInstallInCheck
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.multibindings.IntoSet
import ink.music.core.contract.DownloadRepository
import ink.music.core.model.*
import ink.music.data.repo.BackendScope
import ink.music.data.repo.DownloadedAudio
import ink.music.data.repo.DownloadedAudioLookup
import ink.music.data.repo.SettingsStorage
import ink.music.data.repo.StoredTrack
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val DOWNLOAD_WORK = "ink.music.download"
internal const val TRACK_ID = "trackId"

@Singleton
internal class LiveDownloads @Inject constructor(
    private val store: DownloadStore, private val manager: WorkManager,
    private val folder: MusicFolder, private val publisher: SongPublisher,
    private val settings: SettingsStorage, @BackendScope scope: CoroutineScope,
) : DownloadRepository, DownloadedAudioLookup {
    private val operations = Mutex()

    /** The songs that were put into Music/Monaria and have been taken away since. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val gone = store.flow.map { saved -> saved.values.mapNotNullTo(HashSet<String>()) { it.shared } }.distinctUntilChanged()
        .flatMapLatest { songs -> if (songs.isEmpty()) flowOf(emptySet()) else folder.changes.onStart { emit(Unit) }.map { folder.missing(songs) } }
        .distinctUntilChanged().flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, emptySet())

    private fun inApp(entry: StoredDownload) = store.file(entry).isFile

    override val items = combine(store.flow, manager.getWorkInfosByTagFlow(DOWNLOAD_WORK), gone) { saved, work, gone ->
        val states = work.associate { it.id.toString() to it.state }
        saved.values.toList().asReversed().map { entry ->
            if (entry.state in active && states[entry.id]?.isFinished == true) {
                entry.item().copy(state = DownloadState.Failed(AppError.Unknown(null)))
            } else {
                val shared = entry.shared != null && entry.shared !in gone
                if (entry.state == TransferState.DONE && !shared && !inApp(entry)) entry.item().copy(state = DownloadState.Missing)
                else entry.item().copy(inMusic = shared)
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        // Waiting downloads follow the "Wi-Fi only" setting as it is now: a download queued under one value used to keep
        // it, so turning the setting off did not release downloads stuck waiting for Wi-Fi. The first value (app start)
        // also moves downloads queued with the old Wi-Fi transport request (never met on Ethernet or behind a VPN).
        scope.launch {
            var first = true
            settings.flow.map { it.downloadOnWifiOnly }.distinctUntilChanged().collect { wifiOnly ->
                operations.withLock {
                    for (entry in store.flow.first().values.filter { it.state in active }) {
                        val work = manager.getWorkInfoByIdFlow(UUID.fromString(entry.id)).first()
                        when {
                            work == null -> requeue(entry, wifiOnly)
                            work.state == WorkInfo.State.ENQUEUED && (first || entry.wifiOnly != wifiOnly) -> {
                                manager.cancelWorkById(work.id)
                                requeue(entry, wifiOnly)
                            }
                        }
                    }
                }
                first = false
            }
        }
    }

    /** Puts a waiting download back in the queue under a new work id, with the network rule [wifiOnly]. */
    private suspend fun requeue(entry: StoredDownload, wifiOnly: Boolean) {
        val moved = entry.copy(id = UUID.randomUUID().toString(), wifiOnly = wifiOnly, state = TransferState.QUEUED, progress = 0f)
        try { store.replace(moved) } catch (_: IOException) { return }
        schedule(moved)
    }

    override fun isDownloaded(trackId: Long): Flow<Boolean> = items.map { entries ->
        entries.any { it.track.id == trackId && it.state == DownloadState.Done }
    }.distinctUntilChanged()

    override suspend fun find(trackId: Long): DownloadedAudio? {
        val entry = store.get(trackId) ?: return null
        if (entry.state != TransferState.DONE) return null
        val file = store.file(entry)
        val address = if (file.isFile) file.toURI().toString()
            else entry.shared?.takeIf { withContext(Dispatchers.IO) { folder.missing(setOf(it)).isEmpty() } } ?: return null
        return DownloadedAudio(address, entry.actualQuality ?: entry.requestedQuality)
    }

    override suspend fun enqueue(tracks: List<Track>, quality: Quality?) {
        val config = settings.current()
        withContext(Dispatchers.IO) {
            operations.withLock {
                for (track in tracks.distinctBy(Track::id)) {
                    try {
                        val existing = store.get(track.id)
                        if (existing?.state == TransferState.DONE && (inApp(existing) || existing.shared != null && folder.missing(setOf(existing.shared)).isEmpty())) continue
                        if (existing != null && existing.state in active) {
                            val state = manager.getWorkInfoByIdFlow(UUID.fromString(existing.id)).first()?.state
                            if (state != null && !state.isFinished) continue
                        }
                        val requested = quality ?: config.downloadQuality
                        val failure = if (track.trialOnly || !track.playable) AppError.NotAvailable(
                            track.unavailable ?: if (track.trialOnly) Unavailable.VIP_ONLY else Unavailable.NO_COPYRIGHT,
                        ) else null
                        val entry = StoredDownload(StoredTrack(track), UUID.randomUUID().toString(), requested,
                            config.downloadOnWifiOnly)
                        store.replace(entry)
                        if (failure != null) store.fail(entry, failure) else schedule(entry)
                    } catch (_: IOException) {
                        // The repository exposes transfer failures through items.
                    }
                }
            }
        }
    }

    override suspend fun cancel(trackId: Long) = remove(trackId, false)
    override suspend fun delete(trackId: Long) = remove(trackId, true)

    private suspend fun remove(trackId: Long, includeFinished: Boolean) {
        withContext(Dispatchers.IO) {
            operations.withLock {
                val entry = try { store.remove(trackId, includeFinished) } catch (_: IOException) { null }
                    ?: return@withLock
                withContext(NonCancellable) {
                    try {
                        manager.cancelWorkById(UUID.fromString(entry.id)).await()
                    } finally {
                        // an exported copy is the user's own; a song that only lives there is the download itself
                        if (!store.file(entry).delete()) entry.shared?.let(folder::delete)
                        store.cleanupPartials(entry)
                    }
                }
            }
        }
    }

    override val exporting = combine(publisher.progress, manager.getWorkInfosForUniqueWorkFlow(EXPORT_WORK)) { progress, work ->
        // (a work about to start; a running one says how far it is, up to its last moment)
        progress ?: ExportProgress(0, 0).takeIf { work.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED } }
    }.stateIn(scope, SharingStarted.Eagerly, null)
    override val exported: Flow<ExportResult> = publisher.results

    override suspend fun export(trackIds: List<Long>?) {
        // (a work's data holds about a thousand ids)
        val parts = trackIds?.chunked(1000)?.map { workDataOf(TRACK_IDS to it.toLongArray()) } ?: listOf(Data.EMPTY)
        for (input in parts) manager.enqueueUniqueWork(EXPORT_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<ExportWorker>().setInputData(input).build())
    }
    override suspend fun cancelExport() { manager.cancelUniqueWork(EXPORT_WORK) }

    private suspend fun schedule(entry: StoredDownload) {
        // "Wi-Fi only" means "not on mobile data": an unmetered network. Asking for the Wi-Fi transport itself was never
        // met on Ethernet, or on Wi-Fi behind a VPN (that network's transport is the VPN), and the download waited forever
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (entry.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        val work = OneTimeWorkRequestBuilder<DownloadWorker>().setId(UUID.fromString(entry.id))
            .setInputData(workDataOf(TRACK_ID to entry.track.id)).setConstraints(constraints.build())
            .addTag(DOWNLOAD_WORK).build()
        try {
            manager.enqueueUniqueWork("$DOWNLOAD_WORK:${entry.track.id}", ExistingWorkPolicy.REPLACE, work).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            try { store.fail(entry, AppError.Unknown(null)) } catch (_: IOException) { }
        }
    }

    private val active get() = setOf(TransferState.QUEUED, TransferState.RUNNING)
}

@Module
@DisableInstallInCheck
abstract class DownloadBindings {
    @Binds internal abstract fun downloads(impl: LiveDownloads): DownloadRepository
    @Binds @IntoSet internal abstract fun localAudio(impl: LiveDownloads): DownloadedAudioLookup

    companion object {
        @Provides @Singleton fun workManager(@ApplicationContext context: Context): WorkManager = WorkManager.getInstance(context)
    }
}
