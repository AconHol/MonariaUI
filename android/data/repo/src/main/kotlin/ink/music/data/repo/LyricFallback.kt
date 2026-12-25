package ink.music.data.repo

import ink.music.core.model.*
import ink.music.data.cloud.CatalogIndex
import ink.music.data.cloud.PluginCatalog
import ink.music.data.cloud.parseLrc
import ink.music.data.lx.LxSources
import java.text.Normalizer
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal fun Lyrics.found() = isPureMusic || lines.any {
    it.text.trim().lowercase() !in setOf("", "暂无歌词", "无歌词", "no lyrics", "no lyrics available")
}

internal fun plainOrLrc(text: String, ms: Long, translation: String? = null): Lyrics {
    val parsed = parseLrc(text,translation)
    if (parsed.found() || text.isBlank() || parsed.credits.isNotEmpty() || LyricFormats.isMarkup(text)) return parsed
    return parsed.copy(lines = listOf(LyricLine(0,ms,text.trim().breakable(),null)))
}

// Keep edition qualifiers (Live, Remix, etc.). Do not use substring or fuzzy artist matches.
private val spacing = Regex("""[\p{Z}\s\p{Cf}]+""")
private val artistsSeparator = Regex("""\s*(?:、|&|;|\s/\s)\s*""")
internal fun normalized(text: String) = Normalizer.normalize(text,Normalizer.Form.NFKC)
    .lowercase().replace('’','\'').replace('–','-').replace('—','-').replace(spacing,"")
private fun artistNames(names: List<String>) = names.flatMap { it.split(artistsSeparator) }
    .map(::normalized).filter(String::isNotEmpty).distinct().sorted()

internal fun Track.matchable(): Boolean {
    val names = artistNames(artists.map { it.name })
    return durationMs > 0 && normalized(name).isNotBlank() && names.isNotEmpty() &&
        names.none { it in setOf("<unknown>","unknown","unknownartist","未知歌手","未知艺术家") }
}

internal fun Track.matchesLyrics(title: String, names: List<String>, duration: Long) =
    matchable() && duration > 0 && abs(durationMs - duration) <= 3000 &&
        normalized(name) == normalized(title) && artistNames(artists.map { it.name }) == artistNames(names)

private fun Track.best(rows: List<Track>): Track? = rows.filter {
    matchesLyrics(it.name,it.artists.map(ArtistRef::name),it.durationMs)
}.minByOrNull { abs(durationMs - it.durationMs) }

internal data class LyricHit(val channel: String, val value: Lyrics)
internal interface LyricChannels {
    suspend fun order(): List<LyricSource> = LyricSource.entries
    suspend fun catalog(song: Track): Lyrics?
    suspend fun lx(song: Track): Lyrics?
    suspend fun external(song: Track): Lyrics?
}

private suspend fun <T> attempt(block: suspend () -> T?): T? = try {
    withTimeoutOrNull(15_000) { block() }
} catch (e: CancellationException) { throw e }
catch (_: Exception) { null }

internal suspend fun LyricChannels.resolve(song: Track, sources: List<LyricSource> = LyricSource.entries, valid: () -> Boolean): LyricHit? {
    if (!song.matchable()) return null
    suspend fun tryChannel(label: String, block: suspend () -> Lyrics?): LyricHit? {
        if (!valid()) return null
        return attempt(block)?.takeIf { valid() && it.found() }?.let { LyricHit(label,it) }
    }
    for (source in sources) {
        when (source) {
            LyricSource.PLATFORM -> Unit // handled by LiveLyricsRepository
            LyricSource.PLUGIN -> tryChannel("MusicFree") { catalog(song) }?.let { return it }
            LyricSource.LX -> tryChannel("LX") { lx(song) }?.let { return it }
            LyricSource.LRCLIB -> tryChannel("LRCLIB") { external(song) }?.let { return it }
        }
    }
    return null
}

/** By the id the song has on a platform first (a plugin's song has one too), then by nothing but its name, artist and length. */
internal suspend fun lxLyrics(song: Track, scripts: List<LxScript>, ask: suspend (LxScript, Track, Platform) -> Pair<String, String?>?): Lyrics? {
    for (script in scripts) for (platform in listOf(song.lxPlatform,Platform.LOCAL).distinct()) {
        if (platform !in script.lyricPlatforms) continue
        val result = ask(script,song,platform) ?: continue
        plainOrLrc(result.first,song.durationMs,result.second).takeIf { it.found() }?.let { return it }
    }
    return null
}

internal class LiveLyricChannels @Inject constructor(
    private val sources: LxSources, private val setting: CatalogSetting,
    private val index: CatalogIndex, private val lrclib: LrcLib,
) : LyricChannels {
    override suspend fun order() = setting.lyricSources.first()
    private fun Track.query() = "$name $artistText"

    override suspend fun catalog(song: Track): Lyrics? {
        val selected = setting.choice.first() ?: return null
        if (song.platform == Platform.MUSICFREE && song.ref?.substringBefore(':') == selected) return null
        val script = sources.installed().find { it.id == selected && it.catalogCapable && "getLyric" in it.methods }
            ?: return null
        val plugin = PluginCatalog(index,selected,{ id -> sources.scripts.value.find { it.id == id } }, sources::invoke)
        if ("search" !in script.methods) return plugin.lyricsByMetadata(song)
        val rows = plugin.search(song.query(),SearchType.TRACK,0,30).items.filterIsInstance<SearchHit.T>()
        val candidate = song.best(rows.map { it.track }) ?: return null
        return plugin.lyrics(candidate.id)
    }

    override suspend fun lx(song: Track): Lyrics? {
        val scripts = sources.lyricScripts()
        return lxLyrics(song,scripts) { script, target, platform ->
            withTimeoutOrNull(15_000L / scripts.size) { sources.lyric(script,target,platform) }
        }
    }

    override suspend fun external(song: Track) = lrclib.lookup(song)
}
