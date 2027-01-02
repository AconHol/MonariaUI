package ink.music.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.core.app.ActivityOptionsCompat
import ink.music.core.contract.*
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.core.testing.SampleData
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 自定义封面 and 恢复原封面, tapped as they are in a song's and a playlist's options. */
@RunWith(RobolectricTestRunner::class)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w360dp-h800dp-mdpi")
class OwnCoverTest {
    private val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
    private val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics, fake.playback,
        fake.downloads, fake.settings, fake.comments, fake.local, fake.sources)
    private val song = SampleData.tracks[0]
    private var chosen: Uri? = null
    private var asked = 0
    private val picker = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked++; dispatchResult(requestCode, chosen)
            }
        }
    }

    @After fun tidy() { OwnCovers.all = emptyMap() }

    @Test fun aPictureIsChosenShownAndTakenBack() {
        val seen = ArrayList<String?>()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent {
            CompositionLocalProvider(LocalBackend provides b, LocalActivityResultRegistryOwner provides picker) {
                LaunchedEffect(Unit) { b.settings.covers.pictures.collect { OwnCovers.all = it } }
                val cover = song.cover
                LaunchedEffect(cover) { seen += cover }
                Column { CoverRows(song) {} }
            }
        }
        val view = activity.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        // (drawn now and then: a change starts its clock with the first draw of what arrives)
        val canvas = Canvas(Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888))
        fun settle() = repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40)); Thread.sleep(2); if (it % 4 == 1) view.draw(canvas) }
        fun tap(y: Float) {
            val at = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, 60f, y, 0)); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
            view.dispatchTouchEvent(MotionEvent.obtain(at, at + 60, MotionEvent.ACTION_UP, 60f, y, 0)); settle()
        }
        settle()
        tap(24f)
        assertEquals("the picker was left without a choice", 1, asked); assertTrue(b.settings.covers.pictures.value.isEmpty())
        chosen = Uri.parse("content://fixture/one"); tap(24f)
        assertEquals(mapOf(songCover(song.id) to "content://fixture/one"), b.settings.covers.pictures.value)
        assertEquals(listOf(song.album.coverUrl, "content://fixture/one"), seen)
        assertEquals("the song itself keeps its cover", song.album.coverUrl, b.playback.state.value.queue.first { it.id == song.id }.album.coverUrl)
        tap(72f)
        assertTrue(b.settings.covers.pictures.value.isEmpty())
        assertEquals(song.album.coverUrl, seen.last())
        activity.pause().stop().destroy()
    }

    @Test fun theHeartGivesWayToAPicture() {
        val liked = SampleData.commute.summary.copy(id = 77, kind = PlaylistKind.LIKED)
        assertTrue(liked.heart)
        OwnCovers.all = mapOf(listCover(77) to "file:///own.jpg")
        assertFalse(liked.heart); assertEquals("file:///own.jpg", liked.cover)
        assertEquals("a song of the same number is another thing", song.copy(id = 77).album.coverUrl, song.copy(id = 77).cover)
    }
}
