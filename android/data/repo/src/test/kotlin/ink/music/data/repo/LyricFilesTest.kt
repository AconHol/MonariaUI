package ink.music.data.repo

import ink.music.core.model.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 歌词时间偏移 and 切换歌词: what was changed about a song's lyrics is kept apart from the cache, and survives a restart. */
class LyricFilesTest {
    private val folder = Files.createTempDirectory("lyrics").toFile()
    private val one = Lyrics(listOf(LyricLine(1_000, 2_000, "一", listOf(LyricWord(1_000, 2_000, "一")))), listOf(LyricLine(1_000, 2_000, "one", null)), listOf("作词：甲"), false)
    private val two = Lyrics(listOf(LyricLine(0, 500, "二", null)), null, emptyList(), false)
    private val choice = LyricChoice("LRCLIB/5", "LRCLIB", "湖 · 乙")

    @After fun clean() { folder.deleteRecursively() }

    @Test fun keptUntilTakenBack() = runBlocking {
        val files = LyricFiles(folder)
        assertTrue(files.choose(7, choice, one))
        files.offset(7, -300); files.offset(8, 90_000)
        fun again() = LyricFiles(folder)
        assertEquals(mapOf(7L to LyricTuning(-300, choice), 8L to LyricTuning(MAX_LYRIC_OFFSET)), again().all.value)
        assertEquals(choice to one, again().chosen(7))
        assertNull(again().chosen(8))

        // the same again leaves the offset; other lyrics have other times
        files.choose(7, choice, one); assertEquals(-300L, files.all.value.getValue(7).offsetMs)
        val other = choice.copy(id = "LRCLIB/6")
        files.choose(7, other, two)
        assertEquals(LyricTuning(0, other), again().all.value[7]); assertEquals(two, again().chosen(7)!!.second)

        files.offset(7, 200); files.choose(7, null, null); files.offset(8, 0)
        assertEquals(emptyMap<Long, LyricTuning>(), again().all.value)
        assertEquals("nothing left behind", listOf("songs.json"), folder.list()!!.toList())
    }

    @Test fun lostOrBrokenFilesMeanAutomaticLyrics() = runBlocking {
        LyricFiles(folder).choose(7, choice, one)
        File(folder, "7.json").writeText("{")
        assertNull(LyricFiles(folder).chosen(7))
        File(folder, "songs.json").writeText("[")
        assertEquals(emptyMap<Long, LyricTuning>(), LyricFiles(folder).all.value)
        // where nothing can be written the lyrics in use stay
        val blocked = File(folder, "file").apply { writeText("") }
        assertFalse(LyricFiles(blocked).run { choose(7, choice, one).also { assertEquals(emptyMap<Long, LyricTuning>(), all.value) } })
    }

    @Test fun theSameSongComesFirst() {
        fun at(id: Long, name: String = "Lake", ms: Long = 168_000, artist: String = "Two", lyrics: Lyrics? = null) =
            LyricOption("S", fixtureSong.copy(id = id, name = name, durationMs = ms, artists = listOf(ArtistRef(0, artist))), lyrics)
        val plain = two.copy(lines = listOf(LyricLine(0, 10, "a", null), LyricLine(0, 10, "b", null)))
        val rows = listOf(at(1, "Other"), at(2, "Lake (Live)"), at(3, ms = 200_000), at(4, artist = "Cover"), at(5, ms = 170_000), at(6, lyrics = plain), at(7), at(7))
        assertEquals(listOf(7L, 5L, 6L, 4L, 3L, 1L, 2L), fixtureSong.inOrder(listOf(rows)).map { it.song.id })
        assertEquals("a few of each channel", 24, fixtureSong.inOrder(List(2) { c -> List(30) { at(c * 100L + it) } }).size)
    }
}

/** Channels that answer 切换歌词 with [answers], each after its own time. */
internal class FoundChannels(private val answers: List<Pair<Long, List<LyricOption>?>>) : FixtureChannels() {
    val asked = mutableListOf<Pair<String?, List<LyricSource>>>()
    override fun find(song: Track, query: String?, sources: List<LyricSource>): Flow<List<LyricOption>?> {
        asked += query to sources
        return kotlinx.coroutines.flow.channelFlow { for ((wait, rows) in answers) launch { kotlinx.coroutines.delay(wait); send(rows) } }
    }
    override suspend fun read(option: LyricOption): Lyrics? = option.lyrics ?: if (option.song.id == 404L) throw java.io.IOException() else Lyrics(emptyList(), null, emptyList(), false)
}
