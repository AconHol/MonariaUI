package ink.music.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.launch

/** A finished download that only the app itself can see. */
internal val DownloadItem.canExport get() = state == DownloadState.Done && !inMusic

/** Runs what writes into the phone's Music folder. Before Android 10 the storage permission is asked for first. */
@Composable
internal fun rememberMusicFolderAccess(): (() -> Unit) -> Unit {
    if (Build.VERSION.SDK_INT >= 29) return remember { { action -> action() } }
    val ctx = LocalContext.current
    var next by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) next?.invoke(); next = null }
    return { action ->
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) action()
        else { next = action; ask.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
    }
}

internal fun exportText(result: ExportResult) = when {
    result.failed > 0 -> txf("已导出 %d 首，%d 首失败", result.saved, result.failed)
    result.saved > 0 -> txf("已导出 %d 首到 Music/Monaria", result.saved)
    else -> tx("没有需要导出的歌曲")
}

private fun exportCount(progress: ExportProgress) = if (progress.total == 0) tx("正在导出") else "${progress.done} / ${progress.total}"

/** On the downloads page: export all that can be, how far that is, and a way to stop it. Nothing when there is nothing to export. */
@Composable
internal fun ExportKey(items: List<DownloadItem>) {
    val downloads = LocalBackend.current.downloads; val scope = rememberCoroutineScope(); val access = rememberMusicFolderAccess()
    val running by downloads.exporting.collectAsStateWithLifecycle()
    val left = items.any { it.canExport }
    Refresh(if (running != null) 2 else if (left) 1 else 0, contentAlignment = Alignment.CenterEnd) { state ->
        if (state != 0) Row(Modifier.heightIn(min = 38.dp).tap {
            if (state == 2) scope.launch { downloads.cancelExport() } else access { scope.launch { downloads.export() } }
        }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // (the leaving side keeps the last count)
            var shown by remember { mutableStateOf(running) }
            running?.let { shown = it }
            Icon(if (state == 2) Ic.close else Ic.share, size = 16.dp)
            Txt(if (state == 2) exportCount(shown ?: ExportProgress(0, 0)) else tx("导出"), 13.sp)
        }
    }
}

/** What there is to set about downloads: in Settings › 播放与下载, and behind the gear of the downloads page. */
@Composable
internal fun DownloadSettingRows(nav: Nav) {
    val b = LocalBackend.current; val scope = rememberCoroutineScope(); val access = rememberMusicFolderAccess()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val items by b.downloads.items.collectAsStateWithLifecycle()
    val running by b.downloads.exporting.collectAsStateWithLifecycle()
    val choices = choices()
    @Composable fun choice(id: String) = choices.getValue(id).let { c -> SettingRow(c.title, value = c.label(s)) { nav.go(Route.SettingsChoice(id)) } }
    // (without the permission the songs would stay in the app)
    LaunchedEffect(s.downloadPlace) { if (s.downloadPlace == DownloadPlace.MUSIC) access { } }
    choice("download")
    SettingRow(tx("只在 Wi-Fi 下下载"), sw = s.downloadOnWifiOnly) { scope.launch { b.settings.update { it.copy(downloadOnWifiOnly = !it.downloadOnWifiOnly) } } }
    choice("downloadPlace")
    Group(tx("导出"))
    choice("downloadLyrics")
    SettingRow(tx("导出已下载的歌曲"), value = running?.let(::exportCount) ?: txf("%d 首", items.count { it.canExport })) {
        if (running == null) access { scope.launch { b.downloads.export() } }
    }
}

@Composable
fun DownloadSettingsPage(nav: Nav) {
    val ink = LocalInk.current
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp)) {
        item { PageHeader(nav, tx("下载设置")) }
        item { DownloadSettingRows(nav); Spacer(Modifier.height(24.dp)) }
    }
}
