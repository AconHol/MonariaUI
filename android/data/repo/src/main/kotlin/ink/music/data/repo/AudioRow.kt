package ink.music.data.repo

import ink.music.core.model.*
import java.io.InputStream
import java.nio.charset.Charset

internal data class AudioRow(
    val id: Long, val uri: String, val path: String, val filename: String, val duration: Long,
    val title: String?, val album: String?, val albumId: Long, val artist: String?, val artistId: Long,
    val mime: String?, val bitrate: Long, val sampleRate: Long = 0, val bits: Int = 0,
) {
    fun model(): Track {
        fun String?.known() = this?.takeUnless { it.isBlank() || it == "<unknown>" }
        val quality = when {
            sampleRate > 48000 || bits > 16 -> Quality.HIRES
            filename.substringAfterLast('.').lowercase() in lossless || mime in losslessMime -> Quality.LOSSLESS
            bitrate >= 256_000 -> Quality.EXHIGH
            bitrate >= 160_000 -> Quality.HIGHER
            else -> Quality.STANDARD
        }
        val artist = ArtistRef(-artistId.coerceAtLeast(1), artist.known() ?: "未知歌手")
        return Track(-id, title.known() ?: filename.substringBeforeLast('.'), listOf(artist),
            AlbumRef(-albumId.coerceAtLeast(1), album.known() ?: "未知专辑", "monaria-local://art/-$id"),
            duration, Fee.FREE, quality, true, null, ref = uri)
    }

    fun matches(tree: String): Boolean = path == tree || path.startsWith("$tree/")
    fun lyricMatches(name: String) = name.equals(filename.substringBeforeLast('.') + ".lrc", true)

    companion object {
        private val lossless = setOf("flac", "alac", "wav", "ape", "aiff", "aif", "wv")
        private val losslessMime = setOf("audio/flac", "audio/x-flac", "audio/alac", "audio/raw", "audio/x-wav", "audio/wav")
    }
}

internal fun List<AudioRow>.included(minSec: Int, excluded: Set<String>) =
    filter { row -> row.duration >= minSec * 1000L && excluded.none(row::matches) }.map(AudioRow::model).sortedBy(Track::name)

// ID3v2.3/4 unsynchronised lyrics. Limit the tag read even for a malformed size field.
internal fun InputStream.embeddedLyrics(): String? {
    fun readExact(n: Int): ByteArray? {
        val bytes = ByteArray(n)
        var at = 0
        while (at < n) {
            val count = read(bytes, at, n - at)
            if (count <= 0) return null
            at += count
        }
        return bytes
    }
    fun ByteArray.sizeAt(start: Int, syncSafe: Boolean): Int {
        var value = 0
        for (i in start until start + 4) value = (value shl (if (syncSafe) 7 else 8)) or (this[i].toInt() and 255)
        return value
    }
    val header = readExact(10) ?: return null
    if (String(header, 0, 3) != "ID3" || header[3].toInt() !in 3..4) return null
    var left = header.sizeAt(6, true).coerceAtMost(8 * 1024 * 1024)
    while (left >= 10) {
        val frame = readExact(10) ?: break
        val size = frame.sizeAt(4, header[3].toInt() == 4)
        if (size !in 1..left - 10) break
        left -= size + 10
        if (String(frame, 0, 4) == "USLT" && size in 6..524288) {
            val body = readExact(size) ?: break
            val charset: Charset = when (body[0].toInt()) {
                0 -> Charsets.ISO_8859_1
                1 -> Charsets.UTF_16
                2 -> Charsets.UTF_16BE
                else -> Charsets.UTF_8
            }
            return String(body, 4, size - 4, charset).substringAfter('\u0000').trim('\u0000', '\uFEFF')
        }
        var skip = size.toLong()
        while (skip > 0) skip -= this.skip(skip).takeIf { it > 0 } ?: return null
    }
    return null
}
