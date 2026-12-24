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
        assertEquals(-3L, track.artists.single().id)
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

    @Test fun sidecarAndEmbeddedLyrics() {
        assertTrue(row.lyricMatches("One.live.LRC"))
        assertFalse(row.lyricMatches("One.lrc"))
        val raw = "[00:01.00]First"
        val frame = byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(0) + raw.toByteArray()
        val id3 = "ID3".toByteArray() + byteArrayOf(3,0,0,0,0,0,(frame.size + 10).toByte()) +
            "USLT".toByteArray() + byteArrayOf(0,0,0,frame.size.toByte(),0,0) + frame
        val text = id3.inputStream().embeddedLyrics()
        assertEquals(raw, text)
        assertEquals(1000L, parseLrc(text!!).lines.single().startMs)
        assertNull(id3.copyOf(23).inputStream().embeddedLyrics())
    }
}
