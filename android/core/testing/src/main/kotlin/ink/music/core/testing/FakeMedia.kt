package ink.music.core.testing

import ink.music.core.contract.AudioSources
import ink.music.core.contract.LocalLibrary
import ink.music.core.model.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class FakeLocalLibrary(private val latencyMs: Long, private val minSec: () -> Int) : LocalLibrary {
    override val state = MutableStateFlow<LocalState>(LocalState.NeedsPermission)
    private val paths = listOf("Music/夜航", "Music/山谷", "Music/海岸")
    override val folders = MutableStateFlow(paths.map { LocalFolder(it, 4, false) })
    override val lyricTrees = MutableStateFlow(emptyList<String>())
    private val scanLock = Mutex()
    private val tracks = SampleData.tracks.take(12).mapIndexed { i, track ->
        val id = -(i + 1L)
        track.copy(id = id, fee = Fee.FREE, ref = "content://media/external/audio/media/${-id}",
            album = AlbumRef(-(i / 4 + 1L), paths[i / 4].substringAfter('/'), "monaria-local://art/$id"),
            artists = track.artists.map { it.copy(id = -it.id) })
    }
    private val info = tracks.associate { t ->
        val i = (-t.id - 1).toInt(); val album = i / 4
        t.id to LocalInfo(albumArtist = t.artists.first().name, disc = 1, number = i % 4 + 1, total = 4, date = listOf("2021-06-18", "2018", "2023-11-03")[album],
            genres = listOf(listOf("民谣", "独立"), listOf("古典"), listOf("流行"))[album], composer = t.artists.first().name, lyricist = "林间",
            arranger = "林间".takeIf { i % 3 == 0 }, label = "示例唱片", language = "chi", bpm = 84 + i * 3, gain = ReplayGain(-7.2f + i % 4, .98f, -6.1f, .99f).takeIf { album != 1 },
            codec = "FLAC", sampleRate = if (album == 2) 96_000 else 44_100, bits = if (album == 2) 24 else 16, channels = 2, bitrate = 920_000,
            sizeBytes = t.durationMs * 115, folder = "/storage/emulated/0/" + paths[album], fileName = "%02d %s.flac".format(i % 4 + 1, t.name), addedMs = 1_790_000_000_000 - i * 86_400_000L)
    }
    override suspend fun rescan() = scanLock.withLock {
        state.value = LocalState.Scanning(0)
        delay(latencyMs.coerceAtLeast(1))
        val included = tracks.filterIndexed { i, t ->
            folders.value.none { it.path == paths[i / 4] && it.excluded } && t.durationMs >= minSec() * 1000L
        }.sortedBy { it.name }
        state.value = LocalState.Ready(included, included.associate { it.id to info.getValue(it.id) })
    }
    override suspend fun setFolderExcluded(path: String, excluded: Boolean) {
        folders.update { list -> list.map { if (it.path == path) it.copy(excluded = excluded) else it } }
        rescan()
    }
    override suspend fun addLyricTree(uri: String) = lyricTrees.update { (it + uri).distinct() }
    override suspend fun removeLyricTree(uri: String) = lyricTrees.update { it - uri }
    override suspend fun artwork(trackId: Long, sizePx: Int): ByteArray? {
        if (tracks.none { it.id == trackId }) return null
        val side = sizePx.coerceIn(1, 1024)
        // Grayscale PNG, with a printed disc in the album's shade. Works on Android and the plain JVM.
        val bytes = ByteArrayOutputStream()
        val png = DataOutputStream(bytes)
        png.writeLong(0x89504e470d0a1a0aUL.toLong())
        fun chunk(type: String, data: ByteArray) {
            val tag = type.toByteArray(Charsets.US_ASCII)
            png.writeInt(data.size)
            png.write(tag)
            png.write(data)
            png.writeInt(CRC32().apply { update(tag); update(data) }.value.toInt())
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply { writeInt(side); writeInt(side); write(byteArrayOf(8, 0, 0, 0, 0)) }
        chunk("IHDR", header.toByteArray())
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels).use { stream ->
            val row = ByteArray(side + 1)
            for (y in 0 until side) {
                for (x in 0 until side) {
                    val dx = 2 * x - side
                    val dy = 2 * y - side
                    val radius = dx * dx + dy * dy
                    row[x + 1] = if (radius in side * side / 18..side * side * 2 / 3) (60 - trackId * 4).toByte() else 218.toByte()
                }
                stream.write(row)
            }
        }
        chunk("IDAT", pixels.toByteArray())
        chunk("IEND", byteArrayOf())
        return bytes.toByteArray()
    }
}

