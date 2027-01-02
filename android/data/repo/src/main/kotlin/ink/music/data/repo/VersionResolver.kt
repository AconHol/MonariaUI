package ink.music.data.repo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.LocalVersions
import ink.music.core.model.*
import ink.music.data.lx.LxSources
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
internal data class StoredVersion(val source: String, val song: StoredTrack) {
    constructor(value: SongVersion) : this(value.source, StoredTrack(value.song))
    fun model() = SongVersion(source, song.model())
}

private val variants = Regex("""(?i)\b(live|dj|remix|cover|instrumental|karaoke|acoustic)\b|现场|伴奏|翻唱|纯音乐|混音""")
internal fun Track.sameRecording(other: Track): Boolean {
    fun Track.tags() = variants.findAll("$name ${translation.orEmpty()} ${album.name}").map { it.value.lowercase() }.toSet()
    return matchesLyrics(other.name, other.artists.map { it.name }, other.durationMs) && tags() == other.tags()
}

/** A chosen or previously working recording is tried once, then the native source and the rest in order. */
internal suspend fun <T : Any> resolveRecording(
    input: Track, order: List<String>, saved: SongVersion?, blocked: Set<Pair<String,Long>>,
    candidates: suspend (String) -> List<Track>, play: suspend (SongVersion) -> T?,
): Pair<SongVersion,T>? {
    val seen = blocked.toMutableSet()
    suspend fun test(version: SongVersion): Pair<SongVersion,T>? {
        if (version.source !in order || !seen.add(version.source to version.song.id)) return null
        return play(version)?.let { version to it }
    }
    if (saved != null && (saved.song.id == input.id || input.sameRecording(saved.song))) test(saved)?.let { return it }
    for (source in order.sortedBy { it != input.sourceKey }) {
        if (source == input.sourceKey) test(SongVersion(source,input))?.let { return it }
        for (song in candidates(source)) {
            if (song.id != input.id && !input.sameRecording(song)) continue
            test(SongVersion(source,song))?.let { return it }
        }
    }
    return null
}

/** Nothing could be asked: no answer, which is not the same as no. */
class Unreached : IOException()

/** What came of asking the sources for a song whose remembered version is [saved]; [rejected] as in [VersionResolver.reject]. */
internal class Asked(private val saved: SongVersion?, rejected: Map<Pair<String,Long>,Boolean>) {
    /** Something did not answer. */
    var lost = rejected.containsValue(true)
    private var answered = false
    /** [saved] is as good as before: only the network kept it from playing. */
    var keep = saved != null && rejected[saved.source to saved.song.id] == true
        private set
    /** No source said no, they were all out of reach. */
    val offline get() = lost && !answered

    /** What [play] gives for [version]; it throws [Unreached] if it could not ask. */
    suspend fun <T: Any> ask(version: SongVersion, play: suspend (SongVersion) -> T?): T? = try {
        play(version).also { if (it == null) answered = true }
    } catch (_: Unreached) {
        lost = true
        if (version.source == saved?.source && version.song.id == saved.song.id) keep = true
        null
    }
}

