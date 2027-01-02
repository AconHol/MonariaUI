package ink.music.playback

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import ink.music.core.model.Quality
import ink.music.playback.codec.LosslessExtractors
import ink.music.playback.codec.LosslessRenderer
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finds out how loud a song is before it has been heard: a second, silent player goes to a few places all over it and
 * listens for two seconds at each, which comes within half a decibel of the whole. A song that is all on the phone is then
 * heard in full, as soon as no other one waits for its first figures. One after the other, on the main thread as every
 * player; the work is on a thread of its own.
 *
 * [wanted]: the song still plays or comes next, and its level (true: of the whole of it) is not known. [busy]: the player needs the network for itself.
 * [near]: all of a song is on the phone. [length]: of its file in bytes, -1 if it is not known.
 */
@OptIn(UnstableApi::class, ExperimentalCoroutinesApi::class)
internal class LoudnessScout(private val context: Context, scope: CoroutineScope,
    private val near: (ResolvedAudio) -> Boolean, private val length: (ResolvedAudio) -> Long, private val wanted: (String, Boolean) -> Boolean, private val busy: () -> Boolean, private val found: (String, Loudness) -> Unit) {
    private class Ask(val id: String, val audio: ResolvedAudio, val durationMs: Long)
    private val asked = Channel<Ask>(Channel.UNLIMITED)

    init {
        scope.launch {
            val later = ArrayDeque<Ask>()
            while (true) {
                val whole = if (asked.isEmpty) later.removeFirstOrNull() else null
                val ask = whole ?: asked.receive()
                if (look(ask, whole != null)) later.addLast(ask)
            }
        }
    }

    fun ask(id: String, audio: ResolvedAudio, durationMs: Long) { asked.trySend(Ask(id, audio, durationMs)) }

    /** True if the whole of it is left for later. (A preview that is a part of a longer file is only heard as it plays.) */
    private suspend fun look(ask: Ask, whole: Boolean): Boolean {
        val audio = ask.audio; val near = near(audio)
        if (audio.trial != null || whole && !near) return false
        withTimeoutOrNull(20_000) { while (!near && busy() && wanted(ask.id, whole)) delay(200) }
        if (!wanted(ask.id, whole)) return false
        val ear = Ear()
        val thread = HandlerThread("loudness", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val sink = FineSink(context, Silence(), SongLevel(ear))
        val renderers = RenderersFactory { handler, _, listener, _, _ ->
            arrayOf<Renderer>(LosslessRenderer(handler, listener, sink), MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, handler, listener, sink))
        }
        val player = ExoPlayer.Builder(context, renderers).setPlaybackLooper(thread.looper)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(AHEAD_MS, AHEAD_MS, 0, 0).build()).build()
        try {
            val data = if (near) audio.dataSource else DataSource.Factory { Sips(audio.dataSource.createDataSource(), length(audio)) }
            val item = MediaItem.Builder().setMediaId(ask.id).setUri(audio.uri).setCustomCacheKey(audio.key).build()
            player.setMediaSource(ProgressiveMediaSource.Factory(data, LosslessExtractors()).setContinueLoadingCheckIntervalBytes(32 * 1024).createMediaSource(item))
            player.playWhenReady = true
            suspend fun hear(untilMs: Long) = withTimeoutOrNull(if (whole) 300_000 else 60_000) {
                while (player.playbackState != Player.STATE_ENDED && player.currentPosition < untilMs) {
                    if (player.playerError != null || !wanted(ask.id, whole) || whole && !asked.isEmpty) return@withTimeoutOrNull null
                    delay(20)
                }
            } != null
            val own = Handler(thread.looper).asCoroutineDispatcher()
            suspend fun tell(lengthUs: Long) { withContext(own) { ear.meter?.result(lengthUs) }?.let { found(ask.id, it) } }

            val places = if (audio.quality == Quality.HIRES) 4 else 8   // (ten times the size of an MP3)
            if (!whole && ask.durationMs > places * AT_EACH_MS * 2) {
                for (i in 0 until places) {
                    val from = ask.durationMs * (2 * i + 1) / (2 * places) - AT_EACH_MS / 2
                    player.seekTo(from)
                    if (i == 0) player.prepare()
                    if (!hear(from + AT_EACH_MS)) return false
                }
                tell(0)
                return near
            }
            // (only all of it tells how loud it may be made as well)
            player.prepare()
            if (hear(Long.MAX_VALUE)) tell(player.duration * 1000) else return whole && !asked.isEmpty
            return false
        } finally {
            player.release()
            thread.quitSafely()
        }
    }

    private class Ear : SongLevels {
        var meter: LoudnessMeter? = null
        override fun gain(id: String?) = 0f
        override val pace = 0f
        override fun meter(id: String, rate: Int, channels: Int) = LoudnessMeter(rate, channels).also { meter = it }
        override fun heard(id: String, meter: LoudnessMeter, lengthUs: Long) = Unit
    }

    private companion object { const val AT_EACH_MS = 2_000L; const val AHEAD_MS = 500 }
}

