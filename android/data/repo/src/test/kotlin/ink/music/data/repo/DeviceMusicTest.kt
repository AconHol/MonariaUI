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