/** [changed]: the scripts that can be used are others now. */
internal class FakeAudioSources(private val changed: () -> Unit) : AudioSources {
    private val sample = LxScript("sample", "示例音源", "界面预览", "1.0", "Monaria", null,
        setOf(Platform.NETEASE, Platform.QQ), LxStatus.Ready)
    private val catalog = sample.copy(id = "catalog",name = "示例曲库",platforms = emptySet(),
        type = SourceType.MUSICFREE,methods = setOf("search","getMediaSource","getLyric","getTopLists","getTopListDetail",
            "getRecommendSheetsByTag","getMusicSheetInfo","importMusicSheet"),
        updateUrl = "https://example.invalid/test.js",
        variables = listOf(SourceVariable("url","服务器地址","例如 https://example.invalid"),SourceVariable("username","用户名"),
            SourceVariable("password","密码",secret = true)))
    private val broken = sample.copy(id = "broken",name = "示例音源（失败）",platforms = emptySet(),methods = emptySet(),
        status = LxStatus.Failed("脚本运行出错","ReferenceError: 'config' is not defined"))
    override val scripts = MutableStateFlow(listOf(sample,catalog,broken))
    private val journals = mutableMapOf<String,MutableStateFlow<List<String>>>()
    override fun logs(id: String) = journals.getOrPut(id) { MutableStateFlow(when (id) {
        "broken" -> listOf("20:14:02 info 示例音源（失败） 1.0 (12 KB)","20:14:03 http GET https://example.invalid/config 503 0B 412ms",
            "20:14:03 error ReferenceError: 'config' is not defined\n    at <anonymous> (script:42:7)",
            "20:14:03 error 脚本运行出错: ReferenceError: 'config' is not defined")
        else -> listOf("20:12:40 info 示例音源 1.0 (12 KB)","20:12:41 log loaded","20:12:41 info ready",
            "20:13:05 http POST https://example.invalid/url 200 96B 233ms","20:13:05 musicUrl wy 320k ok")
    }) }
    override suspend fun reload(id: String): Outcome<LxScript> {
        scripts.update { rows -> rows.map { if (it.id == id) it.copy(status = LxStatus.Loading) else it } }
        kotlinx.coroutines.delay(1200)
        scripts.update { rows -> rows.map { if (it.id == id) it.copy(status = LxStatus.Ready,platforms = sample.platforms,methods = sample.methods) else it } }
        return Outcome.Success(scripts.value.first { it.id == id })
    }
    override fun clearLogs(id: String) { logs(id).value = emptyList() }
    override suspend fun update(id: String) = Outcome.Success(scripts.value.first { it.id == id })
    override suspend fun setEnabled(id: String, enabled: Boolean) {
        scripts.update { rows -> rows.map { if (it.id == id) it.copy(enabled = enabled) else it } }
        if (!enabled) activeId.compareAndSet(id,null)
        changed()
    }
    override val activeId = MutableStateFlow<String?>(sample.id)
    private fun add(location: String): Outcome<LxScript> {
        val script = sample.copy(id = UUID.randomUUID().toString(), name = location.substringBefore('?').substringAfterLast('/').ifBlank { "导入音源" })
        scripts.update { it + script }
        activeId.compareAndSet(null, script.id)
        changed()
        return Outcome.Success(script)
    }
    private val filled = mutableMapOf<String,Map<String,String>>()
    override fun variables(id: String) = filled[id].orEmpty()
    override suspend fun setVariables(id: String, values: Map<String,String>) { filled[id] = values }
    override suspend fun importFile(uri: String) = add(uri)
    override suspend fun importUrl(url: String) = add(url)
    override suspend fun setActive(id: String?) {
        activeId.value = id?.takeIf { key -> scripts.value.any { it.id == key && it.available && it.type == SourceType.LX } }
    }
    override suspend fun remove(id: String) {
        scripts.update { list -> list.filterNot { it.id == id } }
        activeId.compareAndSet(id, null)
        changed()
    }
}
