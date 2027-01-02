package ink.music.data.lx

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import ink.music.core.model.*
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** [reason] is one of the fixed texts below (the interface has them in both languages), [detail] the script's own words. */
internal class ScriptError(val reason: String, val detail: String? = null) : Exception(detail ?: reason)

internal const val TIMED_OUT = "脚本运行超时"
internal const val BROKEN = "脚本运行出错"
internal const val NOT_STARTED = "脚本没有完成初始化"
internal const val UNSUPPORTED = "脚本没有提供可用的平台或功能"
internal const val CRASHED = "脚本进程意外退出"
internal const val TOO_LARGE = "脚本返回的内容过大"

private const val TURN_MS = 15_000L

/**
 * One script in an engine of its own, alive between calls as it is in LX, so what it set up once stays. The event loop
 * is here, a turn of the engine for each timer, reply and call: the engine's own async functions would hold an
 * evaluation until everything it started is over (a timer set as a deadline, say), and end it on one unhandled rejection.
 */
internal class ScriptRuntime(private val raw: String, private val state: PluginState = PluginState(), to: (String) -> Unit) {
    private val log = { line: String -> to(state.mask(line)) }
    private class Turn(val code: String, val wakes: Boolean)
    private val catalog = commonJs(raw)
    // deep recursion is common in packed scripts: more stack than a pool's thread has
    private val thread = Executors.newSingleThreadExecutor { Thread(null, it, "script", 8L shl 20) }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = ScriptHttp(state.cookies.takeIf { catalog }, log)
    private val turns = Channel<Turn>(Channel.UNLIMITED)
    private val timers = ConcurrentHashMap<Int, Job>()
    private val requests = ConcurrentHashMap<Int, Job>()
    private val payloads = ConcurrentHashMap<Int, Any>()
    private val calls = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    /** Calls are numbered apart from the replies, which the engine numbers. */
    private val ids = AtomicInteger(1 shl 30)
    /** What can still wake the script: with nothing left, one that has not started never will. */
    private val awaited = AtomicInteger()
    private val ready = CompletableDeferred<String>()
    private val update = CompletableDeferred<String>()
    private val booted = CompletableDeferred<Unit>()
    private var lastError: String? = null
    @Volatile private var turnSince = 0L

    /** See [ScriptHttp.watch]. */
    fun watch() = http.watch()

    /** Stuck in a turn (a loop without an end), as opposed to waiting for a reply. */
    val stuck get() = turnSince.let { it != 0L && System.nanoTime() - it > 3_000_000_000L }

