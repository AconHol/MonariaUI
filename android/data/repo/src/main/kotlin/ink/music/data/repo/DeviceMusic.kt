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
import android.util.Size
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.LocalLibrary
import ink.music.core.model.*
import ink.music.data.cloud.parseLrc
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
internal class DeviceMusic @Inject constructor(
    @ApplicationContext private val context: Context, private val settings: SettingsStorage,
    @BackendScope private val scope: CoroutineScope, private val lyricIndex: DeviceLyricsDao? = null,
) : LocalLibrary {
    private val resolver = context.contentResolver
    private val audio = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    private val lock = Mutex()
    private val prefs = context.getSharedPreferences("local_music", Context.MODE_PRIVATE)
    override val state = MutableStateFlow<LocalState>(LocalState.NeedsPermission)
    override val folders = MutableStateFlow(emptyList<LocalFolder>())
    override val lyricTrees = MutableStateFlow(persisted())
    @Volatile private var rows = emptyMap<Long, AudioRow>()
    /** Songs without any picture, so that a list does not look for it each time. */
    private val bare = ConcurrentHashMap.newKeySet<Long>()
    private val index = TagIndex(File(context.filesDir, "local_tags.json"))
    /** The songs the system does not list (see [UnlistedSongs]), as they were found the last time. */
    private val unlisted = UnlistedSongs(context, File(context.filesDir, "local_unlisted.json"))
    private var reading: Job? = null
    /** For the search in lyrics: how many songs had their lyrics read since the last scan, null when all are. */
    val lyricsRead = MutableStateFlow<Int?>(0)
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
        lyricsRead.value = null
    }

    override suspend fun rescan() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!permission()) return@withLock denied()
            index.load()
            val previous = rows.values.toList()
            val minSec = settings.current().localMinSec
            val excluded = prefs.getStringSet("excluded", null).orEmpty()
            state.value = LocalState.Scanning(0)
            try {
                if (!observing) {
                    resolver.registerContentObserver(audio, true, observer)
                    observing = true
                }
                val listed = queryAudio()
                bare.clear()
                show(listed + unlisted.beside(listed, lyricTrees.value), minSec, excluded)
                readTags()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                denied()
            } catch (_: RuntimeException) {
                // A volume can disappear during a cursor read. Retain the last complete snapshot.
                if (reading?.isActive != true) lyricsRead.value = null
            } finally {
                if (state.value is LocalState.Scanning) state.value = previous.ready(minSec, excluded)
            }
        }
    }

    private fun show(found: List<AudioRow>, minSec: Int, excluded: Set<String>) {
        val scanned = found.map { it.copy(tags = index.of(it)) }.withAlbums()
        rows = scanned.associateBy { -it.id }
        folders.value = scanned.groupingBy { it.path }.eachCount().toSortedMap().map { (path, count) ->
            LocalFolder(path, count, path in excluded)
        }
        state.value = scanned.ready(minSec, excluded)
    }

    private fun List<AudioRow>.ready(minSec: Int, excluded: Set<String>) = included(minSec, excluded).let { tracks ->
        val byId = associateBy { -it.id }
        LocalState.Ready(tracks, tracks.associate { it.id to byId.getValue(it.id).info() })
    }

    /**
     * A while after the scan: looks for songs the system does not list, then reads the tags of the files that are new or
     * have changed, and shows them as they come.
     */
    private fun readTags(afterMs: Long = 1_500) {
        reading?.cancel()
        fun todo() = rows.values.filter { it.tags == null || index.outdated(it) }
        lyricsRead.value = 0
        reading = scope.launch(Dispatchers.IO) {
            delay(afterMs)
            if (unlisted.possible(lyricTrees.value) && unlisted.look(lyricTrees.value)) lock.withLock {
                val listed = rows.values.filterNot(unlisted::found)
                if (state.value is LocalState.Ready) show(listed + unlisted.beside(listed, lyricTrees.value),
                    settings.current().localMinSec, prefs.getStringSet("excluded", null).orEmpty())
            }
            val todo = todo()
            if (todo.isNotEmpty()) try {
                for ((i, row) in todo.withIndex()) {
                    ensureActive()
                    index.put(row, tagsOf(row)?.stored() ?: StoredTags())
                    if (i % 250 == 249) showTags()
                }
                showTags()
            } finally { index.save(rows.values.mapTo(HashSet()) { it.id }) }
            cacheIo { readLyrics() }
            lyricsRead.value = null
        }
    }

    /** The lyrics of the songs that are new, or that have changed with a file of theirs, for [SongsByLyrics]. */
    private suspend fun readLyrics() {
        val kept = lyricIndex?.stamps()?.associate { it.song to it.stamp } ?: return
        val beside = HashMap<String, LyricFolder>()
        var read = 0
        for (row in rows.values.toList()) {
            currentCoroutineContext().ensureActive()
            val files = beside.getOrPut(row.path) { LyricFolder(row.path) }.of(row)
            // (the 2 is for what an older system could not simplify)
            val stamp = "${if (Build.VERSION.SDK_INT >= 29) 2 else 1}|${row.size}:${row.modified}" + files.joinToString("") { "|${it.name}:${it.modified}" }
            if (kept[-row.id] == stamp) continue
            lyricIndex.put(DeviceLyrics(-row.id, stamp, LyricWords.plain(lyrics(row, files))))
            if (++read % 20 == 0) lyricsRead.value = read
        }
        kept.keys.filter { it !in rows }.chunked(500).forEach { lyricIndex.delete(it) }
    }

    private class Beside(val name: String, val modified: Long, val open: () -> InputStream?)

    /** The lyric files of one folder, looked up once for all its songs. */
    private inner class LyricFolder(path: String) {
        private fun List<Beside>.byName() = groupBy { it.name.substringBeforeLast('.').lowercase() }
            .mapValues { (_, files) -> files.sortedBy { AudioRow.lyricKind(it.name) } }
        private val documents = documents(path).filter { AudioRow.lyricKind(it.name) != null }.map { Beside(it.name, it.modified) { resolver.openInputStream(it.uri) } }.byName()
        private val plain by lazy { File(path).listFiles { _, name -> AudioRow.lyricKind(name) != null }.orEmpty().map { Beside(it.name, it.lastModified()) { if (it.canRead()) it.inputStream() else null } }.byName() }
        fun of(row: AudioRow): List<Beside> = documents[row.lyricName] ?: plain[row.lyricName].orEmpty()
    }

    /** The lines of these songs as they are in the files now. */
    suspend fun lyricLines(ids: List<Long>): Map<Long, List<String>> = withContext(Dispatchers.IO) {
        val beside = HashMap<String, LyricFolder>()
        ids.mapNotNull { rows[it] }.associate { row -> -row.id to LyricWords.linesOf(lyrics(row, beside.getOrPut(row.path) { LyricFolder(row.path) }.of(row))) }
    }

    private suspend fun showTags() = lock.withLock {
        rows = rows.values.map { row -> index.of(row).let { if (it === row.tags) row else row.copy(tags = it) } }.withAlbums().associateBy { -it.id }
        if (state.value is LocalState.Ready) state.value = rows.values.toList()
            .ready(settings.current().localMinSec, prefs.getStringSet("excluded", null).orEmpty())
    }

    private fun tagsOf(row: AudioRow): AudioTags? = runCatching {
        resolver.openFileDescriptor(Uri.parse(row.uri), "r")?.use { opened -> FileInputStream(opened.fileDescriptor).channel.use(::readTags) }
    }.getOrNull()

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
                result.add(AudioRow(id, ContentUris.withAppendedId(audio, id).toString(), folder, name, duration,
                    text("title"), text("album"), number("album_id"), text("artist"), number("artist_id"), text("mime_type"),
                    number("bitrate"), number("samplerate"), number("bits_per_sample").toInt(),
                    text("album_artist"), text("composer"), text("genre"), number("year").toInt(),
                    // (before Android 11 the disc is in the thousands of the track)
                    text("cd_track_number")?.substringBefore('/')?.toIntOrNull() ?: (number("track") % 1000).toInt(),
                    text("disc_number")?.substringBefore('/')?.toIntOrNull() ?: (number("track") / 1000).toInt(),
                    number("_size"), number("date_modified"), number("date_added") * 1000))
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
        bare.clear()
        lock.withLock { if (state.value is LocalState.Ready) readTags(0) }
    }

    suspend fun tracks(): List<Track> {
        if (rows.isEmpty() && state.value !is LocalState.Ready) rescan()
        return (state.value as? LocalState.Ready)?.tracks ?: rows.values.map { it.model() }
    }

    suspend fun album(id: Long): Outcome<AlbumDetail> {
        val found = tracks().filter { it.album.id == id }.inAlbumOrder { rows[it]?.info() }
        val album = found.firstOrNull()?.album ?: return unsupported
        val about = found.mapNotNull { rows[it.id]?.info() }
        val by = about.firstNotNullOfOrNull { it.albumArtist }?.let { splitArtists(it).map { name -> ArtistRef(artistId(name), name) } }
        // "2023 · 流行": the years and the kinds its songs have
        val years = about.mapNotNull { it.year }.let { y -> if (y.isEmpty()) null else if (y.min() == y.max()) "${y.min()}" else "${y.min()}–${y.max()}" }
        val text = (listOfNotNull(years) + about.flatMap { it.genres }.distinct().take(3)).joinToString(" · ").ifEmpty { null }
        return Outcome.Success(AlbumDetail(album, by ?: found.flatMap { it.artists }.distinct(), null, text, found))
    }

    suspend fun artist(wanted: Long): Outcome<ArtistDetail> {
        // a list saved before the artists had ids of their own holds MediaStore's
        val id = if (wanted > -LOCAL_ARTISTS) rows.values.firstOrNull { it.artistId == -wanted }?.model()?.artists?.first()?.id ?: wanted else wanted
        val songs = tracks().filter { track -> track.artists.any { it.id == id } }
        val artist = songs.firstOrNull()?.artists?.first { it.id == id } ?: return unsupported
        // the newest first, as on the platforms
        val albums = songs.groupBy { it.album.id }.values.sortedByDescending { of -> of.firstNotNullOfOrNull { rows[it.id]?.info()?.date }.orEmpty() }
            .map { AlbumBrief(it.first().album, null, it.size) }
        return Outcome.Success(ArtistDetail(artist, null, null, songs, albums.size, musicCount = songs.size, albums = albums))
    }

    private suspend fun find(id: Long): AudioRow? {
        if (rows.isEmpty() && state.value !is LocalState.Ready) rescan()
        return rows[id]
    }

    /** The files beside a song that [match] gives a place, in the order of the places. */
    private fun companionFiles(row: AudioRow, match: (String) -> Int?): List<Uri> =
        documents(row.path).mapNotNull { file -> match(file.name)?.let { it to file.uri } }.sortedBy { it.first }.map { it.second }

    private class Document(val name: String, val modified: Long, val uri: Uri)

    /** The files of a folder, as far as it was granted. */
    private fun documents(folder: String): List<Document> {
        for (grant in lyricTrees.value) {
            val tree = Uri.parse(grant)
            val root = DocumentsContract.getTreeDocumentId(tree)
            val volume = root.substringBefore(':')
            val path = folder.removePrefix(volumePath(volume)).trim('/')
            if (path.split('/').any { it == ".." }) continue
            val parent = "$volume:$path"
            if (parent != root && !parent.startsWith(root.trimEnd('/') + "/") && !root.endsWith(':')) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val names = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val found = ArrayList<Document>()
            try {
                resolver.query(children, names, null, null, null)?.use { cursor ->
                    val time = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    while (cursor.moveToNext())
                        found += Document(cursor.getString(1).orEmpty(), if (time >= 0) cursor.getLong(time) else 0, DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)))
                }
            } catch (_: Exception) { continue }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    suspend fun lyrics(id: Long): Lyrics = withContext(Dispatchers.IO) {
        val row = find(id) ?: return@withContext parseLrc("")
        lyrics(row, companionFiles(row, row::lyricMatch).map { uri -> Beside("", 0) { resolver.openInputStream(uri) } }
            // (before Android 13 they can be read without a folder being granted)
            .ifEmpty { row.lyricNames().map { File(row.path, it) }.map { file -> Beside("", 0) { if (file.canRead()) file.inputStream() else null } } })
    }

    private fun lyrics(row: AudioRow, files: List<Beside>): Lyrics {
        val beside = files.mapNotNull { file -> runCatching { file.open()?.use { it.limited(LYRIC_BYTES) }?.let(::lyricText) }.getOrNull() }
        val best = bestLyrics(tagsOf(row)?.lyrics.orEmpty() + beside, row.length) ?: parseLrc("")
        val info = row.info()
        val credits = listOf("作词" to info.lyricist, "作曲" to info.composer, "编曲" to info.arranger).mapNotNull { (what, who) -> who?.let { "$what：$it" } }
        return if (best.credits.isEmpty()) best.copy(credits = credits) else best
    }

    /** The name of a file the user picked, and its text. */
    suspend fun lyricFile(uri: String): Pair<String,String>? = withContext(Dispatchers.IO) { runCatching {
        val from = Uri.parse(uri)
        val name = resolver.query(from, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        resolver.openInputStream(from)?.use { it.limited(LYRIC_BYTES) }?.let(::lyricText)?.let { (name ?: from.lastPathSegment.orEmpty()) to it }
    }.getOrNull() }

    override suspend fun artwork(trackId: Long, sizePx: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (trackId in bare) return@withContext null
        val row = find(trackId) ?: return@withContext null
        val px = sizePx.coerceIn(64, 2048)
        val found = embedded(row, px) ?: beside(row, px) ?: fromSystem(row, px) ?: fromAlbum(row, px)
        if (found == null) bare.add(trackId)
        try {
            found?.let { ByteArrayOutputStream().apply { it.compress(Bitmap.CompressFormat.JPEG, 90, this) }.toByteArray() }
        } finally { found?.recycle() }
    }

    /** In the file: read by ourselves, for the system knows only some of the formats, then by the system. */
    private fun embedded(row: AudioRow, px: Int): Bitmap? = runCatching {
        resolver.openFileDescriptor(Uri.parse(row.uri), "r")?.use { opened -> FileInputStream(opened.fileDescriptor).channel.use { channel ->
            Pictures().also { readTags(channel, it) }.inOrder().firstNotNullOfOrNull { shrunk(it, px) }
        } }
    }.getOrNull() ?: runCatching {
        val reader = MediaMetadataRetriever()
        try { reader.setDataSource(context, Uri.parse(row.uri)); reader.embeddedPicture } finally { reader.release() }?.let { shrunk(it, px) }
    }.getOrNull()

    /** An image next to the song, as far as the app may see it: of the song's name, or one that names itself a cover. */
    private fun beside(row: AudioRow, px: Int): Bitmap? {
        val open = companionFiles(row, row::coverMatch).map { uri -> { resolver.openInputStream(uri) } } +
            File(row.path).listFiles().orEmpty().mapNotNull { file -> row.coverMatch(file.name)?.let { it to file } }.sortedBy { it.first }.map { (_, file) -> { file.inputStream() } }
        return open.firstNotNullOfOrNull { image -> runCatching { image()?.use { it.limited(MAX_BLOCK) }?.let { shrunk(it, px) } }.getOrNull() }
    }

    /** The system may see the images in the song's folder where the app may not. */
    private fun fromSystem(row: AudioRow, px: Int): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) resolver.loadThumbnail(Uri.parse(row.uri), Size(px, px), null)
        else resolver.openInputStream(ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), row.albumId))?.use { it.limited(MAX_BLOCK) }?.let { shrunk(it, px) }
    }.getOrNull()

    /** Often only some of an album's songs bring the picture. */
    private fun fromAlbum(row: AudioRow, px: Int): Bitmap? {
        if (!row.hasAlbum) return null
        val album = row.model().album.id
        return rows.values.asSequence().filter { it.id != row.id && it.path == row.path && -it.id !in bare && it.hasAlbum && it.model().album.id == album }
            .take(6).firstNotNullOfOrNull { embedded(it, px) }
    }

    private fun shrunk(data: ByteArray, px: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        while (minOf(options.outWidth, options.outHeight) / options.inSampleSize >= px * 2 ||
            options.outWidth.toLong() * options.outHeight / options.inSampleSize / options.inSampleSize > 16_000_000) options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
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
        const val LYRIC_BYTES = 1 shl 20
    }
}
