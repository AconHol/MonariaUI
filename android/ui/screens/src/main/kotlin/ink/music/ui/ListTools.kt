package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun ListName(initial: String, action: String, busy: Boolean, placeholder: String = tx("歌单名称"), save: (String) -> Unit) {
    val p = LocalInk.current.palette
    val hide = rememberHideKeyboard()
    var name by remember(initial) { mutableStateOf(initial) }
    Row(Modifier.padding(vertical = 10.dp).fillMaxWidth().height(42.dp).border(1.dp,p.ln)
        .padding(start = 10.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (name.isEmpty()) Txt(placeholder,13.sp,color=p.mu)
            BasicTextField(name, { name = it }, singleLine=true, textStyle=fieldStyle(13.sp),
                cursorBrush = SolidColor(p.fg),modifier=Modifier.fillMaxWidth())
        }
        Refresh(name.isNotBlank() && !busy) { enabled ->
            Box(Modifier.fillMaxHeight().width(80.dp).background(if (enabled) p.fg else p.bg).tap {
                if (enabled) { hide(); save(name.trim()) }
            }, contentAlignment=Alignment.Center) { Txt(action,13.sp,color=if (enabled) p.bg else p.mu) }
        }
    }
}

/** Opened via PageHost so back, keyboard dismissal and switching screens follow the other list pages. */
@Composable
fun ListToolsPage(nav: Nav, importing: Boolean = false) {
    val b = LocalBackend.current
    val ink = LocalInk.current
    val scope = rememberCoroutineScope()
    val settings by b.settings.settings.collectAsStateWithLifecycle()
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    fun finish(row: PlaylistSummary) {
        clearMemo()
        if (importing) nav.playlistResult = row.id to txf("已导入“%s”，共 %d 首", row.name, row.trackCount)
        if (nav.top == (if (importing) Route.ImportPlaylist else Route.ListTools)) nav.back()
    }

    fun applyChange(block: suspend () -> Outcome<PlaylistSummary>) {
        if (busy) return
        busy = true
        note = null
        scope.launch {
            when (val result = block()) {
                is Outcome.Failure -> note = errorText(result.error)
                is Outcome.Success -> finish(result.value)
            }
            busy = false
        }
    }
    InkLazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=if (ink.isC) 12.dp else pad,
        vertical=if (ink.isC) 6.dp else 0.dp),refreshable=false) {
        item { PageHeader(nav,if (importing) tx("导入歌单") else tx("新建歌单")) }
        item { Refresh(note to busy) { (message,working) ->
            if (working) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LoadingMark()
                if (importing) Txt(tx("正在导入…"),13.sp)
            } else if (message != null) Txt(message,12.sp,maxLines=3)
        } }
        if (!importing) item {
            Group(tx("新建歌单"))
            ListName("", tx("创建"),busy) { name -> applyChange { b.playlists.create(name,false) } }
        }
        if (importing) item {
            val catalog = scripts.find { it.id == settings.localSourceId && "importMusicSheet" in it.methods }
            Refresh(catalog?.name) { name ->
                Column {
                    if (name == null) {
                        Txt(tx("导入歌单由曲库插件完成。请先添加支持导入歌单的 MusicFree 插件，并在“曲库”中选中它。"),
                            13.sp, color = ink.palette.mu, maxLines = 4, modifier = Modifier.padding(vertical = 12.dp))
                        SettingRow(tx("曲库与音源"), icon = Ic.gear, value = "") { nav.go(Route.SettingsSection("sources")) }
                    } else {
                        SettingRow(tx("曲库"), icon = Ic.list, value = name) { nav.go(Route.SettingsChoice("localCatalog")) }
                        ImportLink(busy, playlist = true) { text -> applyChange { b.playlists.importPlaylist(text) } }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

internal class PlaylistMenu(val owner: Long, val list: PlaylistSummary, val changed: (String?) -> Unit)

internal fun canManage(list: PlaylistSummary, owner: UserProfile?) = owner != null &&
    owner.platform == platformOf(list.id) && list.isMine && !list.isSubscribed && list.kind == PlaylistKind.NORMAL

private enum class ListAction { MENU, RENAME, DELETE }

@Composable
internal fun PlaylistMenuSheet(request: PlaylistMenu, nav: Nav, release: () -> Unit) {
    val b = LocalBackend.current
    val ink = LocalInk.current
    val scope = rememberCoroutineScope()
    val list = request.list
    val session by b.auth.session.collectAsStateWithLifecycle()
    val owner = (session as? Session.LoggedIn)?.profile
    var action by remember { mutableStateOf(ListAction.MENU) }
    var note by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var applied by remember { mutableStateOf<(() -> Unit)?>(null) }

    // Apply the row change when the sheet has finished closing, with the row fully visible.
    DisposableEffect(request) {
        onDispose {
            applied?.invoke()
            release()
        }
    }
    fun close() { if (nav.playlistMenu === request) nav.playlistMenu = null }
    LaunchedEffect(owner?.id) { if (owner?.id != request.owner) close() }
    fun save(name: String?) {
        if (saving || owner?.id != request.owner || !canManage(list,owner) || nav.playlistMenu !== request) return
        saving = true
        note = null
        scope.launch {
            val result = if (name == null) b.playlists.delete(list.id) else b.playlists.rename(list.id,name)
            when (result) {
                is Outcome.Success -> {
                    clearMemo()
                    applied = { request.changed(name) }
                    close()
                }
                is Outcome.Failure -> {
                    note = errorText(result.error)
                    saving = false
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().background(ink.palette.bg).padding(horizontal=pad,vertical=16.dp)) {
        Txt(list.name,16.sp,weight=androidx.compose.ui.text.font.FontWeight.SemiBold,maxLines=2)
        Refresh(action) { current ->
            Column {
                when (current) {
                    ListAction.MENU -> {
                        SettingRow(tx("重命名"),icon=Ic.list,enabled = !saving) { action = ListAction.RENAME }
                        CoverRows(list) { note = it }
                        SettingRow(tx("删除"),icon=Ic.trash, enabled = !saving) { action = ListAction.DELETE }
                    }
                    ListAction.RENAME -> ListName(list.name,tx("保存"),saving) { save(it) }
                    ListAction.DELETE -> SettingRow(tx("确认删除歌单"),enabled = !saving) {
                        save(null)
                    }
                }
                SettingRow(tx("取消"),enabled = !saving) { close() }
            }
        }
        Refresh(note to saving) { (message,busy) ->
            if (busy) LoadingMark() else if (message != null) Txt(message,12.sp,maxLines=3)
        }
    }
}
