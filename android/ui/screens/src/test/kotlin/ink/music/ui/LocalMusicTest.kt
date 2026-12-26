package ink.music.ui

import ink.music.core.contract.Alphabet
import ink.music.core.model.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class LocalMusicTest {
    private fun song(id: Long, name: String, artist: String, album: String, ms: Long = 1000) = Track(-id, name, listOf(ArtistRef(-id, artist)),
        AlbumRef(-album.hashCode().toLong(), album, null), ms, Fee.FREE, Quality.LOSSLESS, true, null)
    private val tracks = listOf(song(1, "One", "赵", "海岸", 5000), song(2, "Two", "安", "山谷", 9000), song(3, "Three", "安", "海岸", 2000), song(4, "Four", "林", "山谷", 7000))
    private val info = mapOf(
        -1L to LocalInfo(number = 2, date = "2021", genres = listOf("Folk"), folder = "/storage/emulated/0/Music/A", composer = "某人", addedMs = 30),
        -2L to LocalInfo(disc = 2, number = 1, date = "2023-05-01", genres = listOf("folk", "流行"), folder = "/storage/emulated/0/Music/B", addedMs = 10),
        -3L to LocalInfo(number = 1, date = "2021", folder = "/storage/emulated/0/Music/A", addedMs = 40, fileName = "03 demo.flac"),
        -4L to LocalInfo(disc = 1, number = 9, folder = "/storage/emulated/0/Music/B", addedMs = 20))
    private fun ids(sort: LocalSort) = tracks.inOrder(sort, info).map { -it.id }

    // (as Android 10 and later read them)
    @Before fun pinyin() { val read = mapOf("赵" to "zhao", "安" to "an", "林" to "lin", "海" to "hai", "岸" to "an", "山" to "shan", "谷" to "gu", "流" to "liu", "行" to "xing"); Alphabet.latin = { read.getValue(it) } }
    @After fun reset() { Alphabet.latin = null }

    @Test fun aPlaylistsOrders() {
        fun ids(sort: SongSort) = tracks.inOrder(sort).map { -it.id }
        assertEquals(listOf(1L, 2, 3, 4), ids(SongSort.DEFAULT))
        assertEquals(listOf(4L, 1, 3, 2), ids(SongSort.TITLE))
        assertEquals(listOf(3L, 2, 4, 1), ids(SongSort.ARTIST))         // and by title
        assertEquals(listOf(1L, 3, 2, 4), ids(SongSort.ALBUM))          // an album's songs as they were
        assertEquals(listOf(2L, 4, 1, 3), ids(SongSort.DURATION))
        // Chinese and Latin names in one order
        val mixed = listOf("山谷", "Harbour", "林", "Gone", "海岸", "Island").mapIndexed { i, name -> song(i + 1L, name, "安", "海岸") }
        assertEquals(listOf("Gone", "海岸", "Harbour", "Island", "林", "山谷"), mixed.inOrder(SongSort.TITLE).map { it.name })
    }

    @Test fun everyOrder() {
        assertEquals(listOf(1L, 2, 3, 4), ids(LocalSort.TITLE))         // as the library gives them
        assertEquals(listOf(3L, 2, 4, 1), ids(LocalSort.ARTIST))        // 安 林 赵 by pinyin
        assertEquals(listOf(3L, 1, 4, 2), ids(LocalSort.ALBUM))         // discs, then their songs
        assertEquals(listOf(3L, 1, 4, 2), ids(LocalSort.ADDED))
        assertEquals(listOf(2L, 3, 1, 4), ids(LocalSort.YEAR))          // without a year last
        assertEquals(listOf(2L, 4, 1, 3), ids(LocalSort.DURATION))
    }

    @Test fun groupsAndFinding() {
        val genres = tracks.grouped(LocalGroupKind.GENRE, info)
        assertEquals(setOf("Folk" to 2, "流行" to 1), genres.map { it.key to it.tracks.size }.toSet())
        assertEquals(listOf(2, 2), tracks.grouped(LocalGroupKind.FOLDER, info).map { it.tracks.size })
        assertEquals("Music/A", folderPath("/storage/emulated/0/Music/A")); assertEquals("A", folderName("/storage/emulated/0/Music/A"))
        fun find(q: String) = filterLocal(tracks, info, q).map { -it.id }
        assertEquals(listOf(1L), find("某人")); assertEquals(listOf(1L, 2), find("folk")); assertEquals(listOf(3L), find("demo"))
        assertEquals(listOf(2L), find("2023")); assertEquals(listOf(2L, 3), find("安")); assertEquals(4, find(" ").size)
    }

    @Test fun longWordsTakeMoreOfTheLine() {
        LyricPrefs.wordByWord = true
        val line = LyricLine(1000, 1000, "I remember", listOf(LyricWord(1000, 500, "I "), LyricWord(1500, 500, "remember")))
        assertEquals(.2f, line.progress(1500), .001f)
        assertEquals(.6f, line.progress(1750), .001f)
        assertEquals(1f, line.progress(9000), .001f)
        assertEquals(0f, line.progress(900), .001f)
    }
}
