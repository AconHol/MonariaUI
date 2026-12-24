package ink.music.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ink.music.core.model.DownloadState
import ink.music.core.model.Outcome
import ink.music.core.model.QueueContext
import ink.music.ui.theme.LocalInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal enum class LyricCardOpen { Ready, Unavailable, BadPosition, NotStarted }

internal suspend fun openLyricCard(b: Backend, cue: LyricCardCue): LyricCardOpen {
    val id = cue.songId() ?: return LyricCardOpen.Unavailable
    if (!cue.isValid()) return LyricCardOpen.BadPosition
    val state = b.playback.state.value
    val downloaded = b.downloads.items.value.firstOrNull { it.state == DownloadState.Done && it.track.id == id }?.track
    val track = state.queue.firstOrNull { it.id == id } ?: downloaded
        ?: (b.catalog.tracks(listOf(id)) as? Outcome.Success)?.value?.firstOrNull { it.id == id }
        ?: return LyricCardOpen.Unavailable
    // the id of a plugin's song or a file is another song on another device
    if (if (cue.check == null) !track.numberedByPlatform else cue.check != track.cardCheck()) return LyricCardOpen.Unavailable
    if (!track.playable && downloaded == null && state.current?.id != id) return LyricCardOpen.Unavailable
    if (track.durationMs > 0L && cue.startMs >= track.durationMs) return LyricCardOpen.BadPosition
    if (b.playback.state.value.current?.id != id) {
        b.playback.play(listOf(downloaded ?: track), 0, QueueContext(QueueContext.Type.CUSTOM, null, tx("歌词卡片")))
        // Media3 has to acknowledge the new queue before we seek; otherwise the old song may move.
        withTimeoutOrNull(8000) { b.playback.state.first { it.current?.id == id } }
            ?: return LyricCardOpen.NotStarted
    }
    if (b.playback.state.value.current?.id != id) return LyricCardOpen.NotStarted
    b.playback.seekTo(cue.startMs)
    return LyricCardOpen.Ready
}

@Composable
internal fun rememberLyricCardImport(nav: Nav, hideKeyboard: () -> Unit): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    val backend = LocalBackend.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !loading) {
            loading = true
            scope.launch {
                fun note(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                try {
                    val cue = withContext(Dispatchers.IO) {
                        try { context.contentResolver.openInputStream(uri)?.use(LyricCardMetadata::read) }
                        catch (_: IOException) { null }
                        catch (_: SecurityException) { null }
                        catch (_: IllegalArgumentException) { null }
                    }
                    if (cue == null) {
                        note(tx("找不到歌词定位信息，请选择 Monaria 保存的原始 PNG。"))
                    } else when (openLyricCard(backend, cue)) {
                        LyricCardOpen.Ready -> nav.go(Route.Lyrics)
                        LyricCardOpen.Unavailable -> note(tx("未能找到或播放这首歌。"))
                        LyricCardOpen.BadPosition -> note(tx("图片中的时间点超出了歌曲范围。"))
                        LyricCardOpen.NotStarted -> note(tx("播放器还未切换到这首歌，请重试。"))
                    }
                } finally {
                    loading = false
                }
            }
        }
    }
    return loading to {
        hideKeyboard()
        picker.launch(arrayOf("image/*"))
    }
}

@Composable
internal fun LyricCardImportButton(loading: Boolean, select: () -> Unit) {
    val label = tx("导入歌词卡片")
    val tint = if (loading) LocalInk.current.palette.mu2 else LocalInk.current.palette.mu
    Box(Modifier.size(28.dp).semantics { contentDescription = label; role = Role.Button }
        .then(if (loading) Modifier else Modifier.tap(select)), contentAlignment = Alignment.Center) {
        // Page corner and upwards arrow: select a saved card, not ordinary text search.
        Icon("M5 3h10l4 4v14H5zM14 3v5h5M12 17v-6m-2.5 2.5L12 11l2.5 2.5", size = 15.dp, color = tint)
    }
}
