package ink.music.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/** What [SongLevel] asks about the songs, by the ids of their media items, and tells. All on the playback thread. */
internal interface SongLevels {
    /** How much louder or softer it is to be played now, in dB. */
    fun gain(id: String?): Float
    /** How fast the level follows while a song plays, in dB per second. */
    val pace: Float
    /** To measure it with while it plays; null if there is no need. */
    fun meter(id: String, rate: Int, channels: Int): LoudnessMeter?
    /** What [meter] has by now. [lengthUs]: of the song, 0 if it is not known. */
    fun heard(id: String, meter: LoudnessMeter, lengthUs: Long)
}

/** 音量均衡: every song at its level, from its very first sample to its last. Measures it as it goes by. */
@OptIn(UnstableApi::class)
internal class SongLevel(private val songs: SongLevels) : BaseAudioProcessor() {
    private var id: String? = null
    private var lengthUs = 0L
    private var meter: LoudnessMeter? = null
    private var gain = 0f
    private val window = Timeline.Window()

    override fun onConfigure(inputAudioFormat: AudioFormat) = if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) inputAudioFormat else AudioFormat.NOT_SET

    override fun onFlush(streamMetadata: StreamMetadata) {
        val timeline = streamMetadata.timeline; val uid = streamMetadata.periodUid
        val at = if (uid == null || timeline.isEmpty) C.INDEX_UNSET else timeline.getIndexOfPeriod(uid)
        val next = if (at == C.INDEX_UNSET) null else timeline.getWindow(timeline.getPeriod(at, Timeline.Period()).windowIndex, window).mediaItem.mediaId
        if (next != id) {
            tell()
            id = next; lengthUs = 0
            meter = next?.let { songs.meter(it, inputAudioFormat.sampleRate, inputAudioFormat.channelCount) }
        }
        if (next != null && window.durationUs != C.TIME_UNSET) lengthUs = window.durationUs
        meter?.start(streamMetadata.positionOffsetUs * inputAudioFormat.sampleRate / 1_000_000)
        gain = songs.gain(id)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val from = inputBuffer.order(ByteOrder.nativeOrder())
        if (!from.hasRemaining()) return
        meter?.add(from)
        val out = replaceOutputBuffer(from.remaining())
        val to = songs.gain(id)
        if (gain != to) {
            val channels = inputAudioFormat.channelCount
            while (gain != to && from.hasRemaining()) {
                val frames = minOf(STRETCH, from.remaining() / (4 * channels))
                val step = songs.pace * frames / inputAudioFormat.sampleRate
                val before = factor(gain)
                gain = if (to > gain) minOf(gain + step, to) else maxOf(gain - step, to)
                val after = factor(gain)
                for (f in 1..frames) { val now = before + (after - before) * f / frames; repeat(channels) { out.putFloat(from.getFloat() * now) } }
            }
        }
        if (gain == 0f) out.put(from) else { val now = factor(gain); while (from.hasRemaining()) out.putFloat(from.getFloat() * now) }
        out.flip()
    }

    override fun onQueueEndOfStream() = tell()
    override fun onReset() { tell(); id = null; meter = null }

    private fun tell() { val id = id ?: return; meter?.let { songs.heard(id, it, lengthUs) } }
    private fun factor(db: Float) = 10.0.pow(db / 20.0).toFloat()

    private companion object { const val STRETCH = 32 }
}
