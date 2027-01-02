package ink.music.data.repo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import ink.music.core.contract.coverOf
import ink.music.core.contract.songCover
import ink.music.core.model.Outcome
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/** The pictures chosen for songs and playlists: kept as copies, cut square, replaced, taken back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverFilesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val covers = CoverFiles(context)
    private val key = songCover(fixtureSong.id)
    private val folder = File(context.filesDir, "covers")

    @After fun tidy() { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 35) }

    /** Red left of the middle, blue right of it, with green ends that do not belong in the square. */
    private fun wide(name: String, w: Int, h: Int): File {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (x in 0 until w) for (y in 0 until h) b.setPixel(x, y, if (x < (w - h) / 2 || x >= (w + h) / 2) Color.GREEN else if (x < w / 2) Color.RED else Color.BLUE)
        return File(context.cacheDir, name).also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 100, it) } }
    }
    private fun choose(file: File) = runBlocking { covers.set(key, Uri.fromFile(file).toString()) }
    private fun shown() = BitmapFactory.decodeFile(checkNotNull(Uri.parse(covers.pictures.value.getValue(key)).path))
    private fun same(want: Int, got: Int) = assertTrue("${Integer.toHexString(want)} ${Integer.toHexString(got)}",
        abs(Color.red(want) - Color.red(got)) < 40 && abs(Color.green(want) - Color.green(got)) < 40 && abs(Color.blue(want) - Color.blue(got)) < 40)

    @Test fun theMiddleOfThePictureIsKept() {
        assertEquals(Outcome.Success(Unit), choose(wide("wide.jpg", 300, 120)))
        val b = shown()
        assertEquals(120, b.width); assertEquals(120, b.height)
        same(Color.RED, b.getPixel(10, 60)); same(Color.BLUE, b.getPixel(110, 60))
    }

    @Test fun aNewPictureHasANewAddressAndTheOldOneGoes() {
        choose(wide("one.jpg", 80, 60)); val first = covers.pictures.value.getValue(key)
        choose(wide("two.jpg", 90, 70)); val second = covers.pictures.value.getValue(key)
        assertNotEquals(first, second)
        assertEquals(1, folder.list().orEmpty().size)
        assertEquals("read again at the next start", covers.pictures.value, CoverFiles(context).pictures.value)
        assertEquals(second, covers.pictures.value.coverOf(fixtureSong))
        assertEquals("another song keeps its own", fixtureSong.album.coverUrl, covers.pictures.value.coverOf(fixtureSong.copy(id = -7)))
    }

    @Test fun theOriginalComesBack() = runBlocking {
        choose(wide("one.jpg", 80, 60)); covers.reset(key)
        assertEquals(fixtureSong.album.coverUrl, covers.pictures.value.coverOf(fixtureSong))
        assertEquals(0, folder.list().orEmpty().size)
    }

    @Test fun whatIsNoPictureChangesNothing() {
        choose(wide("one.jpg", 80, 60)); val before = covers.pictures.value
        val text = File(context.cacheDir, "no.jpg").apply { writeText("not a picture") }
        assertTrue(choose(text) is Outcome.Failure)
        assertTrue(choose(File(context.cacheDir, "gone.jpg")) is Outcome.Failure)
        assertEquals(before, covers.pictures.value)
        assertEquals(1, folder.list().orEmpty().size)
    }

    @Test fun aTurnedPhotoStandsUprightOnAndroid8() {
        val file = wide("turned.jpg", 200, 100)
        ExifInterface(file.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 26)
        assertEquals(Outcome.Success(Unit), choose(file))
        val b = shown()
        // a quarter turn to the right: what was left is now on top
        same(Color.RED, b.getPixel(50, 10)); same(Color.BLUE, b.getPixel(50, 90))
    }
}
