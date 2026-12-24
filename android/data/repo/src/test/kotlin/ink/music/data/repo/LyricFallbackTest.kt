package ink.music.data.repo

import ink.music.core.model.*
import ink.music.data.cloud.parseLrc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

internal val fixtureSong = Track(42,"Lake",listOf(ArtistRef(2,"Two")), AlbumRef(3,"Field",null),
    168_000,Fee.FREE,Quality.STANDARD,true,null)

internal open class FixtureChannels : LyricChannels {
    val calls = mutableListOf<String>()
    override suspend fun catalog(song: Track): Lyrics? {
        calls.add("custom")
        return null
    }
    override suspend fun lx(song: Track): Lyrics? {
        calls.add("lx")
        return parseLrc("")
    }
    override suspend fun external(song: Track): Lyrics? {
        calls.add("lrclib")
        return parseLrc("[00:01]Last")
    }
}

class LyricFallbackTest {
    @Test fun matchesFullTitleArtistsAndExactTolerance() {
        assertTrue(fixtureSong.matchesLyrics(" ＬＡＫＥ ",listOf("two"),165000))
        assertTrue(fixtureSong.matchesLyrics("Lake",listOf("Two"),171000))
        assertFalse(fixtureSong.matchesLyrics("Lake",listOf("Two"),164999))
        assertFalse(fixtureSong.matchesLyrics("Lake",listOf("Two"),171001))
        assertFalse(fixtureSong.matchesLyrics("Lake (Live)",listOf("Two"),168000))
        assertFalse(fixtureSong.matchesLyrics("Lake",listOf("Two","Three"),168000))
        assertFalse(fixtureSong.matchesLyrics("Lake",listOf("Two"),0))
        assertFalse(fixtureSong.copy(artists=emptyList()).matchable())
    }

    @Test fun everyChannelInItsTurnUntilOneHasThem() = runBlocking {
        val channels = FixtureChannels()
        assertEquals("LRCLIB",channels.resolve(fixtureSong) { true }!!.channel)
        assertEquals(listOf("custom","lx","lrclib"),channels.calls)
        channels.calls.clear()
        assertEquals("LRCLIB",channels.resolve(fixtureSong,listOf(LyricSource.LRCLIB,LyricSource.LX)) { true }!!.channel)
        assertEquals(listOf("lrclib"),channels.calls)
        assertNull(channels.resolve(fixtureSong.copy(durationMs = 0)) { true })
    }

    @Test fun pureMusicStopsFallbackAndAChannelThatFailsDoesNot() = runBlocking {
        val channels = object : FixtureChannels() {
            override suspend fun catalog(song: Track): Lyrics? = error("offline")
            override suspend fun lx(song: Track): Lyrics? {
                super.lx(song)
                return parseLrc("纯音乐")
            }
        }
        val hit = channels.resolve(fixtureSong) { true }!!
        assertTrue(hit.value.isPureMusic)
        assertEquals("LX",hit.channel)
        assertEquals(listOf("lx"),channels.calls)
    }

    @Test fun cancellationStopsWork() = runBlocking {
        assertNull(FixtureChannels().resolve(fixtureSong) { false })
        val cancel = object : FixtureChannels() {
            override suspend fun catalog(song: Track): Lyrics? = throw CancellationException()
        }
        assertTrue(runCatching { cancel.resolve(fixtureSong) { true } }.exceptionOrNull() is CancellationException)
    }

    private fun row(name:String="Lake",artist:String="Two",sec:Double=168.0,
                    timed:String?=null,plain:String?=null,pure:Boolean=false) =
        """{"trackName":"$name","artistName":"$artist","albumName":"Field","duration":$sec,"instrumental":$pure,
          "syncedLyrics":${timed?.let { "\"$it\"" }},"plainLyrics":${plain?.let { "\"$it\"" }}}"""

    @Test fun exactAnonymousRequestAndInstrumental() = runBlocking {
        MockWebServer().use { server ->
            val client = LrcLib("0.27.0",server.url("/"))
            server.enqueue(MockResponse().setBody(row(pure=true)))
            assertTrue(client.lookup(fixtureSong)!!.isPureMusic)
            assertEquals(1,server.requestCount)
            val request = server.takeRequest()
            assertEquals("Monaria/0.27.0",request.getHeader("User-Agent"))
            assertNull(request.getHeader("Cookie"))
            assertNull(request.getHeader("Authorization"))
            val url = request.requestUrl!!
            assertEquals("/api/get",url.encodedPath)
            assertEquals("Lake",url.queryParameter("track_name"))
            assertEquals("Two",url.queryParameter("artist_name"))
            assertEquals("Field",url.queryParameter("album_name"))
            assertEquals("168",url.queryParameter("duration"))
        }
    }

    @Test fun searchRequiresSignatureAndPrefersSyncedLyrics() = runBlocking {
        MockWebServer().use { server ->
            val client = LrcLib("fixture",server.url("/"))
            server.enqueue(MockResponse().setBody(row(name="Lake (Acoustic)",timed="[00:00]Wrong")))
            server.enqueue(MockResponse().setBody(listOf(row(plain="Plain"),
                row(artist="One",timed="[00:01]Wrong"),row(sec=171.1,timed="[00:01]Wrong"),
                row(sec=171.0,timed="[00:02]Timed")).joinToString(",", "[","]")))
            val result = client.lookup(fixtureSong)!!.lines.single()
            assertEquals("Timed",result.text)
            assertEquals(2000L,result.startMs)
            server.takeRequest()
            assertEquals("/api/search?track_name=Lake&artist_name=Two",server.takeRequest().path)
        }
    }

    @Test fun missingExactAcceptsPlainAndRespectsRetryAfter() = runBlocking {
        MockWebServer().use { server ->
            val client = LrcLib("fixture",server.url("/"))
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"statusCode":404}"""))
            server.enqueue(MockResponse().setBody("[${row(plain="Plain")}]"))
            assertEquals("Plain",client.lookup(fixtureSong)!!.lines.single().text)
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After","30"))
            assertNull(client.lookup(fixtureSong))
            assertNull(client.lookup(fixtureSong))
            assertEquals(3,server.requestCount)
        }
    }
}
