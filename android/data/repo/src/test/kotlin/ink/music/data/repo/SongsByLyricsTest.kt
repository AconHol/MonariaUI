package ink.music.data.repo

import android.Manifest
import android.database.MatrixCursor
import androidx.room.Room
import ink.music.core.model.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 搜索 → 歌词: in the cache, in what was chosen by hand, and in the songs on the device with the files beside them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SongsByLyricsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val database = Room.inMemoryDatabaseBuilder(context, BackendDatabase::class.java).build()
    private val index = Room.inMemoryDatabaseBuilder(context, DeviceLyricsDatabase::class.java).build()
    private val dao = database.backendDao()
    private val cache = LocalCache(dao)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runtime = SessionRuntime(scope, ink.music.data.cloud.CatalogIndex())
    private val folder = Files.createTempDirectory("songs").toFile()

    @After fun close() {
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        database.close(); index.close(); folder.deleteRecursively()
    }

    private fun lyrics(vararg lines: String) = Lyrics(lines.mapIndexed { i, l -> LyricLine(1_000L * i, 1_000, l, null) }, null, emptyList(), false)
    private fun song(id: Long, name: String = "Song $id") = fixtureSong.copy(id = id, name = name)
    private suspend fun SongsByLyrics.all(words: String): List<Pair<Long, String>> {
        val rows = ArrayList<SearchHit>(); var next: String? = null
        do { val page = (find(words, next) as Outcome.Success).value; rows += page.items; next = page.next } while (next != null)
        return rows.map { it as SearchHit.T }.map { it.track.id to it.line!!.text }
    }

    @Test fun whatIsInTheCacheAndWhatWasChosen() = runBlocking {
        val files = LyricFiles(File(folder, "chosen"))
        val search = SongsByLyrics(dao, runtime, files = files)
        cache.put("lyrics:$LOCAL_ACCOUNT_ID:1", StoredLyrics(lyrics("The quiet river", "runs on")).copy(song = StoredTrack(song(1))))
        // (from before songs were kept with their lyrics: one is known from a list, one was heard, one is not known)
        cache.put("lyrics:$LOCAL_ACCOUNT_ID:2", StoredLyrics(lyrics("A river, quiet"))); cache.put("track:$LOCAL_ACCOUNT_ID:2", StoredTrack(song(2)))
        cache.put("lyrics:$LOCAL_ACCOUNT_ID:3:LRCLIB", StoredLyrics(lyrics("QUIET  RIVER"))); LocalListeningHistory(database, dao).record(LOCAL_ACCOUNT_ID, song(3))
        cache.put("lyrics:$LOCAL_ACCOUNT_ID:4", StoredLyrics(lyrics("quiet river")))
        cache.put("lyrics:5:6", StoredLyrics(lyrics("quiet river")).copy(song = StoredTrack(song(6))))
        cache.put("lyrics:$LOCAL_ACCOUNT_ID:7", StoredLyrics(lyrics("something else")).copy(song = StoredTrack(song(7))))
        assertEquals("the last one used first, the words apart after them; another account's are not shown",
            listOf(3L to "QUIET  RIVER", 1L to "The quiet river", 2L to "A river, quiet"), search.all("quiet river"))
        assertEquals(listOf(1L to "The quiet river"), search.all("river runs"))
        assertEquals(emptyList<Any>(), search.all("nowhere")); assertEquals(emptyList<Any>(), search.all(" ，"))

        // the one chosen counts, not what was there before
        files.choose(1, LyricChoice("LRCLIB/9", "LRCLIB", "x"), lyrics("Another text"), song(1))
        assertEquals(listOf(1L to "Another text"), search.all("another text"))
        assertEquals(listOf(3L, 2L), search.all("quiet river").map { it.first })
        // newer lyrics in the cache
        delay(5); cache.put("lyrics:$LOCAL_ACCOUNT_ID:7", StoredLyrics(lyrics("by the quiet river")).copy(song = StoredTrack(song(7))))
        assertEquals(listOf(7L, 3L, 2L), search.all("quiet river").map { it.first })
        cacheIo { dao.clearAccountCache(LOCAL_ACCOUNT_ID) }
        assertEquals(emptyList<Any>(), search.all("quiet river"))
    }

    /** (with the system's own table, as in InkApp) */
    @Test fun traditionalAndSimplified() = runBlocking {
        val simple = android.icu.text.Transliterator.getInstance("Traditional-Simplified")
        LyricWords.simplify = { simple.transliterate(it) }
        try {
            val search = SongsByLyrics(dao, runtime)
            cache.put("lyrics:$LOCAL_ACCOUNT_ID:1", StoredLyrics(lyrics("風吹過安靜的港口", "我們等天亮")).copy(song = StoredTrack(song(1))))
            cache.put("lyrics:$LOCAL_ACCOUNT_ID:2", StoredLyrics(lyrics("我们等天亮，在安静的港口")).copy(song = StoredTrack(song(2))))
            for (words in listOf("安静的港口", "安靜的港口")) assertEquals(listOf(2L, 1L), search.all(words).map { it.first })
            assertEquals(listOf(1L to "風吹過安靜的港口"), search.all("风吹过"))
        } finally { LyricWords.simplify = { it } }
    }

    @Test fun manyInPages() = runBlocking {
        val search = SongsByLyrics(dao, runtime)
        for (i in 1L..70) cache.put("lyrics:$LOCAL_ACCOUNT_ID:$i", StoredLyrics(lyrics("la la $i")).copy(song = StoredTrack(song(i))))
        val first = (search.find("la la", null) as Outcome.Success).value
        assertEquals((70L downTo 41).toList(), first.items.map { (it as SearchHit.T).track.id })
        val second = (search.find("la la", first.next) as Outcome.Success).value
        assertEquals("a page asked for twice is not given twice", Page<SearchHit>(emptyList(), null), (search.find("la la", first.next) as Outcome.Success).value)
        val third = (search.find("la la", second.next) as Outcome.Success).value
        assertEquals((40L downTo 1).toList(), (second.items + third.items).map { (it as SearchHit.T).track.id }); assertNull(third.next)
    }

    @Test fun songsOnTheDevice() = runBlocking {
        fun be(n: Int) = ByteArray(4) { (n shr (3 - it) * 8).toByte() }
        fun tagged(text: String) = (byteArrayOf(3) + "eng".toByteArray() + 0 + text.toByteArray()).let { body ->
            "ID3".toByteArray() + byteArrayOf(3, 0, 0) + be(body.size + 10) + "USLT".toByteArray() + be(body.size) + ByteArray(2) + body }
        val media = Robolectric.buildContentProvider(LocalLyricsTest.Files::class.java).create("media").get()
        var times = mutableMapOf(1 to 10, 2 to 10, 3 to 10)
        fun file(id: Int, bytes: ByteArray) { media.files["$id"] = File(folder, "$id.mp3").apply { writeBytes(bytes) } }
        file(1, tagged("[00:01]The quiet river")); file(2, ByteArray(64)); file(3, ByteArray(64))
        val beside = File(folder, "2.lrc").apply { writeText("[00:01]A river\n[00:02]quiet and wide") }
        media.rows = { MatrixCursor(arrayOf("_id", "_data", "_display_name", "duration", "title", "artist", "_size", "date_modified")).apply {
            for ((id, time) in times) addRow(arrayOf<Any>(id, "${folder.path}/$id.mp3", "$id.mp3", 100_000, "Song $id", "Fixture", 64, time))
        } }
        shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        val music = DeviceMusic(context, SettingsStorage(context), scope, index.dao())
        suspend fun read() { music.rescan(); withTimeout(10_000) { music.lyricsRead.first { it == null } } }
        val search = SongsByLyrics(dao, runtime, music, index.dao())

        // the words are there only once the songs have been read: the search waits for them
        val early = async(Dispatchers.Default) { search.all("quiet river") }
        read()
        assertEquals(listOf(-1L to "The quiet river", -2L to "A river"), withTimeout(10_000) { early.await() })
        assertEquals("and for the next start they are there", 3, index.dao().stamps().size)
        assertEquals(listOf(-2L to "quiet and wide"), search.all("wide"))

        // a changed file, another lyric file, a song that is gone; the others are not read again
        val before = index.dao().stamps().associate { it.song to it.stamp }
        file(1, tagged("[00:01]The loud river")); times = mutableMapOf(1 to 20, 2 to 10)
        beside.writeText("[00:01]Nothing of it"); beside.setLastModified(5_000)
        read()
        assertEquals(listOf(-1L to "The loud river"), search.all("river"))
        assertEquals(setOf(-1L, -2L), index.dao().stamps().map { it.song }.toSet())
        val after = index.dao().stamps().associate { it.song to it.stamp }
        assertTrue(after.all { (song, stamp) -> before[song] != stamp })

        // what was found for it elsewhere is in the cache, and it is shown once
        cache.put("lyrics:$LOCAL_ACCOUNT_ID:-2", StoredLyrics(lyrics("Found for it, a river")))
        assertEquals(listOf(-2L to "Found for it, a river", -1L to "The loud river"), search.all("river"))
        music.setFolderExcluded(folder.path, true); withTimeout(10_000) { music.lyricsRead.first { it == null } }
        assertEquals(emptyList<Any>(), search.all("river"))
    }
}
