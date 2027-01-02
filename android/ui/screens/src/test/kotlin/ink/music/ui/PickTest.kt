package ink.music.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import ink.music.core.contract.PlaylistRepository
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.core.testing.SampleData
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 多选: several songs of a list at once. */
@RunWith(RobolectricTestRunner::class)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w360dp-h900dp-mdpi")
class PickTest {
    private val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
    private val lists = object : PlaylistRepository by fake.playlists {
        var wrong: AppError? = null
        override suspend fun addTracks(playlistId: Long, tracks: List<Track>) = wrong?.let { Outcome.Failure(it) } ?: fake.playlists.addTracks(playlistId, tracks)
    }
    private val b = Backend(fake.auth, fake.user, fake.discover, lists, fake.catalog, fake.search, fake.lyrics, fake.playback,
        fake.downloads, fake.settings, fake.comments, fake.local, fake.sources)

    /** As it stands in its row. */
    private val Track.line get() = translation?.let { "$name  ($it)" } ?: name

    @Before fun fresh() = clearMemo()

    private fun songs(id: Long) = runBlocking { (fake.playlists.detail(id) as Outcome.Success).value.tracks }
    private fun mine() = runBlocking { (fake.user.myPlaylists() as Outcome.Success).value.filter { it.kind == PlaylistKind.NORMAL && it.isMine } }
    private fun TestScreen.boxes() = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ToggleableState) }
    private fun TestScreen.hold(song: String) = nodes().last { n -> SemanticsActions.OnLongClick in n.config && n.boundsInRoot.let { r -> nodes().any { t -> t.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == song } && r.contains(t.boundsInRoot.center) } } }
        .config[SemanticsActions.OnLongClick].action!!()

    /** [route] as the shell shows it, and the sheet for choosing a playlist. */
    private fun page(route: Route, test: TestScreen.(Nav) -> Unit) {
        val nav = Nav(listOf(Route.Home, route))
        onScreen(b, { CompositionLocalProvider(LocalNav provides nav, LocalPageRoute provides route) {
            Box { when (route) { is Route.Playlist -> PlaylistPage(nav, route); Route.Recent -> RecentPage(nav); Route.Downloads -> DownloadsPage(nav); else -> SearchPage(nav) }
                nav.pickInto?.let { into -> PickIntoSheet(into, onClose = { nav.pickInto = null }) } }
        } }) { test(nav) }
    }

    @Test fun manySongsGoIntoAPlaylistAtOnce() {
        val from = mine().first { songs(it.id).size >= 4 }; val to = runBlocking { (fake.playlists.create("夜跑", false) as Outcome.Success).value }
        val all = songs(from.id)
        page(Route.Playlist(from.id, from.name)) { nav ->
            until("songs") { all[0].line in shown() }
            assertTrue(boxes().isEmpty())
            press("多选"); until("boxes") { "已选 0 首" in shown() && boxes().size >= 4 }
            val playing = fake.playback.state.value.current?.id
            press(all[1].line); press(all[3].line); until("two") { "已选 2 首" in shown() }
            assertEquals(2, boxes().count { it == ToggleableState.On }); assertEquals("a tap ticks, it does not play", playing, fake.playback.state.value.current?.id)
            // one of them is there already
            runBlocking { fake.playlists.addTracks(to.id, listOf(all[3])) }
            press("加到歌单"); until("the playlists") { nav.pickInto != null && to.name in shown() }
            press(to.name); until("added") { "已将 1 首加到“夜跑”，其余 1 首已在其中" in shown() }
            assertEquals(listOf(all[3].id, all[1].id), songs(to.id).map { it.id }); assertNull(nav.pickInto)
            until("the boxes go by themselves") { nav.picking == null && boxes().isEmpty() && "多选" !in shown() && "取消" !in shown() }
        }
    }

    @Test fun allOfThemAndFromOneToAnother() {
        val from = mine().first { songs(it.id).size >= 5 }; val all = songs(from.id)
        page(Route.Playlist(from.id, from.name)) { nav ->
            until("songs") { all[0].line in shown() }
            press("多选"); until("boxes") { "已选 0 首" in shown() }
            press("全选"); until("all") { "已选 ${all.size} 首" in shown() && "全不选" in shown() }
            press("全不选"); until("none") { "已选 0 首" in shown() }
            press(all[1].line); until("one") { "已选 1 首" in shown() }
            hold(all[4].line); until("from the last one to this") { "已选 4 首" in shown() }
            // the same page, looked through: what is ticked stays
            press("下一首播放"); until("queued") { "已将 4 首加入播放队列" in shown() }
            val st = fake.playback.state.value
            assertEquals(all.subList(1, 5).map { it.id }, st.queue.drop(st.index + 1).take(4).map { it.id })
        }
    }

    @Test fun whatFailsKeepsTheTicks() {
        val from = mine().first { songs(it.id).size >= 4 }; val all = songs(from.id); lists.wrong = AppError.Offline
        page(Route.Playlist(from.id, from.name)) { nav ->
            until("songs") { all[0].line in shown() }
            press("多选"); until("boxes") { "已选 0 首" in shown() }
            press("加到歌单"); pass(200); assertNull("nothing is ticked", nav.pickInto)
            press(all[0].line); press("加到歌单"); until("the playlists") { nav.pickInto != null && mine().last().name in shown() }
            press(mine().last().name); until("said") { errorText(AppError.Offline) in shown() }
            pass(2_400); assertNotNull(nav.picking); assertEquals(1, boxes().count { it == ToggleableState.On })
            lists.wrong = null; nav.picking!!.stop(); until("closed") { boxes().isEmpty() }
        }
    }

    @Test fun takenOutOfThePlaylistAfterASecondTap() {
        val from = mine().first { songs(it.id).size >= 4 }; val all = songs(from.id)
        page(Route.Playlist(from.id, from.name)) {
            until("songs") { all[0].line in shown() }
            press("多选"); until("boxes") { "已选 0 首" in shown() }
            press(all[0].line); press(all[2].line); press("移除"); until("asks") { "确认移除" in shown() }
            assertEquals(all.size, songs(from.id).size)
            press("确认移除"); until("gone") { "已从歌单移除 2 首" in shown() && all[0].line !in shown() }
            assertEquals(all.map { it.id } - listOf(all[0].id, all[2].id), songs(from.id).map { it.id })
        }
    }

    @Test fun aPlaylistOfOthersHasNothingToRemove() {
        val other = SampleData.allPlaylists.first { !it.summary.isMine && it.tracks.isNotEmpty() }.summary
        page(Route.Playlist(other.id, other.name)) {
            until("songs") { songs(other.id)[0].line in shown() }
            press("多选"); until("boxes") { "已选 0 首" in shown() && "加到歌单" in shown() }
            assertFalse("移除" in shown())
        }
    }

    @Test fun takenOutOfTheRecentSongsTogether() {
        val all = runBlocking { fake.user.recentTracks().first { it.size > 3 } }
        page(Route.Recent) {
            until("songs") { all[0].line in shown() }
            press("多选"); until("boxes") { "已选 0 首" in shown() }
            press("全选"); press("移除"); until("asks") { "确认移除" in shown() }; press("确认移除")
            until("empty") { "还没有播放记录" in shown() }
            assertTrue(runBlocking { fake.user.recentTracks().first() }.isEmpty())
        }
    }

    @Test fun aWayOfSayingWhatCameOfIt() {
        assertEquals("已加到“夜跑”", addedText("夜跑", 1, 1)); assertEquals("“夜跑”中已有这首歌曲", addedText("夜跑", 1, 0))
        assertEquals("已将 12 首加到“夜跑”", addedText("夜跑", 12, 12)); assertEquals("“夜跑”中已有这些歌曲", addedText("夜跑", 12, 0))
    }
}
