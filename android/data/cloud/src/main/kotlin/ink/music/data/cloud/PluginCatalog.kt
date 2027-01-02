package ink.music.data.cloud

import ink.music.core.model.*
import kotlinx.serialization.json.*
import okhttp3.Credentials
import okhttp3.HttpUrl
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
    private fun String.http() = (if (startsWith("//")) "https:$this" else this).toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()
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
        // (as MusicFree hands items back: each says whose it is)
        val value = clean(json("platform" to name).merge(base).merge(row)).toString()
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

    /** What the plugin finds for [keyword] as lyrics, or as songs if it does not know the difference (the host sees to it). */
    suspend fun searchLyrics(keyword: String): List<Track> {
        val plugin = current()
        return plugin.call("search",JsonPrimitive(keyword),JsonPrimitive(1),JsonPrimitive("lyric")).items().map { plugin.track(it) }
    }

    /** A catalog without search can accept public metadata, never a foreign id, local URI or artwork. */
    suspend fun lyricsByMetadata(track: Track): Lyrics = current().readLyrics(json(
        "title" to track.name,"artist" to track.artistText,"album" to track.album.name,
        "duration" to track.durationMs / 1000.0))

    private suspend fun LxScript.readLyrics(row: JsonObject): Lyrics {
        val result = call("getLyric",row)
        if (result.obj().flag("instrumental","isPureMusic")) return Lyrics(emptyList(),null,emptyList(),true)
        timedLines(result.obj())?.let { return it }
        val lyrics = (result as? JsonPrimitive)?.contentOrNull ?: result.obj().str("rawLrc","lyric").ifBlank { row.str("rawLrc") }
        val parsed = parseLrc(lyrics,result.obj().str("translation"))
        if (parsed.isPureMusic || parsed.lines.isNotEmpty() || lyrics.isBlank() || lyrics.trimStart().startsWith("[")) return parsed
        val duration = ((row.str("duration").toDoubleOrNull() ?: 0.0) * 1000).toLong()
        return parsed.copy(lines = listOf(LyricLine(0,duration,lyrics.trim(),null)))
    }
    /** The word-timed form of the protocol (lines): what is not as it should be loses its word times, then its text. */
    private fun timedLines(result: JsonObject): Lyrics? {
        val rows = result["lines"] as? JsonArray ?: return null
        if (rows.size > 3000) return null
        fun JsonElement?.ms() = (this as? JsonPrimitive)?.doubleOrNull?.takeIf { it >= 0 && it < 1e9 }?.let { kotlin.math.round(it).toLong() }
        class Row(val start: Long, val end: Long?, val text: String, val words: List<LyricWord>?, val translation: String?)
        /** The text of one form of a line, with its words if their times are in order and inside the line's. */
        fun read(value: JsonElement?, start: Long, end: Long?): Pair<String,List<LyricWord>?>? {
            if (value is JsonPrimitive) return value.takeIf { it.isString && it.content.isNotBlank() }?.let { it.content to null }
            val parts = (value as? JsonArray)?.takeIf { it.size in 1..300 }?.map { it.obj() } ?: return null
            val texts = parts.map { (it["text"] as? JsonPrimitive)?.takeIf { text -> text.isString }?.content ?: return null }
            val whole = texts.joinToString("")
            if (whole.isBlank()) return null
            val starts = parts.map { it["start"].ms() ?: return whole to null }
            if (starts.first() < start || end != null && starts.last() > end || starts.zipWithNext().any { (a,b) -> b < a }) return whole to null
            return whole to texts.mapIndexed { i,text ->
                val next = starts.getOrNull(i + 1)
                val stop = parts[i]["end"].ms()?.takeIf { it >= starts[i] } ?: next ?: end ?: (starts[i] + 500)
                LyricWord(starts[i],(if (next != null) minOf(stop,next) else stop) - starts[i],text)
            }
        }
        val lines = rows.mapNotNull { element ->
            val row = element.obj()
            val start = row["start"].ms() ?: return@mapNotNull null
            val end = row["end"].ms()?.takeIf { it >= start }
            val (text,words) = read(row["original"],start,end) ?: return@mapNotNull null
            // (a backing voice sings over the line it belongs to: one line at a time is shown)
            if (row.flag("isBackground")) return@mapNotNull null
            Row(start,end,text.trim(),words?.let { trimmed(it) },read(row["translation"],0,null)?.first?.trim())
        }.sortedBy { it.start }.ifEmpty { return null }
        fun length(i: Int) = (lines[i].end ?: lines.getOrNull(i + 1)?.start ?: (lines[i].start + 5000)) - lines[i].start
        val translated = if (lines.any { it.translation != null }) lines.mapIndexedNotNull { i,row ->
            row.translation?.let { LyricLine(row.start,length(i),it,null) }
        } else result.str("translation").takeIf { it.isNotBlank() }?.let { text ->
            // matched by time, each to one line, no more than 0.3 s away; without times line by line
            val own = parseLrc(text,"").lines
            if (own.isEmpty()) text.lines().filter { it.isNotBlank() }.zip(lines.indices) { words,i -> LyricLine(lines[i].start,length(i),words.trim(),null) }
            else own.groupBy { line -> lines.indices.minBy { kotlin.math.abs(lines[it].start - line.startMs) } }
                .filter { (i,near) -> near.any { kotlin.math.abs(lines[i].start - it.startMs) <= 300 } }.toSortedMap()
                .map { (i,near) -> near.minBy { kotlin.math.abs(lines[i].start - it.startMs) }.copy(startMs = lines[i].start) }
        }
        return Lyrics(lines.mapIndexed { i,row -> LyricLine(row.start,length(i),row.text,row.words) },translated?.takeIf { it.isNotEmpty() },emptyList(),false)
    }
    /** As the line's own text, without the spaces around it. */
    private fun trimmed(words: List<LyricWord>): List<LyricWord> {
        val rows = words.dropWhile { it.text.isBlank() }.dropLastWhile { it.text.isBlank() }.toMutableList()
        if (rows.isNotEmpty()) {
            rows[0] = rows[0].copy(text = rows[0].text.trimStart())
            rows[rows.lastIndex] = rows.last().copy(text = rows.last().text.trimEnd())
        }
        return rows
    }
    override suspend fun stream(track: Track, quality: Quality): StreamUrl {
        val (plugin,row) = item(track.id)
        // the quality asked for, then lower ones, then better ones: a plugin answers nothing (or fails) for those it lacks
        val wanted = when(quality) {
            Quality.STANDARD -> 0
            Quality.HIGHER -> 1
            Quality.EXHIGH -> 2
            Quality.LOSSLESS, Quality.HIRES -> 3
        }
        val order = (wanted downTo 0) + (wanted + 1..3)
        fun link(value: JsonElement?): Pair<HttpUrl,JsonObject>? =
            ((value as? JsonPrimitive)?.contentOrNull ?: value.obj().str("url")).trim().toHttpUrlOrNull()?.let { it to value.obj() }
        var level = levels[wanted]
        var found: Pair<HttpUrl,JsonObject>? = null
        for (i in order) {
            found = link(plugin.call("getMediaSource",row,JsonPrimitive(levels[i])))
            if (found != null) { level = levels[i]; break }
        }
        if (found == null) for (i in order) {
            found = link(row.obj("source")[levels[i]]) ?: link(row.obj("qualities")[levels[i]])
            if (found != null) { level = levels[i]; break }
        }
        val media = found ?: link(row["url"]) ?: missing()
        // What the plugin says its own address needs. Nothing of the app's or the accounts' is known to it.
        val headers = buildMap {
            fun safe(text: String) = text.length in 1..8192 && text.all { it.code in 32..126 }
            if (media.first.username.isNotEmpty()) put("Authorization",Credentials.basic(media.first.username,media.first.password))
            for ((key,value) in media.second.obj("headers")) {
                val text = (value as? JsonPrimitive)?.contentOrNull ?: continue
                if (!safe(text) || !key.matches(Regex("[\\w-]{1,64}")) || key.lowercase() in connection) continue
                put(known[key.lowercase()] ?: key,text)
            }
            if ("User-Agent" !in this) media.second.str("userAgent").takeIf(::safe)?.let { put("User-Agent",it) }
        }
        val address = media.first.newBuilder().username("").password("").build().toString()
        val actual = when (media.second.str("quality").ifBlank { level }) {
            "low" -> Quality.STANDARD
            "standard" -> Quality.HIGHER
            "high" -> Quality.EXHIGH
            else -> Quality.LOSSLESS
        }
        val clip = media.second.flag("trial","isTrial","preview","isPreview") ||
            media.second.num("durationMs").isShortPreview(track.durationMs)
        return StreamUrl(address,actual,if (clip) TrialWindow(0,30) else null,headers)
    }
    suspend fun importLink(link: String): Pair<String,List<Track>> {
        val plugin = current()
        val result = plugin.call("importMusicSheet",JsonPrimitive(link)) ?: missing()
        val tracks = result.items().map { plugin.track(it) }
        if (tracks.isEmpty()) missing()
        return result.obj().title().ifBlank { plugin.name } to tracks
    }

    companion object {
        private val levels = listOf("low","standard","high","super")
        private val known = listOf("User-Agent","Referer","Origin","Cookie","Authorization").associateBy { it.lowercase() }
        /** These are the connection's own: the player asks for the parts it needs itself. */
        private val connection = setOf("host","range","connection","content-length","accept-encoding","transfer-encoding","content-type")
        private val privateKeys = setOf("cookie","headers","authorization","token","key","secret","password","music_u")
    }
}