    private val loop = scope.launch(thread) {
        val engine = QuickJs.create(Dispatchers.IO)
        try {
            engine.memoryLimit = 96L * 1024 * 1024
            engine.maxStackSize = 2L * 1024 * 1024
            engine.evaluationTimeoutMillis = TURN_MS
            bind(engine)
            boot(engine)
            booted.complete(Unit)
            settle()
            for (turn in turns) {
                run(engine, turn.code)
                if (turn.wakes) awaited.decrementAndGet()
                settle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            fail(ScriptError(BROKEN, e.message ?: e.javaClass.simpleName))
        } finally {
            http.close()
            engine.close()
            state.save()
        }
    }

    init {
        loop.invokeOnCompletion {
            fail(ScriptError(CRASHED))
            scope.cancel()
            thread.close()
        }
    }

    fun close() { loop.cancel() }

    private fun fail(error: ScriptError) {
        ready.completeExceptionally(error)
        calls.values.forEach { it.completeExceptionally(error) }
    }

    private fun settle() {
        if (!ready.isCompleted && awaited.get() == 0) ready.completeExceptionally(
            lastError?.let { ScriptError(BROKEN, it) } ?: ScriptError(NOT_STARTED))
    }

    private fun bind(engine: QuickJs) {
        fun Any?.int() = (this as Number).toInt()
        engine.function("__write") { args -> log("${args[0]} ${args[1]}") }
        engine.function("__utility") { args -> utility(args) }
        engine.function("__timer") { args ->
            val id = args[0].int()
            val wait = (args[1] as Number).toLong()
            if (timers.remove(id)?.also { it.cancel() } != null) awaited.decrementAndGet()
            if (wait >= 0) {
                awaited.incrementAndGet()
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    delay(wait)
                    if (timers.remove(id) != null) turns.send(Turn("__ink('tick',$id)", true))
                }
                timers[id] = job
                job.start()
            }
        }
        engine.function("__send") { args ->
            val id = args[0].int()
            val url = args[1] as String
            val options = args[2] as String
            awaited.incrementAndGet()
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val reply = http.request(id, url, options)
                if (requests.remove(id) != null) {
                    payloads[id] = reply.head
                    payloads[-id] = reply.body
                    turns.send(Turn("__ink('reply',$id)", true))
                }
            }
            requests[id] = job
            job.start()
        }
        engine.function("__abort") { args ->
            val id = args[0].int()
            val request = requests.remove(id)
            http.cancel(id)
            request?.cancel()
            payloads.remove(id)
            payloads.remove(-id)
            if (request != null) awaited.decrementAndGet()
        }
        engine.function("__take") { args -> payloads.remove(args[0].int()) ?: "{\"error\":\"No reply\"}" }
        engine.function("__done") { args ->
            val id = args[0].int()
            val text = args[2] as? String ?: "null"
            val target = if (id == 0) ready else calls.remove(id)
            if (args[1] == true) target?.complete(text) else target?.completeExceptionally(ScriptError(BROKEN, text))
        }
        engine.function("__update") { args -> update.complete(args[0] as String) }
        if (!catalog) return
        engine.function("__library") { args -> resource(libraries.getValue(args[0] as String)) }
        engine.function("__variables") { state.variables }
        engine.function("__store") { args -> state.store(args[0] as String, args[1] as String, args[2] as String, args[3] as String) }
    }

    private suspend fun boot(engine: QuickJs) {
        engine.evaluate<Any?>("$base\nvoid 0", "host")
        if (catalog) {
            engine.evaluate<Any?>("$catalogBridge\nvoid 0", "host")
            if (run(engine, "(function(module,exports,require){$raw\n}).call(module.exports,module,exports,require)")) run(engine, "__boot()")
            return
        }
        val script = header("", raw)
        val info = buildJsonObject {
            put("name", script.name)
            put("description", script.description)
            put("version", script.version)
            put("author", script.author)
            put("homepage", script.homepage)
            put("rawScript", raw)
        }
        engine.evaluate<Any?>("globalThis.__scriptInfo = $info;\n$bridge\nvoid 0", "host")
        // as LX runs it: a script of its own, not the inside of a function, so its declarations are global
        run(engine, raw)
    }

    /** One turn and the microtasks it leaves. What goes wrong in it is the script's: noted, and the script goes on. */
    private suspend fun run(engine: QuickJs, code: String): Boolean {
        turnSince = System.nanoTime()
        try {
            engine.evaluate<Any?>("$code\n;void 0", "script")
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val text = (e.message ?: e.javaClass.simpleName).trimEnd().lines().take(4).joinToString("\n")
            lastError = text.lineSequence().first()
            log("error $text")
            return false
        } finally { turnSince = 0 }
    }

    private suspend fun ask(data: JsonObject): JsonElement {
        ready.await()
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<String>()
        calls[id] = answer
        if (loop.isCompleted) fail(ScriptError(CRASHED))
        payloads[id] = data.toString()
        turns.send(Turn("__ink('call',$id)", false))
        try { return Json.parseToJsonElement(answer.await()) } finally { calls.remove(id); payloads.remove(id) }
    }

    /** What the script offers. A script checks for its update after it has started, so that gets a moment. */
    suspend fun describe(): JsonObject {
        val metadata = Json.parseToJsonElement(ready.await()).jsonObject
        if (catalog) {
            if (metadata.text("platform").isNullOrBlank() || (metadata["methods"] as? JsonArray).isNullOrEmpty()) throw ScriptError(UNSUPPORTED)
            return metadata
        }
        val offer = Offer(metadata)
        withTimeoutOrNull(3_000) {
            booted.await()
            while (!update.isCompleted && awaited.get() > 0) delay(50)
        }
        val news = if (update.isCompleted) runCatching { Json.parseToJsonElement(update.await()).jsonObject }.getOrNull() else null
        return offer.describe(news)
    }

    suspend fun call(request: JsonObject, timeoutMs: Long): JsonObject {
        if (catalog) try {
            return ask(request).jsonObject.also { if (it.toString().length > MAX_BYTES) throw ScriptError(TOO_LARGE) }
        } finally { state.save() }
        val offer = Offer(Json.parseToJsonElement(ready.await()).jsonObject)
        return offer.answer(request, timeoutMs, log, ::ask)
    }

    private companion object {
        fun resource(path: String) = checkNotNull(LxAudio::class.java.getResourceAsStream("/$path")).bufferedReader().use { it.readText() }
        val base by lazy { resource("script-host.js") }
        val bridge by lazy { resource("lx-host.js") }
        val catalogBridge by lazy {
            val zh = Locale.getDefault().let { if (it.language != "zh") "en-US" else if (it.script == "Hant" || it.country in setOf("TW", "HK", "MO")) "zh-TW" else "zh-CN" }
            resource("plugin-web.js") + "\nglobalThis.__lang = '$zh';\n" + resource("catalog-host.js")
        }
        /** What plugins can require, read only when one does. */
        val libraries = mapOf("crypto-js" to "crypto-js/4.2.0/crypto-js.js", "dayjs" to "dayjs/1.11.21/dayjs.min.js",
            "qs" to "qs/6.15.3/dist/qs.js", "he" to "he/1.2.0/he.js", "axios" to "axios/1.21.1/dist/axios.min.js",
            "big-integer" to "big-integer/1.6.52/BigInteger.min.js").mapValues { "META-INF/resources/webjars/" + it.value } +
            listOf("cheerio", "webdav", "buffer").associateWith { "plugin-libs/$it.js" }
    }
}

