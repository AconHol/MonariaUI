package ink.music.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.core.contract.*
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.launch

/** The pictures the user chose for songs and playlists (see [CustomCovers]): every cover of the app is read through here. */
internal object OwnCovers { var all by mutableStateOf(emptyMap<String, String>()) }
internal val Track.cover get() = OwnCovers.all.coverOf(this)
internal val PlaylistSummary.cover get() = OwnCovers.all.coverOf(this)
/** 我喜欢的音乐 has a heart for a cover, until a picture is chosen for it. */
internal val PlaylistSummary.heart get() = kind == PlaylistKind.LIKED && listCover(id) !in OwnCovers.all

/** 自定义封面 and 恢复原封面, the same two rows wherever a song's or a playlist's options are. */
@Composable internal fun CoverRows(track: Track, say: (String?) -> Unit) = CoverRows(songCover(track.id), say)
@Composable internal fun CoverRows(list: PlaylistSummary, say: (String?) -> Unit) = CoverRows(listCover(list.id), say)

@Composable
private fun CoverRows(key: String, say: (String?) -> Unit) {
    val covers = LocalBackend.current.settings.covers; val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { say(((covers.set(key, uri.toString()) as? Outcome.Failure)?.error as? AppError.Unknown)?.cause?.let(::tx)) }
    }
    SettingRow(tx("自定义封面"), icon = Ic.picture) {
        say(null)
        try { pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
        catch (_: ActivityNotFoundException) { say(tx("这台设备没有可以选图片的应用")) }
    }
    Refresh(key in OwnCovers.all) { own -> if (own) SettingRow(tx("恢复原封面"), icon = Ic.undo) { say(null); scope.launch { covers.reset(key) } } }
}

/** What a playlist's page offers for its cover. */
@Composable
internal fun ListCoverSheet(list: PlaylistSummary, onClose: () -> Unit) {
    val ink = LocalInk.current
    var note by remember(list.id) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().background(ink.palette.bg).padding(horizontal = pad, vertical = 16.dp)) {
        Txt(list.name, 16.sp, weight = FontWeight.SemiBold, maxLines = 2)
        CoverRows(list) { note = it }
        SettingRow(tx("取消")) { onClose() }
        Refresh(note) { if (it != null) Txt(it, 12.sp, maxLines = 3) }
    }
}
