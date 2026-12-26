package ink.music.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import ink.music.core.model.*
import ink.music.data.repo.StreamAccess
import ink.music.data.cloud.StreamUrl
import ink.music.data.repo.MediaHttp
import ink.music.data.repo.SettingsStorage
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.Request

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface DownloadDependencies {
    fun downloadStore(): DownloadStore
    fun mediaHttp(): MediaHttp
    fun musicFolder(): MusicFolder
    fun songPublisher(): SongPublisher
    fun settingsStorage(): SettingsStorage
}

class DownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val services by lazy { EntryPointAccessors.fromApplication(applicationContext, DownloadDependencies::class.java) }
    private val store get() = services.downloadStore()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val trackId = inputData.getLong(TRACK_ID, -1)
        val token = id.toString()
        val entry = store.get(trackId)?.takeIf { it.id == token } ?: return@withContext Result.success()
        val file = store.file(entry)
        if (entry.state == TransferState.DONE && entry.shared != null) return@withContext Result.success()
        if (file.isFile) {
            store.change(trackId, token) { it.copy(state = TransferState.DONE, progress = 1f, bytes = file.length()) }
            return@withContext Result.success()
        }

        var partial: File? = null
        try {
            if (!store.change(trackId, token) { it.copy(state = TransferState.RUNNING, progress = 0f, bytes = null) }) {
                return@withContext Result.success()
            }
            val access = services.mediaHttp().access(entry.track.model())
            val audio = resolve(entry, access)
            if (!store.change(trackId, token) { it.copy(actualQuality = audio.quality) }) return@withContext Result.success()
            store.cleanupPartials(entry)
            val temporary = store.partial(entry)
            partial = temporary
            // the network rule is the work's constraint (WorkManager stops the work if the network turns metered).
            // Binding the sockets to a Wi-Fi network found no such network on Ethernet or behind a VPN, and the work
            // retried for ever
            val call = access.client.newCall(Request.Builder().url(audio.url).apply {
                audio.headers.forEach { (name,value) -> header(name,value) }
            }.build())
            val length = transfer(call, entry, temporary)
            // the phone's own folder, when that is chosen; a song that cannot go there stays in the app
            val shared = if (services.settingsStorage().current().downloadPlace == DownloadPlace.MUSIC)
                try { services.songPublisher().publish(entry, temporary) } catch (_: IOException) { null } else null
            if (shared == null) store.complete(entry, temporary, length)
            else withContext(NonCancellable) {
                var kept = false
                try { kept = store.complete(entry, shared, length) } finally { if (!kept) services.musicFolder().delete(shared) }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: DownloadFailure) {
            failOrRetry(entry, error.failure)
        } catch (_: IOException) {
            failOrRetry(entry, AppError.Unknown(null))
        } finally {
            partial?.delete()
        }
    }

    private suspend fun resolve(entry: StoredDownload, access: StreamAccess): StreamUrl {
        var failure = AppError.NotAvailable(Unavailable.NO_COPYRIGHT)
        for (quality in Quality.entries.take(entry.requestedQuality.ordinal + 1).asReversed()) {
            when (val response = access.stream(quality)) {
                is Outcome.Success -> {
                    if (response.value.trial == null) return response.value
                    failure = AppError.NotAvailable(Unavailable.VIP_ONLY)
                }
                is Outcome.Failure -> {
                    if (response.error !is AppError.NotAvailable) throw DownloadFailure(response.error)
                    failure = response.error as AppError.NotAvailable
                }
            }
        }
        throw DownloadFailure(failure)
    }

    private suspend fun transfer(call: Call, entry: StoredDownload, output: File): Long = coroutineScope {
        suspendCancellableCoroutine { continuation ->
            val reader = launch(Dispatchers.IO) {
                try {
                    continuation.resume(readAudio(call, entry, output))
                } catch (cancelled: CancellationException) {
                    continuation.cancel(cancelled)
                } catch (error: IOException) {
                    continuation.resumeWithException(error)
                }
            }
            continuation.invokeOnCancellation { call.cancel(); reader.cancel() }
        }
    }

    private suspend fun readAudio(call: Call, entry: StoredDownload, output: File): Long {
        val started = SystemClock.elapsedRealtime()
        val response = try { call.execute() } catch (_: IOException) { throw DownloadFailure(AppError.Offline) }
        return response.use {
            if (!it.isSuccessful) throw DownloadFailure(AppError.Server(it.code, null))
            val body = it.body
            if (body.contentType()?.let { type -> type.subtype == "json" || type.subtype == "html" } == true) {
                throw DownloadFailure(AppError.Unknown(null))
            }
            val size = body.contentLength()
            var total = 0L
            var lastProgress = started
            var foreground = size > LARGE_DOWNLOAD
            if (foreground) tryForeground()
            val input = body.byteStream()
            output.outputStream().buffered().use { sink ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = try { input.read(buffer) } catch (_: IOException) { throw DownloadFailure(AppError.Offline) }
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    total += count
                    val now = SystemClock.elapsedRealtime()
                    if (!foreground && now - started >= FOREGROUND_AFTER_MS) {
                        foreground = true
                        tryForeground()
                    }
                    if (now - lastProgress >= 750) {
                        val fraction = if (size > 0) (total.toDouble() / size).toFloat().coerceIn(0f, 0.99f) else 0f
                        val active = store.change(entry.track.id, entry.id) { current ->
                            current.copy(progress = fraction, bytes = size.takeIf { value -> value > 0 })
                        }
                        if (!active) throw CancellationException("Download removed")
                        lastProgress = now
                    }
                }
            }
            if (total <= 0 || (size >= 0 && total != size)) throw DownloadFailure(AppError.Offline)
            total
        }
    }

    private suspend fun failOrRetry(entry: StoredDownload, error: AppError): Result {
        return try {
            if ((error == AppError.Offline || (error is AppError.Server && error.code in 500..599)) && runAttemptCount < 4) {
                store.change(entry.track.id, entry.id) { it.copy(state = TransferState.QUEUED, progress = 0f) }
                Result.retry()
            } else {
                store.fail(entry, error)
                Result.failure()
            }
        } catch (_: IOException) {
            Result.failure()
        }
    }

    private suspend fun tryForeground() {
        try { setForeground(getForegroundInfo()) } catch (_: IllegalStateException) { }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notifications = applicationContext.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "音乐下载", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, CHANNEL)
            .setContentTitle("正在下载音乐").setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true).setProgress(0, 0, true).build()
        val notificationId = (id.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(notificationId, notification)
    }

    private class DownloadFailure(val failure: AppError) : IOException()

    companion object {
        private const val CHANNEL = "music_downloads"
        private const val LARGE_DOWNLOAD = 32L * 1024 * 1024
        private const val FOREGROUND_AFTER_MS = 6 * 60 * 1000L
    }
}
