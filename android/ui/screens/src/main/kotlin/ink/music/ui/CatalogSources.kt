package ink.music.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.*
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.Refresh
import kotlinx.coroutines.launch

/** A MusicFree plugin that songs are looked for in. */
internal data class ReadSource(val id: String?, val name: String)

internal fun AppSettings.sourceKeys(charts: Boolean) = if (charts) toplistSources else searchSources

private fun options(charts: Boolean, scripts: List<LxScript>): List<ReadSource> =
    scripts.filter { script ->
        script.catalogCapable && if (charts) Feature.TOPLISTS in script.catalogFeatures else "search" in script.methods
    }.map { ReadSource(it.id, it.name) }

internal fun AppSettings.selectedSources(charts: Boolean, scripts: List<LxScript>): List<ReadSource> {
    val available = options(charts, scripts).associateBy { it.id }
    return sourceKeys(charts).ifEmpty { listOf(catalogKey) }.distinct().mapNotNull(available::get)
}

@Composable
internal fun readSources(charts: Boolean): List<ReadSource> {
    val backend = LocalBackend.current
    val settings by backend.settings.settings.collectAsStateWithLifecycle()
    val scripts by backend.sources.scripts.collectAsStateWithLifecycle()
    return settings.selectedSources(charts, scripts)
}

@Composable
internal fun CatalogSourcesPage(nav: Nav, route: Route.CatalogSources) {
    val ink = LocalInk.current
    val b = LocalBackend.current
    val scope = rememberCoroutineScope()
    val settings by b.settings.settings.collectAsStateWithLifecycle()
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    val charts = route.charts
    val choices = options(charts, scripts)
    val selected = settings.selectedSources(charts, scripts)
    fun toggle(source: ReadSource?) {
        scope.launch {
            b.settings.update { s ->
                val keys = s.selectedSources(charts, scripts).mapNotNull { it.id }
                val id = source?.id
                val next = when {
                    id == null -> emptyList()
                    id in keys -> keys - id
                    else -> keys + id
                }
                if (charts) s.copy(toplistSources = next) else s.copy(searchSources = next)
            }
        }
    }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad),
        refreshable = false) {
        item { PageHeader(nav, route.title) }
        item {
            SettingRow(tx("跟随曲库"), sw = settings.sourceKeys(charts).isEmpty()) {
                if (settings.sourceKeys(charts).isNotEmpty()) toggle(null)
                else if (selected.isNotEmpty()) scope.launch {
                    b.settings.update { s ->
                        if (charts) s.copy(toplistSources = listOf(s.catalogKey)) else s.copy(searchSources = listOf(s.catalogKey))
                    }
                }
            }
            Refresh(choices) { rows ->
                Column {
                    rows.forEach { source ->
                        SettingRow(source.name, sw = source in selected) {
                            toggle(source)
                        }
                    }
                }
            }
        }
    }
}

internal data class ChartGroup(val provider: ReadSource, val result: Outcome<List<PlaylistSummary>>?)

@Composable
internal fun chartGroups(enabled: Boolean = true, home: List<PlaylistSummary> = emptyList()): List<ChartGroup> {
    val sources = readSources(charts = true)
    val current = LocalBackend.current.settings.settings.collectAsStateWithLifecycle().value.catalogKey
    if (!enabled) return emptyList()
    val groups = mutableListOf<ChartGroup>()
    for (source in sources) key(source.id) {
        val feed = home.takeIf { it.isNotEmpty() && (source.id == current) }
        val rows by load(source.id, memo = "charts", cached = { discover.cachedToplists(source.id)?.value }) {
            discover.toplists(source.id)
        }
        // Shelf cards only contain a title and image. Keep their rank and fill missing counts
        // from the already requested chart catalog for the same source.
        val index = (rows as? Outcome.Success)?.value.orEmpty().associateBy { it.id }
        val ordered = feed?.map { card ->
            val full = index[card.id]
            if (full == null) card else card.copy(
                trackCount = card.trackCount.takeIf { it > 0 } ?: full.trackCount,
                coverUrl = card.coverUrl ?: full.coverUrl)
        }
        groups.add(ChartGroup(source, ordered?.let { Outcome.Success(it) } ?: rows))
    }
    return groups
}
