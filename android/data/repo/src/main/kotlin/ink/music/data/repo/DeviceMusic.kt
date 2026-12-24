package ink.music.data.repo

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.LocalLibrary
import ink.music.core.model.*
import ink.music.data.cloud.parseLrc
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
internal class DeviceMusic @Inject constructor(
    @ApplicationContext private val context: Context, private val settings: SettingsStorage,
    @BackendScope private val scope: CoroutineScope,
) : LocalLibrary {
    private val resolver = context.contentResolver
    private val audio = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    private val lock = Mutex()
    private val prefs = context.getSharedPreferences("local_music", Context.MODE_PRIVATE)
    override val state = MutableStateFlow<LocalState>(LocalState.NeedsPermission)
    override val folders = MutableStateFlow(emptyList<LocalFolder>())
    override val lyricTrees = MutableStateFlow(persisted())
    @Volatile private var rows = emptyMap<Long, AudioRow>()
    private var observing = false
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) { changes.tryEmit(Unit) }
    }

    init {
        scope.launch { settings.flow.map { it.localMinSec }.distinctUntilChanged().collect { rescan() } }
        scope.launch { changes.collectLatest { delay(750); rescan() } }
    }

    private fun permission() = context.checkSelfPermission(if (Build.VERSION.SDK_INT >= 33)
        Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun denied() {
        if (observing) resolver.unregisterContentObserver(observer)
        observing = false
        rows = emptyMap()
        folders.value = emptyList()
        state.value = LocalState.NeedsPermission
    }

    override suspend fun rescan() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!permission()) return@withLock denied()
            val previous = rows.values.toList()
            val minSec = settings.current().localMinSec
            val excluded = prefs.getStringSet("excluded", null).orEmpty()
            state.value = LocalState.Scanning(0)
            try {
                if (!observing) {
                    resolver.registerContentObserver(audio, true, observer)
                    observing = true
                }
                val scanned = queryAudio()
                rows = scanned.associateBy { -it.id }
                folders.value = scanned.groupingBy { it.path }.eachCount().toSortedMap().map { (path, count) ->
                    LocalFolder(path, count, path in excluded)
                }
                state.value = LocalState.Ready(scanned.included(minSec, excluded))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                denied()
            } catch (_: RuntimeException) {
                // A volume can disappear during a cursor read. Retain the last complete snapshot.
            } finally {
                if (state.value is LocalState.Scanning) state.value = LocalState.Ready(previous.included(minSec, excluded))
            }
        }
    }

    private suspend fun queryAudio(): List<AudioRow> {
        val result = ArrayList<AudioRow>()
        // Providers vary by API level and OEM. Read optional technical columns only where available.
        resolver.query(audio, null, null, null, null)?.use { cursor ->
            val columns = cursor.columnNames.withIndex().associate { it.value to it.index }
            fun text(name: String) = columns[name]?.let(cursor::getString)
            fun number(name: String) = text(name)?.toLongOrNull() ?: 0L
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = number("_id")
                if (id <= 0 || number("is_pending") != 0L || number("is_trashed") != 0L) continue
                val file = text("_data")?.let(::File)
                val name = text("_display_name") ?: file?.name ?: continue
                val folder = file?.parent ?: "/" + text("relative_path").orEmpty().trim('/')
                val duration = number("duration")
                val bitrate = number("bitrate").takeIf { it > 0 } ?: (number("_size") * 8000 / duration.coerceAtLeast(1))
                result.add(AudioRow(id, ContentUris.withAppendedId(audio, id).toString(), folder, name, duration,
                    text("title"), text("album"), number("album_id"), text("artist"), number("artist_id"), text("mime_type"),
                    bitrate, number("samplerate"), number("bits_per_sample").toInt()))
                if (result.size % 100 == 0) state.value = LocalState.Scanning(result.size)
            }
        } ?: error("Audio volume unavailable")
        return result
    }

    override suspend fun setFolderExcluded(path: String, excluded: Boolean) {
        lock.withLock {
            val old = prefs.getStringSet("excluded", null).orEmpty()
            prefs.edit().putStringSet("excluded", if (excluded) old + path else old - path).apply()
        }
        rescan()
    }

    private fun persisted() = resolver.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }
        .map { it.uri.toString() }.sorted()

    override suspend fun addLyricTree(uri: String) = treePermission(uri, true)
    override suspend fun removeLyricTree(uri: String) = treePermission(uri, false)
    private suspend fun treePermission(value: String, add: Boolean) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(value)
        if (!DocumentsContract.isTreeUri(uri)) return@withContext
        try {
            if (add) resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            else resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The grant was revoked or the picker offered only temporary access.
        }
        lyricTrees.value = persisted()
    }

    suspend fun tracks(): List<Track> {
        if (rows.isEmpty() && state.value !is LocalState.Ready) rescan()
        return (state.value as? LocalState.Ready)?.tracks ?: rows.values.map { it.model() }
    }

    suspend fun album(id: Long): Outcome<AlbumDetail> {
        val found = tracks().filter { it.album.id == id }
        val album = found.firstOrNull()?.album ?: return unsupported
        return Outcome.Success(AlbumDetail(album, found.flatMap { it.artists }.distinct(), null, null, found))
    }

    suspend fun artist(id: Long): Outcome<ArtistDetail> {
        val songs = tracks().filter { track -> track.artists.any { it.id == id } }
        val artist = songs.firstOrNull()?.artists?.first { it.id == id } ?: return unsupported
        val albums = songs.groupBy { it.album.id }.values.map { AlbumBrief(it.first().album, null, it.size) }
        return Outcome.Success(ArtistDetail(artist, null, null, songs, albums.size, musicCount = songs.size, albums = albums))
    }

    private suspend fun find(id: Long): AudioRow? {
        if (rows.isEmpty() && state.value !is LocalState.Ready) rescan()
        return rows[id]
    }

    private fun companionFile(row: AudioRow, match: (String) -> Boolean): Uri? {
        for (grant in lyricTrees.value) {
            val tree = Uri.parse(grant)
            val root = DocumentsContract.getTreeDocumentId(tree)
            val volume = root.substringBefore(':')
            val base = if (volume == "primary") "/storage/emulated/${android.os.Process.myUid() / 100000}" else "/storage/$volume"
            val path = row.path.removePrefix(base).trim('/')
            if (path.split('/').any { it == ".." }) continue
            val parent = "$volume:$path"
            if (parent != root && !parent.startsWith(root.trimEnd('/') + "/") && !root.endsWith(':')) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val names = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            try {
                resolver.query(children, names, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (match(cursor.getString(1).orEmpty())) return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                    }
                }
            } catch (_: Exception) { continue }
        }
        return null
    }

    suspend fun lyrics(id: Long): Lyrics = withContext(Dispatchers.IO) {
        val row = find(id) ?: return@withContext parseLrc("")
        val embedded = runCatching { resolver.openInputStream(Uri.parse(row.uri))?.use { it.embeddedLyrics() } }.getOrNull()
        val text = embedded?.takeIf(String::isNotBlank) ?: runCatching {
            companionFile(row, row::lyricMatches)?.let { uri ->
                resolver.openInputStream(uri)?.use { it.limited(524288)?.decodeToString()?.removePrefix("\uFEFF") }
            }
        }.getOrNull().orEmpty()
        val parsed = parseLrc(text)
        if (parsed.lines.isNotEmpty() || text.isBlank() || parsed.isPureMusic) parsed
        else parsed.copy(lines = listOf(LyricLine(0, row.duration, text.trim(), null)))
    }

    override suspend fun artwork(trackId: Long, sizePx: Int): ByteArray? = withContext(Dispatchers.IO) {
        val row = find(trackId) ?: return@withContext null
        val data = runCatching {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(context, Uri.parse(row.uri))
                reader.embeddedPicture
            } finally { reader.release() }
        }.getOrNull() ?: runCatching {
            val uri = companionFile(row) { it.lowercase() in coverNames }
            val file = File(row.path).listFiles()?.firstOrNull { it.name.lowercase() in coverNames && it.canRead() }
            (if (uri != null) resolver.openInputStream(uri) else file?.inputStream())?.use { it.limited(12 * 1024 * 1024) }
        }.getOrNull() ?: return@withContext null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        options.inJustDecodeBounds = false
        val target = sizePx.coerceIn(64, 2048)
        while (minOf(options.outWidth, options.outHeight) / options.inSampleSize >= target * 2) {
            options.inSampleSize = options.inSampleSize * 2
        }
        if (options.outWidth.toLong() * options.outHeight / options.inSampleSize / options.inSampleSize > 16_000_000) return@withContext null
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: return@withContext null
        try {
            ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, this) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun InputStream.limited(max: Int): ByteArray? {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = read(buffer)
            if (n < 0) return bytes.toByteArray()
            if (bytes.size() + n > max) return null
            bytes.write(buffer, 0, n)
        }
    }

    private companion object {
        val coverNames = setOf("cover.jpg", "cover.jpeg", "cover.png", "folder.jpg", "folder.jpeg", "folder.png")
    }
}
