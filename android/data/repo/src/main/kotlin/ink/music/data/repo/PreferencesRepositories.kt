package ink.music.data.repo

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.SearchRepository
import ink.music.core.contract.SettingsRepository
import ink.music.core.model.*
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@Singleton
internal class LiveSearchRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cache: LocalCache, @BackendScope scope: CoroutineScope, private val session: SessionRuntime,
    private val inLyrics: SongsByLyrics? = null,
) : SearchRepository {
    private fun historyKey(owner: Long) = stringPreferencesKey(if (owner == 0L) "search_history" else "search_history:$owner")
    override val history = combine(context.localPreferences(), session.session) { prefs, current ->
        decodeStored<List<String>>(prefs[historyKey(current.ownerId)]).orEmpty()
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override suspend fun hot(source: String?): Outcome<List<HotSearch>> {
        val account = session.catalogAccount(source) ?: return unsupported
        return cache.fetch("hot-search:${account.catalogKey}", valid = account.valid, encode = { words -> words.map(::StoredHotSearch) },
            decode = { words -> words.map(StoredHotSearch::model) }) {
            account.remote(account.catalog) { hot() }
        }
    }

    override suspend fun cachedHot(source: String?): Cached<List<HotSearch>>? {
        val account = session.catalogAccount(source) ?: return null
        return cache.read<List<StoredHotSearch>>("hot-search:${account.catalogKey}", valid = account.valid)
            ?.mapValue { words -> words.map(StoredHotSearch::model) }
    }

    override suspend fun suggest(keyword: String, source: String?): Outcome<List<String>> {
        if (keyword.isBlank()) return Outcome.Success(emptyList())
        val account = session.catalogAccount(source) ?: return unsupported
        return account.remote(account.catalog) { suggest(keyword.trim()) }
    }

    override suspend fun search(keyword: String, type: SearchType, next: String?, source: String?): Outcome<Page<SearchHit>> {
        val offset = next?.toIntOrNull() ?: 0
        if (keyword.isBlank() || offset !in 0..Int.MAX_VALUE - PAGE_SIZE) return Outcome.Success(Page(emptyList(), null))
        val account = session.catalogAccount(source) ?: return unsupported
        return account.remote(account.catalog) { search(keyword.trim(), type, offset, PAGE_SIZE) }
    }

    override suspend fun lyrics(words: String, next: String?): Outcome<Page<SearchHit>> =
        inLyrics?.find(words, next) ?: Outcome.Success(Page(emptyList(), null))

    override suspend fun addHistory(keyword: String) {
        val key = historyKey(session.ready().ownerId)
        val term = keyword.trim().takeIf(String::isNotEmpty) ?: return
        updatePreferences {
            context.backendPreferences.edit {
                val existing = decodeStored<List<String>>(it[key]).orEmpty()
                it[key] = storageJson.encodeToString((listOf(term) + existing.filterNot { old ->
                    old.equals(term, ignoreCase = true)
                }).take(20))
            }
        }
    }

    override suspend fun removeHistory(keyword: String) {
        val key = historyKey(session.ready().ownerId)
        val term = keyword.trim()
        updatePreferences {
            context.backendPreferences.edit { prefs ->
                val rows = decodeStored<List<String>>(prefs[key]).orEmpty()
                prefs[key] = storageJson.encodeToString(rows.filterNot { it.equals(term,ignoreCase = true) })
            }
        }
    }

    override suspend fun clearHistory() {
        val key = historyKey(session.ready().ownerId)
        updatePreferences { context.backendPreferences.edit { it.remove(key) } }
    }

    companion object {
        private const val PAGE_SIZE = 30
    }
}

interface StreamCacheControl {
    suspend fun sizeBytes(): Long
    suspend fun clear()
}

@Singleton
class SettingsStorage @Inject internal constructor(@ApplicationContext private val context: Context) {
    private val key = stringPreferencesKey("settings")
    private val stored = context.localPreferences().map { preferences ->
        decodeStored<StoredSettings>(preferences[key]) ?: StoredSettings()
    }
    val flow = stored.map { it.model() }
    val showSleepCountdownEverywhere = stored.map { it.showSleepCountdownEverywhere }

    suspend fun toggleSleepCountdownEverywhere() {
        edit { it.copy(showSleepCountdownEverywhere = !it.showSleepCountdownEverywhere) }
    }

    suspend fun current(): AppSettings = flow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        edit { existing ->
            StoredSettings(transform(existing.model())).copy(
                showSleepCountdownEverywhere = existing.showSleepCountdownEverywhere,
            )
        }
    }

    internal suspend fun edit(transform: (StoredSettings) -> StoredSettings) {
        updatePreferences {
            context.backendPreferences.edit {
                val existing = decodeStored<StoredSettings>(it[key]) ?: StoredSettings()
                it[key] = storageJson.encodeToString(transform(existing))
            }
        }
    }
}

@Singleton
internal class LiveSettingsRepository @Inject constructor(
    private val backupProvider: javax.inject.Provider<BackupService>,
    private val versionsProvider: javax.inject.Provider<VersionResolver>,
    private val storage: SettingsStorage, private val caches: Set<@JvmSuppressWildcards StreamCacheControl>,
    override val covers: CoverFiles,
    @BackendScope scope: CoroutineScope,
) : SettingsRepository {
    override val backup get() = backupProvider.get()
    override val versions get() = versionsProvider.get()
    override val settings = storage.flow.stateIn(scope, SharingStarted.Eagerly, AppSettings())
    override suspend fun update(transform: (AppSettings) -> AppSettings) = storage.update(transform)
    override suspend fun cacheSizeBytes() = caches.sumOf { it.sizeBytes() }
    override suspend fun clearCache() { caches.forEach { it.clear() } }
}

private inline fun updatePreferences(action: () -> Unit) {
    try { action() } catch (_: IOException) { }
}
