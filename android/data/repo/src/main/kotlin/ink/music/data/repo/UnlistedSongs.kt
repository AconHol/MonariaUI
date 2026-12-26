package ink.music.data.repo

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where the system mounts a volume, by its name in the addresses of documents. */
internal fun volumePath(volume: String) =
    if (volume == "primary") "/storage/emulated/${android.os.Process.myUid() / 100000}" else "/storage/$volume"

/**
 * Songs of the kinds the player reads by itself and the system takes for other files (.ape on most phones): MediaStore does
 * not list them as music, and from Android 10 an app may not see them. They are looked for in the folders the user has
 * granted, and before Android 10 among all files. What was found is kept, so that it is there at the next start.
 */
internal class UnlistedSongs(context: Context, private val file: File) {
    @Serializable internal data class Found(val id: Long, val uri: String, val path: String, val name: String, val size: Long, val modified: Long)

    private val resolver = context.contentResolver
    @Volatile private var kept: List<Found>? = null
    private fun kept() = kept ?: runCatching { json.decodeFromString<List<Found>>(file.readText()) }.getOrDefault(emptyList()).also { kept = it }

    fun possible(trees: List<String>) = trees.isNotEmpty() || Build.VERSION.SDK_INT < 29 || kept().isNotEmpty()
    fun found(row: AudioRow) = row.uri.let { uri -> uri.startsWith(DOCUMENTS) || uri.startsWith(FILES) }

    /** Those the system does not list after all, in folders that are still granted. */
    fun beside(listed: List<AudioRow>, trees: List<String>): List<AudioRow> {
        val all = kept().filter { song -> song.uri.startsWith(FILES) || trees.any { song.uri.startsWith("$it/") } }
        if (all.isEmpty()) return all.map(::row)
        val known = listed.mapTo(HashSet()) { "${it.path}/${it.filename}".lowercase() }
        return all.filter { known.add("${it.path}/${it.name}".lowercase()) }.map(::row)
    }

    /** As MediaStore gives a file it cannot read: with the folder's name as the album. */
    private fun row(song: Found) = AudioRow(song.id, song.uri, song.path, song.name, 0, null, song.path.substringAfterLast('/'),
        LOCAL_ARTISTS * 4 + (hashOf(song.path) and LOCAL_ARTISTS - 1), null, 0, null, 0, size = song.size, modified = song.modified, addedMs = song.modified)

    /** Looks again. True when there is anything new or gone. */
    suspend fun look(trees: List<String>): Boolean {
        val songs = ArrayList<Found>()
        if (Build.VERSION.SDK_INT < 29) runCatching { amongFiles(songs) }
        for (tree in trees) inFolders(Uri.parse(tree), songs)
        currentCoroutineContext().ensureActive()
        val now = songs.distinctBy { "${it.path}/${it.name}".lowercase() }.sortedBy { it.id }
        if (now == kept()) return false
        kept = now
        runCatching {
            val fresh = File(file.path + ".new")
            fresh.writeText(json.encodeToString(now))
            if (!fresh.renameTo(file)) fresh.delete()
        }
        return true
    }

    private fun amongFiles(into: MutableList<Found>) {
        val files = MediaStore.Files.getContentUri("external")
        resolver.query(files, arrayOf("_id", "_data", "_size", "date_modified"), kinds.joinToString(" OR ") { "_data LIKE '%.$it'" }, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val at = File(cursor.getString(1) ?: continue)
                if (at.name.startsWith('.') || !at.canRead()) continue
                into += Found(cursor.getLong(0), ContentUris.withAppendedId(files, cursor.getLong(0)).toString(), at.parent.orEmpty(), at.name, cursor.getLong(2), cursor.getLong(3) * 1000)
            }
        }
    }

    private suspend fun inFolders(tree: Uri, into: MutableList<Found>) {
        val folders = ArrayDeque(listOf(runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return))
        val seen = folders.toHashSet()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        while (folders.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val folder = folders.removeFirst()
            val path = "${volumePath(folder.substringBefore(':'))}/${folder.substringAfter(':')}".trimEnd('/')
            val songs = ArrayList<Found>(); val inside = ArrayList<String>(); var hidden = false
            try {
                resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), columns, null, null, null)?.use { cursor ->
                    val at = columns.map(cursor::getColumnIndex)
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(at[0]) ?: continue; val name = cursor.getString(at[1]) ?: continue
                        when {
                            name == ".nomedia" -> hidden = true
                            name.startsWith('.') -> Unit
                            at[2] >= 0 && cursor.getString(at[2]) == Document.MIME_TYPE_DIR -> if (!id.endsWith(":Android")) inside += id
                            name.substringAfterLast('.', "").lowercase() in kinds -> songs += Found(
                                LOCAL_ARTISTS * 3 + (hashOf("$path/$name") and LOCAL_ARTISTS - 1), DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(), path, name,
                                if (at[3] >= 0) cursor.getLong(at[3]) else 0, if (at[4] >= 0) cursor.getLong(at[4]) else 0)
                        }
                    }
                }
            } catch (_: Exception) { continue }
            // (the system leaves such a folder out with all that is in it)
            if (hidden) continue
            into += songs
            for (id in inside) if (seen.size < MOST && seen.add(id)) folders += id
        }
    }

    companion object {
        const val DOCUMENTS = "content://com.android.externalstorage.documents/"
        private const val FILES = "content://media/external/file/"
        /** The kinds of ink.music.playback.codec.LosslessExtractors. */
        private val kinds = setOf("ape", "aiff", "aif", "aifc")
        /** Folders to look into, at the most. */
        private const val MOST = 4_000
        private val json = Json { ignoreUnknownKeys = true }
    }
}
