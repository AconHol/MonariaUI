package ink.music.data.lx

import java.io.File
import kotlinx.serialization.json.*
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * What a MusicFree plugin has that outlives a run of it: what the user filled in for it, its cookies, and what it
 * stores (musicfree/storage, in [file]; its "session" part and the cookies only as long as the process is there).
 */
internal class PluginState(private val file: File? = null) {
    /** The user's values, a JSON object of strings. */
    @Volatile var variables = "{}"
    private val session = LinkedHashMap<String, String>()

    /** [line] without the values the user filled in: plugins like to log those. */
    fun mask(line: String): String {
        if (variables.length <= 2) return line
        return runCatching { Json.parseToJsonElement(variables).jsonObject.values.map { it.jsonPrimitive.content }.filter { it.length >= 4 } }
            .getOrDefault(emptyList()).sortedByDescending { it.length }.fold(line) { text, value -> text.replace(value, "…") }
    }

    private val local by lazy {
        LinkedHashMap<String, String>().apply {
            runCatching { Json.parseToJsonElement(file!!.readText()).jsonObject.forEach { (k, v) -> put(k, v.jsonPrimitive.content) } }
        }
    }
    private var changed = false

    /** The value asked for; whether there was room for a new one. */
    @Synchronized fun store(action: String, kind: String, key: String, value: String): Any? {
        val rows = if (kind == "session") session else local
        return when (action) {
            "get" -> rows[key]
            "set" -> {
                val room = if (kind == "session") 1L shl 20 else 10L shl 20
                val size = rows.entries.sumOf { if (it.key == key) 0L else 2L * (it.key.length + it.value.length) }
                (size + 2L * (key.length + value.length) <= room).also { fits ->
                    if (fits && rows.put(key, value) != value && rows === local) changed = true
                }
            }
            else -> { if (rows.remove(key) != null && rows === local) changed = true; null }
        }
    }

    @Synchronized fun save() {
        val file = file ?: return
        if (!changed) return
        changed = false
        runCatching {
            val next = File(file.path + ".new")
            next.writeText(JsonObject(local.mapValues { JsonPrimitive(it.value) }).toString())
            check(next.renameTo(file))
        }
    }

    val cookies = object : CookieJar {
        private val rows = LinkedHashMap<String, Cookie>()
        @Synchronized override fun loadForRequest(url: HttpUrl) = rows.values.filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            for (cookie in cookies) {
                val key = listOf(cookie.name, cookie.domain, cookie.path).joinToString("\n")
                if (cookie.expiresAt <= System.currentTimeMillis()) rows.remove(key) else if (rows.size < 500 || key in rows) rows[key] = cookie
            }
        }
    }
}
