package ink.music.data.download

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import ink.music.data.repo.AudioKind
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicFolderTest {
    private val context = RuntimeEnvironment.getApplication()
    private val folder = MusicFolder(context)

    /** The part of the system's list of songs that is needed here. */
    class Songs : ContentProvider() {
        val rows = LinkedHashMap<Long, ContentValues>()
        override fun onCreate() = true
        private fun file(uri: Uri) = File(context!!.cacheDir, "song-${ContentUris.parseId(uri)}")
        override fun insert(uri: Uri, values: ContentValues?): Uri = ContentUris.withAppendedId(uri, rows.size + 7L).also { rows[rows.size + 7L] = ContentValues(values) }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) =
            rows[ContentUris.parseId(uri)]?.let { it.putAll(values); 1 } ?: 0
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = if (rows.remove(ContentUris.parseId(uri)) != null) { file(uri).delete(); 1 } else 0
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf(MediaStore.MediaColumns._ID)).apply { rows.keys.forEach { addRow(arrayOf(it)) } }
        override fun getType(uri: Uri): String? = null
    }

    private val sdk = Build.VERSION.SDK_INT
    @After fun back() = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)

    @Test fun names() {
        assertEquals("甲, Second - 歌 名", MusicFolder.nameOf(listOf("甲", "Second"), "歌 名"))
        assertEquals("AC_DC - What_ _Live_", MusicFolder.nameOf(listOf("AC/DC"), "What? <Live>"))
        assertEquals("歌", MusicFolder.nameOf(emptyList(), ".歌...")); assertEquals("Monaria", MusicFolder.nameOf(listOf(""), ".."))
        val long = MusicFolder.nameOf(listOf("甲"), "😀".repeat(200))
        assertTrue(long.toByteArray().size <= 200); assertFalse(long.last().isHighSurrogate())
    }

    @Test fun throughTheSystemsList() {
        val songs = Robolectric.setupContentProvider(Songs::class.java, "media")
        val song = folder.save("甲 - 歌", AudioKind.FLAC) { it.write(byteArrayOf(1, 2, 3)) }
        val row = songs.rows.values.single()
        assertEquals("甲 - 歌.flac", row.getAsString("_display_name")); assertEquals("Music/Monaria", row.getAsString("relative_path"))
        assertEquals(0, row.getAsInteger("is_pending")); assertTrue(row.getAsString("mime_type").startsWith("audio/"))
        assertTrue(folder.missing(setOf(song)).isEmpty())
        // a song that fails half way, or is called off, leaves nothing
        assertTrue(runCatching { folder.save("b", AudioKind.MP3) { throw IOException("full") } }.exceptionOrNull() is IOException)
        assertTrue(runCatching { folder.save("c", AudioKind.MP3) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
        assertEquals(1, songs.rows.size)
        folder.delete(song)
        assertEquals(setOf(song), folder.missing(setOf(song)))
    }

    @Test fun straightIntoTheFolder() {
        // (by the number alone: this way no picture of an old Android has to be fetched for one test)
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 28)
        val first = folder.save("甲 - 歌", AudioKind.MP3) { it.write(1) }; val second = folder.save("甲 - 歌", AudioKind.MP3) { it.write(byteArrayOf(2, 2)) }
        val files = listOf(first, second).map { File(Uri.parse(it).path!!) }
        assertEquals(listOf("甲 - 歌.mp3", "甲 - 歌 (1).mp3"), files.map(File::getName)); assertEquals(listOf(1L, 2L), files.map(File::length))
        assertTrue(files[0].parent!!.endsWith("/Music/Monaria"))
        assertTrue(runCatching { folder.save("b", AudioKind.MP3) { throw IOException("full") } }.isFailure)
        assertEquals(2, files[0].parentFile!!.list()!!.size)
        folder.delete(first)
        assertEquals(setOf(first), folder.missing(setOf(first, second)))
    }
}
