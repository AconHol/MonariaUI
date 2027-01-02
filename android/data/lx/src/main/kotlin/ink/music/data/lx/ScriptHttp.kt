package ink.music.data.lx

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody

internal const val MAX_BYTES = 4 * 1024 * 1024

internal fun InputStream.readLimited(): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count == -1) return output.toByteArray()
        if (output.size() + count > MAX_BYTES) throw IOException("Response exceeds four MiB")
        output.write(buffer, 0, count)
    }
}

internal fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

/** Scripts have their own client: nothing of the accounts (cookies, sign-in, interceptors) is on it. */
internal val scriptClient = OkHttpClient.Builder()
    .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE)
    .callTimeout(15, TimeUnit.SECONDS).build()

internal suspend fun Call.fetch(): Pair<Response, ByteArray> = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            try {
                response.use { continuation.resume(it to it.body.byteStream().readLimited()) }
            } catch (error: IOException) { continuation.resumeWithException(error) }
        }
    })
}

/** One answer for a script: [head] is its status and headers, or the error, as JSON; [body] text, or bytes if asked. */
internal class ScriptReply(val head: String, val body: Any = "")

/** [jar]: for a plugin, which has cookies of its own; LX scripts see to theirs themselves. */
internal class ScriptHttp(private val jar: CookieJar? = null, private val log: (String) -> Unit = {}) {
    private val calls = ConcurrentHashMap<Int, Call>()
    private val answers = AtomicInteger()
    private val losses = AtomicInteger()
    /** To be asked later: whether nothing at all came back since now, though something was sent for (or, with the time up, still is). */
    fun watch(): (late: Boolean) -> Boolean {
        val answered = answers.get()
        val lost = losses.get()
        return { late -> answers.get() == answered && (losses.get() > lost || late && calls.isNotEmpty()) }
    }
    fun cancel(id: Int) { calls.remove(id)?.cancel() }
    fun close() = calls.values.forEach(Call::cancel)

    private fun JsonElement.plain() = (this as? JsonPrimitive)?.content ?: toString()

