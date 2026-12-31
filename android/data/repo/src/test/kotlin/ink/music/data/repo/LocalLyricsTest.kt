package ink.music.data.repo

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import ink.music.core.model.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

/** From the phone's list of songs to lyrics with the times of their words: beside the song, in a granted folder, in its tags. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalLyricsTest {
    /** What both of the system's providers do here: a list, and files by the last part of their address. */
    open class Files : ContentProvider() {
        var rows: (Uri) -> Cursor? = { null }
        val files = HashMap<String, File>()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = rows(uri)
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(files.getValue(uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val folder = File(context.cacheDir, "songs").apply { mkdirs() }

    @After fun close() {
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    private val words = listOf("I\u00A0", "know\u00A0", "the\u00A0", "rain\u00A0", "will\u00A0", "find\u00A0", "you")
    private fun at(i: Int) = 1_000L + 300 * i
    private fun stamp(ms: Long) = "00:%02d.%03d".format(ms / 1000, ms % 1000)
    private val enhanced = "[${stamp(at(0))}]" + words.withIndex().joinToString("") { (i, w) -> "<${stamp(at(i))}>$w" } + "<${stamp(at(7))}>"
    private val plain = "[00:01.00]" + words.joinToString("")
    private val ttml = "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"1.000s\" end=\"3.100s\">" +
        words.withIndex().joinToString("") { (i, w) -> "<span begin=\"${at(i)}ms\" end=\"${at(i + 1)}ms\">$w</span>" } + "</p></div></body></tt>"

    private fun le(n: Int, bytes: Int) = ByteArray(bytes) { (n shr it * 8).toByte() }
    private fun be(n: Int) = ByteArray(4) { (n shr (3 - it) * 8).toByte() }
    private fun safe(n: Int) = ByteArray(4) { (n shr (3 - it) * 7 and 127).toByte() }
    private fun id3(kind: String, body: ByteArray) = (kind.toByteArray() + be(body.size) + ByteArray(2) + body).let { "ID3".toByteArray() + byteArrayOf(3, 0, 0) + safe(it.size) + it }

    @Test fun wordsOfLocalSongs() = runBlocking {
        val sylt = byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(2, 1, 0) + words.withIndex().fold(byteArrayOf()) { all, (i, w) -> all + (if (i == 0) "\n$w" else w).toByteArray() + 0 + be(at(i).toInt()) }
        val none = ByteArray(64)
        // in the tags as SYLT and as text, beside the song, in the granted folder (of two files the one with the words' times)
        val songs = listOf(id3("SYLT", sylt), id3("USLT", byteArrayOf(3) + "eng".toByteArray() + 0 + enhanced.toByteArray()), none, none)
        File(folder, "3.lrc").writeText(enhanced)
        val granted = mapOf("4.lrc" to plain, "4.ttml" to ttml, "5.ttml" to "not of this song")
        val media = Robolectric.buildContentProvider(Files::class.java).create("media").get()
        val documents = Robolectric.buildContentProvider(Files::class.java).create("com.android.externalstorage.documents").get()
        songs.forEachIndexed { i, bytes -> media.files["${i + 1}"] = File(folder, "${i + 1}.mp3").apply { writeBytes(bytes) } }
        media.rows = { MatrixCursor(arrayOf("_id", "_data", "_display_name", "duration", "title", "artist", "_size")).apply {
            for (i in 1..songs.size) addRow(arrayOf<Any>(i, (if (i == 4) "/storage/emulated/0/Music" else folder.path) + "/$i.mp3", "$i.mp3", 200_000, "Song $i", "Fixture", 64))
        } }
        documents.rows = { MatrixCursor(arrayOf("document_id", "_display_name")).apply { granted.keys.forEach { addRow(arrayOf("primary:Music/$it", it)) } } }
        granted.forEach { (name, text) -> documents.files["primary:Music/$name"] = File(folder, "granted-$name").apply { writeText(text) } }
        shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)

        val music = DeviceMusic(context, SettingsStorage(context), scope)
        music.addLyricTree(DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Music").toString())
        assertEquals(1, music.lyricTrees.value.size)
        music.rescan()
        val tracks = music.tracks()
        assertEquals(4, tracks.size)
        for (track in tracks) {
            val line = music.lyrics(track.id).lines.single()
            assertEquals(track.name, "I know the rain will find you", line.text)
            assertEquals(track.name, line.text, line.words!!.joinToString("") { it.text })
            assertEquals(track.name, words.indices.map(::at), line.words!!.map { it.startMs })
        }
        // songs the system does not list: in the granted folder and those inside it, where the system would look too
        fun ape(minutes: Int) = "MAC ".toByteArray() + le(3990, 2) + ByteArray(2) + le(52, 4) + le(24, 4) + le(minutes * 4, 4) + le(0, 4) + le(0, 4) + le(0, 4) + le(0, 4) + ByteArray(16) +
            le(2000, 2) + le(0, 2) + le(73_728 * 4, 4) + le(1_000, 4) + le(minutes, 4) + le(16, 2) + le(2, 2) + le(44_100, 4)
        val tree = mapOf("primary:Music" to listOf("甲 - 乙.ape", "1.ape", "Sub/", "Hidden/", ".x.ape", "a.txt"), "primary:Music/Sub" to listOf("c.APE"), "primary:Music/Hidden" to listOf(".nomedia", "d.ape"))
        documents.rows = { uri -> MatrixCursor(arrayOf("document_id", "_display_name", "mime_type", "_size", "last_modified")).apply {
            val folder = DocumentsContract.getDocumentId(uri)
            tree.getValue(folder).forEach { name -> addRow(arrayOf<Any?>("$folder/${name.trim('/')}", name.trim('/'), if (name.endsWith('/')) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream", 76, 5_000L)) }
        } }
        tree.forEach { (folder, names) -> names.forEach { documents.files["$folder/$it"] = File(this@LocalLyricsTest.folder, "found").apply { writeBytes(ape(20)) } } }
        media.rows = { MatrixCursor(arrayOf("_id", "_data", "_display_name", "duration", "title")).apply { addRow(arrayOf<Any>(1, "/storage/emulated/0/Music/1.ape", "1.ape", 200_000, "Listed")) } }
        suspend fun names(of: DeviceMusic, wanted: Set<String>) = withTimeout(10_000) { of.state.first { s -> s is LocalState.Ready && s.tracks.map { it.name }.toSet() == wanted } as LocalState.Ready }
        music.rescan()
        val found = names(music, setOf("乙", "c", "Listed"))
        val one = found.tracks.single { it.name == "乙" }
        assertEquals("甲", one.artistText); assertEquals(Quality.LOSSLESS, one.maxQuality); assertEquals(Platform.LOCAL, platformOf(one.id)); assertTrue(one.durationMs > 30_000)
        assertEquals("/storage/emulated/0/Music", found.info.getValue(one.id).folder); assertEquals("APE", found.info.getValue(one.id).codec)
        assertEquals("primary:Music/甲 - 乙.ape", DocumentsContract.getDocumentId(Uri.parse(one.ref)))
        assertEquals(mapOf("/storage/emulated/0/Music" to 2, "/storage/emulated/0/Music/Sub" to 1), music.folders.value.associate { it.path to it.trackCount })
        // there again at the next start, with the same number, and before anything was looked for
        withTimeout(10_000) { while ("\"${-one.id}\"" !in runCatching { File(context.filesDir, "local_tags.json").readText() }.getOrDefault("")) delay(20) }
        documents.rows = { null }
        val again = DeviceMusic(context, SettingsStorage(context), scope)
        again.rescan()
        assertEquals(one, (withTimeout(10_000) { again.state.first { it is LocalState.Ready } } as LocalState.Ready).tracks.single { it.id == one.id })
        // gone with the folder
        music.lyricTrees.value.forEach { music.removeLyricTree(it) }
        names(music, setOf("Listed"))
        // and as it is kept for later
        val kept = StoredLyrics(Lyrics(listOf(LyricLine(0, 1, "a\u00A0b", listOf(LyricWord(0, 1, "a\u00A0"), LyricWord(1, 1, "b")))), null, emptyList(), false)).model()
        assertEquals("a b", kept.lines.single().text); assertEquals("a ", kept.lines.single().words!![0].text)
        assertEquals("a b", plainOrLrc("a\u00A0b", 1).lines.single().text)
    }
}
