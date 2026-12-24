package ink.music.data.cloud

import ink.music.core.model.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Adapter for the public MusicFree plugin protocol. A plugin never receives another source's item. */
class PluginCatalog(
    private val index: CatalogIndex,
    private val selected: String?,
    private val lookup: (String) -> LxScript?,
    private val invoke: suspend (String, String, JsonArray) -> JsonElement?,
) : CloudApi {
    private fun source(id: String?) = id?.let(lookup)?.takeIf { it.available && it.type == SourceType.MUSICFREE } ?: missing()
    private fun current() = source(selected)
    private fun item(id: Long): Pair<LxScript, JsonObject> {
        val plugin = source(index.get("plugin:$id"))
        return plugin to Json.parseToJsonElement(index.get("item:$id") ?: missing()).jsonObject
    }

    private fun JsonObject.title() = str("title","name","artist","album")
    private fun String.http() = toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()
    private fun JsonObject.art() = str("artwork","coverImg","cover","avatar").http()
    private fun JsonElement?.obj() = this as? JsonObject ?: empty
    private fun JsonElement?.items() = (this as? JsonArray)?.filterIsInstance<JsonObject>() ?: obj().rows("data","musicList")
    private fun JsonObject.merge(other: JsonObject) = JsonObject(this + other)
    private fun clean(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.filterKeys { it.lowercase() !in privateKeys }.mapValues { clean(it.value) })
        is JsonArray -> JsonArray(value.map(::clean))
        else -> value
    }
    private fun LxScript.save(type: String, row: JsonObject): Long {
        val raw = row.str("id").ifBlank { row.title() }
        if (raw.isBlank() || raw.length > 1024) invalid()
        val mapped = index.surrogate("plugin", "$id:$type:$raw", MUSICFREE_ID_BASE)
        val base = index.get("item:$mapped")?.let { Json.parseToJsonElement(it).jsonObject } ?: empty
        val value = clean(base.merge(row)).toString()
        require(value.length < 100_000)
        index.put("plugin:$mapped", id)
        index.put("item:$mapped", value)
        index.put("kind:$mapped", type)
        return mapped
    }
    private suspend fun LxScript.call(method: String, vararg args: JsonElement) =
        if (method in methods) invoke(id, method, JsonArray(args.toList())) else null

    private fun LxScript.artistRef(row: JsonObject) = ArtistRef(save("artist", row),row.str("name","title","artist"))
    private fun LxScript.artists(row: JsonObject): List<ArtistRef> {
        val artists = row.rows("artists")
        if (artists.isNotEmpty()) return artists.map { artistRef(it) }
        val name = row.str("artist","singer","author")
        if (name.isBlank()) return emptyList()
        return listOf(artistRef(json("name" to name,"id" to (row["artistId"] ?: JsonPrimitive(name)))))
    }
    private fun LxScript.albumRef(row: JsonObject) = AlbumRef(save("album",row), row.str("title","name","album"),row.art())

    private fun LxScript.track(row: JsonObject): Track {
        val album = row["album"].obj().takeIf { it.isNotEmpty() } ?: json("title" to row.str("album","albumName"),
            "artwork" to row.art(), "artist" to row.str("artist"), "id" to (row["albumId"] ?: JsonPrimitive(row.str("album").ifBlank { "-" })))
        val raw = row.str("id").ifBlank { row.title() }
        val key = when (row.str("lxSource","platform").ifBlank { name }.lowercase()) {
            "wy","网易","网易云","网易云音乐","netease" -> "wy"
            "tx","qq","qq音乐","qq 音乐" -> "tx"
            "kg","酷狗","酷狗音乐","kugou" -> "kg"
            else -> "-"
        }
        val playable = "getMediaSource" in methods || row.str("url").http() != null ||
            row["source"] is JsonObject || row["qualities"] is JsonObject
        return Track(save("track",row),row.title(),artists(row),albumRef(album),
            ((row.str("duration").toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(0),
            Fee.FREE,Quality.LOSSLESS,playable,if (playable) null else Unavailable.REMOVED,
            translation = row.str("alias").takeIf { it.isNotBlank() && it != row.title() },ref = "$id:$key:$raw")
    }
    private fun LxScript.sheet(row: JsonObject, chart: Boolean = false) = PlaylistSummary(
        save(if (chart) "chart" else "sheet",row),row.title(),row.art(),row.str("artist","creator","author").ifBlank { name },
        null,row.num("worksNum","trackCount","musicCount").toInt(),row.num("playCount"),row.str("description").optional(),
        if (chart) PlaylistKind.TOPLIST else PlaylistKind.NORMAL,false,false)

    override suspend fun search(keyword: String,type: SearchType,offset: Int,limit: Int): Page<SearchHit> {
        val plugin = current()
        val kind = when (type) {
            SearchType.TRACK -> "music"
            SearchType.PLAYLIST -> "sheet"
            SearchType.ALBUM -> "album"
            SearchType.ARTIST -> "artist"
        }
        val result = plugin.call("search",JsonPrimitive(keyword),JsonPrimitive(offset / limit + 1),JsonPrimitive(kind)) ?: missing()
        val rows = result.items().map {
            when (type) {
                SearchType.TRACK -> SearchHit.T(plugin.track(it))
                SearchType.PLAYLIST -> SearchHit.P(plugin.sheet(it))
                SearchType.ALBUM -> SearchHit.Al(plugin.albumRef(it),plugin.artists(it))
                SearchType.ARTIST -> SearchHit.Ar(plugin.artistRef(it),it.art())
            }
        }
        return Page(rows,if (rows.isNotEmpty() && result.obj().str("isEnd") == "false") (offset+limit).toString() else null)
    }

    override suspend fun tracks(ids: List<Long>) = ids.map {
        val (plugin,row) = item(it)
        plugin.track(row.merge(plugin.call("getMusicInfo",row).obj()))
    }

    override suspend fun charts(): List<PlaylistSummary> {
        val plugin = current()
        return plugin.call("getTopLists").items().flatMap { it.rows("data","list").ifEmpty { listOf(it) } }
            .map { plugin.sheet(it,true) }
    }

    override suspend fun recommended(): List<PlaylistSummary> {
        val plugin = current()
        val tags = plugin.call("getRecommendSheetTags").obj()
        val tag = tags.rows("pinned","hot").firstOrNull() ?: tags.rows("data").firstOrNull()?.rows("data")?.firstOrNull()
            ?: json("id" to "","title" to "")
        return plugin.call("getRecommendSheetsByTag",tag,JsonPrimitive(1)).items().map { plugin.sheet(it) }
    }

    private suspend fun LxScript.pages(method: String, row: JsonObject, type: String? = null): Pair<JsonObject,List<JsonObject>> {
        if (method !in methods) {
            val embedded = if (type == "album") row.rows("albumList") else row.rows("musicList")
            return row to embedded
        }
        var info = row
        val songs = mutableListOf<JsonObject>()
        val seen = mutableSetOf<String>()
        for (page in 1..100) {
            val result = if (type != null) call(method,row,JsonPrimitive(page),JsonPrimitive(type))
                else call(method,row,JsonPrimitive(page))
            if (result == null) {
                if (method == "getArtistWorks" && type == "album") break
                missing()
            }
            info = info.merge(result.obj().obj("sheetItem","playlistItem","albumItem","topListItem"))
            val batch = result.items().filter { seen.add(it.str("id").ifBlank { it.title() }) }
            songs.addAll(batch)
            if (batch.isEmpty() || result.obj().str("isEnd") != "false") break
        }
        return info to songs
    }
    override suspend fun playlist(id: Long): PlaylistDetail {
        val (plugin,row) = item(id)
        val chart = index.get("kind:$id") == "chart"
        val (info,tracks) = plugin.pages(if (chart) "getTopListDetail" else "getMusicSheetInfo",row)
        return PlaylistDetail(plugin.sheet(info,chart).copy(trackCount = tracks.size),tracks.map { plugin.track(it) })
    }
    override suspend fun album(id: Long): AlbumDetail {
        val (plugin,row) = item(id)
        val (info,tracks) = plugin.pages("getAlbumInfo",row)
        return AlbumDetail(plugin.albumRef(info),plugin.artists(info),null,info.str("description").optional(),tracks.map { plugin.track(it) })
    }
    override suspend fun artist(id: Long): ArtistDetail {
        val (plugin,row) = item(id)
        val tracks = plugin.pages("getArtistWorks",row,"music").second.map { plugin.track(it) }
        val albums = plugin.pages("getArtistWorks",row,"album").second.map { AlbumBrief(plugin.albumRef(it),null,it.num("worksNum").toInt()) }
        return ArtistDetail(plugin.artistRef(row),row.art(),row.str("description").optional(),tracks,albums.size,
            musicCount = tracks.size, albums = albums)
    }
    override suspend fun lyrics(id: Long): Lyrics {
        val (plugin,row) = item(id)
        return plugin.readLyrics(row)
    }

    /** A catalog without search can accept public metadata, never a foreign id, local URI or artwork. */
    suspend fun lyricsByMetadata(track: Track): Lyrics = current().readLyrics(json(
        "title" to track.name,"artist" to track.artistText,"album" to track.album.name,
        "duration" to track.durationMs / 1000.0))

    private suspend fun LxScript.readLyrics(row: JsonObject): Lyrics {
        val result = call("getLyric",row)
        if (result.obj().flag("instrumental","isPureMusic")) return Lyrics(emptyList(),null,emptyList(),true)
        val lyrics = (result as? JsonPrimitive)?.contentOrNull ?: result.obj().str("rawLrc","lyric").ifBlank { row.str("rawLrc") }
        val parsed = parseLrc(lyrics,result.obj().str("translation"))
        if (parsed.isPureMusic || parsed.lines.isNotEmpty() || lyrics.isBlank() || lyrics.trimStart().startsWith("[")) return parsed
        val duration = ((row.str("duration").toDoubleOrNull() ?: 0.0) * 1000).toLong()
        return parsed.copy(lines = listOf(LyricLine(0,duration,lyrics.trim(),null)))
    }
    override suspend fun stream(track: Track, quality: Quality): StreamUrl {
        val (plugin,row) = item(track.id)
        val level = when(quality) {
            Quality.STANDARD -> "low"
            Quality.HIGHER -> "standard"
            Quality.EXHIGH -> "high"
            Quality.LOSSLESS, Quality.HIRES -> "super"
        }
        val result = plugin.call("getMediaSource",row,JsonPrimitive(level))
        val media = listOf(result,row.obj("source")[level],row.obj("qualities")[level],row["url"])
            .firstNotNullOfOrNull { value ->
                val raw = (value as? JsonPrimitive)?.contentOrNull ?: value.obj().str("url")
                raw.http()?.let { it to value.obj() }
            } ?: missing()
        // Never forward the script's cookies or credentials to the player.
        val hints = media.second.obj("headers")
        val headers = buildMap {
            fun safe(text: String) = text.length in 1..1024 && text.all { it.code in 32..126 }
            for ((key,value) in hints) {
                val text = (value as? JsonPrimitive)?.contentOrNull ?: continue
                if (!safe(text)) continue
                when (key.lowercase()) {
                    "user-agent" -> put("User-Agent",text)
                    "referer" -> text.http()?.let { put("Referer",it) }
                    "origin" -> text.http()?.let { put("Origin",it.trimEnd('/')) }
                }
            }
            media.second.str("userAgent").takeIf(::safe)?.let { put("User-Agent",it) }
        }
        val actual = when (media.second.str("quality").ifBlank { level }) {
            "low" -> Quality.STANDARD
            "standard" -> Quality.HIGHER
            "high" -> Quality.EXHIGH
            else -> Quality.LOSSLESS
        }
        val clip = media.second.flag("trial","isTrial","preview","isPreview") ||
            media.second.num("durationMs").isShortPreview(track.durationMs)
        return StreamUrl(media.first,actual,if (clip) TrialWindow(0,30) else null,headers)
    }
    suspend fun importLink(link: String): Pair<String,List<Track>> {
        val plugin = current()
        val result = plugin.call("importMusicSheet",JsonPrimitive(link)) ?: missing()
        val tracks = result.items().map { plugin.track(it) }
        if (tracks.isEmpty()) missing()
        return result.obj().title().ifBlank { plugin.name } to tracks
    }

    companion object {
        private val privateKeys = setOf("cookie","headers","authorization","token","key","secret","password","music_u")
    }
}
