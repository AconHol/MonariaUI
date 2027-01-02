package ink.music.data.repo

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.hilt.migration.DisableInstallInCheck
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.multibindings.Multibinds
import ink.music.core.contract.*
import ink.music.data.cloud.CatalogIndex
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class BackendScope

@Module
@DisableInstallInCheck
abstract class RepositoryBindings {
    @Binds internal abstract fun local(impl: DeviceMusic): LocalLibrary
    @Binds internal abstract fun auth(impl: LiveAuthRepository): AuthRepository
    @Binds internal abstract fun user(impl: LiveUserRepository): UserRepository
    @Binds internal abstract fun listened(impl: LocalListeningRecord): ListeningRecord
    @Binds internal abstract fun discover(impl: LiveDiscoverRepository): DiscoverRepository
    @Binds internal abstract fun playlist(impl: LivePlaylistRepository): PlaylistRepository
    @Binds internal abstract fun catalog(impl: LiveCatalogRepository): CatalogRepository
    @Binds internal abstract fun search(impl: LiveSearchRepository): SearchRepository
    @Binds internal abstract fun lyricChannels(impl: LiveLyricChannels): LyricChannels
    @Binds internal abstract fun lyrics(impl: LiveLyricsRepository): LyricsRepository
    @Binds internal abstract fun comments(impl: LiveCommentRepository): CommentRepository
    @Binds internal abstract fun settings(impl: LiveSettingsRepository): SettingsRepository
    @Binds internal abstract fun updates(impl: GitHubUpdates): AppUpdates
    @Multibinds internal abstract fun cacheControls(): Set<StreamCacheControl>
}

@Module
@DisableInstallInCheck
object RepositoryModule {
    @Provides @Singleton @BackendScope
    fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Provides @Singleton fun catalogIndex(@ApplicationContext context: Context) = CatalogIndex(context)

    @Provides @Singleton fun http() = OkHttpClient.Builder().addNetworkInterceptor(HttpsOnly).build()

    @Provides @Singleton
    fun lx(@ApplicationContext context: Context, settings: SettingsRepository, @BackendScope scope: CoroutineScope) =
        ink.music.data.lx.LxSources(context, settings, scope)

    @Provides @Singleton fun database(@ApplicationContext context: Context): BackendDatabase =
        Room.databaseBuilder(context, BackendDatabase::class.java, "ink_backend.db")
            .addMigrations(cacheMigration)
            .build()

    @Provides fun dao(database: BackendDatabase): BackendDao = database.backendDao()

    @Provides @Singleton fun listened(@ApplicationContext context: Context): ListenedDatabase =
        Room.databaseBuilder(context, ListenedDatabase::class.java, "ink_listening.db").build()

    @Provides @Singleton internal fun deviceLyrics(@ApplicationContext context: Context): DeviceLyricsDao =
        Room.databaseBuilder(context, DeviceLyricsDatabase::class.java, "ink_lyrics.db").fallbackToDestructiveMigration(true).build().dao()
}
