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
            "getMediaSource" -> { assertEquals("high",args.last().jsonPrimitive.content); json("url" to "https://fixture.invalid/song","headers" to json("Cookie" to "fixture","Referer" to "https://fixture.invalid/","Host" to "fixture.invalid","Range" to "bytes=0-")) }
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
        assertEquals("what the plugin says its address needs, but not what is the connection's own",
            mapOf("Cookie" to "fixture","Referer" to "https://fixture.invalid/"),audio.headers)
        assertTrue(api.lyrics(track.id).lines.isNotEmpty())
        assertEquals(track.id,api.album(track.album.id).tracks.single().id)
        assertEquals(track.id,api.artist(track.artists.first().id).hotSongs.single().id)
    }
    @Test fun lyricsAreLookedForAsLyrics() = runBlocking {
        val plugin = PluginCatalog(index,source.id,{ source }) { _,method,args ->
            when (method) {
                "search" -> { assertEquals(listOf("lake","1","lyric"),args.map { it.jsonPrimitive.content }); json("data" to listOf(song)) }
                else -> { assertEquals("getLyric",method); json("rawLrc" to "[00:01]test") }
            }
        }
        val found = plugin.searchLyrics("lake").single()
        assertEquals("Test",found.name)
        assertEquals("test",plugin.lyrics(found.id).lines.single().text)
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

    private suspend fun played(row: JsonObject, asked: MutableList<String> = ArrayList(), answer: (String) -> JsonElement?): StreamUrl {
        val api = PluginCatalog(index,source.id,{ source }) { _,method,args ->
            when (method) {
                "search" -> json("data" to listOf(row),"isEnd" to true)
                "getMediaSource" -> args.last().jsonPrimitive.content.let { asked += it; answer(it) }
                else -> null
            }
        }
        return api.stream((api.search("q",SearchType.TRACK,0,30).items.first() as SearchHit.T).track,Quality.EXHIGH)
    }
    @Test fun aQualityThePluginLacksFallsBackToTheNext() = runBlocking {
        val asked = ArrayList<String>()
        val low = played(song,asked) { if (it == "standard") json("url" to "https://fixture.invalid/s") else null }
        assertEquals("https://fixture.invalid/s",low.url); assertEquals(Quality.HIGHER,low.quality)
        assertEquals(listOf("high","standard"),asked)
        asked.clear()
        assertEquals("https://fixture.invalid/best",played(song,asked) { if (it == "super") json("url" to "https://fixture.invalid/best") else null }.url)
        assertEquals(listOf("high","standard","low","super"),asked)
        // nothing from the plugin: what the song itself brought
        assertEquals("https://fixture.invalid/own",played(json("id" to "x","title" to "T","qualities" to json("low" to json("url" to "https://fixture.invalid/own")))) { null }.url)
        assertEquals("https://fixture.invalid/url",played(json("id" to "y","title" to "T","url" to "https://fixture.invalid/url")) { null }.url)
    }
    @Test fun aNameAndPasswordInTheAddressGoInAHeader() = runBlocking {
        val audio = played(song) { json("url" to "https://me:secret@fixture.invalid/a.mp3") }
        assertEquals("https://fixture.invalid/a.mp3",audio.url)
        assertEquals(mapOf("Authorization" to okhttp3.Credentials.basic("me","secret")),audio.headers)
    }
    @Test fun wordTimesOfTheStructuredForm() = runBlocking {
        fun word(text: String, start: Int, end: Int? = null) = json(*listOfNotNull("text" to text,"start" to start,end?.let { "end" to it }).toTypedArray())
        suspend fun read(vararg lines: JsonObject) = PluginCatalog(index,source.id,{ source }) { _,method,_ ->
            when (method) { "search" -> json("data" to listOf(song)); "getLyric" -> json("lines" to lines.toList()); else -> null }
        }.let { it.lyrics((it.search("q",SearchType.TRACK,0,30).items.first() as SearchHit.T).track.id) }
        val good = read(json("start" to 1000,"end" to 3000,"original" to listOf(word("one ",1000,1400),word("two",1500)),"translation" to "zwei"))
        assertEquals("one two",good.lines.single().text)
        assertEquals(listOf(1000L to 400L,1500L to 1500L),good.lines.single().words?.map { it.startMs to it.durationMs })
        assertEquals("zwei",good.translation?.single()?.text)
        // words out of order: the line stays, without their times
        val bad = read(json("start" to 1000,"original" to listOf(word("one ",1500),word("two",1200))),json("start" to 4000,"original" to "three"))
        assertEquals(listOf("one two","three"),bad.lines.map { it.text })
        assertTrue(bad.lines.all { it.words == null })
    }
}
