package ink.music.ui

import android.graphics.Bitmap
import ink.music.core.model.KUGOU_ID_BASE
import ink.music.core.model.Platform
import ink.music.core.model.QQ_ID_BASE
import ink.music.core.model.Track
import ink.music.core.model.platform
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

/**
 * Where a card's lyrics are in which song. The ids of plugin songs and of files belong to this device: [check] tells
 * whether the id still means the same song (null: the platform's own number, the same everywhere).
 */
internal data class LyricCardCue(val trackId: String, val startMs: Long, val check: String? = null) {
    fun songId(): Long? = trackId.takeIf { it.removePrefix("-").let { n -> n.length in 1..19 && n.all { c -> c in '0'..'9' } } }
        ?.toLongOrNull()?.takeIf { it > 0L || it < 0L && check != null }

    fun isValid(): Boolean = songId() != null && startMs in 0L..86_400_000L && (check == null || check.isCardCheck())
}

private fun String.isCardCheck() = length == 8 && all { it in '0'..'9' || it in 'a'..'f' }

/** Kugou songs that came without a number are counted down from the top of its range on each device (CatalogIndex.surrogate). */
internal val Track.numberedByPlatform: Boolean get() = when (platform) {
    Platform.NETEASE, Platform.QQ -> true
    Platform.KUGOU -> id - KUGOU_ID_BASE < QQ_ID_BASE / 2
    else -> false
}

/** Not the length: some plugins only give it once the song is opened. */
internal fun Track.cardCheck(): String = "%08x".format(CRC32().apply { update("$name\u0000$artistText".toByteArray()) }.value)

internal fun Track.cardCue(startMs: Long) = LyricCardCue(id.toString(), startMs, if (numberedByPlatform) null else cardCheck())

/**
 * PNG tEXt chunk. No account ID, lyrics or URLs are stored in the metadata.
 * The image remains an ordinary PNG for apps that do not understand this cue.
 */
internal object LyricCardMetadata {
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    private const val ihdr = 0x49484452
    private const val text = 0x74455874
    private const val idat = 0x49444154
    private const val iend = 0x49454e44
    private const val headerEnd = 33
    private const val scanBudget = 512 * 1024
    private const val key = "MonariaLyrics\u0000"

    fun write(bitmap: Bitmap, out: OutputStream, cue: LyricCardCue): Boolean {
        if (!cue.isValid()) return false
        val png = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)) return false
        return insert(png.toByteArray(), out, cue)
    }

    internal fun insert(png: ByteArray, out: OutputStream, cue: LyricCardCue): Boolean {
        if (!cue.isValid() || png.size <= headerEnd || !signature.indices.all { png[it] == signature[it] }) return false
        val from = if (cue.check == null) "1|netease" else "2|${cue.check}"
        val payload = (key + "$from|${cue.trackId}|${cue.startMs}").toByteArray(Charsets.US_ASCII)
        out.write(png, 0, headerEnd)
        val chunks = DataOutputStream(out)
        chunks.writeInt(payload.size)
        chunks.writeInt(text)
        chunks.write(payload)
        chunks.writeInt(crc(text, payload))
        out.write(png, headerEnd, png.size - headerEnd)
        return true
    }

    /** Only read an image header and small, bounded ancillary chunks. Never decode the selection. */
    fun read(stream: InputStream): LyricCardCue? = try {
        parse(DataInputStream(stream.buffered()))
    } catch (_: IOException) {
        null
    }

    private fun parse(png: DataInputStream): LyricCardCue? {
        val magic = ByteArray(8).also(png::readFully)
        if (!magic.contentEquals(signature) || png.readInt() != 13 || png.readInt() != ihdr) return null
        val header = ByteArray(13).also(png::readFully)
        if (png.readInt() != crc(ihdr, header)) return null
        var cue: LyricCardCue? = null
        var budget = scanBudget
        while (budget >= 12) {
            val size = png.readInt()
            val type = png.readInt()
            if (size < 0) return null
            if (type == idat) return cue
            if (type == iend || size > budget - 12) return null
            budget -= size + 12
            if (type == text && size <= 160) {
                val payload = ByteArray(size).also(png::readFully)
                val check = png.readInt()
                val value = payload.toString(Charsets.US_ASCII)
                if (!value.startsWith(key)) continue
                if (cue != null || crc(type, payload) != check) return null
                val fields = value.removePrefix(key).split('|')
                if (fields.size != 4) return null
                val song = when {
                    fields[0] == "1" && fields[1] == "netease" -> null
                    fields[0] == "2" -> fields[1]
                    else -> return null
                }
                val stamp = fields[3].takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull() ?: return null
                cue = LyricCardCue(fields[2], stamp, song).takeIf { it.isValid() } ?: return null
            } else {
                var remaining = size + 4
                while (remaining > 0) {
                    val skipped = png.skipBytes(remaining)
                    if (skipped == 0) { if (png.read() < 0) return null; remaining-- }
                    else remaining -= skipped
                }
            }
        }
        return null
    }

    private fun crc(type: Int, value: ByteArray): Int = CRC32().apply {
        update(type ushr 24); update(type ushr 16); update(type ushr 8); update(type)
        update(value)
    }.value.toInt()
}
