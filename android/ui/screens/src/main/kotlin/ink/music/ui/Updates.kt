package ink.music.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ink.music.core.contract.NewVersion
import ink.music.core.contract.UpdateStatus
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.Refresh
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// ---------- 检查更新 (this branch only: main is not on GitHub) ----------

internal object Updates { var sheet by mutableStateOf(false) }

/** Nothing of the app is open over one of the three tabs. */
private val Nav.atRest get() = stack.size == 1 && !sheetQueue && !sheetPast && !sheetSleep && !sheetSort && !sheetMode && !sheetQuality && sortList == null &&
    lyricShare == null && memoryTrack == null && historyMenu == null && playlistMenu == null && menuTrack == null

/** The drawer for a new version, and the check each time the app is opened. */
@Composable
internal fun UpdateHost(nav: Nav) {
    val updates = LocalBackend.current.updates ?: return
    val found by updates.found.collectAsStateWithLifecycle()
    // (kept while the drawer goes down)
    var last by remember { mutableStateOf(found) }
    found?.let { last = it }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(updates) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { Entrance.gateOpen }.first { it }
            delay(1_500)
            if (updates.opened() != null && nav.atRest) Updates.sheet = true
        }
    }
    LaunchedEffect(Updates.sheet, found) { if (Updates.sheet) found?.let(updates::shown) }
    BackHandler(Updates.sheet) { Updates.sheet = false }
    SheetHost(Updates.sheet && last != null, onClose = { Updates.sheet = false }) { last?.let { UpdateSheet(it) { Updates.sheet = false } } }
}

@Composable
private fun UpdateSheet(new: NewVersion, close: () -> Unit) {
    val p = LocalInk.current.palette
    val context = LocalContext.current; val clipboard = LocalClipboardManager.current
    var note by remember { mutableStateOf<String?>(null) }
    fun open(url: String) {
        if (runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isSuccess) close()
        else { clipboard.setText(AnnotatedString(url)); note = tx("没有可以打开链接的应用，链接已复制") }
    }
    Column(Modifier.fillMaxWidth().background(p.bg).padding(start = pad, end = pad, top = 16.dp, bottom = 24.dp)) {
        Txt(txf("发现新版本 %s", new.version), 16.sp, weight = FontWeight.SemiBold)
        Txt(txf("当前版本 %s", appVersion()), 12.sp, color = p.mu, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
        new.file?.let { SettingRow(tx("下载安装包"), icon = Ic.download) { open(it) } }
        SettingRow(tx("查看更新内容"), icon = Ic.list) { open(new.page) }
        SettingRow(tx("取消")) { close() }
        Refresh(note) { if (it != null) Txt(it, 12.sp, maxLines = 3, modifier = Modifier.padding(top = 8.dp)) }
    }
}

/** 关于: the check by hand, and whether it runs on its own. */
@Composable
internal fun UpdateRows() {
    val updates = LocalBackend.current.updates ?: return
    val scope = rememberCoroutineScope()
    val found by updates.found.collectAsStateWithLifecycle()
    val status by updates.status.collectAsStateWithLifecycle()
    val auto by updates.auto.collectAsStateWithLifecycle()
    SettingRow(tx("检查更新"), value = when (status) {
        UpdateStatus.CHECKING -> tx("正在检查")
        UpdateStatus.UNREACHABLE -> tx("无法连接 GitHub")
        UpdateStatus.FAILED -> tx("检查失败")
        else -> found?.version ?: if (status == UpdateStatus.NEWEST) tx("已是最新版本") else ""
    }) {
        if (status != UpdateStatus.CHECKING) scope.launch { updates.check(); if (updates.found.value != null) Updates.sheet = true }
    }
    SettingRow(tx("自动检查更新"), sw = auto) { updates.setAuto(!auto) }
}

/** The version for the settings' own row: the installed one, or that there is a newer one. */
@Composable
internal fun versionLine(): String {
    val found = LocalBackend.current.updates?.found?.collectAsStateWithLifecycle()?.value
    return if (found != null) txf("新版本 %s", found.version) else appVersion()
}
