package ink.music.data.lx

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import ink.music.core.contract.AudioSources
import ink.music.core.contract.SettingsRepository
import ink.music.core.model.*
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

class LxSources(
    private val context: Context, private val settings: SettingsRepository, private val scope: CoroutineScope,
) : AudioSources {
    private val prefs = context.getSharedPreferences("lx_scripts", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val client = ScriptClient(context, scope)
    private val logs = ConcurrentHashMap<String, SourceLog>()
    private fun logFile(id: String) = File(context.cacheDir, "source-logs/${UUID.fromString(id)}.txt")
    /** Kept in the cache folder, so what led to a failure is still there after a restart. */
    private fun journal(id: String) = logs.computeIfAbsent(id) {
        SourceLog().also { log -> scope.launch(Dispatchers.IO) {
            val file = logFile(id)
            var written = runCatching { file.readText().split(RECORD) }.getOrDefault(emptyList())
            log.lines.update { (written + it).takeLast(SourceLog.LIMIT) }
            log.lines.takeWhile { !log.dropped }.collect { lines ->
                if (lines == written) return@collect
                written = lines
                runCatching {
                    file.parentFile?.mkdirs()
                    if (lines.isEmpty()) file.delete() else file.writeText(lines.joinToString(RECORD))
                }
                delay(1_000)
            }
            file.delete()
        } }
    }
    private fun dropLog(id: String) {
        val log = logs.remove(id) ?: return
        log.dropped = true
        log.lines.value = emptyList()
    }
    override fun logs(id: String) = journal(id).lines.asStateFlow()
    override fun clearLogs(id: String) { journal(id).lines.value = emptyList() }

    private suspend fun execute(id: String, request: JsonObject? = null, timeoutMs: Long = CALL_MS, log: SourceLog = journal(id)): JsonObject? =
        ask(id, request, timeoutMs, log).value

    private suspend fun ask(id: String, request: JsonObject?, timeoutMs: Long = CALL_MS, log: SourceLog = journal(id)): ScriptResult {
        val result = client.execute(id, request, timeoutMs, filled(id), log::add)
        if (result.value == null) log.add("error " + (result.error ?: BROKEN) + result.detail?.let { ": $it" }.orEmpty())
        return result
    }
    private fun filled(id: String) = prefs.getString("vars:$id", null) ?: "{}"
    override fun variables(id: String): Map<String, String> =
        Json.parseToJsonElement(filled(id)).jsonObject.mapValues { it.value.jsonPrimitive.content }
    override suspend fun setVariables(id: String, values: Map<String, String>) {
        startup.join()
        val keys = list.value.find { it.id == id }?.variables?.map { it.key } ?: return
        val kept = values.filterKeys { it in keys }.filterValues { it.isNotEmpty() && it.length <= 65_536 }
        prefs.edit().putString("vars:$id", JsonObject(kept.mapValues { JsonPrimitive(it.value) }).toString()).apply()
    }

    private val list = MutableStateFlow(emptyList<LxScript>())
    private val active = MutableStateFlow(prefs.getString("active", null))
    override val scripts = list.asStateFlow()
    override val activeId = active.asStateFlow()

    private val startup = scope.launch(Dispatchers.IO) {
        list.value = File(context.noBackupFilesDir, "lx").listFiles().orEmpty().filter { it.extension == "js" }
            .sortedBy { it.lastModified() }.mapNotNull { file ->
                runCatching {
                    val id = file.nameWithoutExtension
                    val meta = prefs.getString(id, null)?.let { Json.parseToJsonElement(it).jsonObject }
                    header(id, file.inputStream().use { it.readLimited().decodeToString() }).validated(meta)
                }.getOrNull()
            }
        if (list.value.none { it.id == active.value && it.available && it.type == SourceType.LX }) select(null)
        settleCatalog()
        scope.launch { renew() }
    }

    /**
     * Once after an update that gave plugins more to work with: those that failed are run again, and the others asked
     * for what they did not tell before (the values they want filled in).
     */
    private suspend fun renew() {
        startup.join()
        for (script in list.value.filter { it.type == SourceType.MUSICFREE }) {
            val previous = prefs.getString(script.id, null) ?: continue
            val meta = Json.parseToJsonElement(previous).jsonObject
            if (meta.text("host") == HOST || meta.text("missing") == "true") continue
            if (script.status is LxStatus.Failed) { reload(script.id); continue }
            val told = execute(script.id) ?: continue
            lock.withLock {
                if (prefs.getString(script.id, null) != previous) return@withLock
                val next = JsonObject(meta + told.filterKeys { it in setOf("methods", "userVariables") } + ("host" to JsonPrimitive(HOST)))
                prefs.edit().putString(script.id, next.toString()).apply()
                list.update { rows -> rows.map { if (it.id == script.id) it.validated(next) else it } }
            }
        }
    }

    private fun LxScript.validated(meta: JsonObject?): LxScript {
        val providers = ink.music.data.lx.lyricKeys + mapOf("kw" to Platform.IMPORTED,"mg" to Platform.IMPORTED)
        val music = (meta?.get("sources") as? JsonObject)?.keys.orEmpty().intersect(providers.keys)
        fun action(key: String) = (meta?.get(key) as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.intersect(providers.keys)
        val pictures = action("picSources")
        val keys = music.mapNotNull { providers[it] }.toSet()
        val lyrics = action("lyricSources").mapNotNull { providers[it] }.toSet()
        val functions = (meta?.get("methods") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()
        val plugin = !meta?.text("platform").isNullOrBlank() || meta?.text("type") == "MUSICFREE"
        val status = if (meta?.text("missing") == "true") LxStatus.Failed("请更新或重新导入脚本")
            else if (keys.isNotEmpty() || functions.isNotEmpty() || lyrics.isNotEmpty() || pictures.isNotEmpty()) LxStatus.Ready
            else LxStatus.Failed(meta?.text("error") ?: UNSUPPORTED, meta?.text("detail"))
        return copy(name = meta?.text("platform")?.take(100) ?: meta?.text("title")?.take(100) ?: if (plugin) "MusicFree" else name, author = meta?.text("author")?.take(100) ?: author,
            version = meta?.text("version")?.take(64) ?: version, platforms = keys, status = status,
            type = if (plugin) SourceType.MUSICFREE else SourceType.LX,
            lyricPlatforms = lyrics, musicKeys = music, lyricKeys = action("lyricSources"), pictureKeys = pictures,
            methods = if (plugin) functions else buildSet {
                if (keys.isNotEmpty()) add("musicUrl")
                if (lyrics.isNotEmpty()) add("lyric")
                if (pictures.isNotEmpty()) add("pic")
            }, enabled = !prefs.getBoolean("disabled:$id", false),
            variables = (meta?.get("userVariables") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().take(32).mapNotNull { row ->
                val key = row.text("key")?.takeIf { it.length in 1..200 } ?: return@mapNotNull null
                SourceVariable(key, row.text("name")?.take(100)?.ifBlank { null } ?: key, row.text("hint")?.take(300)?.ifBlank { null },
                    secret = row.text("type") == "password" || Regex("(?i)pass(word|wd)?$|密码").containsMatchIn(key + "\n" + row.text("name").orEmpty()))
            },
            updateNote = meta?.text("log"), updateUrl = listOf("origin", "srcUrl", "updateUrl")
                .firstNotNullOfOrNull { meta?.text(it)?.let(::safeLink) })
    }

    private fun safeLink(raw: String) = raw.take(8192).toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.query == null }
        ?.newBuilder()?.fragment(null)?.build()?.toString()

    override suspend fun importFile(uri: String) = importFrom(null) {
        val content = Uri.parse(uri)
        require(content.scheme == "content")
        checkNotNull(context.contentResolver.openInputStream(content)).use { it.readLimited().decodeToString() }
    }

    override suspend fun importUrl(url: String) = importFrom(url) { download(url) }

    /** A script, or the list of a MusicFree subscription: its plugins one after another, those already here brought up to date. */
    private suspend fun importFrom(origin: String?, read: suspend () -> String): Outcome<LxScript> {
        val content = scope.async(Dispatchers.IO) { runCatching { read() } }.await()
        val links = content.getOrNull()?.let(::subscription)
        if (links == null) return install(null, origin) { content.getOrThrow() }
        // (in the app's own scope, as each import is: leaving the page does not stop it)
        return scope.async {
            startup.join()
            var failed: Outcome.Failure? = null
            val done = links.mapNotNull { link ->
                val here = list.value.find { it.updateUrl != null && it.updateUrl == safeLink(link) && it.status != LxStatus.Loading }
                when (val one = if (here != null && here.status is LxStatus.Ready) update(here.id) else {
                    here?.let { remove(it.id) }
                    install(null, link) { download(link) }
                }) {
                    is Outcome.Success -> one.value
                    is Outcome.Failure -> { failed = one; null }
                }
            }
            done.firstOrNull()?.let { Outcome.Success(it) } ?: checkNotNull(failed)
        }.await()
    }

    private class NoScript(val code: Int) : java.io.IOException("HTTP $code")

    private suspend fun download(url: String): String {
        val target = url.toHttpUrl()
        require(target.username.isEmpty() && target.password.isEmpty()) { "Address with a password" }
        val (response, body) = scriptClient.newCall(Request.Builder().url(target).build()).fetch()
        if (!response.isSuccessful) throw NoScript(response.code)
        return body.decodeToString()
    }

    /** Runs a script that failed again, as it is: what stopped it may have been the network, or an older version of this app. */
    override suspend fun reload(id: String): Outcome<LxScript> {
        startup.join()
        val script = list.value.find { it.id == id }?.takeIf { it.status is LxStatus.Failed } ?: return Outcome.Failure(AppError.Unknown("Source removed"))
        client.forget(id)
        return install(id, script.updateUrl, again = true) { context.scriptFile(id).inputStream().use { it.readLimited().decodeToString() } }
    }

    override suspend fun update(id: String): Outcome<LxScript> {
        startup.join()
        val url = list.value.find { it.id == id }?.updateUrl ?: return Outcome.Failure(AppError.Unknown("No update link"))
        return install(id, url) { download(url) }
    }

    private fun write(id: String, raw: String) {
        val file = AtomicFile(context.scriptFile(id))
        val out = file.startWrite()
        try { out.write(raw.toByteArray()); file.finishWrite(out) }
        catch (e: Exception) { file.failWrite(out); throw e }
    }

    private suspend fun install(existing: String?, origin: String?, again: Boolean = false, read: suspend () -> String): Outcome<LxScript> =
        // in the app's own scope: leaving the page does not stop an import
        scope.async(Dispatchers.IO) {
            startup.join()
            val staging = UUID.randomUUID().toString()
            val id = existing ?: staging
            val log = journal(id)
            try {
                val raw = read()
                require(raw.isNotBlank()) { "Empty file" }
                require(raw.toByteArray().size <= MAX_BYTES) { "Over four MiB" }
                val script = header(id,raw).let {
                    if (commonJs(raw)) it.copy(name = "MusicFree",type = SourceType.MUSICFREE,methods = emptySet()) else it
                }
                write(staging, raw)
                if (existing == null) list.update { it + script }
                else if (again) list.update { rows -> rows.map { if (it.id == id) it.copy(status = LxStatus.Loading) else it } }
                log.add("info ${script.name} ${script.version.orEmpty()}".trimEnd() + " (${raw.length / 1024} KB)")
                val ran = client.execute(staging, null, IMPORT_MS, filled(id), log::add)
                if (staging != id) client.forget(staging)
                val result = ran.value
                val meta = buildJsonObject {
                    if (ran.error != null) { put("error", ran.error); put("detail", ran.detail?.lineSequence()?.first()?.take(300)) }
                    result?.forEach { (key,value) ->
                        when (key) {
                            "srcUrl","updateUrl" -> put(key,result.text(key)?.let(::safeLink))
                            "log" -> put(key,result.text(key)?.let(SourceLog::redact))
                            "platform","version","author","methods","userVariables","sources","lyricSources","picSources" -> put(key,value)
                        }
                    }
                    put("type", script.type.name)
                    put("host", HOST)
                    put("origin", origin?.let(::safeLink))
                }
                lock.withLock {
                    val before = list.value.find { it.id == id } ?: return@withLock Outcome.Failure(AppError.Unknown("Source removed"))
                    val after = script.validated(meta)
                    val failed = after.status as? LxStatus.Failed
                    val error = failed?.message
                    log.add(if (failed == null) "info ready" else "error " + listOfNotNull(error,failed.detail).joinToString(": "))
                    if (existing != null && !again) {
                        if (error != null || before.type != after.type || before.catalogCapable && !after.catalogCapable)
                            return@withLock Outcome.Failure(AppError.Unknown(error ?: "Incompatible source"))
                        write(id, raw)
                        client.forget(id)
                    }
                    prefs.edit().putString(id, meta.toString()).apply()
                    list.update { rows -> rows.map { if (it.id == id) after else it } }
                    if (active.value == id && after.platforms.isEmpty()) select(null)
                    if (active.value == null && after.available && after.platforms.isNotEmpty()) select(id)
                    if (error != null) Outcome.Failure(AppError.Unknown(error)) else Outcome.Success(after)
                }.also { settleCatalog() }
            } catch (e: CancellationException) {
                if (existing == null) { list.update { rows -> rows.filterNot { it.id == id } }; context.scriptFile(id).delete() }
                throw e
            } catch (e: Exception) {
                log.add("error cannot read the script: " + (e.message ?: e.javaClass.simpleName))
                if (again) list.update { rows -> rows.map { if (it.id == id) it.copy(status = LxStatus.Failed("无法读取脚本")) else it } }
                Outcome.Failure(when {
                    e is NoScript -> AppError.Server(e.code, null)
                    e is java.io.IOException && origin != null && !again -> AppError.Unknown("下载失败，请检查链接和网络")
                    else -> AppError.Unknown("无法读取脚本")
                })
            } finally {
                if (existing != null) { context.scriptFile(staging).delete(); context.storeFile(staging).delete() }
            }
        }.await()

    suspend fun invoke(id: String, method: String, args: JsonArray): JsonElement? {
        startup.join()
        val source = list.value.find { it.id == id && it.available && it.type == SourceType.MUSICFREE && method in it.methods }
            ?: return null
        val request = buildJsonObject { put("method",method); put("args",args) }
        val ran = ask(id,request)
        val value = ran.value?.get("result")?.takeIf { it != JsonNull }
        if (value == null && ran.offline) throw java.io.IOException("No reply")
        return value?.takeIf { source in list.value }
    }

    /** The plugin songs are looked for in stays the one chosen while it can be used. Otherwise it is the first that can. */
    private suspend fun settleCatalog() {
        val usable = list.value.filter { it.catalogCapable }.map { it.id }
        settings.update { if (it.localSourceId in usable) it else it.copy(localSourceId = usable.firstOrNull()) }
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        startup.join()
        lock.withLock {
            if (list.value.none { it.id == id }) return
            prefs.edit().putBoolean("disabled:$id", !enabled).apply()
            list.update { rows -> rows.map { if (it.id == id) it.copy(enabled = enabled) else it } }
            if (!enabled && active.value == id) select(null)
        }
        settleCatalog()
    }

    private fun select(id: String?) {
        prefs.edit().putString("active", id).apply()
        active.value = id
    }

    override suspend fun setActive(id: String?) {
        startup.join()
        lock.withLock { if (id == null || list.value.any { it.id == id && it.available && it.type == SourceType.LX && it.platforms.isNotEmpty() }) select(id) }
    }

    override suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        startup.join()
        lock.withLock {
            if (list.value.none { it.id == id }) return@withLock
            AtomicFile(context.scriptFile(id)).delete()
            if (active.value == id) select(null)
            prefs.edit().remove(id).remove("disabled:$id").remove("vars:$id").apply()
            client.forget(id)
            context.storeFile(id).delete()
            dropLog(id)
            list.update { rows -> rows.filterNot { it.id == id } }
        }
        settleCatalog()
    }

    /** Only descriptive data and explicitly requested source text. Never the log or runtime state. */
    suspend fun archive(includeScripts: Boolean): List<JsonObject> {
        startup.join()
        return lock.withLock {
            list.value.filter { it.status != LxStatus.Loading }.map { script ->
                val meta = prefs.getString(script.id,null)?.let { Json.parseToJsonElement(it).jsonObject }
                buildJsonObject {
                    put("id",script.id)
                    put("title",script.name)
                    put("type",script.type.name)
                    put("version",script.version)
                    put("author",script.author)
                    put("origin",script.updateUrl?.let(::safeLink))
                    put("enabled",script.enabled)
                    for (key in listOf("methods","userVariables","sources","lyricSources","picSources","platform"))
                        meta?.get(key)?.let { put(key,it) }
                    if (includeScripts && meta?.text("missing") != "true")
                        put("body",context.scriptFile(script.id).inputStream().use { it.readLimited().decodeToString() })
                }
            }
        }
    }

    /** Confirmed backups never fetch a URL. A link alone creates a disabled row until an explicit update. */
    suspend fun restoreArchive(rows: List<JsonObject>, replace: Boolean, selected: String?) {
        startup.join()
        val ids = rows.map { requireNotNull(it.text("id")).also { id -> require(UUID.fromString(id).toString() == id) } }
        require(ids.distinct().size == rows.size && rows.size <= 256)
        val prepared = rows.mapIndexed { index,row ->
            val id = ids[index]
            val raw = row.text("body")
            require(raw == null || (raw.isNotBlank() && raw.toByteArray().size <= MAX_BYTES))
            require(!row.text("title").isNullOrBlank())
            SourceType.valueOf(requireNotNull(row.text("type")))
            val meta = buildJsonObject {
                for (key in listOf("type","title","author","version","methods","userVariables","sources","lyricSources","picSources","platform"))
                    row[key]?.let { put(key,it) }
                put("origin",row.text("origin")?.let(::safeLink))
                if (raw == null) put("missing","true")
            }
            val script = header(id,raw.orEmpty()).validated(meta).copy(enabled = raw != null && row.text("enabled") == "true")
            Triple(script,raw,meta)
        }
        lock.withLock {
            val before = list.value
            val next = if (replace) mutableListOf() else before.toMutableList()
            val editor = prefs.edit()
            for ((script,raw,meta) in prepared) {
                val old = before.find { it.id == script.id }
                if (old != null && (!replace || raw == null) && (raw == null || prefs.getString(old.id,null)
                        ?.let { Json.parseToJsonElement(it).jsonObject.text("missing") } != "true")) {
                    if (replace) next.add(old)
                    continue
                }
                next.removeAll { it.id == script.id }
                write(script.id,raw.orEmpty())
                editor.putString(script.id,meta.toString()).putBoolean("disabled:" + script.id,!script.enabled)
                next.add(script)
            }
            if (replace) for (old in before.filter { it.id !in ids }) {
                AtomicFile(context.scriptFile(old.id)).delete()
                editor.remove(old.id).remove("disabled:" + old.id).remove("vars:" + old.id)
                client.forget(old.id)
                context.storeFile(old.id).delete()
                dropLog(old.id)
            }
            check(editor.commit())
            list.value = next
            val key = if (replace) selected else active.value ?: selected
            select(key?.takeIf { next.any { row -> row.id == key && row.type == SourceType.LX && row.available } })
        }
    }

    suspend fun installed(): List<LxScript> {
        startup.join()
        return list.value
    }

    /** Upgrade pre-0.27 metadata only on demand, and only for enabled LX scripts. */
    suspend fun lyricScripts(): List<LxScript> {
        for (script in installed().filter { it.available && it.type == SourceType.LX }) {
            val previous = prefs.getString(script.id,null) ?: continue
            val meta = Json.parseToJsonElement(previous).jsonObject
            if ("picSources" in meta) continue
            val capabilities = execute(script.id) ?: continue
            lock.withLock {
                if (prefs.getString(script.id,null) == previous && script in list.value) {
                    val updated = JsonObject(meta + capabilities.filterKeys { it in setOf("sources","lyricSources","picSources") })
                    prefs.edit().putString(script.id,updated.toString()).apply()
                    list.update { rows -> rows.map { if (it == script) it.validated(updated) else it } }
                }
            }
        }
        return ordered().filter { it.lyricPlatforms.isNotEmpty() }
    }

    suspend fun lyric(script: LxScript, input: Track, platform: Platform): Pair<String,String?>? {
        val track = if (platform == Platform.LOCAL) input else input.native(list.value) ?: return null
        if (script !in list.value || !script.available || platform !in script.lyricPlatforms) return null
        if (platform != Platform.LOCAL && track.platform != platform) return null
        val key = if (platform == Platform.LOCAL) "local" else track.lxKey ?: return null
        if (key !in script.lyricKeys) return null
        val result = execute(script.id,lyricRequest(track,key),LYRIC_MS) ?: return null
        val text = result.text("lyric")
        journal(script.id).add(if (text.isNullOrBlank()) "warn lyric $key empty" else "lyric $key ok")
        if (text.isNullOrBlank() || script !in list.value) return null
        return text to result.text("tlyric")
    }

    private fun ordered() = list.value.orderedLx(settings.settings.value.lxOrder,active.value)

    override suspend fun picture(track: Track): String? {
        startup.join()
        return tryScripts(ordered()) { script ->
            val key = track.lxKey?.takeIf { it in script.pictureKeys && track.platform != Platform.MUSICFREE }
                ?: "local".takeIf { it in script.pictureKeys } ?: return@tryScripts null
            val request = JsonObject(lyricRequest(track,key) + ("action" to JsonPrimitive("pic")))
            execute(script.id,request,LYRIC_MS)?.text("url")?.takeIf { script in list.value }
        }
    }

    /** @throws java.io.IOException if the script could not reach anything, which is no answer about the song. */
    suspend fun resolve(input: Track, quality: Quality, extra: Map<String, String> = emptyMap(), scriptId: String): LxAudio? {
        startup.join()
        val track = input.native(list.value,extra) ?: return null
        val key = track.lxKey ?: return null
        val choices = ordered().filter { it.id == scriptId && it.canResolve(track) }
        val request = buildJsonObject {
            put("source",key)
            put("quality",quality.name)
            put("musicInfo",if (key == "local") lyricRequest(track,key)["musicInfo"]!! else musicInfo(track,extra))
        }
        var offline = false
        val found = tryScripts(choices) { script ->
            val ran = ask(script.id,request,(SCRIPTS_MS / choices.size).coerceIn(PLAY_MIN_MS,PLAY_MS))
            val url = ran.value?.text("url")
            if (url == null) offline = ran.offline
            if (url == null || script !in list.value) null
            else LxAudio(url,Quality.valueOf(ran.value.text("quality")!!),script.name)
        }
        if (found == null && offline) throw java.io.IOException("No reply")
        return found
    }
}

/** A plugin's song under the id its platform knows it by, which is what LX scripts ask for. Null when that is not known. */
internal fun Track.native(sources: List<LxScript>, extra: Map<String, String> = emptyMap()): Track? {
    if (platform != Platform.MUSICFREE) return this
    val ref = ref?.split(':',limit = 3) ?: return null
    if (ref.size != 3 || sources.none { it.id == ref[0] && it.available }) return null
    val raw = ref[2]
    return when (lxPlatform) {
        Platform.NETEASE -> copy(id = raw.toLongOrNull()?.takeIf { it in 1 until QQ_ID_BASE } ?: return null,
            ref = null,album = album.copy(id = 0))
        Platform.QQ -> copy(id = QQ_ID_BASE, ref = extra["songmid"] ?: raw,album = album.copy(id = QQ_ID_BASE))
        Platform.KUGOU -> copy(id = KUGOU_ID_BASE,ref = extra["hash"] ?: raw,album = album.copy(id = KUGOU_ID_BASE))
        else -> null
    }
}

/** Leave time for the next script even when the first one hangs. */
internal suspend fun <T: Any> tryScripts(rows: List<LxScript>, call: suspend (LxScript) -> T?): T? =
    withTimeoutOrNull(SCRIPTS_MS) {
        for (script in rows) {
            val value = try {
                withTimeoutOrNull((SCRIPTS_MS / rows.size.coerceAtLeast(1)).coerceAtLeast(PLAY_MIN_MS)) { call(script) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (value != null) return@withTimeoutOrNull value
        }
        null
    }

// LX itself gives a script 20 s for a call. Import and playback get more: the first run of a large script on a slow
// phone, and a play link tried in several qualities.
private const val CALL_MS = 20_000L
private const val IMPORT_MS = 30_000L
private const val LYRIC_MS = 15_000L
private const val PLAY_MS = 30_000L
private const val PLAY_MIN_MS = 12_000L
private const val SCRIPTS_MS = 45_000L
private const val RECORD = "\u001e"
/** Of what the app offers plugins: higher than what is noted with one, and it is worth asking it again. */
private const val HOST = "2"

/** The plugins a MusicFree subscription lists ({"plugins":[{"name","url","version"}]}), or null if [raw] is not one. */
internal fun subscription(raw: String): List<String>? {
    if (!raw.removePrefix("\uFEFF").trimStart().startsWith("{")) return null
    val rows = runCatching { Json.parseToJsonElement(raw.removePrefix("\uFEFF")).jsonObject["plugins"] as? JsonArray }.getOrNull() ?: return null
    return rows.mapNotNull { (it as? JsonObject)?.text("url")?.trim()?.takeIf { url -> url.toHttpUrlOrNull() != null } }.distinct().take(200)
        .ifEmpty { null }
}
