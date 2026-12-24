package ink.music.data.cloud

import ink.music.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PluginCatalogTest {
    private val index = CatalogIndex()
    private val source = LxScript("one","Fixture",null,"1",null,null,emptySet(),LxStatus.Ready,
        type=SourceType.MUSICFREE, methods=setOf("search","getTopLists","getTopListDetail","getLyric","getMediaSource",
            "getMusicSheetInfo","getRecommendSheetTags","getRecommendSheetsByTag","importMusicSheet","getMusicInfo",
            "getArtistWorks","getAlbumInfo"))
    private val song = json("id" to "item","title" to "Test","artist" to "Artist","album" to "Record",
        "duration" to 65,"artwork" to "file:///private","albumId" to 12,"artistId" to 17,"platform" to "tx")
    private val sheet = json("id" to "item","title" to "List")
    private fun catalog(id: String = source.id) = PluginCatalog(index,id,{ source.copy(id=it) }) { _,method,args ->
        when (method) {
            "search" -> json("data" to listOf(song),"isEnd" to false)
            "getTopLists" -> JsonArray(listOf(json("data" to listOf(sheet))))
            "getTopListDetail","getMusicSheetInfo","getAlbumInfo" -> json("musicList" to listOf(song))
            "getRecommendSheetTags" -> json("pinned" to listOf(sheet))
            "getRecommendSheetsByTag" -> { assertEquals(sheet,args.first()); json("data" to listOf(sheet)) }
            "importMusicSheet" -> JsonArray(listOf(song))
            "getMediaSource" -> { assertEquals("high",args.last().jsonPrimitive.content); json("url" to "https://fixture.invalid/song","headers" to json("Cookie" to "fixture","Referer" to "https://fixture.invalid/")) }
            "getLyric" -> json("rawLrc" to "[00:01]test")
            "getMusicInfo" -> json("title" to "Info")
            "getArtistWorks" -> json("data" to listOf(song))
            else -> null
        }
    }
    @Test fun identityPagingAndPlayback() = runBlocking {
        val api = catalog()
        val page = api.search("song",SearchType.TRACK,0,30)
        val track = (page.items.first() as SearchHit.T).track
        assertEquals("30",page.next)
        assertEquals(Platform.MUSICFREE,track.platform)
        assertEquals(Platform.QQ,track.lxPlatform)
        assertEquals(65000L,track.durationMs)
        assertNull(track.album.coverUrl)
        assertNotEquals(track.id,catalog("two").importLink("link").second.first().id)
        assertEquals(track.id,api.importLink("link").second.first().id)
        assertEquals("Info",api.tracks(listOf(track.id)).first().name)
        val audio = api.stream(track,Quality.EXHIGH)
        assertEquals("https://fixture.invalid/song",audio.url)
        assertEquals(mapOf("Referer" to "https://fixture.invalid/"),audio.headers)
        assertTrue(api.lyrics(track.id).lines.isNotEmpty())
        assertEquals(track.id,api.album(track.album.id).tracks.single().id)
        assertEquals(track.id,api.artist(track.artists.first().id).hotSongs.single().id)
    }
    @Test fun lyricLookupByMetadataOmitsLocalReferencesAndAcceptsInstrumental() = runBlocking {
        val plugin = PluginCatalog(index,source.id,{ source }) { _,method,args ->
            assertEquals("getLyric",method)
            val row = args.single().jsonObject
            assertEquals(setOf("title","artist","duration","album"),row.keys)
            assertFalse(args.toString().contains("private"))
            json("instrumental" to true)
        }
        val local = Track(-1,"Lake",listOf(ArtistRef(-2,"Two")),AlbumRef(-3,"Field","private"),
            100000,Fee.FREE,Quality.STANDARD,true,null,ref="content://private")
        assertTrue(plugin.lyricsByMetadata(local).isPureMusic)
    }

    @Test fun discoveryRequiresBothParts() = runBlocking {
        assertEquals(setOf(Feature.TOPLISTS,Feature.RECOMMENDED_PLAYLISTS),source.catalogFeatures)
        assertTrue(source.copy(methods=setOf("getTopLists")).catalogFeatures.isEmpty())
        assertFalse(source.copy(enabled=false).catalogCapable)
        val chart = catalog().charts().single()
        val list = catalog().recommended().single()
        assertNotEquals(chart.id,list.id)
        assertEquals(catalog().playlist(list.id).tracks,catalog().playlist(chart.id).tracks)
    }
}
