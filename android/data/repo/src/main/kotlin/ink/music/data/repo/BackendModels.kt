package ink.music.data.repo

import ink.music.core.model.AppError
import ink.music.core.model.Quality
import ink.music.core.model.Unavailable

/** [uri]: a file in the app, or a song in the phone's Music/Monaria. */
data class DownloadedAudio(val uri: String, val quality: Quality)

interface DownloadedAudioLookup {
    suspend fun find(trackId: Long): DownloadedAudio?
}

fun AppError.encodeAppError(): String = when (this) {
    AppError.Offline -> "offline"
    AppError.SessionExpired -> "expired"
    AppError.RateLimited -> "rate-limited"
    is AppError.NotAvailable -> "unavailable:${reason.name}"
    is AppError.Server -> "server:$code"
    is AppError.Unknown -> "unknown"
}

fun decodeAppError(encoded: String?): AppError? = when {
    encoded == null -> null
    encoded == "offline" -> AppError.Offline
    encoded == "expired" -> AppError.SessionExpired
    encoded == "rate-limited" -> AppError.RateLimited
    encoded.startsWith("server:") -> encoded.substringAfter(':').toIntOrNull()?.let { AppError.Server(it, null) }
    encoded.startsWith("unavailable:") -> Unavailable.entries.firstOrNull { it.name == encoded.substringAfter(':') }
        ?.let(AppError::NotAvailable)
    else -> AppError.Unknown(null)
}
