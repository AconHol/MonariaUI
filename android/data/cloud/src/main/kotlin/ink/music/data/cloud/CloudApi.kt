package ink.music.data.cloud

import android.content.Context
import ink.music.core.model.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class CloudError(val error: AppError) : Exception()
internal fun missing(): Nothing = throw CloudError(AppError.NotAvailable(Unavailable.REMOVED))
internal fun invalid(): Nothing = throw CloudError(AppError.Unknown("Unexpected music service response"))

suspend fun <T> cloudCall(block: suspend () -> T): Outcome<T> = withContext(Dispatchers.IO) {
    try { Outcome.Success(block()) }
    catch (e: CancellationException) { throw e }
    catch (e: CloudError) { Outcome.Failure(e.error) }
    catch (_: IOException) { Outcome.Failure(AppError.Offline) }
    catch (_: Exception) { Outcome.Failure(AppError.Unknown("Unexpected music service response")) }
}

/** What a catalog can be read for. On this branch the only one is [PluginCatalog]: what it does not offer stays missing. */
interface CloudApi {
    suspend fun homeFeed(): HomeFeed = HomeFeed()
    suspend fun tracks(ids: List<Long>): List<Track>
    suspend fun album(id: Long): AlbumDetail
    suspend fun artist(id: Long): ArtistDetail
    suspend fun similar(id: Long): List<Track> = missing()
    suspend fun lyrics(id: Long): Lyrics
    suspend fun lyrics(track: Track): Lyrics = lyrics(track.id)
    suspend fun stream(track: Track, quality: Quality): StreamUrl
    suspend fun playlist(id: Long): PlaylistDetail
    suspend fun search(keyword: String, type: SearchType, offset: Int, limit: Int): Page<SearchHit>
    suspend fun hot(): List<HotSearch> = emptyList()
    suspend fun suggest(keyword: String): List<String> = emptyList()
    suspend fun recommended(): List<PlaylistSummary>
    suspend fun newSongs(): List<Track> = missing()
    suspend fun charts(): List<PlaylistSummary>
    suspend fun count(id: Long): Int = missing()
    suspend fun comments(id: Long, sort: CommentSort, next: String?, parent: Long? = null): Page<Comment> = missing()
}

/** [trial]: only an excerpt, and which part of the song it is, in seconds. */
data class StreamUrl(val url: String, val quality: Quality, val trial: TrialWindow?,
    val headers: Map<String,String> = emptyMap(), val durationMs: Long? = null)
data class TrialWindow(val start: Long, val end: Long)

internal val empty = JsonObject(emptyMap())
internal fun JsonObject.str(vararg keys: String): String = keys.firstNotNullOfOrNull {
    (get(it) as? JsonPrimitive)?.contentOrNull?.takeUnless(String::isBlank)
}.orEmpty()
internal fun JsonObject.num(vararg keys: String) = str(*keys).toLongOrNull() ?: 0L
internal fun JsonObject.flag(vararg keys: String) = str(*keys) in setOf("true", "1")
internal fun JsonObject.obj(vararg keys: String) = keys.firstNotNullOfOrNull { get(it) as? JsonObject } ?: empty
internal fun JsonObject.rows(vararg keys: String): List<JsonObject> =
    keys.firstNotNullOfOrNull { get(it) as? JsonArray }?.filterIsInstance<JsonObject>().orEmpty()
internal fun String.optional() = takeIf(String::isNotBlank)
internal fun json(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject {
    for ((key, value) in pairs) when (value) {
        is JsonElement -> put(key, value)
        is Number -> put(key, value)
        is Boolean -> put(key, value)
        is List<*> -> putJsonArray(key) { value.forEach { item ->
            when (item) {
                is Number -> add(item)
                is JsonElement -> add(item)
                else -> add(item.toString())
            }
        } }
        null -> Unit
        else -> put(key, value.toString())
    }
}

/** The index stores public catalog identifiers and media metadata only. */
class CatalogIndex(context: Context? = null) {
    private val prefs = context?.getSharedPreferences("catalog_refs", Context.MODE_PRIVATE)
    private val memory = mutableMapOf<String, String>()
    @Synchronized fun get(key: String): String? = prefs?.getString(key, null) ?: memory[key]
    @Synchronized fun put(key: String, value: String) {
        if (value.isBlank() || get(key) == value) return
        if (prefs == null) memory[key] = value else prefs.edit().putString(key, value).apply()
    }
    @Synchronized fun surrogate(type: String, raw: String, base: Long): Long {
        val key = "$type:$raw"
        get(key)?.toLongOrNull()?.let { return it }
        val id = base + (get("$type:next-id")?.toLongOrNull() ?: (QQ_ID_BASE - 1))
        put("$type:next-id", (id - base - 1).toString())
        put("$type:$id:raw", raw)
        put(key, id.toString())
        return id
    }
}
