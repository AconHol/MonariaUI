package ink.music.di

import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import ink.music.core.contract.*
import ink.music.data.download.DownloadBindings
import ink.music.data.repo.RepositoryBindings
import ink.music.data.repo.RepositoryModule
import ink.music.playback.PlaybackBindings

@Module(includes = [RepositoryModule::class, RepositoryBindings::class, PlaybackBindings::class, DownloadBindings::class])
@InstallIn(SingletonComponent::class)
object LiveBackendModule {
    @Provides fun sources(impl: ink.music.data.lx.LxSources): AudioSources = impl
    @Provides fun sleepCountdownPreference(storage: ink.music.data.repo.SettingsStorage) =
        ink.music.ui.SleepCountdownPreference(storage.showSleepCountdownEverywhere, storage::toggleSleepCountdownEverywhere)
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface LiveBackend {
    fun auth(): AuthRepository
    fun user(): UserRepository
    fun discover(): DiscoverRepository
    fun playlists(): PlaylistRepository
    fun catalog(): CatalogRepository
    fun search(): SearchRepository
    fun lyrics(): LyricsRepository
    fun comments(): CommentRepository
    fun settings(): SettingsRepository
    fun playback(): PlaybackController
    fun downloads(): DownloadRepository
}
