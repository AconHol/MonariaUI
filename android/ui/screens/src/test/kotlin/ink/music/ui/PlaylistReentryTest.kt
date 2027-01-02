package ink.music.ui

import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import ink.music.core.contract.PlaylistRepository
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.ui.theme.DataRefresh
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.LocalPageLoads
import ink.music.ui.theme.PageLoads
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w450dp-h900dp-xhdpi")
@OptIn(InternalComposeUiApi::class)
class PlaylistReentryTest {
    private fun root(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) root(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun SemanticsNode.labels(): List<String> =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + children.flatMap { it.labels() }

    private fun SemanticsNode.has(text: String): Boolean =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(text) } == true || children.any { it.has(text) }

    private class Fixture {
        val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
        val route = Route.Playlist(90124, "Cached playlist")
        val playlist = PlaylistDetail(PlaylistSummary(route.id, route.title, null, "Test", null,
            1, 0, null, PlaylistKind.NORMAL, false, false), fake.playback.state.value.queue.take(1))
        val disk = Channel<Cached<PlaylistDetail>?>(Channel.UNLIMITED)
        val network = Channel<Outcome<PlaylistDetail>>(Channel.UNLIMITED)
        val requested = AtomicInteger()
        val completed = AtomicInteger()
        val diskRead = AtomicInteger()
        val cachedResults = AtomicInteger()
        val backend = Backend(fake.auth, fake.user, fake.discover, object : PlaylistRepository by fake.playlists {
            override suspend fun cachedDetail(id: Long): Cached<PlaylistDetail>? {
                diskRead.incrementAndGet()
                return disk.receive().also { cachedResults.incrementAndGet() }
            }
            override suspend fun detail(id: Long): Outcome<PlaylistDetail> {
                requested.incrementAndGet()
                return network.receive().also { completed.incrementAndGet() }
            }
        }, fake.catalog, fake.search, fake.lyrics, fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources)
    }

    private data class Visit(val generation: Int, val loads: PageLoads)

    private fun checkPage(test: (Fixture, (Visit) -> Unit, (String) -> Boolean, (() -> Boolean) -> Unit) -> Unit) {
        clearMemo()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val f = Fixture()
        val current = mutableStateOf<Visit?>(null)
        val nav = Nav(listOf(Route.Home, f.route))
        val settings = AppSettings(theme = ThemeId.A, eink = EinkMode.ON, einkFlash = false, imageReveal = false)
        runBlocking { f.fake.settings.update { settings } }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setContent {
                val visit = current.value ?: return@setContent
                key(visit.generation) {
                    CompositionLocalProvider(LocalBackend provides f.backend, LocalPageLoads provides visit.loads, LocalNav provides nav) {
                        InkTheme(settings) { PlaylistPage(nav, f.route) }
                    }
                }
            }
            fun has(s: String): Boolean {
                val view = root(activity.window.decorView) ?: return false
                // A disk hit adds lazy slots after first composition. Robolectric's paused
                // Choreographer may not run AndroidComposeView's pending measure on its own.
                view.measureAndLayoutForTest()
                return view.semanticsOwner.unmergedRootSemanticsNode.has(s)
            }
            fun settle(condition: () -> Boolean) {
                repeat(150) {
                    shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
                    if (condition()) return
                    Thread.sleep(8)
                }
                val labels = root(activity.window.decorView)?.semanticsOwner?.unmergedRootSemanticsNode?.labels()
                assertTrue("Playlist state missing (disk checks: ${f.diskRead.get()}, requests: ${f.requested.get()}, " +
                    "resolved: ${f.completed.get()}, rendered: $labels)", condition())
            }
            shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS)
            try { test(f, { current.value = it }, ::has, ::settle) } finally { clearMemo() }
        }
    }

    @Test fun coldWarmAndOfflineEntriesKeepTheirOwnLoadingAndEntranceStates() = checkPage { f, show, has, settle ->
        val cold = PageLoads().apply { entered = false }
        val error = AppError.Unknown("network failed")
        show(Visit(0, cold))
        settle { f.diskRead.get() == 1 && has(tx("歌单")) }
        assertEquals("Only the unresolved cache probe can delay entrance", 1, cold.pending)
        assertFalse("The disk probe must not flash loading", has(tx("正在加载")))
        f.disk.trySend(null)
        settle { f.requested.get() == 1 && has(tx("正在加载")) }
        assertEquals("A cache miss should enter with its real loading UI", 0, cold.pending)
        f.network.trySend(Outcome.Failure(error))
        settle { f.completed.get() == 1 }
        assertTrue("The loading mark enters in place on a real miss", has(tx("正在加载")))
        cold.entered = true
        settle { has(errorText(error)) && !has(tx("正在加载")) }

        show(Visit(1, PageLoads()))
        settle { f.diskRead.get() == 2 && !has(errorText(error)) }
        f.disk.trySend(null)
        settle { f.requested.get() == 2 && has(tx("正在加载")) }
        f.network.trySend(Outcome.Success(f.playlist))
        settle { has(f.route.title) }

        val warm = PageLoads().apply { entered = false }
        show(Visit(2, warm))
        val trackTitle = f.playlist.tracks.single().name
        settle { has(f.route.title) && has(trackTitle) }
        assertFalse("The page is still entering with its cached header and songs", warm.entered)
        assertEquals("A memory hit does not delay entrance", 0, warm.pending)
        assertEquals(2, f.diskRead.get())
        assertEquals(2, f.requested.get())
        assertFalse("A cache hit never mounts the loading mark", has(tx("正在加载")))
        warm.entered = true
        settle { f.requested.get() == 3 }
        val fresh = f.playlist.copy(summary = f.playlist.summary.copy(name = "Fresh playlist"))
        f.network.trySend(Outcome.Success(fresh))
        settle { has("Fresh playlist") }
        assertTrue("The changed network copy is marked for the in-place animation", DataRefresh.recent(warm))
        assertFalse(has(tx("正在加载")))

        clearMemo()
        val offline = PageLoads().apply { entered = false }
        show(Visit(3, offline))
        settle { f.diskRead.get() == 3 && has(tx("歌单")) }
        assertFalse(has(tx("正在加载")))
        assertEquals(1, offline.pending)
        f.disk.trySend(Cached(f.playlist, 0L))
        settle { f.cachedResults.get() == 3 && has(f.route.title) && has(trackTitle) }
        assertFalse("A disk hit animates the cached songs, not an empty page", offline.entered)
        assertFalse(has(tx("正在加载")))
        assertEquals(0, offline.pending)
        assertEquals(3, f.requested.get())
        offline.entered = true
        settle { f.requested.get() == 4 }
        f.network.trySend(Outcome.Failure(error))
        settle { f.completed.get() == 4 }
        shadowOf(Looper.getMainLooper()).idleFor(120, TimeUnit.MILLISECONDS)
        assertTrue(has(f.route.title))
        assertFalse(has(errorText(error)))
        assertFalse(has(tx("正在加载")))

    }
}
