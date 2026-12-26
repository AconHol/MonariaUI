package ink.music.data.repo

import ink.music.core.model.*
import ink.music.data.cloud.parseLrc
import org.junit.Assert.*
import org.junit.Test

class DeviceMusicTest {
    private val row = AudioRow(8, "content://media/external/audio/media/8", "/Music/A", "One.live.flac", 30000,
        null, "Album", 2, "Singer", 3, "audio/flac", 900_000)

    @Test fun qualityIdentityAndReference() {
        val track = row.model()
        assertEquals(-8L, track.id)
        assertEquals(-2L, track.album.id)
        assertEquals(artistId("singer"), track.artists.single().id)
        assertTrue(track.artists.single().id < -LOCAL_ARTISTS)
        assertEquals(Platform.LOCAL, platformOf(track.artists.single().id))
        assertEquals("monaria-local://art/-8", track.album.coverUrl)
        assertEquals("One.live", track.name)
        assertEquals(row.uri, track.ref)
        assertEquals(Quality.LOSSLESS, track.maxQuality)
        assertEquals(Quality.HIRES, row.copy(bits = 24).model().maxQuality)
        assertEquals(Quality.HIRES, row.copy(sampleRate = 96000).model().maxQuality)
        assertEquals(Quality.STANDARD, row.copy(filename = "test.mp3", mime = "audio/mpeg", bitrate = 128000).model().maxQuality)
    }

    @Test fun filterDurationAndFolderBoundaries() {
        val rows = listOf(row, row.copy(id = 9, path = "/Music/AB"), row.copy(id = 10, path = "/Music/A/B"),
            row.copy(id = 11, path = "/Other", duration = 29999))
        assertEquals(listOf(-9L), rows.included(30, setOf("/Music/A")).map(Track::id))
        assertEquals(4, rows.included(0, emptySet()).size)
    }

    @Test fun lengthsTheSystemDoesNotKnow() {
        // an Ogg file with FLAC in it: MediaStore says 0
        val ogg = row.copy(duration = 0, bitrate = 0, size = 5_000_000, tags = StoredTags(codec = "FLAC", duration = 40_000))
        assertEquals(40_000L, ogg.model().durationMs); assertEquals(1_000_000L, ogg.info().bitrate)
        assertEquals(1, listOf(ogg).included(30, emptySet()).size); assertEquals(0, listOf(ogg).included(60, emptySet()).size)
        // a kind that cannot be played stays out as before
        assertEquals(0, listOf(ogg.copy(tags = StoredTags(codec = "WMA", duration = 40_000)), row.copy(duration = 0)).included(30, emptySet()).size)
    }

    @Test fun lyricFilesBesideTheSong() {
        assertNotNull(row.lyricMatch("One.live.LRC"))
        assertNull(row.lyricMatch("One.lrc"))
        assertNull(row.lyricMatch("One.live.flac"))
        // the kinds with word times first
        assertTrue(row.lyricMatch("one.live.ttml")!! < row.lyricMatch("One.live.lrc")!!)
        assertTrue(row.lyricMatch("One.live.krc")!! < row.lyricMatch("One.live.lrc")!!)
        val lines = "[00:01.00]First\n[00:03.00]Second"; val words = "[1000,900]First(1000,400) line(1400,500)"
        assertEquals("First line", bestLyrics(listOf(lines, words), 9000)!!.lines.single().text)
        assertEquals(2, bestLyrics(listOf("Only words", lines), 9000)!!.lines.size)
        assertNull(bestLyrics(listOf("", " "), 9000))
    }

    @Test fun severalArtists() {
        assertEquals(listOf("甲", "乙"), splitArtists("甲/乙"))
        assertEquals(listOf("甲", "乙", "Three"), splitArtists("甲、乙 feat. Three"))
        assertEquals(listOf("AC/DC"), splitArtists("AC/DC"))
        assertEquals(listOf("Earth, Wind & Fire"), splitArtists("Earth, Wind & Fire"))
        assertEquals(listOf("One", "Two"), splitArtists("One; Two; one"))
        assertEquals(listOf("One", "Two"), splitArtists("One (feat. Two)"))
    }

    @Test fun namesFromTheFileNameWhenThereAreNoTags() {
        val plain = row.copy(filename = "某歌手 - 某首歌.mp3", artist = "<unknown>", title = "某歌手 - 某首歌").model()
        assertEquals("某首歌", plain.name); assertEquals("某歌手", plain.artistText)
        val numbered = row.copy(filename = "03 - Song.mp3", artist = null, title = null).model()
        assertEquals("Song", numbered.name); assertEquals("未知歌手", numbered.artistText)
        val tagged = row.copy(filename = "A - B.mp3", artist = "Singer", title = "Real").model()
        assertEquals("Real", tagged.name); assertEquals("Singer", tagged.artistText)
    }

