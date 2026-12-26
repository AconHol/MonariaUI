package ink.music.data.download

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.model.AppError
import ink.music.core.model.DownloadItem
import ink.music.core.model.DownloadState
import ink.music.core.model.Quality
import ink.music.data.repo.StoredTrack
import ink.music.data.repo.decodeAppError
import ink.music.data.repo.encodeAppError
import ink.music.data.repo.storageJson
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable
internal enum class TransferState { QUEUED, RUNNING, DONE, FAILED }

@Serializable
internal data class StoredDownload(
    val track: StoredTrack, val id: String, val requestedQuality: Quality, val wifiOnly: Boolean,
    val actualQuality: Quality? = null, val state: TransferState = TransferState.QUEUED,
    val progress: Float = 0f, val bytes: Long? = null, val failure: String? = null,
    /** The song's address in Music/Monaria: the only copy when it was downloaded there, else one that was exported. */
    val shared: String? = null,
) {
    fun item() = DownloadItem(track.model(), actualQuality ?: requestedQuality, when (state) {
        TransferState.QUEUED -> DownloadState.Queued
        TransferState.RUNNING -> DownloadState.Running(progress)
        TransferState.DONE -> DownloadState.Done
        TransferState.FAILED -> DownloadState.Failed(decodeAppError(failure) ?: AppError.Unknown(null))
    }, bytes)
}

private val Context.downloadIndex by preferencesDataStore("ink_downloads")

@Singleton
internal class DownloadStore @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.downloadIndex
    private val key = stringPreferencesKey("entries_v1")
    private val directory = File(context.noBackupFilesDir, "music_downloads")
    val flow = preferences.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }.map { decode(it[key]) }

    suspend fun get(trackId: Long) = flow.first()[trackId]

    suspend fun replace(download: StoredDownload) {
        edit { it[download.track.id] = download }
    }

    suspend fun change(track: Long, id: String, transform: (StoredDownload) -> StoredDownload): Boolean {
        var matched = false
        edit {
            val current = it[track]
            if (current?.id == id) {
                it[track] = transform(current)
                matched = true
            }
        }
        return matched
    }

    suspend fun remove(track: Long, includeFinished: Boolean): StoredDownload? {
        var removed: StoredDownload? = null
        edit {
            val current = it[track]
            if (current != null && (includeFinished || current.state != TransferState.DONE)) removed = it.remove(track)
        }
        return removed
    }

    fun file(entry: StoredDownload) = File(directory, "${entry.track.id}-${entry.id}.audio")

    fun partial(entry: StoredDownload): File {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("Download directory unavailable")
        return File.createTempFile(entry.id + "-", ".part", directory)
    }

    fun cleanupPartials(entry: StoredDownload) {
        directory.listFiles()?.filter { it.name.startsWith(entry.id + "-") && it.name.endsWith(".part") }?.forEach(File::delete)
    }

    suspend fun complete(entry: StoredDownload, partial: File, received: Long): Boolean =
        change(entry.track.id, entry.id) { current ->
            if (!partial.renameTo(file(current))) throw IOException("Download could not be moved into place")
            current.copy(state = TransferState.DONE, progress = 1f, bytes = received)
        }

    /** Finished with its only copy at [shared]. */
    suspend fun complete(entry: StoredDownload, shared: String, received: Long): Boolean =
        change(entry.track.id, entry.id) { it.copy(state = TransferState.DONE, progress = 1f, bytes = received, shared = shared) }

    suspend fun fail(entry: StoredDownload, error: AppError) =
        change(entry.track.id, entry.id) { it.copy(state = TransferState.FAILED, failure = error.encodeAppError()) }

    private suspend fun edit(transform: (MutableMap<Long, StoredDownload>) -> Unit) {
        preferences.edit { values ->
            val items = decode(values[key]).toMutableMap()
            transform(items)
            values[key] = storageJson.encodeToString(items)
        }
    }

    private fun decode(value: String?): Map<Long, StoredDownload> = try {
        value?.let { storageJson.decodeFromString<Map<Long, StoredDownload>>(it) }.orEmpty()
    } catch (_: IllegalArgumentException) {
        emptyMap()
    }
}
