package ink.music.data.repo

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.model.*
import ink.music.data.cloud.parseLrc
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Anonymous v1 endpoints from https://lrclib.net/docs. Serialize requests and respect server backoff. */
@Singleton
internal class LrcLib internal constructor(
    private val version: String,
    private val base: HttpUrl = "https://lrclib.net/".toHttpUrl(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        context.packageManager.getPackageInfo(context.packageName,0).versionName.orEmpty()
    )

    private val client = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).retryOnConnectionFailure(false).callTimeout(6,TimeUnit.SECONDS).build()
    private val lock = Mutex()
    private var lastRequest = 0L
    private var retryAfter = 0L
    private data class Reply(val status: Int, val retrySeconds: Long?, val text: String?)

    private suspend fun request(track: Track, exact: Boolean): Reply? = request(if (exact) "get" else "search") {
        addQueryParameter("track_name", track.name.trim())
        addQueryParameter("artist_name", track.artistText.trim())
        if (exact) {
            if (track.album.name.isNotBlank()) addQueryParameter("album_name", track.album.name.trim())
            addQueryParameter("duration", (track.durationMs / 1000.0).roundToLong().toString())
        }
    }

    private suspend fun request(method: String, parameters: HttpUrl.Builder.() -> Unit): Reply? = lock.withLock {
        if (now() < retryAfter) return null
        delay((lastRequest + 300 - now()).coerceIn(0,300))
        val url = base.newBuilder().addPathSegment("api").addPathSegment(method).apply(parameters)
        val call = client.newCall(Request.Builder().url(url.build()).header("User-Agent","Monaria/$version").build())
        val response = suspendCancellableCoroutine<Reply?> { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resume(null)
                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use {
                            val body = if (it.isSuccessful && !it.body.source().request(2_097_153L)) it.body.string() else null
                            Reply(it.code,it.header("Retry-After")?.toLongOrNull(),body)
                        }
                    } catch (_: IOException) { null }
                    continuation.resume(reply)
                }
            })
        }
        lastRequest = now()
        if (response?.status == 429 || response?.status == 503) {
            val seconds = (response.retrySeconds ?: 60L).coerceIn(1,Long.MAX_VALUE / 2000)
            retryAfter = lastRequest + seconds * 1000 + Random.nextLong(1,seconds * 300 + 1)
        }
        response
    }

    /** [rank]: 2 word by word (or no words to sing at all), 1 line by line, 0 without times. */
    private data class Match(val lyrics: Lyrics, val rank: Int, val delta: Long)
    private fun JsonObject.field(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
    private fun match(track: Track, row: JsonObject): Match? {
        fun field(key: String) = row.field(key)
        val seconds = field("duration").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
        val ms = (seconds * 1000).roundToLong()
        if (!track.matchesLyrics(field("trackName").ifBlank { field("name") },listOf(field("artistName")),ms)) return null
        val delta = abs(ms - track.durationMs)
        return read(row,track.durationMs)?.let { (lyrics, rank) -> Match(lyrics,rank,delta) }
    }

    private fun read(row: JsonObject, durationMs: Long): Pair<Lyrics,Int>? {
        if (row.field("instrumental") == "true") return Lyrics(emptyList(),null,emptyList(),true) to 2
        if (row.field("hasWordSync") == "true") parseLrc(row.field("lyricsfile")).takeIf { it.lines.any { line -> line.words != null } }
            ?.let { return it to 2 }
        val synced = parseLrc(row.field("syncedLyrics"))
        if (synced.found()) return synced to 1
        val text = row.field("plainLyrics").ifBlank { return null }
        return plainOrLrc(text,durationMs) to 0
    }

    /** Everything found for [words], with its lyrics. */
    suspend fun find(words: String): List<LyricOption> {
        val reply = request("search") { addQueryParameter("q",words) }
        if (reply?.status != 200) throw IOException()
        return Json.parseToJsonElement(reply.text ?: throw IOException()).jsonArray.filterIsInstance<JsonObject>().mapNotNull { row ->
            val id = row.field("id").toLongOrNull() ?: return@mapNotNull null
            val ms = ((row.field("duration").toDoubleOrNull()?.takeIf(Double::isFinite) ?: 0.0) * 1000).roundToLong().coerceAtLeast(0)
            val (lyrics) = read(row,ms) ?: return@mapNotNull null
            LyricOption("LRCLIB",Track(id,row.field("trackName").ifBlank { row.field("name") },listOf(ArtistRef(0,row.field("artistName"))),
                AlbumRef(0,row.field("albumName"),null),ms,Fee.FREE,Quality.STANDARD,true,null),lyrics)
        }
    }

    suspend fun lookup(track: Track): Lyrics? {
        if (!track.matchable() || track.durationMs !in 1_000L..3_600_000L) return null
        val response = request(track,true) ?: return null
        if (response.status !in setOf(200,404)) return null
        val exact = response.text?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            ?.let { match(track,it) }
        if (exact?.rank == 2) return exact.lyrics
        // Another version of the text may have the words' times, or the lines' where this one has none.
        val search = request(track,false)?.text?.let { runCatching { Json.parseToJsonElement(it).jsonArray }.getOrNull() }
        val found = listOfNotNull(exact) + search.orEmpty().filterIsInstance<JsonObject>().mapNotNull { match(track,it) }
        return found.sortedWith(compareBy({ -it.rank },{ if (it === exact) -1L else it.delta })).firstOrNull()?.lyrics
    }
}