    @Test fun theFilesOwnWordsGoBeforeMediaStores() {
        val own = StoredTags(title = "正名", artists = listOf("真歌手"), album = "真专辑")
        val both = row.copy(title = "媒体库的歌名", tags = own).model()
        assertEquals("正名", both.name); assertEquals("真歌手", both.artistText); assertEquals("真专辑", both.album.name)
        // two guesses at an old encoding: MediaStore's looks at more of it, unless it is plainly wrong or only the file's name
        val guess = own.copy(guessed = true)
        assertEquals("媒体库的歌名", row.copy(title = "媒体库的歌名", tags = guess).model().name)
        assertEquals("正名", row.copy(title = "ÕýÃû", tags = guess).model().name)
        assertEquals("正名", row.copy(title = "One.live", tags = guess).model().name)
        assertEquals("Café", row.copy(title = "Café", tags = guess).model().name)
        assertEquals("真专辑", row.copy(album = null, tags = guess).model().album.name)
        assertEquals("Album", row.copy(tags = StoredTags()).model().album.name)
    }

    @Test fun songsMediaStoreCannotReadGoToTheirAlbum() {
        // it gives them the folder's name and an id for that
        val read = row.copy(id = 1, album = "一张专辑", albumId = 70)
        val unread = row.copy(id = 2, album = "A", albumId = 5, tags = StoredTags(album = "一张专辑"))
        val other = row.copy(id = 3, album = "A", albumId = 5, tags = StoredTags(album = "另一张"))
        val same = other.copy(id = 4); val bare = row.copy(id = 5, album = "A", albumId = 5)
        val albums = listOf(read, unread, other, same, bare).withAlbums()
        val ids = albums.map { it.model().album.id }
        assertEquals(listOf(-70L, -70L), ids.take(2)); assertEquals(ids[2], ids[3]); assertEquals(-5L, ids[4])
        assertTrue(ids[2] < -2 * LOCAL_ARTISTS); assertEquals(Platform.LOCAL, platformOf(ids[2]))
        assertEquals(albums, albums.withAlbums())
        // two albums of one name: the maker tells which
        val a = read.copy(albumArtist = "甲"); val b = read.copy(id = 6, albumId = 71, albumArtist = "乙")
        val mine = unread.copy(tags = StoredTags(album = "一张专辑", albumArtist = "乙"))
        assertEquals(-71L, listOf(a, b, mine).withAlbums().last().model().album.id)
        // the folder's name is not an album whose songs share a cover
        assertTrue(read.hasAlbum); assertTrue(unread.hasAlbum); assertFalse(bare.hasAlbum); assertFalse(bare.copy(album = null).hasAlbum)
    }

    @Test fun imagesThatAreTheSongsCover() {
        assertEquals(0, row.coverMatch("one.LIVE.webp"))
        assertTrue(row.coverMatch("Cover.jpg")!! < row.coverMatch("folder.PNG")!!)
        assertNotNull(row.coverMatch("AlbumArt.jpg"))
        assertNull(row.coverMatch("Another song.jpg")); assertNull(row.coverMatch("cover.txt"))
    }

    @Test fun tagsReadByAnOlderVersionAreReadAgain() {
        val file = java.io.File.createTempFile("tags", ".json")
        try {
            file.writeText("""{"8":{"modified":0,"size":0,"tags":{"title":"Old"}}}""")
            val index = TagIndex(file).apply { load() }
            assertEquals("Old", index.of(row)!!.title); assertTrue(index.outdated(row))
            index.put(row, StoredTags(title = "New", album = "Album")); index.save(setOf(8))
            val again = TagIndex(file).apply { load() }
            assertEquals("New", again.of(row)!!.title); assertFalse(again.outdated(row))
        } finally { file.delete() }
    }

    @Test fun albumOrderIsByDiscThenTrack() {
        val info = mapOf(-1L to LocalInfo(disc = 2, number = 1), -2L to LocalInfo(disc = 1, number = 2), -3L to LocalInfo(number = 1), -4L to LocalInfo())
        val tracks = (1L..4L).map { row.copy(id = it).model() }
        assertEquals(listOf(-3L, -2L, -4L, -1L), tracks.inAlbumOrder(info::get).map(Track::id))
    }

    @Test fun replayGainOnlyLowersAndNeverClips() {
        val gain = ReplayGain(trackDb = -6.0206f, trackPeak = .9f, albumDb = 3f, albumPeak = .5f)
        assertEquals(1f, gain.volume(GainMode.OFF))
        assertEquals(.5f, gain.volume(GainMode.TRACK), .001f)
        assertEquals(1f, gain.volume(GainMode.ALBUM))
        assertEquals(.8f, ReplayGain(trackDb = 0f, trackPeak = 1.25f).volume(GainMode.TRACK), .001f)
        assertEquals(.5f, ReplayGain(albumDb = -6.0206f).volume(GainMode.TRACK), .001f)
        assertEquals(1f, (null as ReplayGain?).volume(GainMode.TRACK))
    }
}
