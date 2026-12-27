package ink.music.data.repo

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.AppUpdates
import ink.music.core.contract.NewVersion
import ink.music.core.contract.UpdateStatus
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.OkHttpClient
import okhttp3.Request

/** The latest release of the public repository: https://docs.github.com/en/rest/releases/releases#get-the-latest-release */
private const val LATEST = "https://api.github.com/repos/AconHol/MonariaUI/releases/latest"
private const val DAY = 24 * 3_600_000L
private const val HOUR = 3_600_000L

/** Whether version [a] is later than [b]: by its numbers ("0.28.10" after "0.28.9"), a leading v left aside. */
internal fun later(a: String, b: String): Boolean {
    fun numbers(version: String) = Regex("""^[vV]?(\d{1,9}(?:\.\d{1,9})*)(?!\d)""").find(version.trim())?.groupValues?.get(1)?.split('.')?.map(String::toInt).orEmpty()
    val x = numbers(a); val y = numbers(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

@Singleton
internal class GitHubUpdates internal constructor(
    private val prefs: SharedPreferences, private val installed: String, http: OkHttpClient, private val scope: CoroutineScope,
    private val url: String = LATEST, private val now: () -> Long = System::currentTimeMillis,
) : AppUpdates {
    @Inject constructor(@ApplicationContext context: Context, http: OkHttpClient, @BackendScope scope: CoroutineScope) : this(
        context.getSharedPreferences("updates", Context.MODE_PRIVATE),
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(), http, scope,
    )

    @Serializable private data class Release(@SerialName("tag_name") val tag: String, @SerialName("html_url") val page: String, val assets: List<Asset> = emptyList())
    @Serializable private data class Asset(val name: String, @SerialName("browser_download_url") val url: String)

    private val client = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    private val lock = Mutex()
    override val found = MutableStateFlow(stored())
    override val status = MutableStateFlow(UpdateStatus.NONE)
    override val auto = MutableStateFlow(prefs.getBoolean("auto", true))

    override fun setAuto(on: Boolean) {
        auto.value = on
        prefs.edit().putBoolean("auto", on).apply()
    }

    override fun opened(): NewVersion? {
        if (!auto.value) return null
        val new = found.value?.takeIf { it.version != prefs.getString("shown", null) }
        // (a time further off than a day was set by a clock that has since been put right)
        if (prefs.getLong("next", 0L) - now() !in 1..DAY) scope.launch { ask() }
        return new
    }

    override fun shown(new: NewVersion) = prefs.edit().putString("shown", new.version).apply()

    // (goes on when the page that asked is left)
    override suspend fun check() = scope.launch { ask() }.join()

    private suspend fun ask() {
        if (!lock.tryLock()) return lock.withLock { }
        try {
            status.value = UpdateStatus.CHECKING
            val result = try {
                client.newCall(Request.Builder().url(url).header("User-Agent", "Monaria/$installed").header("Accept", "application/vnd.github+json").build())
                    .execute().use { if (it.isSuccessful) take(storageJson.decodeFromString(it.body.string())) else UpdateStatus.FAILED }
            } catch (_: IOException) { UpdateStatus.UNREACHABLE } catch (_: SerializationException) { UpdateStatus.FAILED }
            val answered = result == UpdateStatus.NEWEST || result == UpdateStatus.NONE
            prefs.edit().putLong("next", now() + if (answered) DAY else HOUR).apply()
            status.value = result
        } finally { lock.unlock() }
    }

    private fun take(release: Release): UpdateStatus {
        if (!release.page.startsWith("https://github.com/")) return UpdateStatus.FAILED
        val new = NewVersion(release.tag.trim().removePrefix("v"), release.page,
            release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) && it.url.startsWith("https://github.com/") }?.url)
        val later = later(new.version, installed)
        prefs.edit().putString("version", if (later) new.version else null).putString("page", new.page).putString("file", new.file).apply()
        found.value = new.takeIf { later }
        return if (later) UpdateStatus.NONE else UpdateStatus.NEWEST
    }

    private fun stored(): NewVersion? {
        val version = prefs.getString("version", null)?.takeIf { later(it, installed) } ?: return null
        return NewVersion(version, prefs.getString("page", null) ?: return null, prefs.getString("file", null))
    }
}
