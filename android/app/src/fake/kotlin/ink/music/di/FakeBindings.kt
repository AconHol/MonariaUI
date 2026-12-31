package ink.music.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.*
import ink.music.core.testing.FakeBackend
import ink.music.ui.SleepCountdownPreference
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow

/** fake flavor: every contract interface is served by the sample-data backend. */
@Module
@InstallIn(SingletonComponent::class)
object FakeBindings {
    @Provides fun local(b: FakeBackend): LocalLibrary = b.local
    @Provides fun sources(b: FakeBackend): AudioSources = b.sources
    @Provides @Singleton fun backend(): FakeBackend = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() })
    @Provides fun auth(b: FakeBackend): AuthRepository = b.auth
    @Provides fun user(b: FakeBackend): UserRepository = b.user
    @Provides fun discover(b: FakeBackend): DiscoverRepository = b.discover
    @Provides fun playlists(b: FakeBackend): PlaylistRepository = b.playlists
    @Provides fun catalog(b: FakeBackend): CatalogRepository = b.catalog
    @Provides fun search(b: FakeBackend): SearchRepository = b.search
    @Provides fun lyrics(b: FakeBackend): LyricsRepository = b.lyrics
    @Provides fun playback(b: FakeBackend): PlaybackController = b.playback
    @Provides fun downloads(b: FakeBackend): DownloadRepository = b.downloads
    @Provides fun settings(b: FakeBackend): SettingsRepository = b.settings
    @Provides @Singleton fun sleepCountdownPreference(@ApplicationContext context: Context): SleepCountdownPreference {
        val preferences = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
        val key = "showSleepCountdownEverywhere"
        val show = MutableStateFlow(preferences.getBoolean(key, false))
        return SleepCountdownPreference(show) {
            show.value = !show.value
            preferences.edit().putBoolean(key, show.value).apply()
        }
    }
    @Provides fun comments(b: FakeBackend): CommentRepository = b.comments
    @Provides @Singleton fun updates(): AppUpdates = ink.music.core.testing.FakeUpdates()
    @Provides fun record(b: FakeBackend): ListeningRecord = b.record
    @Provides fun usb(b: FakeBackend): UsbExclusiveOutput = b.usb
}
