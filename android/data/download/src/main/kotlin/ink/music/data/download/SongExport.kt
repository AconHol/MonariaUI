package ink.music.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.hilt.android.EntryPointAccessors
import ink.music.core.contract.LyricsRepository
import ink.music.core.contract.offsetOf
import ink.music.core.model.*
import ink.music.data.repo.MediaHttp
import ink.music.data.repo.SettingsStorage
import ink.music.data.repo.SongFile
import ink.music.data.repo.SongTags
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.Request

internal const val EXPORT_WORK = "ink.music.export"
internal const val TRACK_IDS = "trackIds"

/** Makes a download a song file like any other: a name, the song's particulars, its cover and its lyrics. */
@Singleton
internal class SongPublisher @Inject constructor(
    private val folder: MusicFolder, private val lyrics: LyricsRepository, private val http: MediaHttp, private val settings: SettingsStorage,
) {
    /** What the running export has done so far, and what each one came to. */
    val progress = MutableStateFlow<ExportProgress?>(null)
    val results = MutableSharedFlow<ExportResult>(extraBufferCapacity = 4)

    /** Puts [file] into Music/Monaria and gives its address there. Lyrics or a cover that cannot be had are left out. */
    suspend fun publish(entry: StoredDownload, file: File): String = withContext(Dispatchers.IO) {
        val track = entry.track.model()
        val mode = settings.current().downloadLyrics
        SongFile(file).use { song ->
            coroutineScope {
                val text = async { if (mode == LyricTag.OFF) null else words(track, mode == LyricTag.WORD) }
                val cover = async { if (song.hasCover) null else track.album.coverUrl?.let { cover(it) } }
                val tags = SongTags(track.name, track.artists.map { it.name }, track.album.name.takeIf(String::isNotBlank), text.await(), cover.await())
                folder.save(MusicFolder.nameOf(tags.artists, tags.title), song.kind) { out -> song.write(tags, out) { ensureActive() } }
            }
        }
    }

    private suspend fun words(track: Track, byWord: Boolean): String? = withTimeoutOrNull(20_000) {
        (lyrics.lyrics(track) as? Outcome.Success)?.value?.let { LyricFormats.write(LyricFormats.moved(it, lyrics.offsetOf(track.id)), byWord) }?.takeIf(String::isNotBlank)
    }

    private fun cover(address: String): ByteArray? {
        val url = address.sized(800).let { if (it.startsWith("http://") && ".126.net" in it) "https://" + it.removePrefix("http://") else it }
        if (!url.startsWith("http")) return null
        return try {
            val call = http.open.newCall(Request.Builder().url(url).build())
            call.timeout().timeout(15, TimeUnit.SECONDS)
            val data = call.execute().use { answer ->
                if (!answer.isSuccessful || answer.body.source().request(MAX_COVER + 1)) null else answer.body.bytes()
            } ?: return null
            // players read these two; anything else is made one
            if (data.size > 8 && (data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() || data[1] == 'P'.code.toByte() && data[2] == 'N'.code.toByte())) data
            else BitmapFactory.decodeByteArray(data, 0, data.size)?.let { picture ->
                ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 92, it); picture.recycle() }.toByteArray()
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    private companion object { const val MAX_COVER = 8L * 1024 * 1024 }
}

/** Copies finished downloads into Music/Monaria: the ones in [TRACK_IDS], or all of them. Those already there are passed over. */
class ExportWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val services by lazy { EntryPointAccessors.fromApplication(applicationContext, DownloadDependencies::class.java) }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = services.downloadStore(); val folder = services.musicFolder(); val publisher = services.songPublisher()
        val wanted = inputData.getLongArray(TRACK_IDS)?.toSet()
        publisher.progress.value = ExportProgress(0, 0)
        try {
            val entries = store.flow.first().values.filter { it.state == TransferState.DONE && (wanted == null || it.track.id in wanted) && store.file(it).isFile }
            val gone = folder.missing(entries.mapNotNullTo(HashSet()) { it.shared })
            val waiting = entries.filter { it.shared == null || it.shared in gone }
            var saved = 0; var failed = 0; var inARow = 0
            publisher.progress.value = ExportProgress(0, waiting.size)
            if (waiting.size > 10) try { setForeground(getForegroundInfo()) } catch (_: IllegalStateException) { }
            for (entry in waiting) {
                ensureActive()
                try {
                    val song = publisher.publish(entry, store.file(entry))
                    // (when the download was deleted in the meantime the song stays all the same: it was asked for)
                    withContext(NonCancellable) {
                        try { store.change(entry.track.id, entry.id) { it.copy(shared = song) } } catch (error: IOException) { folder.delete(song); throw error }
                    }
                    saved++; inARow = 0
                } catch (_: IOException) { failed++; inARow++ }
                publisher.progress.value = ExportProgress(saved + failed, waiting.size)
                // a full phone fails for every one of them
                if (inARow == 3) { failed = waiting.size - saved; break }
            }
            publisher.results.emit(ExportResult(saved, failed))
        } finally { publisher.progress.value = null }
        Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notifications = applicationContext.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "音乐下载", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, CHANNEL).setContentTitle("正在导出音乐")
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setProgress(0, 0, true).build()
        val number = (id.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(number, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(number, notification)
    }

    private companion object { const val CHANNEL = "music_downloads" }
}
