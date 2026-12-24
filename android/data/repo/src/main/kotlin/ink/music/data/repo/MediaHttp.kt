package ink.music.data.repo

import ink.music.core.model.*
import ink.music.data.cloud.CatalogIndex
import ink.music.data.cloud.StreamUrl
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.CookieJar
import okhttp3.OkHttpClient

/** A resolution and all its quality retries read the same catalog. */
class StreamAccess internal constructor(val client: OkHttpClient, private val resolve: suspend (Quality) -> Outcome<StreamUrl>) {
    suspend fun stream(quality: Quality) = resolve(quality)
}

@Singleton
class MediaHttp @Inject internal constructor(http: OkHttpClient, private val index: CatalogIndex, private val session: SessionRuntime) {
    /** For what imported sources and plugins hand out: any address, http:// too, and nothing of this device. */
    val open = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).apply { networkInterceptors().clear() }.build()

    /** What a plugin said of its song beyond the id, for the LX scripts that take it. */
    fun sourceInfo(track: Track): Map<String, String> = buildMap {
        if (track.platform != Platform.MUSICFREE) return@buildMap
        val encoded = index.get("item:${track.id}") ?: return@buildMap
        val row = kotlinx.serialization.json.Json.parseToJsonElement(encoded) as? kotlinx.serialization.json.JsonObject
        for (key in listOf("songmid","hash","albumMid","strMediaMid")) {
            (row?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { put(key,it) }
        }
    }

    /** [track] as its own plugin plays it. */
    suspend fun access(track: Track): StreamAccess {
        val account = session.cacheAccount()
        return StreamAccess(open) { quality -> account.remote(track.platform) { stream(track, quality) } }
    }
}
