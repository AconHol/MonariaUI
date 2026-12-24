package ink.music.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.sp
import ink.music.core.model.Outcome
import ink.music.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun BackupRows() {
    val backend = LocalBackend.current
    val scope = rememberCoroutineScope()
    var include by rememberSaveable { mutableStateOf(false) }
    var state by rememberSaveable { mutableStateOf("") }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun run(uri: String, export: Boolean, replace: Boolean = false) {
        if (busy) return
        busy = true
        message = tx("正在处理…")
        val scripts = include
        scope.launch {
            try {
                val backup = backend.settings.backup
                val result = if (export) backup.export(uri,scripts) else backup.restore(uri,replace)
                message = if (result is Outcome.Success) {
                    if (export) tx("备份已导出") else { clearMemo(); tx("备份已恢复") }
                } else if (export) tx("备份导出失败") else tx("备份无效或恢复失败")
            } finally { busy = false }
        }
        state = ""
        pending = null
        include = false
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it != null) run(it.toString(),true)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { pending = it.toString(); state = "choose" }
    }
    Refresh(state) { step ->
        Column {
            when (step) {
                "" -> {
                    SettingRow(tx("导出备份"), enabled = !busy) { message = ""; state = "export" }
                    SettingRow(tx("恢复备份"), enabled = !busy) {
                        message = ""
                        open.launch(arrayOf("*/*"))
                    }
                }
                "export" -> {
                    SettingRow(tx("包含音源脚本"),sw = include) { include = !include }
                    SettingRow(tx("导出备份")) { save.launch("Monaria-backup.json") }
                }
                "choose" -> {
                    SettingRow(tx("合并")) { state = "merge" }
                    SettingRow(tx("替换")) { state = "replace" }
                }
                else -> {
                    Txt(tx("备份可能包含脚本，请仅恢复可信文件。"),12.sp,maxLines = 3)
                    val replace = step == "replace"
                    if (replace) Txt(tx("将替换现有的歌单、喜欢的音乐和音源列表。"),12.sp,maxLines = 3)
                    SettingRow(if (replace) tx("确认替换") else tx("确认合并")) {
                        pending?.let { run(it,false,replace) }
                    }
                }
            }
            if (step.isNotEmpty()) SettingRow(tx("取消")) { state = ""; pending = null; include = false }
        }
    }
    Refresh(message) { if (it.isNotEmpty()) Txt(it,12.sp,maxLines = 3) }
}
