package ink.music.ui

import ink.music.core.model.KUGOU_ID_BASE
import ink.music.core.model.MUSICFREE_ID_BASE
import ink.music.core.model.QQ_ID_BASE
import ink.music.core.model.QueueContext
import ink.music.core.testing.FakeBackend
import ink.music.core.testing.SampleData
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LyricCardImportTest {
    private val cue = LyricCardCue("998877665544332211", 12_345)
    private fun plainPng(): ByteArray {
        val pixels = BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 1, 0x67cddd) }
        return ByteArrayOutputStream().also { ImageIO.write(pixels, "png", it) }.toByteArray()
    }
    private fun taggedPng(c: LyricCardCue = cue): ByteArray = ByteArrayOutputStream().also {
        assertTrue(LyricCardMetadata.insert(plainPng(), it, c))
    }.toByteArray()

    @Test fun pngCueRoundTripsWithoutChangingPixels() {
        val stamped = taggedPng()
        assertEquals(cue, LyricCardMetadata.read(stamped.inputStream()))
        val old = ImageIO.read(plainPng().inputStream())
        val new = ImageIO.read(stamped.inputStream())
        assertArrayEquals(old.getRGB(0, 0, 3, 2, null, 0, 3), new.getRGB(0, 0, 3, 2, null, 0, 3))
    }

    // the platforms' own numbers; then a Kugou song without one, a plugin's song and a file, numbered on this device
    private val everywhere = listOf(5L, QQ_ID_BASE + 5, KUGOU_ID_BASE + 5)
    private val here = listOf(MUSICFREE_ID_BASE - 1, MUSICFREE_ID_BASE + 5, -12L)
    private val queue = QueueContext(QueueContext.Type.CUSTOM, null, "test")

    @Test fun cardsOfSongsNumberedOnThisDeviceSayWhichSongTheyMean() {
        for (id in everywhere + here) {
            val song = SampleData.tracks[3].copy(id = id)
            val made = song.cardCue(7_000)
            assertEquals(made, LyricCardMetadata.read(taggedPng(made).inputStream()))
            assertEquals(if (id in here) song.cardCheck() else null, made.check)
        }
        assertFalse("a file's number means nothing by itself", LyricCardCue("-12", 7_000).isValid())
    }

    @Test fun aCardOpensOnlyTheSongItWasMadeFrom() = runBlocking {
        val b = backend()
        for (id in everywhere + here) {
            val song = SampleData.tracks[3].copy(id = id)
            b.playback.play(listOf(SampleData.tracks[5], song), 0, queue)
            // a plugin may give the length only once the song is opened
            assertEquals(LyricCardOpen.Ready, openLyricCard(b, song.copy(durationMs = 0).cardCue(7_000)))
            assertEquals(id, b.playback.state.value.current?.id)
            assertEquals(7_000L, b.playback.state.value.positionMs)
        }
        for (id in here) {
            val song = SampleData.tracks[3].copy(id = id)
            b.playback.play(listOf(SampleData.tracks[5], song), 0, queue)
            val before = b.playback.state.value
            // on another device the same number is another song
            assertEquals(LyricCardOpen.Unavailable, openLyricCard(b, SampleData.tracks[2].copy(id = id).cardCue(7_000)))
            // a card from before the check
            assertEquals(LyricCardOpen.Unavailable, openLyricCard(b, LyricCardCue("$id", 7_000)))
            assertEquals(before, b.playback.state.value)
        }
    }

    @Test fun blankUnrelatedInvalidAndTamperedImagesDoNotResolve() {
        assertNull(LyricCardMetadata.read(plainPng().inputStream()))
        assertNull(LyricCardMetadata.read(byteArrayOf(0, 1, 2).inputStream()))
        val stamped = taggedPng()
        assertNull(LyricCardMetadata.read(stamped.copyOf(45).inputStream()))
        stamped[57] = (stamped[57].toInt() xor 1).toByte()
        assertNull(LyricCardMetadata.read(stamped.inputStream()))
        assertFalse(LyricCardMetadata.insert(plainPng(), ByteArrayOutputStream(), LyricCardCue("https://example.com", 16)))
        assertFalse(LyricCardMetadata.insert(plainPng(), ByteArrayOutputStream(), LyricCardCue("5", -1)))
        assertFalse(LyricCardMetadata.insert(plainPng(), ByteArrayOutputStream(), LyricCardCue("5", Long.MAX_VALUE)))
    }

    private fun backend(): Backend {
        val fake = FakeBackend(clock = { 0L }, latencyMs = 0)
        return Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search,
            fake.lyrics, fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources)
    }

    @Test fun jumpKeepsQueueForCurrentSongAndResolvesExactDifferentSong() = runBlocking {
        val b = backend()
        val initial = b.playback.state.value
        val current = checkNotNull(initial.current)
        assertEquals(LyricCardOpen.Ready, openLyricCard(b, current.cardCue(7876)))
        assertEquals(initial.queue, b.playback.state.value.queue)
        assertEquals(7876L, b.playback.state.value.positionMs)

        val next = initial.queue.first { it.id != current.id }
        assertEquals(LyricCardOpen.Ready, openLyricCard(b, next.cardCue(24_120)))
        assertEquals(next.id, b.playback.state.value.current?.id)
        assertEquals(24_120L, b.playback.state.value.positionMs)

        val unchanged = b.playback.state.value
        assertEquals(LyricCardOpen.BadPosition, openLyricCard(b, next.cardCue(next.durationMs)))
        assertEquals(LyricCardOpen.Unavailable, openLyricCard(b, LyricCardCue("913711123421", 3120)))
        assertEquals(unchanged, b.playback.state.value)
    }
}
