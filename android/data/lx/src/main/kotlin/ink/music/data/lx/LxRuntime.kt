package ink.music.data.lx

import ink.music.core.model.*
import java.util.Locale
import kotlinx.serialization.json.*

data class LxAudio(val url: String, val quality: Quality, val name: String)

internal val platforms = mapOf("wy" to Platform.NETEASE, "tx" to Platform.QQ, "kg" to Platform.KUGOU)
internal val lyricKeys = platforms + ("local" to Platform.LOCAL)
internal val supportedKeys = platforms.keys + setOf("kw","mg","local")
/** Best first. LX itself knows four; some of its forks name the ones above lossless differently. */
internal val levels = linkedMapOf("flac24bit" to Quality.HIRES, "hires" to Quality.HIRES, "master" to Quality.HIRES,
    "flac" to Quality.LOSSLESS, "320k" to Quality.EXHIGH, "192k" to Quality.HIGHER, "128k" to Quality.STANDARD)
/** The names a song's own qualities go by in its musicInfo. */
private val standardLevels = levels.filterKeys { it in setOf("flac24bit", "flac", "320k", "128k") }

internal fun header(id: String, raw: String): LxScript {
    val comment = raw.removePrefix("\uFEFF").trimStart().takeIf { it.startsWith("/*") }?.substringBefore("*/").orEmpty()
    val fields = Regex("""(?m)^[\s*]*@(name|description|version|author|homepage)[ \t]+([^\r\n]*)""")
        .findAll(comment).associate { it.groupValues[1] to it.groupValues[2].trim().take(1024) }
    return LxScript(id, fields["name"]?.takeIf(String::isNotBlank) ?: "LX", fields["description"],
        fields["version"], fields["author"], fields["homepage"], emptySet(), LxStatus.Loading)
}

internal fun musicInfo(track: Track, extra: Map<String, String>): JsonObject = buildJsonObject {
    val seconds = track.durationMs / 1000
    put("source",track.lxKey)
    put("name", track.name)
    put("singer", track.artists.joinToString("、") { it.name })
    put("albumName", track.album.name)
    put("img", track.album.coverUrl)
    put("interval", String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60))
    put("_interval", seconds)
    if (track.platform == Platform.IMPORTED) {
        val parts = requireNotNull(track.ref).split(':')
        val id = parts[1]
        if (track.lxKey == "kw") put("songmid",id.toLong()) else {
            put("songmid",id)
            put("songId",id)
            put("copyrightId",parts.getOrNull(2) ?: id)
        }
        put("albumId","")
    } else if (track.platform == Platform.KUGOU) {
        val parts = track.ref.orEmpty().split(':')
        put("hash", parts.first())
        put("songmid", track.id - KUGOU_ID_BASE)
        put("albumId", track.album.id - KUGOU_ID_BASE)
        put("albumAudioId", parts.getOrNull(1) ?: "0")
        put("album_audio_id", parts.getOrNull(1) ?: "0")
    } else if (track.platform == Platform.QQ) {
        val mid = track.ref ?: extra["songmid"].orEmpty()
        put("songmid", mid)
        put("songId", track.id - QQ_ID_BASE)
        put("albumId", extra["albumMid"].orEmpty())
        put("albumMid", extra["albumMid"].orEmpty())
        put("strMediaMid", extra["strMediaMid"] ?: mid)
    } else {
        put("songmid", track.id)
        put("albumId", track.album.id)
    }
    // (what the song has, not what the account may hear of it: a source of its own needs no membership)
    val types = standardLevels.filterValues { it <= track.topQuality(true) }.keys.reversed()
    putJsonArray("types") {
        types.forEach { type -> addJsonObject { put("type", type); extra["hash.$type"]?.let { put("hash", it) } } }
    }
    putJsonObject("_types") {
        types.forEach { type -> putJsonObject(type) { extra["hash.$type"]?.let { put("hash", it) } } }
    }
}

internal fun lyricRequest(track: Track, key: String) = buildJsonObject {
    put("source",key)
    put("action","lyric")
    put("musicInfo", if (key != "local") musicInfo(track,emptyMap()) else buildJsonObject {
        put("source","local")
        put("name",track.name)
        put("singer",track.artists.joinToString("、") { it.name })
        put("albumName",track.album.name)
        val seconds = track.durationMs / 1000
        put("_interval",seconds)
        put("interval",String.format(Locale.ROOT,"%02d:%02d",seconds / 60,seconds % 60))
    })
}

private val moduleSyntax = Regex("""\b(?:module\s*(?:\.exports|\[)|exports\.|require\s*\()""")
internal fun commonJs(raw: String) = moduleSyntax.containsMatchIn(raw) &&
    !Regex("""\blx\.(send|on)\s*\(""").containsMatchIn(raw)
