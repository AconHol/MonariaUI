package ink.music.playback.codec

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The decoders in src/main/cpp: Qiny by Evilgodxu (MIT, see NOTICE), changed to give out long APE frames in pieces. */
internal object NativeLossless {
    /** False where the library cannot be loaded: the formats are then left to the decoders of the phone, as before. */
    val available: Boolean by lazy {
        try { System.loadLibrary("monaria_codec"); true } catch (_: UnsatisfiedLinkError) { false } catch (_: SecurityException) { false }
    }

    external fun apeOpen(version: Int, level: Int, flags: Int, rate: Int, channels: Int, bits: Int, blocks: Int): Long
    external fun apeBegin(handle: Long, blocks: Int, skip: Int): Boolean
    external fun apeAppend(handle: Long, data: ByteBuffer, position: Int, size: Int): Boolean
    external fun apePending(handle: Long, target: Int, last: Boolean): Int
    external fun apeDecode(handle: Long, target: Int, last: Boolean, out: ByteBuffer): Int
    external fun apeClose(handle: Long)

    external fun alacOpen(frameLength: Int, bits: Int, pb: Int, mb: Int, kb: Int, channels: Int): Long
    external fun alacDecode(handle: Long, data: ByteBuffer, position: Int, size: Int): Int
    external fun alacWrite(handle: Long, out: ByteBuffer)
    external fun alacClose(handle: Long)
}

/** The PCM encoding that keeps every bit of the original, and its bytes per sample. */
@OptIn(UnstableApi::class)
internal fun encodingOf(bits: Int) = if (bits <= 16) C.ENCODING_PCM_16BIT else if (bits <= 24) C.ENCODING_PCM_24BIT else C.ENCODING_PCM_32BIT
internal fun bytesOf(bits: Int) = if (bits <= 16) 2 else if (bits <= 24) 3 else 4

/** What the header of an APE file says. */
internal class ApeHeader(
    val version: Int, val level: Int, val flags: Int, val rate: Int, val channels: Int, val bits: Int,
    /** Samples per channel in a frame and in the last one. */
    val blocks: Int, val lastBlocks: Int, val frames: Int,
) {
    val total get() = (frames - 1L) * blocks + lastBlocks
    fun timeOf(sample: Long) = sample * 1_000_000 / rate

    fun pack(): ByteArray = ByteBuffer.allocate(36).also { b -> intArrayOf(version, level, flags, rate, channels, bits, blocks, lastBlocks, frames).forEach(b::putInt) }.array()

    companion object {
        fun unpack(data: ByteArray): ApeHeader? = if (data.size != 36) null else ByteBuffer.wrap(data).let { b ->
            ApeHeader(b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt())
        }

        /** Null for the kinds the decoder does not know: before version 3.99, floating point, unusual numbers. */
        fun of(version: Int, header: ByteArray): ApeHeader? {
            val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            fun short(at: Int) = b.getShort(at).toInt() and 0xFFFF
            val out = ApeHeader(version, short(0), short(2), b.getInt(20), short(18), short(16), b.getInt(4), b.getInt(8), b.getInt(12))
            return out.takeIf {
                version >= 3990 && it.level in 1000..5000 && it.level % 1000 == 0 && it.flags and FLOAT == 0 && it.rate in 1..768_000 &&
                    it.channels in 1..8 && it.bits in setOf(8, 16, 24, 32) && it.blocks in 1..MOST_BLOCKS && it.lastBlocks in 1..it.blocks && it.frames in 1..MOST_FRAMES
            }
        }

        private const val FLOAT = 1 shl 12
        private const val MOST_BLOCKS = 73_728 * 16
        private const val MOST_FRAMES = 1 shl 20
    }
}

/** What an MP4 file says about its ALAC track. */
internal class AlacHeader(val frameLength: Int, val bits: Int, val pb: Int, val mb: Int, val kb: Int, val channels: Int, val rate: Int) {
    companion object {
        /** Null for what the decoder does not know. The numbers may stand behind the boxes "frma" and "alac". */
        fun of(data: ByteArray): AlacHeader? {
            var at = 0
            for (box in listOf("frma", "alac")) if (data.size >= at + 12 && String(data, at + 4, 4, Charsets.ISO_8859_1) == box) at += 12
            if (data.size < at + 24) return null
            val b = ByteBuffer.wrap(data, at, 24).slice()
            fun byte(i: Int) = b.get(i).toInt() and 0xFF
            val out = AlacHeader(b.getInt(0), byte(5), byte(6), byte(7), byte(8), byte(9), b.getInt(20))
            return out.takeIf {
                byte(4) == 0 && it.channels in 1..8 && it.frameLength in 1..(1 shl 20) / it.channels && it.bits in setOf(16, 20, 24, 32) &&
                    it.kb in 1..31 && it.rate in 1..768_000
            }
        }
    }
}
