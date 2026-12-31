package ink.music.data.repo

import androidx.room.Room
import ink.music.core.model.*
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ListeningRecordTest {
    private val app = RuntimeEnvironment.getApplication()
    private val open = ArrayList<ListenedDatabase>()
    private fun phone() = Room.inMemoryDatabaseBuilder(app, ListenedDatabase::class.java).build().also(open::add)
    private val database = phone()
    private val record = LocalListeningRecord(database, app)
    private fun song(id: Long, name: String, ref: String? = null) = Track(id, name, listOf(ArtistRef(1, "x")), AlbumRef(1, "y", null), 200_000, Fee.FREE, Quality.LOSSLESS, true, null, ref = ref)
    private val day = 20_000L
    private val zone = 8 * HOUR_MS
    /** The phone's clock. */
    private fun at(day: Long, hour: Int, minute: Int = 0) = (day * 24 + hour) * HOUR_MS + minute * 60_000L
    private fun stretch(at: Long, minutes: Int, song: Track, play: Long = at - zone, list: QueueContext? = null, way: ListenedWay = ListenedWay(), end: ListenedEnd? = null) =
        ListenedStretch(at, minutes * 60_000L, song, true, zone, play, 0, minutes * 60_000L, way, list, end)
    private suspend fun minutes(r: LocalListeningRecord = record) = r.songs(0, day + 9).first().associate { it.track.name to it.ms / 60_000 }

    @After fun close() = open.forEach { it.close() }

    @Test fun hoursAndSongsAddUp() = runTest {
        record.save(stretch(at(day, 22, 50), 5, song(1, "old name")))
        record.save(stretch(at(day, 22, 50), 20, song(1, "a")))          // the same stretch, grown past the hour
        record.save(stretch(at(day, 23, 55), 10, song(-2, "b")))         // into the next day
        assertEquals(listOf(22 to 10L, 23 to 15L), record.hours(day, day).first().map { it.hourOfDay to it.ms / 60_000 })
        assertEquals(listOf(day + 1 to 5L), record.hours(day + 1, day + 5).first().map { it.day to it.ms / 60_000 })
        val songs = record.songs(day, day + 1).first()
        assertEquals(listOf("a" to 20L, "b" to 10L), songs.map { it.track.name to it.ms / 60_000 })
        assertEquals(listOf(1, 1), songs.map { it.plays })
        assertEquals("x", songs[0].track.artistText)
        assertEquals(listOf(ListenedMoment(at(day, 22, 50), 600_000, 1, true), ListenedMoment(at(day, 23), 600_000, 1, false), ListenedMoment(at(day, 23, 55), 300_000, -2, true)),
            record.moments(day, day).first())
        record.clear()
        assertEquals(0, record.hours(0, day + 9).first().size + record.songs(0, day + 9).first().size)
    }

    @Test fun aPlayKeepsWhereItCameFromAndHowItWent() = runTest {
        val album = QueueContext(QueueContext.Type.ALBUM, 7, "y")
        val loud = ListenedWay(Quality.LOSSLESS, AudioOrigin.DOWNLOAD, OutputKind.SPEAKER, RepeatMode.SHUFFLE, 1.25f)
        val start = at(day, 9) - zone
        record.save(stretch(at(day, 9), 1, song(1, "a"), start, album, loud))
        record.save(stretch(at(day, 9, 5), 2, song(1, "a"), start, album, loud.copy(output = OutputKind.BLUETOOTH)))
        record.save(stretch(at(day, 9, 5), 2, song(1, "a"), start, album, loud.copy(output = OutputKind.BLUETOOTH), ListenedEnd.SKIPPED))
        assertEquals(listOf(ListenedPlay(start, 1, "ALBUM", 7, "y", "SKIPPED")), database.dao().allPlays())
        val parts = database.dao().allParts()
        assertEquals(listOf("SPEAKER", "BLUETOOTH"), parts.map { it.output })
        assertEquals(listOf(start, start + 300_000), parts.map { it.at })                 // world time
        assertEquals(listOf(at(day, 9), at(day, 9, 5)), parts.map { it.local })           // the phone's clock
        assertEquals(ListenedPart(start, at(day, 9), start, 60_000, 1, 0, 60_000, "LOSSLESS", "DOWNLOAD", "SPEAKER", "SHUFFLE", 1.25f), parts[0])
    }

    @Test fun aDayOrASongIsTakenOutWhole() = runTest {
        record.save(stretch(at(day, 23, 55), 10, song(1, "a")))
        record.save(stretch(at(day, 10), 3, song(2, "b")))
        record.save(stretch(at(day + 1, 10), 4, song(3, "c")))
        var now = at(day + 1, 20) - zone; record.clock = { now++ }                      // (two hearts in one millisecond would be one)
        record.heart(2, true); record.heart(3, true)
        record.clock = { at(day + 2, 0) - zone }
        record.removeDay(day)
        assertEquals(mapOf("a" to 5L, "c" to 4L), minutes())            // what was heard after midnight stays
        record.removeSong(3)
        assertEquals(mapOf("a" to 5L), minutes())
        assertEquals(listOf(1L), database.dao().allPlays().map { it.trackId })
        assertEquals(listOf(2L), database.dao().allHearts().map { it.trackId })
        assertEquals(emptyList<Long>(), database.dao().allSongs().map { it.trackId } - setOf(1L, 2L))
    }

    @Test fun theSongThatIsPlayingDoesNotBringBackWhatWasRemoved() = runTest {
        for (remove in listOf<suspend () -> Unit>({ record.clear() }, { record.removeDay(day) }, { record.removeSong(1) })) {
            record.save(stretch(at(day, 9), 4, song(1, "a")))
            record.clock = { at(day, 9, 5) - zone }
            remove()
            assertEquals(emptyMap<String, Long>(), minutes())
            record.save(stretch(at(day, 9), 5, song(1, "a")))           // saved again as it goes on: nothing new yet
            assertEquals(emptyMap<String, Long>(), minutes())
            record.save(stretch(at(day, 9), 8, song(1, "a")))
            assertEquals(mapOf("a" to 3L), minutes())
            val part = database.dao().allParts().single()
            assertEquals(5L to 8L, part.start / 60_000 to part.stop / 60_000)
            record.save(stretch(at(day, 9), 5, song(2, "b")))
            record.clear()
        }
    }

    @Test fun theArchiveBringsEverythingToAnotherPhone() = runTest {
        val list = QueueContext(QueueContext.Type.PLAYLIST, 42, "晚安 \"歌单\"")
        record.save(stretch(at(day, 23, 50), 20, song(1, "a"), list = list, way = ListenedWay(Quality.HIRES, AudioOrigin.ONLINE, OutputKind.USB, RepeatMode.ONE), end = ListenedEnd.REPEATED))
        record.save(stretch(at(day + 1, 8), 3, song(-5, "b", "content://media/external/audio/media/5")))
        record.save(stretch(at(day + 1, 9), 3, song(-6, "c", "file:///private")))
        record.heart(1, true); record.clock = { System.currentTimeMillis() + 60_000 }; record.heart(1, false)
        val text = storageJson.encodeToString(record.archive())
        val other = phone(); val there = LocalListeningRecord(other, app)
        there.save(stretch(at(day + 1, 8), 1, song(-5, "b")))            // both know this one: the longer stays
        there.save(stretch(at(day + 2, 8), 9, song(9, "own")))
        repeat(2) {                                                      // a second time adds nothing
            there.add(storageJson.decodeFromString(text))
            assertEquals(mapOf("a" to 20L, "own" to 9L, "b" to 3L, "c" to 3L), minutes(there))
        }
        val dao = database.dao(); val copy = other.dao()
        // (the third is no song of this phone: it goes by its name)
        val c = there.songs(0, day + 9).first().single { it.track.name == "c" }.track; assertEquals(Platform.IMPORTED, c.platform)
        assertEquals(dao.allPlays().map { if (it.trackId == -6L) it.copy(trackId = c.id) else it }, copy.allPlays().filter { it.trackId != 9L })
        assertEquals(dao.allParts(), copy.allParts().filter { it.ms != 9 * 60_000L })
        assertEquals(dao.allHearts(), copy.allHearts())
        assertNull(c.ref)                                                // an address that is not the phone's music is left out
        there.add(checkNotNull(there.archive()))
        assertEquals(35L, minutes(there).values.sum())
    }

    /** The system numbered the songs on the phone anew, or a plugin's were: what was heard before stays with the song it was. */
    @Test fun anIdThatNowIsAnotherSongTakesNothingWithIt() = runTest {
        fun local(id: Long, name: String, ms: Long = 200_000, artist: String = "x", album: String = "y") = song(id, name, "content://media/external/audio/media/7").copy(durationMs = ms, artists = listOf(ArtistRef(-9, artist)), album = AlbumRef(-3, album, "content://media/external/audio/albumart/3"))
        record.clock = { at(day, 0) - zone }
        for (id in listOf(-7L, MUSICFREE_ID_BASE + QQ_ID_BASE - 2, KUGOU_ID_BASE + QQ_ID_BASE - 5)) {
            record.save(stretch(at(day, 9), 4, local(id, "before"))); record.heart(id, true)
            record.save(stretch(at(day, 10), 2, local(id, "before (2024)")))                     // only its tags were changed
            assertEquals(mapOf("before (2024)" to 6L), minutes())
            record.save(stretch(at(day, 11), 3, local(id, "now", 180_000, "z", "w")))
            assertEquals(mapOf("before (2024)" to 6L, "now" to 3L), minutes())
            val songs = record.songs(day, day).first().associate { it.track.name to it.track }
            assertEquals(id, songs.getValue("now").id)
            songs.getValue("before (2024)").let { assertEquals(Platform.IMPORTED, it.platform); assertNull(it.album.coverUrl); assertEquals("x", it.artistText); assertEquals(it.id, database.dao().allHearts().single().trackId) }
            record.save(stretch(at(day, 11), 4, local(id, "now", 180_000, "z", "w")))            // and goes on
            assertEquals(mapOf("before (2024)" to 6L, "now" to 4L), minutes())
            record.clear()
        }
        // a platform's own id is that song's whatever it is called
        record.save(stretch(at(day + 1, 9), 4, song(5, "old"))); record.save(stretch(at(day + 1, 10), 4, song(5, "new").copy(durationMs = 90_000, artists = emptyList())))
        assertEquals(mapOf("new" to 8L), minutes())
    }

    /** Song 7 of one phone and song 7 of the other are two songs. */
    @Test fun aSongOfAnotherPhoneIsNotTheOneWithItsNumberHere() = runTest {
        record.save(stretch(at(day, 9), 4, song(-7, "there"))); record.heart(-7, true)
        val other = phone(); val here = LocalListeningRecord(other, app)
        here.save(stretch(at(day, 12), 5, song(-7, "here").copy(durationMs = 90_000)))
        repeat(2) {
            here.add(checkNotNull(record.archive()))
            assertEquals(mapOf("here" to 5L, "there" to 4L), minutes(here))
        }
        val id = here.songs(day, day).first().single { it.track.name == "there" }.track.id
        assertEquals(Platform.IMPORTED, platformOf(id)); assertEquals(id, other.dao().allHearts().single().trackId)
        here.add(checkNotNull(here.archive())); assertEquals(9L, minutes(here).values.sum())
    }

    @Test fun aBrokenArchiveIsRefusedWhole() = runTest {
        record.save(stretch(at(day, 9), 4, song(1, "a")))
        val good = checkNotNull(record.archive())
        val line = good.plays.single()
        for (bad in listOf("$line 5", "x$line", line.replaceFirst(" 1 ", " 77 "), line.dropLast(1) + "9"))
            assertTrue(bad, runCatching { good.copy(plays = listOf(line, bad)).rows() }.isFailure)
        assertTrue(runCatching { good.copy(hearts = listOf("1 2 3")).rows() }.isFailure)
        // what a later version may write: a way and an end this one does not know
        val later = storageJson.decodeFromString<ListeningArchive>(
            """{"songs":${storageJson.encodeToString(good.songs)},"ways":[{"output":"IMPLANT","mood":1}],"plays":["${line.replace(" - ", " MELTED ")}"]}""")
        assertNull(later.rows().plays.single().ended)
        assertNull(later.rows().parts.single().output)
    }

    @Test fun theFileGoesOutAndIn() = runTest {
        record.save(stretch(at(day, 9), 4, song(1, "a")))
        val file = File.createTempFile("record", ".json"); val uri = android.net.Uri.parse("content://test/record")
        shadowOf(app.contentResolver).registerOutputStream(uri, file.outputStream())
        assertTrue(record.export(uri.toString()) is Outcome.Success)
        shadowOf(app.contentResolver).registerInputStream(uri, file.inputStream())
        val there = LocalListeningRecord(phone(), app)
        assertTrue(there.restore(uri.toString()) is Outcome.Success)
        assertEquals(mapOf("a" to 4L), minutes(there))
        file.writeText("""{"format":1,"name":"a backup from before"}""")
        shadowOf(app.contentResolver).registerInputStream(uri, file.inputStream())
        assertTrue(there.restore(uri.toString()) is Outcome.Failure)
        assertEquals(mapOf("a" to 4L), minutes(there))
        file.delete()
    }

    /** Years of listening: it has to stay small enough for a file, and quick enough to write. */
    @Test fun aYearIsAFewMegabytes() = runTest {
        val dao = database.dao()
        dao.putSongs((1L..3_000L).map { ListenedTrack(it, storageJson.encodeToString(StoredTrack(song(it, "a song of the year $it")))) })
        val first = at(day, 8) - zone
        val plays = (0 until 18_000L).map { ListenedPlay(first + it * 1_000_000, 1 + it * 7 % 3_000, "PLAYLIST", it % 40, "list ${it % 40}", "FINISHED") }
        dao.putPlays(plays)
        dao.putParts(plays.flatMap { p -> (0..1).map { ListenedPart(p.id + it * 90_000, p.id + it * 90_000 + zone, p.id, 88_000, it, it * 90_000L, it * 90_000L + 88_000, "LOSSLESS", "ONLINE", "BLUETOOTH", "ALL", 1f) } })
        val began = System.nanoTime()
        val text = storageJson.encodeToString(ListeningFile(1, record.archive()))
        val there = LocalListeningRecord(phone(), app)
        there.add(checkNotNull(storageJson.decodeFromString<ListeningFile>(text).listening))
        println("a year: ${text.length / 1024} KB, out and in ${(System.nanoTime() - began) / 1_000_000} ms")
        assertTrue("${text.length}", text.length < 4 * 1024 * 1024)
        assertEquals(18_000 * 176_000L, there.songs(0, day + 999).first().sumOf { it.ms })
    }
}
