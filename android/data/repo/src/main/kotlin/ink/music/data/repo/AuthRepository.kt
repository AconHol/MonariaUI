package ink.music.data.repo

import ink.music.core.contract.AuthRepository
import ink.music.core.model.*
import ink.music.data.cloud.*
import ink.music.data.lx.LxSources
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** The one account there is: this device's own. Nothing is signed in to; only the catalog it reads can change. */
internal val localUser = UserProfile(LOCAL_ACCOUNT_ID, "本地账号", null, null, null, null, 0, 0, 0)

@Singleton
internal class SessionRuntime @Inject constructor(
    @BackendScope scope: CoroutineScope, val index: CatalogIndex, private val setting: CatalogSetting? = null,
    private val sources: javax.inject.Provider<LxSources>? = null,
) {
    val platform = MutableStateFlow(Platform.LOCAL).asStateFlow()
    val session = MutableStateFlow<Session>(Session.LoggedIn(localUser)).asStateFlow()
    val features = MutableStateFlow(setOf(Feature.EDIT_PLAYLISTS))

    /** The id of the plugin songs are looked for in, null without one. */
    @Volatile private var catalog: String? = null
    init {
        if (setting != null) scope.launch {
            combine(setting.choice, sources?.get()?.scripts ?: flowOf(emptyList())) { choice, scripts ->
                choice to scripts.find { it.id == choice }?.catalogFeatures.orEmpty() + Feature.EDIT_PLAYLISTS
            }.collect { (selected, offered) ->
                catalog = selected
                features.value = offered
            }
        }
    }

    fun ready(): Session = session.value

    /** [source]: a plugin's id, null for the catalog in use. */
    suspend fun catalogAccount(source: String?): CacheAccount? {
        val owner = cacheAccount()
        return if (source == null) owner else anonymous(owner, source)
    }

    /** The catalog [source] for as long as [owner] is the one in use. */
    suspend fun anonymous(owner: CacheAccount, source: String): CacheAccount? {
        val scripts = sources?.get() ?: return null
        if (!owner.valid() || scripts.installed().none { it.catalogCapable && it.id == source }) return null
        return CacheAccount(source, plugin(source)) {
            owner.valid() && scripts.scripts.value.any { it.id == source && it.catalogCapable }
        }
    }

    private fun plugin(id: String?) = sources?.get()?.let { scripts ->
        PluginCatalog(index, id, { key -> scripts.scripts.value.find { it.id == key } }, scripts::invoke)
    }

    suspend fun cacheAccount(): CacheAccount {
        val selected = if (setting == null) catalog else setting.choice.first()
        val previous = catalog
        return CacheAccount(selected, plugin(selected)) { catalog == selected || catalog == previous }
    }
}

internal val Session.ownerId: Long get() = (this as Session.LoggedIn).profile.id

internal val unsupported = Outcome.Failure(AppError.NotAvailable(Unavailable.REMOVED))

/** What one request reads: a catalog, and whether that is still the one in use ([valid]) when the answer comes. */
internal class CacheAccount(sourceId: String?, val plugin: PluginCatalog? = null, val valid: () -> Boolean) {
    suspend fun <T> remote(target: Platform = catalog, block: suspend CloudApi.() -> T): Outcome<T> {
        val adapter = plugin?.takeIf { target == Platform.MUSICFREE } ?: return unsupported
        return checked { cloudCall { adapter.block() } }
    }

    val key = LOCAL_ACCOUNT_ID
    val catalog = Platform.MUSICFREE
    val catalogKey = "$key:$catalog" + sourceId?.let { ":$it" }.orEmpty()
    suspend fun <T> checked(request: suspend () -> Outcome<T>): Outcome<T> {
        if (!valid()) return Outcome.Failure(AppError.SessionExpired)
        val result = request()
        return if (valid()) result else Outcome.Failure(AppError.SessionExpired)
    }
}

@Singleton
internal class LiveAuthRepository @Inject constructor(runtime: SessionRuntime) : AuthRepository {
    override val session = runtime.session
    override val platform = runtime.platform
    override val features = runtime.features.asStateFlow()
}