    private fun body(options: JsonObject, type: String?): RequestBody {
        val form = options["form"]
        val multipart = options["formData"]
        val content = options["body"]
        fun encoded(fields: JsonObject) = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v.plain()) } }.build()
        return when {
            options.text("bytes") != null -> Base64.getDecoder().decode(options.text("bytes")).toRequestBody(type?.toMediaTypeOrNull())
            content != null && content != JsonNull -> if (content is JsonObject && type?.contains("x-www-form-urlencoded") == true)
                encoded(content) else content.plain().toByteArray().toRequestBody((type ?: "application/json").toMediaTypeOrNull())
            form is JsonObject -> encoded(form)
            form is JsonPrimitive && form.isString -> form.content.toByteArray()
                .toRequestBody((type ?: "application/x-www-form-urlencoded").toMediaTypeOrNull())
            multipart is JsonObject && multipart.isNotEmpty() -> MultipartBody.Builder().setType(MultipartBody.FORM)
                .apply { multipart.forEach { (k, v) -> addFormDataPart(k, v.plain()) } }.build()
            else -> ByteArray(0).toRequestBody(type?.toMediaTypeOrNull())
        }
    }

    /** Redirects and cookies as the request wants them. A Cookie header by hand goes alone, unless it asks for "both", and not to another site. */
    private fun client(options: JsonObject, request: Request.Builder, target: HttpUrl): OkHttpClient {
        val follow = options.text("redirects") != "false"
        if (jar == null) return if (follow) scriptClient else scriptClient.newBuilder().followRedirects(false).build()
        val hand = request.build().header("Cookie")
        val mode = options.text("cookies") ?: "auto"
        if (hand != null && mode == "both") {
            val named = hand.split(';').map { it.substringBefore('=').trim() }.toSet()
            val kept = jar.loadForRequest(target).filter { it.name !in named }.map { it.name + "=" + it.value }
            request.header("Cookie", (listOf(hand) + kept).joinToString("; "))
        }
        return scriptClient.newBuilder().followRedirects(follow).cookieJar(when {
            mode == "none" || hand != null && mode != "both" -> CookieJar.NO_COOKIES
            hand == null -> jar
            else -> object : CookieJar by jar { override fun loadForRequest(url: HttpUrl) = emptyList<Cookie>() }
        }).apply {
            fun HttpUrl.site() = runCatching { topPrivateDomain() }.getOrNull() ?: host
            if (hand != null) addNetworkInterceptor { chain ->
                val next = chain.request()
                chain.proceed(if (next.url.site() == target.site()) next else next.newBuilder().removeHeader("Cookie").build())
            }
        }.build()
    }

    private fun charset(response: Response, bytes: ByteArray): java.nio.charset.Charset {
        fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it].toInt() and 255 == mark[it] }
        return when {
            starts(0xFF, 0xFE) -> Charsets.UTF_16LE
            starts(0xFE, 0xFF) -> Charsets.UTF_16BE
            else -> runCatching { response.body.contentType()?.charset() }.getOrNull() ?: Charsets.UTF_8
        }
    }

    suspend fun request(id: Int, url: String, raw: String): ScriptReply {
        var label = url.substringBefore('?').take(300)
        val start = System.nanoTime()
        fun report(result: String) = log("http $label $result ${(System.nanoTime() - start) / 1_000_000}ms")
        return try {
            require(calls.size < 64) { "Too many requests at once" }
            require(raw.length <= MAX_BYTES && url.length <= 32_768) { "Request too large" }
            val options = Json.parseToJsonElement(raw).jsonObject
            val method = options.text("method")?.uppercase() ?: "GET"
            label = "$method $label"
            val target = url.trim().toHttpUrl()
            val request = Request.Builder().url(target).header("Accept", "application/json, */*").header("User-Agent", AGENT)
            var type: String? = null
            (options["headers"] as? JsonObject)?.forEach { (name, value) ->
                if (value == JsonNull) return@forEach
                when (name.trim().lowercase()) {
                    // these follow from the body and the connection (a gzip asked for here would come back packed)
                    "content-length", "transfer-encoding", "accept-encoding", "connection" -> Unit
                    "content-type" -> type = value.plain()
                    else -> request.header(name.trim(), value.plain().trim())
                }
            }
            request.method(method, if (method == "GET" || method == "HEAD") null else body(options, type))
            val call = client(options, request, target).newCall(request.build())
            options.text("timeout")?.toDoubleOrNull()?.toLong()?.takeIf { it > 0 }?.let {
                call.timeout().timeout(it.coerceAtMost(60_000), TimeUnit.MILLISECONDS)
            }
            calls[id] = call
            val (response, bytes) = try { call.fetch() } catch (e: IOException) { losses.incrementAndGet(); throw e }
            answers.incrementAndGet()
            report("${response.code} ${bytes.size}B")
            val head = buildJsonObject {
                put("statusCode", response.code)
                put("statusMessage", response.message)
                put("url", response.request.url.toString())
                put("bytes", bytes.size)
                if (jar != null) putJsonArray("cookies") { response.headers("Set-Cookie").forEach { add(it) } }
                putJsonObject("headers") {
                    response.headers.names().forEach { put(it.lowercase(), response.headers(it).joinToString(", ")) }
                }
            }
            ScriptReply(head.toString(), if (options.text("binary") == "true") bytes
                else if (options.text("charset") == "true") bytes.toString(charset(response, bytes)) else bytes.decodeToString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message?.takeIf(String::isNotBlank) ?: e.javaClass.simpleName
            report("failed ($reason)")
            ScriptReply(buildJsonObject { put("error", reason) }.toString())
        } finally {
            calls.remove(id)
        }
    }

    private companion object {
        /** What LX sends unless the script says otherwise. */
        const val AGENT = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/69.0.3497.100 Safari/537.36"
    }
}