/** What an LX script offers in its inited event, by the source keys this app knows. */
private class Offer(metadata: JsonObject) {
    private val sources = metadata["sources"] as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.list(key: String) = (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    private fun keys(action: String) = supportedKeys.filter { key ->
        val source = sources[key] as? JsonObject
        source != null && (source.text("type") ?: "music") == "music" && action in source.list("actions")
    }
    private val music = keys("musicUrl").associateWith { key ->
        // a local file has no qualities; a script that names none it knows of is asked for the plainest
        if (key == "local") listOf("128k") else levels.keys.filter { it in (sources[key] as JsonObject).list("qualitys") }.ifEmpty { listOf("128k") }
    }
    private val lyrics = keys("lyric")
    private val pictures = keys("pic")

    init {
        if (music.isEmpty() && lyrics.isEmpty() && pictures.isEmpty())
            throw ScriptError(UNSUPPORTED, sources.keys.take(12).joinToString(", ").takeIf(String::isNotEmpty))
    }

    fun describe(update: JsonObject?) = buildJsonObject {
        putJsonObject("sources") { music.forEach { (key, names) -> putJsonArray(key) { names.forEach { add(it) } } } }
        putJsonArray("picSources") { pictures.forEach { add(it) } }
        putJsonArray("lyricSources") { lyrics.forEach { add(it) } }
        put("log", update?.text("log")?.take(1024))
        put("updateUrl", update?.text("updateUrl")?.take(1024)?.toHttpUrlOrNull()?.toString())
    }

    private fun event(key: String, action: String, type: String?, song: JsonElement) = buildJsonObject {
        put("source", key)
        put("action", action)
        putJsonObject("info") {
            put("type", type)
            put("musicInfo", song)
        }
    }

    private fun link(value: JsonElement): String? = ((value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: (value as? JsonObject)?.text("url"))
        ?.trim()?.takeIf { it.length < 8192 }?.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()

    suspend fun answer(request: JsonObject, timeoutMs: Long, log: (String) -> Unit, ask: suspend (JsonObject) -> JsonElement): JsonObject {
        val key = request.text("source")!!
        val song = request.getValue("musicInfo")
        when (val action = request.text("action") ?: "musicUrl") {
            "pic" -> {
                if (key !in pictures) throw ScriptError(UNSUPPORTED, "$action $key")
                return buildJsonObject { put("url", link(ask(event(key, action, null, song)))) }
            }
            "lyric" -> {
                if (key !in lyrics) throw ScriptError(UNSUPPORTED, "$action $key")
                val result = ask(event(key, action, null, song))
                if (result.toString().length > 256_000) throw ScriptError(TOO_LARGE)
                return buildJsonObject {
                    if (result is JsonObject) {
                        put("lyric", result.text("lxlyric")?.takeIf { Regex("<[0-9]+,[0-9]+>").containsMatchIn(it) } ?: result.text("lyric")?.takeIf { it.isNotBlank() } ?: result.text("lxlyric"))
                        put("tlyric", result.text("tlyric"))
                    } else put("lyric", (result as? JsonPrimitive)?.contentOrNull)
                }
            }
        }
        val names = music[key] ?: throw ScriptError(UNSUPPORTED, "musicUrl $key")
        val requested = Quality.valueOf(request.text("quality")!!)
        // the best asked for first, then down (each quality has one name to try); if there is none that low, the lowest
        val choices = names.filter { levels.getValue(it) <= requested }.distinctBy { levels.getValue(it) }.ifEmpty { listOf(names.last()) }
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        var failure = ScriptError(BROKEN)
        for ((index, name) in choices.withIndex()) {
            // one that hangs leaves half of what is left of the time to the next
            val left = (deadline - System.nanoTime()) / 1_000_000
            val share = if (index == choices.lastIndex) left else left / 2
            val type = name.takeUnless { key == "local" }
            val label = listOfNotNull("musicUrl", key, type).joinToString(" ")
            try {
                val url = withTimeoutOrNull(share) { link(ask(event(key, "musicUrl", type, song))) ?: throw ScriptError(BROKEN, "No URL") }
                    ?: throw ScriptError(TIMED_OUT)
                log("$label ok")
                return buildJsonObject {
                    put("url", url)
                    put("quality", levels.getValue(name).name)
                }
            } catch (e: ScriptError) {
                log("error $label: ${e.message}")
                failure = e
            }
        }
        throw failure
    }
}

/** A script opened for one call and closed after it. */
internal suspend fun executeScript(
    raw: String, request: JsonObject? = null, timeoutMs: Long = 20_000, log: (String) -> Unit = {}, state: PluginState = PluginState(),
): JsonObject {
    val runtime = ScriptRuntime(raw, state, log)
    try {
        return withTimeout(timeoutMs) { if (request == null) runtime.describe() else runtime.call(request, timeoutMs) }
    } finally { runtime.close() }
}
