package ink.music.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.CacheBitmapLoader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import ink.music.core.model.AppSettings
import ink.music.core.model.ThemeId

private const val TINTED_ARTWORK = "ink-artwork"

@OptIn(UnstableApi::class)
internal class SessionArtworkPlayer(player: Player) : ForwardingSimpleBasePlayer(player) {
    private var tint: ThemeId? = null
    private var lyric: String? = null

    /** Current lyric line for the notification and lock screen, or null for the normal artist line. */
    fun setLyric(line: String?) {
        if (lyric == line) return
        lyric = line
        invalidateState()
    }

    fun applySettings(settings: AppSettings) {
        val next = settings.theme.takeIf { settings.coverTint }
        if (tint == next) return
        tint = next
        invalidateState()
    }

    /**
     * The notification, lock screen, headset and car buttons ask for "previous" with Media3's default meaning: back to
     * the start once the song has played for 3 s. Monaria's previous always goes to the song before, as in the app.
     */
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (seekCommand != Player.COMMAND_SEEK_TO_PREVIOUS) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        getPlayer().skipBack()
        return Futures.immediateVoidFuture()
    }

    override fun getState(): State {
        val state = super.getState()
        val theme = tint
        val line = lyric
        val original = state.currentMetadata.artworkUri
        if ((theme == null || original == null) && line == null) return state
        val metadata = state.currentMetadata.buildUpon()
        if (theme != null && original != null) {
            // A distinct URI gives Media3 a fresh artwork cache key, without changing the queue item.
            val tinted = Uri.Builder().scheme(TINTED_ARTWORK).authority(theme.name)
                .appendQueryParameter("source", original.toString()).build()
            metadata.setArtworkData(null, null).setArtworkUri(tinted)
        }
        if (line != null) {
            // Notification and lock screen show title + artist: keep who sings it in the title, the line below.
            val title = state.currentMetadata.title
            val artist = state.currentMetadata.artist
            metadata.setTitle(if (artist.isNullOrBlank()) title else "$title - $artist").setArtist(line).setSubtitle(line)
        }
        return state.buildUpon().setPlaylist(state.timeline, state.currentTracks, metadata.build()).build()
    }
}

@OptIn(UnstableApi::class)
internal fun sessionBitmapLoader(context: Context, local: ink.music.core.contract.LocalLibrary): BitmapLoader {
    val original = CacheBitmapLoader(DataSourceBitmapLoader.Builder(context).build())
    return CacheBitmapLoader(object : BitmapLoader {
        override fun supportsMimeType(mimeType: String) = original.supportsMimeType(mimeType)
        override fun decodeBitmap(data: ByteArray) = original.decodeBitmap(data)

        private fun loadSource(uri: Uri): ListenableFuture<Bitmap> {
            if (uri.scheme != "monaria-local") return original.loadBitmap(uri)
            return DataSourceBitmapLoader.DEFAULT_EXECUTOR_SERVICE.get().submit<Bitmap> {
                val id = checkNotNull(uri.lastPathSegment?.toLongOrNull())
                val bytes = checkNotNull(kotlinx.coroutines.runBlocking { local.artwork(id, 512) })
                checkNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            }
        }

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            if (uri.scheme != TINTED_ARTWORK) return loadSource(uri)
            val theme = ThemeId.valueOf(checkNotNull(uri.authority))
            val source = Uri.parse(checkNotNull(uri.getQueryParameter("source")))
            return Futures.transform(loadSource(source), { bitmap ->
                applyCoverTint(checkNotNull(bitmap), theme)
            }, DataSourceBitmapLoader.DEFAULT_EXECUTOR_SERVICE.get())
        }
    })
}

private fun applyCoverTint(source: Bitmap, theme: ThemeId): Bitmap {
    val (color, saturation) = when (theme) {
        ThemeId.A -> 0xECEBE6 to 0.82f
        ThemeId.C -> 0xC4C7BF to 0.9f
        ThemeId.D -> 0xC3C7B8 to 0.9f
    }
    val matrix = ColorMatrix().apply {
        setSaturation(saturation)
        postConcat(ColorMatrix().apply {
            setScale((color shr 16) / 255f, (color shr 8 and 0xFF) / 255f, (color and 0xFF) / 255f, 1f)
        })
    }
    val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    output.density = source.density
    val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
    Canvas(output).drawBitmap(source, 0f, 0f, paint)
    return output
}

/** Plays on from where the player was sent to, also when it was paused. */
internal fun Player.goOn() {
    if (playbackState == Player.STATE_IDLE) prepare()
    if (!playWhenReady) play()
}

/** Previous song (the previous in shuffle order, or the last one when the list repeats); the start of the only song. */
internal fun Player.skipBack() {
    if (mediaItemCount == 0) return
    if (hasPreviousMediaItem()) seekToPreviousMediaItem() else seekTo(0)
    if (playbackState == Player.STATE_IDLE) prepare()
}
