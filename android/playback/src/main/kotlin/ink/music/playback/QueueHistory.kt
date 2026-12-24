package ink.music.playback

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.model.PastQueue
import ink.music.data.repo.StoredTrack
import ink.music.data.repo.storageJson
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** A queue kept: what the list of them shows. Its songs are in a file of their own, read only when it is taken up again. */
@Serializable
internal data class PastEntry(val id: String, val key: String, val context: SavedContext, val count: Int, val track: StoredTrack, val atMs: Long) {
    fun model() = PastQueue(id, context.model(), count, track.model(), atMs)
}

/** The queues each account played before, as files: one list an account (newest first), and the songs of each apart. */
internal class PastQueues(private val root: File, private val limit: Int = 20) {
    private fun dir(owner: Long) = File(root, owner.toString())
    private fun songs(owner: Long, id: String) = File(dir(owner), "$id.json.gz")

    fun list(owner: Long): List<PastEntry> = decode<List<PastEntry>>(read(File(dir(owner), LIST))).orEmpty()

    fun put(owner: Long, key: String, queue: SavedQueue, atMs: Long): List<PastEntry> {
        val old = list(owner)
        val context = queue.context ?: return old
        val track = queue.items.getOrNull(queue.index) ?: queue.items.firstOrNull() ?: return old
        val entry = PastEntry(UUID.randomUUID().toString(), key, context, queue.items.size, track, atMs)
        write(songs(owner, entry.id), storageJson.encodeToString(queue))
        return keep(owner, old, (listOf(entry) + old.filter { it.key != key }).take(limit))
    }

    fun drop(owner: Long, which: (PastEntry) -> Boolean): List<PastEntry> = list(owner).let { old ->
        if (old.none(which)) old else keep(owner, old, old.filterNot(which))
    }

    fun songs(owner: Long, entry: PastEntry): SavedQueue? = decode(read(songs(owner, entry.id)))

    private fun keep(owner: Long, old: List<PastEntry>, now: List<PastEntry>): List<PastEntry> {
        write(File(dir(owner), LIST), storageJson.encodeToString(now))
        (old - now.toSet()).forEach { songs(owner, it.id).delete() }
        return now
    }

    private fun read(file: File): String? = try {
        if (file.exists()) GZIPInputStream(file.inputStream()).bufferedReader().use { it.readText() } else null
    } catch (_: IOException) { null }

    // (whole or not at all: written beside it, then put in its place)
    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        GZIPOutputStream(part.outputStream()).bufferedWriter().use { it.write(text) }
        if (!part.renameTo(file)) throw IOException("could not write ${file.name}")
    }

    private companion object { const val LIST = "list.json.gz" }
}

/** [PastQueues] for the account signed in: the service keeps the queue it is about to replace, the controller takes one up again. */
@Singleton
internal class QueueHistory @Inject constructor(@ApplicationContext context: Context) {
    // (not in the system's backup: long lists would crowd out the rest of it)
    private val files by lazy { PastQueues(File(context.noBackupFilesDir, "queues")) }
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ink-history").apply { isDaemon = true } }
    private val shown = MutableStateFlow(emptyList<PastQueue>())
    val queues = shown.asStateFlow()
    @Volatile private var owner: Long? = null
    private var entries = emptyList<PastEntry>()

    /** One after another, off the main thread; a full disk loses the history's change, never the playback. */
    private fun change(of: Long, work: () -> List<PastEntry>) = worker.execute {
        val now = try { work() } catch (_: IOException) { return@execute }
        if (of == owner && now != entries) { entries = now; shown.value = now.map(PastEntry::model) }
    }

    fun open(account: Long) {
        owner = account
        shown.value = emptyList()
        change(account) { entries = emptyList(); files.list(account) }
    }
    fun keep(account: Long, key: String, queue: SavedQueue) {
        val now = System.currentTimeMillis()
        change(account) { files.put(account, key, queue, now) }
    }
    /** The list [key] is playing: it is not history now. */
    fun playing(account: Long, key: String) = change(account) { files.drop(account) { it.key == key } }
    fun forget(id: String) { owner?.let { account -> change(account) { files.drop(account) { it.id == id } } } }
    /** Its songs, in turn after what is still being written; blocks: not for the main thread. */
    fun read(id: String): SavedQueue? = owner?.let { account ->
        worker.submit<SavedQueue?> { files.list(account).firstOrNull { it.id == id }?.let { files.songs(account, it) } }.get()
    }
}
