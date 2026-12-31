package ink.music.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import ink.music.core.contract.PlaybackController
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// ---------- the punched paper heard as a music box. Silent until asked. ----------

/** [again]: the row before had the same song, so it only rings on, softer. */
internal class Note(val at: Float, val pitch: Int, val again: Boolean)

private const val LEAD = .12f
internal const val ROW = .21f

/**
 * The rows of the paper in turn, the tracks sounding together, each its own note (a week's worth of them, then from the first
 * again: a month has more tracks than notes); one day ([only]) alone: a note for each song. Of a year, the days with more in them.
 */
internal fun tune(p: Punched, only: Int): List<Note> {
    val rung = HashMap<Pair<Int, Int>, Boolean>()          // row and pitch: only ringing on
    p.days.forEachIndexed { d, holes ->
        if (only >= 0 && d != only) return@forEachIndexed
        val songs = holes.map(Punch::track).distinct()
        for (h in holes) if (h.size == 0 || h.size > 2) for (k in 0 until h.rows)
            rung.merge(h.row + k to (if (only < 0) d % SCALE.size else songs.indexOf(h.track) % SCALE.size), k > 0) { a, b -> a && b }
    }
    return rung.map { (at, again) -> Note(LEAD + at.first * ROW, at.second, again) }.sortedWith(compareBy(Note::at, Note::pitch))
}

internal const val BOX_RATE = 32_000
private const val TAIL = 1.5f
private val SCALE = intArrayOf(0, 2, 4, 7, 9, 12, 14)        // from the first day to the last upwards: five notes and their octaves, nothing clashes
private val BASS = floatArrayOf(130.8f, 110f, 87.3f, 98f)

private fun tone(f: Float, seconds: Float, parts: Array<FloatArray>): FloatArray {
    val a = FloatArray((seconds * BOX_RATE).toInt())
    for ((times, loud, fade) in parts) { val w = 2 * PI * f * times / BOX_RATE; for (i in a.indices) a[i] += (loud * exp(-fade * i / BOX_RATE) * sin(w * i)).toFloat() }
    for (i in 0 until min(50, a.size)) a[i] *= i / 50f
    val end = min(1600, a.size); for (i in 0 until end) a[a.size - 1 - i] *= i / end.toFloat()
    return a
}

internal fun render(notes: List<Note>): ShortArray {
    if (notes.isEmpty()) return ShortArray(0)
    val mix = FloatArray(((notes.last().at + TAIL) * BOX_RATE).toInt() + 1)
    fun put(at: Float, a: FloatArray, loud: Float) { val s = (at * BOX_RATE).toInt(); for (i in 0 until min(a.size, mix.size - s)) mix[s + i] += a[i] * loud }
    val high = Array(SCALE.size) { k -> tone(523.25f * 2f.pow(SCALE[k] / 12f), 1.4f, arrayOf(floatArrayOf(1f, .62f, 3.4f), floatArrayOf(3.01f, .1f, 8f), floatArrayOf(5.4f, .05f, 15f))) }
    val low = Array(BASS.size) { k -> tone(BASS[k], 1.5f, arrayOf(floatArrayOf(1f, .6f, 1.8f), floatArrayOf(2f, .22f, 2.6f), floatArrayOf(3f, .07f, 5f))) }
    for (n in notes) put(n.at, high[n.pitch], if (n.again) .2f else .55f)
    for ((i, at) in notes.map(Note::at).distinct().withIndex()) if (i % 4 == 0) put(at, low[i / 4 % low.size], .42f)
    val peak = mix.maxOf { abs(it) }.coerceAtLeast(.01f)
    return ShortArray(mix.size) { (mix[it] / peak * 20_000).toInt().toShort() }
}

/** Plays the paper. The song playing stops for it and goes on afterwards; starting one ends it. */
@Stable
internal class MusicBox(private val scope: CoroutineScope, ctx: Context, private val playback: PlaybackController) {
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    var playing by mutableStateOf(false); private set
    private var row by mutableFloatStateOf(-1f)
    private var job: Job? = null

    /** The row of the paper under the comb; below 0 while silent. */
    fun head(): Float = row

    fun toggle(p: Punched, only: Int) { if (playing) stop() else play(p, only) }
    fun stop() { job?.cancel(); job = null }

    private fun play(p: Punched, only: Int) {
        val notes = tune(p, only); if (notes.isEmpty()) return
        playing = true
        job = scope.launch {
            val was = playback.state.value.isPlaying; var other = false; var track: AudioTrack? = null; var writer: Job? = null
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).setOnAudioFocusChangeListener { if (it < 0) stop() }.build()
            try {
                val pcm = withContext(Dispatchers.Default) { render(notes) }
                if (was) { playback.toggle(); withTimeoutOrNull(1500) { playback.state.first { !it.isPlaying } } }
                audio?.requestAudioFocus(focus)
                val t = AudioTrack.Builder().setAudioAttributes(attributes)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(BOX_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(AudioTrack.getMinBufferSize(BOX_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(16_384)).build()
                track = t; t.play()
                writer = scope.launch(Dispatchers.IO) { var i = 0; while (isActive && i < pcm.size) { val n = t.write(pcm, i, min(2048, pcm.size - i)); if (n <= 0) break; i += n } }
                val end = (notes.last().at - LEAD) / ROW + 1
                var before = -1; var moved = System.nanoTime()
                while (true) {
                    withFrameNanos { }
                    if (playback.state.value.isPlaying) { other = true; break }
                    val head = t.playbackHeadPosition; val at = (head / BOX_RATE.toFloat() - LEAD) / ROW
                    if (head != before) { before = head; moved = System.nanoTime() } else if (System.nanoTime() - moved > 1_500_000_000L) break
                    row = if (at >= end) -1f else at.coerceAtLeast(0f)
                    if (head >= pcm.size - 64) break
                }
            } finally {
                row = -1f; playing = false
                withContext(NonCancellable) {
                    runCatching { track?.setVolume(0f); track?.pause(); track?.flush() }
                    writer?.cancelAndJoin(); runCatching { track?.release() }
                }
                audio?.abandonAudioFocusRequest(focus)
                if (was && !other && !playback.state.value.isPlaying) playback.toggle()
            }
        }
    }
}

@Composable
internal fun rememberMusicBox(): MusicBox {
    val b = LocalBackend.current; val ctx = LocalContext.current.applicationContext; val scope = rememberCoroutineScope()
    val box = remember(b) { MusicBox(scope, ctx, b.playback) }
    DisposableEffect(box) { onDispose { box.stop() } }
    return box
}
