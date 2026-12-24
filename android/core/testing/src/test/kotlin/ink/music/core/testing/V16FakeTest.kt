package ink.music.core.testing

import ink.music.core.model.*
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class V16FakeTest {
    @Test fun thePluginIsTheCatalog() = runTest {
        val b = FakeBackend(latencyMs = 0, scope = backgroundScope)
        assertEquals(Platform.LOCAL, b.auth.platform.value)
        val page = (b.search.search("",SearchType.TRACK) as Outcome.Success).value
        assertTrue(page.items.isNotEmpty())
        assertTrue(page.items.all { (it as SearchHit.T).track.platform == Platform.MUSICFREE })
        val next = (b.search.search("",SearchType.TRACK,checkNotNull(page.next),"catalog") as Outcome.Success).value
        assertTrue(next.items.none { it in page.items })
        assertTrue("an LX source is no catalog", b.search.search("",SearchType.TRACK,source = "sample") is Outcome.Failure)
        val chart = (b.discover.toplists("catalog") as Outcome.Success).value.first()
        assertTrue(b.playlists.detail(chart.id) is Outcome.Success)
    }

    @Test fun aDisabledCatalogIsNoLongerInUseAndTheNextOneIs() = runTest {
        val b = FakeBackend(latencyMs=0,scope=backgroundScope)
        val active = b.sources.activeId.value
        assertEquals("catalog",b.settings.settings.value.localSourceId)
        assertEquals(setOf(Feature.EDIT_PLAYLISTS,Feature.TOPLISTS,Feature.RECOMMENDED_PLAYLISTS),b.auth.features.value)
        b.sources.setEnabled("catalog",false)
        assertNull(b.settings.settings.value.localSourceId)
        assertEquals(setOf(Feature.EDIT_PLAYLISTS),b.auth.features.value)
        assertEquals(emptyList<PlaylistSummary>(),(b.discover.toplists() as Outcome.Success).value)
        assertTrue(b.playlists.importPlaylist("https://example.invalid/1") is Outcome.Failure)
        assertEquals("LX is not touched",active,b.sources.activeId.value)
        b.sources.setEnabled("catalog",true)
        assertEquals("catalog",b.settings.settings.value.localSourceId)
    }

    @Test fun historyAndHomeVisibility() = runTest {
        val b = FakeBackend(latencyMs=0,scope=backgroundScope)
        b.search.clearHistory()
        b.search.addHistory("Lake")
        b.search.addHistory("Cloud")
        b.search.removeHistory("lake")
        assertEquals(listOf("Cloud"),b.search.history.value)
        val settings = AppSettings(localSourceId="catalog")
        assertFalse("playlists" in settings.homeOrder())
        val chosen = settings.copy(localHomeSections=mapOf("catalog" to listOf("playlists","recent")))
        assertEquals("playlists",chosen.homeOrder().first())
        assertFalse("playlists" in chosen.copy(localSourceId=null).homeOrder())
    }

    @Test fun listMenuActionsApplyToOwnedListsOnly() = runTest {
        val b = FakeBackend(latencyMs=0,scope=backgroundScope)
        val before = (b.user.myPlaylists() as Outcome.Success).value
        val liked = before.first()
        assertTrue(b.playlists.delete(liked.id) is Outcome.Failure)
        assertTrue(b.playlists.rename(liked.id,"New") is Outcome.Failure)
        val item = (b.playlists.create("Morning",false) as Outcome.Success).value
        assertTrue(b.playlists.rename(item.id,"Evening") is Outcome.Success)
        assertEquals("Evening",(b.user.myPlaylists() as Outcome.Success).value.last().name)
        assertTrue(b.playlists.delete(item.id) is Outcome.Success)
        assertEquals(before,(b.user.myPlaylists() as Outcome.Success).value)
    }

    @Test fun importMakesACopyKeptHere() = runTest {
        val fake = FakeBackend(latencyMs = 0, scope = backgroundScope)
        val copy = (fake.playlists.importPlaylist("https://example.invalid/1") as Outcome.Success).value
        assertTrue(copy.id < 0)
        val track = (fake.playlists.detail(copy.id) as Outcome.Success).value.tracks.last()
        fake.user.setLiked(track.id,true)
        assertTrue(track.id in fake.user.likedIds.value)
        assertTrue(fake.playlists.removeTracks(copy.id,listOf(track.id)) is Outcome.Success)
        assertEquals(copy.trackCount - 1,(fake.playlists.detail(copy.id) as Outcome.Success).value.tracks.size)
    }

    @Test fun localScanFiltersFoldersAndSuppliesPng() = runTest {
        val fake = FakeBackend(latencyMs = 1, scope = backgroundScope)
        assertEquals(LocalState.NeedsPermission, fake.local.state.value)
        val scan = launch(start = CoroutineStart.UNDISPATCHED) { fake.local.rescan() }
        assertTrue(fake.local.state.value is LocalState.Scanning)
        scan.join()
        val tracks = (fake.local.state.value as LocalState.Ready).tracks
        assertEquals(12, tracks.size)
        assertEquals(3, tracks.distinctBy { it.album.id }.size)
        assertTrue(tracks.all { it.id < 0 && it.album.coverUrl == "monaria-local://art/${it.id}" })
        val artwork = fake.local.artwork(tracks.first().id, 32)!!
        assertEquals(32, ImageIO.read(artwork.inputStream()).width)
        fake.local.setFolderExcluded(fake.local.folders.value.first().path, true)
        assertEquals(8, (fake.local.state.value as LocalState.Ready).tracks.size)
    }

    @Test fun oneMoreSourceIsInUseAtOnce() = runTest {
        val fake = FakeBackend(latencyMs = 0, scope = backgroundScope)
        fun order() = fake.settings.settings.value.playbackSources(fake.sources.scripts.value,fake.sources.activeId.value)
        assertEquals("files, plugins, then LX",listOf("LOCAL","catalog","sample"),order())
        val imported = (fake.sources.importFile("content://fixture/sample.js") as Outcome.Success).value
        assertEquals(listOf("LOCAL","catalog","sample",imported.id),order())
        fake.sources.remove(imported.id)
        assertEquals(listOf("LOCAL","catalog","sample"),order())
    }
}
