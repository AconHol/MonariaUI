package ink.music.data.repo

import android.content.Context
import androidx.room.Room
import ink.music.core.contract.SettingsRepository
import ink.music.core.model.*
import ink.music.data.cloud.CatalogIndex
import ink.music.data.cloud.parseLrc
import ink.music.data.lx.LxSources
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The one account there is, with its lists, history, settings and cache on this device, and the plugins it reads songs from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalBackendTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val database = Room.inMemoryDatabaseBuilder(context, BackendDatabase::class.java).build()
    private val dao = database.backendDao()
    private val cache = LocalCache(dao)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storage = SettingsStorage(context)

    @After fun close() {
        runBlocking {
            storage.update { AppSettings() }
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        File(context.noBackupFilesDir, "lx").deleteRecursively()
        database.close()
    }

    /** Plugins already installed, as an earlier start of the app left them. */
    private fun install(count: Int): List<String> {
        val prefs = context.getSharedPreferences("lx_scripts", Context.MODE_PRIVATE).edit()
        return (1..count).map { n ->
            val id = UUID(0, n.toLong()).toString()
            File(context.noBackupFilesDir, "lx").apply { mkdirs() }.resolve("$id.js").apply { writeText("module.exports = {}") }.setLastModified(n * 100_000L)
            prefs.putString(id, """{"platform":"Plugin $n","type":"MUSICFREE","methods":["search","getTopLists","getTopListDetail"]}""")
            id
        }.also { prefs.commit() }
    }

    private fun sources(): LxSources {
        val settings = object : SettingsRepository {
            override val settings = kotlinx.coroutines.flow.MutableStateFlow(AppSettings())
            override suspend fun update(transform: (AppSettings) -> AppSettings) = storage.update(transform)
            override val backup get() = error("not used")
            override val versions get() = error("not used")
            override val covers get() = error("not used")
            override suspend fun cacheSizeBytes() = 0L
            override suspend fun clearCache() = Unit
        }
        return LxSources(context, settings, scope)
    }

    private suspend fun <T> until(read: suspend () -> T, wanted: (T) -> Boolean): T = withTimeout(5_000) {
        var value = read()
        while (!wanted(value)) { delay(20); value = read() }
        value
    }

    @Test fun thereIsOneAccountAndItIsThisDevices() = runBlocking {
        val auth = LiveAuthRepository(SessionRuntime(scope, CatalogIndex()))
        assertEquals(LOCAL_ACCOUNT_ID, (auth.session.value as Session.LoggedIn).profile.id)
        assertEquals(Platform.LOCAL, auth.platform.value)
        assertEquals(setOf(Feature.EDIT_PLAYLISTS), auth.features.value)
    }

    @Test fun theFirstPluginIsTheCatalogUntilAnotherIsChosenAndTheNextWhenItGoes() = runBlocking {
        val (one, two) = install(2)
        val sources = sources()
        val runtime = SessionRuntime(scope, CatalogIndex(), CatalogSetting(context)) { sources }
        suspend fun chosen() = storage.current().localSourceId
        until(::chosen) { it == one }
        until({ runtime.features.value }) { it == setOf(Feature.EDIT_PLAYLISTS, Feature.TOPLISTS) }
        val first = runtime.cacheAccount()
        assertTrue(first.valid())

        storage.update { it.copy(localSourceId = two) }
        val second = runtime.cacheAccount()
        assertNotEquals("nothing of one catalog is shown for the other", first.catalogKey, second.catalogKey)
        until({ first.valid() }) { !it }
        assertEquals(Outcome.Failure(AppError.SessionExpired), first.checked { Outcome.Success(1) })
        assertTrue(second.valid())
        sources.setEnabled(one, false)
        assertEquals("the one chosen stays", two, chosen())
        assertNull("one that is off is not asked", runtime.catalogAccount(one))

        sources.setEnabled(two, false)
        assertNull(chosen())
        until({ runtime.features.value }) { it == setOf(Feature.EDIT_PLAYLISTS) }
        val none = LiveDiscoverRepository(runtime, cache)
        assertEquals(unsupported, none.toplists(one))
        assertTrue(none.recommendedPlaylists() is Outcome.Failure)
        sources.setEnabled(two, true)
        assertEquals(two, chosen())
    }

    @Test fun songsOfPlatformsThatAreNotHereAreNotAskedFor() = runBlocking {
        val runtime = SessionRuntime(scope, CatalogIndex())
        val catalog = LiveCatalogRepository(cache, runtime)
        for (id in listOf(42L, QQ_ID_BASE + 2, KUGOU_ID_BASE + 2)) assertEquals(unsupported, catalog.album(id))
        val track = fixtureSong.copy(id = QQ_ID_BASE + 2, ref = "fixture")
        assertEquals("but what a backup says of them is kept", track, StoredTrack(track).model())
    }

    @Test fun cachedArtistFromBeforeV6GetsDefaultsForNewFields() = runBlocking {
        val catalog = LiveCatalogRepository(cache, SessionRuntime(scope, CatalogIndex()))
        dao.put(CacheEntry("artist:$LOCAL_ACCOUNT_ID:9", """{"artist":{"id":9,"name":"Artist"},"avatar":null,"description":null,"tracks":[],"albums":4}""", 1))
        assertEquals(Cached(ArtistDetail(ArtistRef(9, "Artist"), null, null, emptyList(), 4), 1), catalog.cachedArtist(9))
    }

    private fun lyrics(channels: LyricChannels) = LiveLyricsRepository(cache, SessionRuntime(scope, CatalogIndex()), channels = channels)
    private val file = fixtureSong.copy(id = -7, ref = "content://media/example")

    @Test fun lyricSelectionChangesPriorityAndIsolatesCacheWhenDisabled() = runBlocking {
        val channels = object : FixtureChannels() {
            var selection = listOf(LyricSource.LRCLIB, LyricSource.PLATFORM)
            override suspend fun order() = selection
        }
        val repo = lyrics(channels)
        assertEquals((repo.lyrics(file) as Outcome.Success).value, repo.cachedLyrics(file.id)?.value)
        assertEquals("LRCLIB", repo.lyricChannel.first())
        assertEquals(listOf("lrclib"), channels.calls)
        channels.selection = emptyList()
        assertNull(repo.cachedLyrics(file.id))
        assertFalse((repo.lyrics(file) as Outcome.Success).value.found())
        channels.selection = listOf(LyricSource.LX)
        repo.lyrics(file)
        assertEquals(listOf("lrclib", "lx"), channels.calls)
        assertNull(repo.lyricChannel.first())
    }

    @Test fun playbackSurfacesShareOneLyricLookup() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val channels = object : FixtureChannels() {
            override suspend fun catalog(song: Track): Lyrics {
                super.catalog(song)
                entered.complete(Unit)
                finish.await()
                return parseLrc("[00:01]Fixture")
            }
        }
        val repo = lyrics(channels)
        val first = async { repo.lyrics(file) }
        withTimeout(5000) { entered.await() }
        val second = async { repo.lyrics(file) }
        delay(100)
        finish.complete(Unit)
        assertEquals(first.await(), second.await())
        assertEquals(listOf("custom"), channels.calls)
        assertEquals("MusicFree", repo.lyricChannel.first())
    }

    @Test fun lyricsChosenByHandComeBeforeEverythingElse() = runBlocking {
        val own = Lyrics(listOf(LyricLine(1_000, 1_000, "Chosen", null), LyricLine(2_000, 1_000, "More", null)), null, emptyList(), false)
        fun at(id: Long, source: String = "LRCLIB", lyrics: Lyrics? = own) = LyricOption(source, fixtureSong.copy(id = id), lyrics)
        val channels = FoundChannels(listOf(600L to listOf(at(1), at(3)), 0L to listOf(at(2, "plugin", null), at(1)), 50L to null))
        val folder = java.nio.file.Files.createTempDirectory("lyrics").toFile()
        fun repo(channels: LyricChannels) = LiveLyricsRepository(cache, SessionRuntime(scope, CatalogIndex()), channels = channels, files = LyricFiles(folder))
        val repo = repo(channels)
        val seen = repo.options(file, " lake ").toList()
        assertEquals("what comes later goes below, and nothing is shown twice", listOf(listOf(2L, 1L), listOf(2L, 1L, 3L), listOf(2L, 1L, 3L)), seen.map { s -> s.options.map { it.song.id } })
        assertEquals(listOf(false, false, true), seen.map { it.done }); assertNull(seen.last().error)
        repo.options(file, "  ").collect { }
        assertEquals(listOf("lake" to channels.order(), null to channels.order()), channels.asked)
        assertEquals(LyricSearch(emptyList(), true, AppError.Offline), lyrics(FoundChannels(listOf(0L to null, 0L to null))).options(file).toList().single())
        assertEquals(LyricSearch(emptyList(), true), lyrics(FoundChannels(emptyList())).options(file).toList().single())

        // none there, or none to be had: what is in use stays
        assertEquals(AppError.Unknown("这一条没有歌词"), (repo.choose(file, at(2, lyrics = null)) as Outcome.Failure).error)
        assertEquals(AppError.Offline, (repo.choose(file, at(404, lyrics = null)) as Outcome.Failure).error)
        assertEquals(emptyMap<Long, LyricTuning>(), repo.tunings.value)
        assertEquals(emptyList<String>(), channels.calls)

        repo.choose(file, at(3))
        assertEquals(LyricChoice("LRCLIB/3", "LRCLIB", "Lake · Two"), repo.tunings.value.getValue(file.id).choice)
        repo.setOffset(file.id, 500)
        // (also in a new process, and with the cache cleared)
        withContext(Dispatchers.IO) { database.clearAllTables() }
        val later = repo(channels)
        assertEquals(Outcome.Success(own), later.lyrics(file)); assertEquals(Outcome.Success(own), later.lyrics(file.id))
        assertEquals(own, later.cachedLyrics(file.id)?.value); assertEquals("LRCLIB", later.lyricChannel.first())
        assertEquals(500L, later.tunings.value.getValue(file.id).offsetMs)
        assertEquals("nothing was asked for", emptyList<String>(), channels.calls)

        later.choose(file, null)
        later.lyrics(file)
        assertTrue("automatic again", channels.calls.isNotEmpty())
        folder.deleteRecursively(); Unit
    }

    @Test fun removesOnlyOneSearchTerm() = runBlocking {
        val search = LiveSearchRepository(context, cache, scope, SessionRuntime(scope, CatalogIndex()))
        search.clearHistory()
        search.addHistory("River")
        search.addHistory("Lake")
        search.removeHistory(" river ")
        withTimeout(3000) { search.history.first { it == listOf("Lake") } }
        search.removeHistory("absent")
        assertEquals(listOf("Lake"), search.history.value)
    }

    @Test fun playlistEditsProtectFavoritesAndPersistUntilDeletion() = runBlocking {
        val runtime = SessionRuntime(scope, CatalogIndex())
        val catalog = LiveCatalogRepository(cache, runtime)
        fun lists() = LocalPlaylists(context, catalog)
        val library = LivePlaylistRepository(cache, runtime, lists())
        val created = (library.create("Test", false) as Outcome.Success).value
        assertTrue(library.rename(FAVORITES, "Not allowed") is Outcome.Failure)
        assertTrue(library.delete(FAVORITES) is Outcome.Failure)
        assertTrue(library.rename(created.id, "  ") is Outcome.Failure)
        assertTrue(library.rename(created.id, " New name ") is Outcome.Success)
        assertEquals("New name", (LivePlaylistRepository(cache, runtime, lists()).detail(created.id) as Outcome.Success).value.summary.name)

        // a song of any list here can be liked without asking anyone for it, whichever app it came from
        val songs = listOf(fixtureSong, fixtureSong.copy(id = KUGOU_ID_BASE + 3))
        val copy = (lists().create(runtime.cacheAccount(), "Copy", songs) as Outcome.Success).value
        val user = LiveUserRepository(runtime, LocalListeningHistory(database, dao), scope, lists())
        assertTrue(user.setLiked(songs[1].id, true) is Outcome.Success)
        assertEquals(setOf(songs[1].id), withTimeout(3000) { user.likedIds.first { it.isNotEmpty() } })
        assertEquals(listOf(songs[1]), (library.detail(FAVORITES) as Outcome.Success).value.tracks)
        assertTrue(user.setLiked(999, true) is Outcome.Failure)
        assertEquals("a like that failed is taken back", setOf(songs[1].id), user.likedIds.value)
        assertTrue(user.setLiked(songs[1].id, false) is Outcome.Success)

        for (id in listOf(created.id, copy.id)) assertTrue(library.delete(id) is Outcome.Success)
        assertTrue(library.detail(created.id) is Outcome.Failure)
        assertTrue(library.detail(FAVORITES) is Outcome.Success)
        assertTrue("no plugin to read the link", library.importPlaylist("https://example.invalid/1") is Outcome.Failure)
    }

    @Test fun recentsCanBeTakenOutOneOrAll() = runBlocking {
        val history = LocalListeningHistory(database, dao)
        fun song(id: Long) = Track(id, "Song $id", listOf(ArtistRef(1, "A")), AlbumRef(1, "B", null), 1_000, Fee.FREE, Quality.HIGHER, true, null)
        suspend fun ids() = history.observe(LOCAL_ACCOUNT_ID).first().map { it.id }
        for (i in 1L..4L) history.record(LOCAL_ACCOUNT_ID, song(i), i * 10)
        history.remove(LOCAL_ACCOUNT_ID, listOf(3L)); assertEquals(listOf(4L, 2L, 1L), ids())
        history.record(LOCAL_ACCOUNT_ID, song(3)); assertEquals(listOf(3L, 4L, 2L, 1L), ids())
        history.remove(LOCAL_ACCOUNT_ID, null); assertTrue(ids().isEmpty())
        history.record(LOCAL_ACCOUNT_ID, song(1)); assertEquals(listOf(1L), ids())
    }

    @Test fun boundedEntriesEvictLeastRecentlyUsedWithoutChangingSaveTime() = runBlocking {
        for ((prefix, limit) in listOf("playlist:0" to 60, "lyrics" to 300, "album:0" to 30, "artist:0" to 30)) {
            for (id in 1..limit) cache.put("$prefix:$id", "value $id")
            val savedAt = dao.get("$prefix:1")?.savedAt
            assertEquals(savedAt, cache.read<String>("$prefix:1")?.savedAtMs)
            assertEquals(savedAt, dao.get("$prefix:1")?.savedAt)
            cache.put("$prefix:${limit + 1}", "next")
            val evicted = if (limit > 1) 2 else 1
            assertNull(cache.read<String>("$prefix:$evicted"))
            assertEquals("next", cache.read<String>("$prefix:${limit + 1}")?.value)
            if (limit > 1) assertEquals("value 1", cache.read<String>("$prefix:1")?.value)
        }
        dao.put(CacheEntry("lyrics:corrupt", "{broken", 1))
        assertNull(cache.read<StoredLyrics>("lyrics:corrupt"))
        assertNull(dao.get("lyrics:corrupt"))
    }

    @Test fun versionOneDatabaseUpgradesAndRetainsCompatibleRows() = runBlocking<Unit> {
        val name = "cache-migration.db"
        context.deleteDatabase(name)
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE cached_data (`key` TEXT NOT NULL PRIMARY KEY, body TEXT NOT NULL, savedAt INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE recent_tracks (accountId INTEGER NOT NULL, trackId INTEGER NOT NULL, playedAt INTEGER NOT NULL, track TEXT NOT NULL, PRIMARY KEY(accountId, trackId))")
            db.execSQL("INSERT INTO cached_data VALUES ('album:0:1', '{}', 1), ('album:0:2', '{}', 2), ('hot-search', '[]', 3)")
            db.version = 1
        }
        val upgraded = Room.databaseBuilder(context, BackendDatabase::class.java, name).addMigrations(cacheMigration).build()
        try {
            assertEquals(1L, upgraded.backendDao().get("album:0:1")?.savedAt) // both fit under the 30-album limit
            assertEquals(2L, upgraded.backendDao().get("album:0:2")?.savedAt)
            assertEquals(Cached(emptyList<StoredHotSearch>(), 3), LocalCache(upgraded.backendDao()).read<List<StoredHotSearch>>("hot-search"))
        } finally {
            upgraded.close()
        }
    }
}
