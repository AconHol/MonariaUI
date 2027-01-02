package ink.music.playback

import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import ink.music.core.contract.songCover
import ink.music.core.model.*
import ink.music.core.testing.SampleData
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the notification and the lock screen are told about the song's cover. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionArtworkTest {
    private val songs = SampleData.tracks.take(2).mapIndexed { i, t -> t.copy(album = t.album.copy(coverUrl = "https://fixture.invalid/$i.jpg")) }

    @Test fun thePictureChosenForTheSongTakesTheCoversPlace() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        val session = SessionArtworkPlayer(player)
        fun shown(): String { shadowOf(Looper.getMainLooper()).idle(); return session.mediaMetadata.artworkUri.toString() }
        player.setMediaItems(songs.map { it.mediaItem() })
        assertEquals("https://fixture.invalid/0.jpg", shown())
        session.setCovers(mapOf(songCover(songs[0].id) to "file:///covers/own.jpg"))
        assertEquals("file:///covers/own.jpg", shown())
        assertEquals("the title stays", songs[0].name, session.mediaMetadata.title)
        // the screen's tint and the lyric line go over the chosen one too
        session.applySettings(AppSettings(theme = ThemeId.A, coverTint = true)); session.setLyric("line")
        assertEquals("ink-artwork://A?source=file%3A%2F%2F%2Fcovers%2Fown.jpg", shown())
        assertEquals("line", session.mediaMetadata.artist)
        session.applySettings(AppSettings(theme = ThemeId.A, coverTint = false)); session.setLyric(null)
        player.seekToNextMediaItem()
        assertEquals("the next song has its own", "https://fixture.invalid/1.jpg", shown())
        player.seekToPreviousMediaItem(); session.setCovers(emptyMap())
        assertEquals("https://fixture.invalid/0.jpg", shown())
        player.release()
    }
}
