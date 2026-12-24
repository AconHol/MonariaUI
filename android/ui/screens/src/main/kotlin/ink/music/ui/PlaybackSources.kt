package ink.music.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.launch

internal fun sourceLabel(key: String, scripts: List<LxScript>, unknown: () -> String = { tx("音源") }) = when (key) {
    Platform.LOCAL.name -> tx("本地文件")
    else -> scripts.firstOrNull { it.id == key }?.name
        ?: Platform.entries.find { it.name == key }?.let(::platformName) ?: unknown()
}

/** Same controls as home-section ordering. Each enabled row retains its relative priority. */
@Composable
internal fun PriorityRow(name: String, at: Int, count: Int, toggle: (() -> Unit)?, move: (Int) -> Unit) {
    val palette = LocalInk.current.palette
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SettingRow(name, sw = toggle?.let { at >= 0 }) { toggle?.invoke() }
        }
        if (at >= 0) for (step in listOf(-1,1)) {
            val enabled = at + step in 0 until count
            Box(Modifier.size(40.dp,48.dp).tap { if (enabled) move(step) }, contentAlignment = Alignment.Center) {
                Icon(Ic.chevD, size = 16.dp, color = if (enabled) palette.fg else palette.mu2,
                    modifier = Modifier.graphicsLayer { rotationZ = if (step < 0) 180f else 0f })
            }
        }
    }
}

@Composable
internal fun LocalPlaybackPage(nav: Nav) {
    val ink = LocalInk.current
    val b = LocalBackend.current
    val scope = rememberCoroutineScope()
    val config by b.settings.settings.collectAsStateWithLifecycle()
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    val active by b.sources.activeId.collectAsStateWithLifecycle()
    fun enabled(s: AppSettings) = s.playbackSources(scripts,active)
    val order = enabled(config)
    val available = AppSettings().playbackSources(scripts,active)
    fun change(key: String, step: Int?) {
        scope.launch {
            b.settings.update { s ->
                val rows = enabled(s).toMutableList()
                val from = rows.indexOf(key)
                when {
                    step == null -> if (!rows.remove(key)) rows.add(key)
                    from >= 0 && from + step in rows.indices -> rows.add(from+step,rows.removeAt(from))
                }
                s.copy(localPlaybackOrder = rows)
            }
        }
    }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad),
        refreshable = false) {
        item { PageHeader(nav, tx("播放来源")); Group(tx("音源优先级")) }
        item {
            Refresh(order to available) { (selected,all) ->
                Column {
                    (selected + (all - selected.toSet())).forEach { key ->
                        PriorityRow(sourceLabel(key,scripts), selected.indexOf(key),selected.size,{ change(key,null) }) { change(key,it) }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
internal fun VersionPage(nav: Nav, route: Route.Versions) {
    val id = route.id
    val input = nav.versionTarget?.takeIf { it.id == id } ?: return
    val ink = LocalInk.current
    val b = LocalBackend.current
    val scope = rememberCoroutineScope()
    val versions = b.settings.versions
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    val rows by load(id) { Outcome.Success(versions.candidates(input)) }
    // (null until known: neither is ticked before that)
    val current by produceState<Result<SongVersion?>?>(null,id) { value = Result.success(versions.remembered(input)) }
    var busy by remember { mutableStateOf(false) }
    fun choose(version: SongVersion?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                versions.select(input,version)
                if (b.playback.state.value.current?.id == id) b.playback.reloadCurrent()
                if ((nav.top as? Route.Versions)?.id == id) nav.back()
            } finally { busy = false }
        }
    }
    InkLazyColumn(Modifier.fillMaxSize(),contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad)) {
        item {
            PageHeader(nav,route.title)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).rule(ink.palette.fa,dotted = ink.isC).tap { choose(null) },verticalAlignment = Alignment.CenterVertically) {
                Txt(tx("自动选择"),14.sp,weight = FontWeight.SemiBold,modifier = Modifier.weight(1f))
                Refresh(current?.let { it.getOrNull() == null } == true) { if (it) Icon(Ic.check,size = 18.dp) }
            }
            Loading(rows) { if (it.isEmpty()) Txt(tx("未找到匹配版本"),13.sp,modifier = Modifier.padding(vertical = 12.dp)) }
        }
        items((rows as? Outcome.Success)?.value.orEmpty(),key = { it.source + "/" + it.song.id }) { option ->
            val t = option.song
            Appear(stagger = true) {
                Row(Modifier.fillMaxWidth().rule(ink.palette.fa,dotted = ink.isC).tap { choose(option) }
                    .padding(vertical = 10.dp),verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Cover(t.album.coverUrl,44.dp)
                    Column(Modifier.weight(1f)) {
                        val source = sourceLabel(option.source,scripts)
                        val about = listOf(fmt(t.durationMs),qualityName(t.topQuality(scripts.any { it.id == option.source })))
                        val by = listOf(t.artistText,t.album.name).filter { it.isNotBlank() }
                        Txt(t.name,14.sp,weight = FontWeight.SemiBold)
                        Txt(by.joinToString(" · "),12.sp,color = ink.palette.mu)
                        Txt((listOf(source) + about).joinToString(" · "),12.sp,color = ink.palette.mu)
                    }
                    Refresh(current?.getOrNull()?.let { it.source == option.source && it.song.id == t.id } == true) { if (it) Icon(Ic.check,size = 18.dp) }
                }
            }
        }
    }
}