@Singleton
class VersionResolver @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val session: SessionRuntime, private val settings: SettingsStorage, private val scripts: LxSources,
    private val device: DeviceMusic, @BackendScope scope: CoroutineScope,
) : LocalVersions {
    private val failed = MutableStateFlow(emptySet<Long>())
    override val unavailable = failed.asStateFlow()
    // (true: only the network failed)
    private val rejected = ConcurrentHashMap<Long,Map<Pair<String,Long>,Boolean>>()
    private val preferred = stringPreferencesKey("local_versions")
    internal suspend fun snapshot() = versions.first()
    internal suspend fun restore(data: Map<Long,StoredVersion>, replace: Boolean) {
        context.backendPreferences.edit {
            val current = if (replace) emptyMap() else decodeStored<Map<Long,StoredVersion>>(it[preferred]).orEmpty()
            it[preferred] = storageJson.encodeToString(data + current)
        }
        rejected.clear()
        failed.value = emptySet()
    }
    private val versions = context.localPreferences().map {
        decodeStored<Map<Long,StoredVersion>>(it[preferred]).orEmpty()
    }
    init {
        scope.launch {
            combine(settings.flow, scripts.scripts) { s, list -> listOf(s.localPlaybackOrder,list) }
                .distinctUntilChanged().collect { failed.value = emptySet(); rejected.clear() }
        }
    }

    override suspend fun remembered(track: Track) = versions.first()[track.id]?.model()
    override suspend fun select(track: Track, version: SongVersion?) {
        rejected.remove(track.id)
        failed.update { it - track.id }
        save(track,version)
    }
    private suspend fun save(track: Track, version: SongVersion?) {
        try {
            context.backendPreferences.edit { data ->
                val old = decodeStored<Map<Long,StoredVersion>>(data[preferred]).orEmpty()
                val next = if (version == null) old - track.id else old + (track.id to StoredVersion(version))
                if (next != old) data[preferred] = storageJson.encodeToString(next)
            }
        } catch (_: IOException) { /* Playback can continue without persistent memory. */ }
    }

    private inner class Lookup(val input: Track, val owner: CacheAccount, val list: List<LxScript>, val onLost: () -> Unit = {}) {
        private val cached = ConcurrentHashMap<String,List<Track>>()
        suspend fun search(key: String): List<Track> {
            cached[key]?.let { return it }
            if (!owner.valid() || !input.matchable()) return emptyList()
            val rows = if (key == Platform.LOCAL.name) device.tracks() else {
                val account = session.anonymous(owner,key) ?: return emptyList()
                val query = "${input.name} ${input.artistText}"
                val result = account.remote(account.catalog) { search(query,SearchType.TRACK,0,30) }
                if (result == Outcome.Failure(AppError.Offline)) onLost()
                (result as? Outcome.Success)?.value?.items.orEmpty().filterIsInstance<SearchHit.T>().map { it.track }
            }
            val matches = rows.asSequence().filter { abs(it.durationMs - input.durationMs) <= 3000 && input.sameRecording(it) }
                .sortedBy { abs(it.durationMs - input.durationMs) }.distinctBy { it.id }.take(8).toList()
            cached[key] = matches
            return matches
        }

        suspend fun find(key: String, all: Boolean): List<Track> {
            if (!owner.valid()) return emptyList()
            val source = list.find { it.id == key }
            val native = key == input.sourceKey
            if (native && !all) return emptyList()
            val direct = if (native) listOf(input) else emptyList()
            val matches = when {
                source?.type == SourceType.LX && source.canResolve(input) -> listOf(input)
                // it only knows ids: a plugin that has the same recording under one it can use lends it
                source?.type == SourceType.LX -> list.filter { it.available && it.type == SourceType.MUSICFREE && "search" in it.methods }
                    .flatMap { search(it.id) }.filter(source::canResolve).take(2)
                source != null && "search" !in source.methods -> emptyList()
                else -> search(key)
            }
            return (direct + matches).distinctBy { it.id }
        }
    }

    private suspend fun <T> attempt(ms: Long = 15_000, block: suspend () -> T): T? = try { reach(ms, block) } catch (_: Unreached) { null }

    /** What [block] gives, null if it fails. */
    private suspend fun <T> reach(ms: Long, block: suspend () -> T): T? {
        var done = false
        val found = try { withTimeoutOrNull(ms) { block().also { done = true } } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: IOException) { null }
            catch (_: Exception) { return null }
        return if (done) found else throw Unreached()
    }

    private fun online() = context.getSystemService(ConnectivityManager::class.java)
        ?.let { it.getNetworkCapabilities(it.activeNetwork) }?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    override suspend fun candidates(track: Track): List<SongVersion> = withContext(Dispatchers.IO) {
        val owner = session.cacheAccount()
        val list = scripts.installed()
        val lookup = Lookup(track,owner,list)
        val config = settings.current()
        val order = config.playbackSources(list,scripts.activeId.value)
        val rows = order.map { key -> async {
            attempt { lookup.find(key,true) }.orEmpty().map { SongVersion(key,it) }
        } }.awaitAll().flatten()
        if (owner.valid()) rows else emptyList()
    }

    /** A resolved URL can still fail in Media3. Exclude that version for this attempt. [passing]: only the network failed, so it stays the remembered one. */
    fun reject(trackId: Long, source: String, versionId: Long, passing: Boolean): Boolean {
        val prior = rejected[trackId].orEmpty()
        val key = source to versionId
        if (key in prior || prior.size >= 24) return false
        rejected[trackId] = prior + (key to passing)
        return true
    }

    fun playing(trackId: Long) { rejected.remove(trackId) }

    /**
     * [track] from whichever source has it, null if none does.
     * @throws Unreached without a network: then nothing is known, and nothing is forgotten.
     */
    suspend fun <T: Any> resolve(track: Track, config: AppSettings, play: suspend (SongVersion) -> T?): T? {
        val owner = session.cacheAccount()
        val list = scripts.installed()
        val order = config.playbackSources(list,scripts.activeId.value)
        val saved = remembered(track)
        val gone = rejected[track.id].orEmpty()
        val asked = Asked(saved,gone)
        val lookup = Lookup(track,owner,list) { asked.lost = true }
        val resolved = resolveRecording(track, order, saved, gone.keys,
            { key -> try { reach(15_000) { lookup.find(key,false) }.orEmpty() } catch (_: Unreached) { asked.lost = true; emptyList() } },
            { if (owner.valid()) asked.ask(it) { version -> reach(if (list.any { row -> row.id == version.source }) 35_000 else 15_000) { play(version) } } else null })
        if (!owner.valid()) return null
        if (resolved == null) {
            rejected.remove(track.id)
            if (asked.offline || !online()) throw Unreached()
            // (what is remembered stays: it is tried first the next time, and costs nothing)
            if (!asked.lost) failed.update { it + track.id }
            return null
        }
        failed.update { it - track.id }
        if (!asked.keep) save(track,resolved.first)
        return resolved.second
    }
}
