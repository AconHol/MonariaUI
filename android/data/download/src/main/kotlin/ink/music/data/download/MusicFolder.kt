package ink.music.data.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.data.repo.AudioKind
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * Music/Monaria on the phone: other players and the file manager see what is in it, and it stays when the app goes.
 * From Android 10 the files are put in through MediaStore, which needs no permission for one's own. Before that they are
 * written straight there, with the storage permission. A song is known by its content or file address.
 */
@Singleton
internal class MusicFolder @Inject constructor(@ApplicationContext private val context: Context) {
    private val resolver = context.contentResolver
    private val songs = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

    /** A new file called [name], or "name (1)" where there is one already. Nothing stays behind when [write] fails. */
    @Throws(IOException::class)
    fun save(name: String, kind: AudioKind, write: (OutputStream) -> Unit): String = try {
        if (Build.VERSION.SDK_INT >= 29) insert(name, kind, write) else create(name, kind, write)
    } catch (error: SecurityException) { throw IOException(error) }
    catch (error: IllegalStateException) { if (error is java.util.concurrent.CancellationException) throw error else throw IOException(error) }
    catch (error: IllegalArgumentException) { throw IOException(error) }

    @RequiresApi(29)
    private fun insert(name: String, kind: AudioKind, write: (OutputStream) -> Unit): String {
        // (the type this very system gives the ending: with any other it would add an ending of its own)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(kind.extension)?.takeIf { it.startsWith("audio/") } ?: kind.mime
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.${kind.extension}")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("No place for the song")
        var done = false
        try {
            (resolver.openOutputStream(uri, "w") ?: throw IOException("No place for the song")).use(write)
            if (resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) < 1) throw IOException("The song is gone")
            done = true
            return uri.toString()
        } finally { if (!done) runCatching { resolver.delete(uri, null, null) } }
    }

    private fun create(name: String, kind: AudioKind, write: (OutputStream) -> Unit): String {
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER)
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("No place for the song")
        var file = File(folder, "$name.${kind.extension}")
        var number = 0
        // (creating it keeps the name for this song)
        while (!file.createNewFile()) file = File(folder, "$name (${++number}).${kind.extension}")
        val part = File(folder, ".${UUID.randomUUID()}.part")
        var done = false
        try {
            part.outputStream().use(write)
            if (!part.renameTo(file)) throw IOException("The song could not be moved into place")
            done = true
        } finally { part.delete(); if (!done) file.delete() }
        MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf(kind.mime), null)
        return Uri.fromFile(file).toString()
    }

    /** Those of [songs] that are not there any more. */
    fun missing(songs: Set<String>): Set<String> {
        val (files, stored) = songs.partition { it.startsWith("file:") }
        val gone = files.filterTo(HashSet()) { Uri.parse(it).path?.let(::File)?.isFile != true }
        if (stored.isNotEmpty() && Build.VERSION.SDK_INT >= 29) {
            val here = HashSet<Long>()
            // by the owner: an address kept from another phone may stand for somebody else's song here
            val read = runCatching {
                resolver.query(this.songs, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?", arrayOf(context.packageName), null)
                    ?.use { while (it.moveToNext()) here += it.getLong(0) }
            }.getOrNull()
            // (no answer is no reason to call them lost)
            if (read != null) stored.filterTo(gone) { runCatching { ContentUris.parseId(Uri.parse(it)) }.getOrNull() !in here }
        }
        return gone
    }

    fun delete(song: String) {
        val uri = Uri.parse(song)
        if (uri.scheme != "file") { runCatching { resolver.delete(uri, null, null) }; return }
        val file = File(uri.path ?: return)
        if (file.delete()) MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)
    }

    /** Something changed among the phone's songs. */
    val changes = callbackFlow {
        val observer = object : ContentObserver(null) { override fun onChange(selfChange: Boolean) { trySend(Unit) } }
        resolver.registerContentObserver(songs, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    companion object {
        const val FOLDER = "Monaria"

        /** "歌手 - 歌名" without what no file may be called, and short enough for any file system. */
        fun nameOf(artists: List<String>, title: String): String {
            val text = listOf(artists.filter(String::isNotBlank).joinToString(", "), title).filter(String::isNotBlank).joinToString(" - ")
                .map { if (it < ' ' || it in "\\/:*?\"<>|\u007F") '_' else it }.joinToString("").trim()
            val short = StringBuilder(); var bytes = 0; var at = 0
            while (at < text.length) {
                val point = text.codePointAt(at); val piece = String(Character.toChars(point))
                bytes += piece.toByteArray().size
                if (bytes > 200) break
                short.append(piece); at += piece.length
            }
            // a file starting with a dot is hidden, and one ending with a dot loses it on a computer
            return short.toString().trim().trimStart('.').trimEnd('.', ' ').ifEmpty { "Monaria" }
        }
    }
}