/** An output that nothing is heard of. It plays many times as fast as it should, and no faster, which leaves the phone some time for everything else. */
@OptIn(UnstableApi::class)
internal class Silence : AudioOutputProvider {
    /** (What is still packed has to be decoded first: it would come here as it is.) */
    override fun getFormatSupport(formatConfig: FormatConfig): FormatSupport = if (formatConfig.format.sampleMimeType != MimeTypes.AUDIO_RAW) FormatSupport.UNSUPPORTED
        else FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
    override fun getOutputConfig(formatConfig: FormatConfig): OutputConfig = formatConfig.format.let { format ->
        OutputConfig.Builder().setEncoding(format.pcmEncoding).setSampleRate(format.sampleRate).setChannelMask(Util.getAudioTrackChannelConfig(format.channelCount))
            .setBufferSize(format.sampleRate * Util.getPcmFrameSize(format.pcmEncoding, format.channelCount))
            .setAudioAttributes(formatConfig.audioAttributes).setAudioSessionId(formatConfig.audioSessionId).build()
    }
    override fun getAudioOutput(config: OutputConfig): AudioOutput = Output(config)
    override fun addListener(listener: AudioOutputProvider.Listener) = Unit
    override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
    override fun release() = Unit

    private class Output(config: OutputConfig) : PlainOutput(config) {
        private val frameBytes = Util.getPcmFrameSize(config.encoding, Integer.bitCount(config.channelMask))
        private var written = 0L
        private var played = 0L
        private var playing = false
        private var since = 0L
        /** What it has played by now, in frames. (Media3 waits for an output that has something left to play.) */
        private fun played(): Long {
            val now = SystemClock.elapsedRealtime()
            if (playing) played = minOf(written, played + (now - since) * TIMES * config.sampleRate / 1000)
            since = now
            return played
        }
        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            if (written - played() > config.sampleRate * 2 / 5) return false
            written += buffer.remaining() / frameBytes
            buffer.position(buffer.limit())
            return true
        }
        override fun getPositionUs() = played() * 1_000_000 / config.sampleRate
        override fun flush() { written = 0; played = 0 }
        override fun getBufferSizeInFrames() = config.sampleRate.toLong()
        override fun play() { played(); playing = true }
        override fun pause() { played(); playing = false }
        override fun stop() = Unit
        override fun release() = tell(AudioOutput.Listener::onReleased)
    }
    private companion object { const val TIMES = 20 }
}

/** Asks for a file in pieces, small ones first, so that not much more is sent than is used. [length]: of the file, -1 if it is not known. */
@OptIn(UnstableApi::class)
internal class Sips(private val from: DataSource, private val length: Long) : DataSource {
    private lateinit var spec: DataSpec
    private var at = 0L
    private var end = -1L
    private var left = 0L
    private var size = FIRST

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec; at = dataSpec.position; end = length; size = FIRST
        sip()
        if (end < 0) end = from.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }?.value?.firstOrNull()
            ?.substringAfterLast('/')?.toLongOrNull() ?: throw IOException("It only comes as a whole")
        return end - at
    }

    private fun sip() {
        left = from.open(spec.buildUpon().setPosition(at).setLength(if (end < 0) size else minOf(size, end - at)).build())
        size = minOf(size * 2, LAST)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (at >= end) return C.RESULT_END_OF_INPUT
        if (left <= 0) { from.close(); sip() }
        val n = from.read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (n < 0) throw IOException("It ended early")
        at += n; left -= n
        return n
    }

    override fun getUri(): Uri? = from.uri
    override fun getResponseHeaders(): Map<String, List<String>> = from.responseHeaders
    override fun addTransferListener(transferListener: TransferListener) = from.addTransferListener(transferListener)
    override fun close() = from.close()

    private companion object { const val FIRST = 32L * 1024; const val LAST = 128L * 1024 }
}
