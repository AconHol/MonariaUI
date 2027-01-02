package ink.music.data.repo

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import ink.music.core.model.*
import ink.music.data.cloud.CatalogIndex
import ink.music.data.lx.LxSources
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** What is remembered of a song's versions when the network goes, and when a source really has nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OfflineVersionsTest {
    private val context = RuntimeEnvironment.getApplication()
    // two scripts that play the song, in the order they were added
    private val first = "00000000-0000-0000-0000-00000000000a"
    private val second = "00000000-0000-0000-0000-00000000000b"
    init {
        val folder = File(context.noBackupFilesDir, "lx").apply { mkdirs() }
        for ((i, id) in listOf(first, second).withIndex()) {
            File(folder, "$id.js").apply { writeText("// fixture") }.setLastModified(1_000_000L * (i + 1))
            context.getSharedPreferences("lx_scripts", 0).edit().putString(id, """{"sources":{"wy":["128k"]}}""").commit()
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runtime = SessionRuntime(scope, CatalogIndex())
    private val settings = SettingsStorage(context)
    private val versions = VersionResolver(context, runtime, settings, LxSources(context, LiveSettingsRepository({ error("") }, { error("") }, settings, emptySet(), CoverFiles(context), scope), scope),
        DeviceMusic(context, settings, scope), scope)
    private val song = fixtureSong
    private val chosen = SongVersion(second, song)
    private val own = SongVersion(first, song)
    private val tried = ArrayList<String>()

    private fun network(on: Boolean) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).setDefaultNetworkActive(true)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance().also {
            shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        })
        shadowOf(manager).setDefaultNetworkActive(on)
    }

    @Before fun open() = runBlocking {
        delay(200)   // (the settings and the scripts, which clear what was tried)
        network(true)
        versions.select(song, chosen)
    }
    @After fun close() {
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    private suspend fun resolve(play: (SongVersion) -> String?): String? {
        tried.clear()
        return versions.resolve(song, settings.current()) { tried += it.source; play(it) }
    }
    private suspend fun kept() = versions.remembered(song)?.let { it.source to it.song.id }

    @Test fun nothingIsForgottenOrGreyedWithoutANetwork() = runBlocking {
        assertTrue(runCatching { resolve { throw IOException() } }.exceptionOrNull() is Unreached)
        assertEquals(listOf(second, first), tried)
        assertEquals(second to chosen.song.id, kept())
        assertFalse(song.id in versions.unavailable.value)
        // a source that says no because it has no network itself
        network(false)
        assertTrue(runCatching { resolve { null } }.exceptionOrNull() is Unreached)
        assertEquals(second to chosen.song.id, kept())
        assertFalse(song.id in versions.unavailable.value)
        network(true)
        assertEquals(second, resolve { it.source })
    }

    @Test fun aVersionOutOfReachForAMomentIsStillTheOneRemembered() = runBlocking {
        assertEquals(first, resolve { if (it.source == second) throw IOException() else it.source })
        assertEquals(second to chosen.song.id, kept())
        // the connection broke while it played
        assertTrue(versions.reject(song.id, second, chosen.song.id, passing = true))
        assertEquals(first, resolve { it.source })
        assertEquals(listOf(first), tried)
        assertEquals(second to chosen.song.id, kept())
        // and nothing else is there: no reason to go on to the next song
        assertTrue(runCatching { resolve { throw IOException() } }.exceptionOrNull() is Unreached)
        assertEquals("the next try begins with it", second, resolve { it.source })
    }

    @Test fun aVersionThatDoesNotPlayGivesWayAndASongNobodyHasIsGreyed() = runBlocking {
        assertNull(resolve { null })
        assertTrue(song.id in versions.unavailable.value)
        assertEquals("tried first again the next time", second to chosen.song.id, kept())
        versions.reject(song.id, second, chosen.song.id, passing = false)
        assertEquals(first, resolve { it.source })
        assertEquals(first to own.song.id, kept())
        assertFalse(song.id in versions.unavailable.value)
        // one says no, another does not answer: the queue goes on, the song is not greyed
        assertNull(resolve { if (it.source == first) null else throw IOException() }.also { versions.select(song, chosen) })
        assertNull(resolve { if (it.source == second) throw IOException() else null })
        assertFalse(song.id in versions.unavailable.value)
        assertEquals(second to chosen.song.id, kept())
    }
}
