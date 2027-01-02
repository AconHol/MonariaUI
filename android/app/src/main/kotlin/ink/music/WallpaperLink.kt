package ink.music

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import ink.music.core.contract.coverOf
import ink.music.core.contract.LyricsRepository
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.SettingsRepository
import ink.music.core.model.AudioPulse
import ink.music.core.model.LyricFormats
import ink.music.core.model.LyricTuning
import ink.music.core.model.Lyrics
import ink.music.core.model.Outcome
import ink.music.core.model.Track
import ink.music.core.model.sized
import ink.music.ui.translationAt
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lets the live wallpaper Moongate move with the music. While something plays and the wallpaper in use is signed with this
 * app's key and offers [ACTION], Monaria connects to it and sends the song, its cover, its lyrics and how far it is.
 * The wallpaper says what it shows ([WANT]) and whether it can be seen ([VISIBLE]): nothing else is loaded or measured.
 * Everything stays on the phone; no account data is sent.
 */
object WallpaperLink {
    private const val ACTION = "tide.link.MUSIC"
    // To the wallpaper. Every message but PULSE carries the song (Int, changes with the song).
    private const val STATE = 1     // arg1 playing; title, artist, duration, position (at the elapsedRealtime "at"), speed, theme, translation
    private const val PULSE = 2     // arg1 loudness, arg2 bass, both 0..1000; -1 when not known
    private const val COVER = 3     // colors (IntArray: the two main ones), jpeg (ByteArray, when wanted)
    private const val LYRICS = 4    // starts (IntArray, ms), lines, translations (Array<String>, "" for none); empty when there are none
    // From the wallpaper
    private const val VISIBLE = 10  // arg1 1 when it can be seen
    private const val WANT = 11     // arg1: the sum of the WANT_ values it shows
    private const val WANT_PULSE = 1
    private const val WANT_COVER = 2
    private const val WANT_LYRICS = 4

    private const val PULSE_MS = 33L
    private const val RETRY_MS = 15_000L
    private const val LINGER_MS = 4_000L

    private const val COVER_PX = 480

    private data class Now(val song: Int, val title: String, val artist: String, val playing: Boolean, val duration: Long,
                           val position: Long, val at: Long, val speed: Float, val theme: String, val translation: Boolean)

    private val scope = MainScope()
    private var watch: Job? = null
    private var bound = false
    private val remote = MutableStateFlow<Messenger?>(null)
    private val seen = MutableStateFlow(false)
    private val want = MutableStateFlow(0)
    private val inbox = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) { VISIBLE -> seen.value = msg.arg1 == 1; WANT -> want.value = msg.arg1 }
        }
    })

    /** Starts following the music (once; it lives in the app's process, not in an activity). */
    fun follow(ctx: Context, playback: PlaybackController, lyrics: LyricsRepository, settings: SettingsRepository) {
        if (watch != null) return
        val app = ctx.applicationContext
        appContext = app
        val playing = playback.state.map { it.isPlaying }.distinctUntilChanged()
        watch = scope.launch {
            launch {
                playing.collectLatest { on ->
                    // the wallpaper can be chosen, changed or updated while music plays: looked at again now and then
                    while (on) { if (wallpaper(app) == null) unbind(app) else if (!bound) bind(app); delay(RETRY_MS) }
                    delay(LINGER_MS)
                    unbind(app)
                }
            }
            launch {
                val now = combine(playback.state, settings.settings) { st, s ->
                    Now(songOf(st.current), st.current?.name.orEmpty(), st.current?.artistText.orEmpty(), st.isPlaying, st.durationMs,
                        st.positionMs, st.positionAtElapsedMs, st.speed, s.theme.name, s.showTranslation)
                }.distinctUntilChanged()
                combine(remote, now) { r, n -> r to n }.collect { (r, n) -> if (r != null) send(r, state(n)) }
            }
            // the cover and the lyrics, once a song, when the wallpaper comes into sight
            val track = playback.state.map { it.current }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.album?.coverUrl == b?.album?.coverUrl }
            // (with the picture the user chose for it, if any)
            val face = combine(track, settings.covers.pictures) { t, own -> t?.let { song -> own.coverOf(song)?.let { song to it } } }.distinctUntilChanged()
            launch {
                combine(remote, face, want.map { it and WANT_COVER != 0 }.distinctUntilChanged()) { r, f, w -> Triple(r, f, w) }.collectLatest { (r, f, picture) ->
                    val (t, url) = f ?: return@collectLatest
                    if (r == null) return@collectLatest
                    seen.first { it }
                    cover(app, songOf(t), url, picture)?.let { send(r, it) }
                }
            }
            launch {
                val song = combine(track, lyrics.tunings) { t, all -> t?.let { it to (all[it.id] ?: LyricTuning()) } }.distinctUntilChanged()
                combine(remote, song, want.map { it and WANT_LYRICS != 0 }.distinctUntilChanged()) { r, t, w -> r to t.takeIf { w } }.collectLatest { (r, tuned) ->
                    val (t, tuning) = tuned ?: return@collectLatest
                    if (r == null) return@collectLatest
                    seen.first { it }
                    val found = lyrics.cachedLyrics(t.id)?.value ?: (lyrics.lyrics(t) as? Outcome.Success)?.value
                    send(r, words(songOf(t), found?.let { pack(LyricFormats.moved(it, tuning.offsetMs)) } ?: Packed(IntArray(0), emptyArray(), emptyArray())))
                }
            }
            launch {
                combine(remote, seen, playing, want) { r, s, p, w -> r.takeIf { s && p && w and WANT_PULSE != 0 } }.distinctUntilChanged().collectLatest { r ->
                    if (r == null) return@collectLatest
                    AudioPulse.hold()
                    try {
                        withContext(Dispatchers.Default) {
                            while (true) {
                                val p = AudioPulse.read(System.nanoTime())
                                send(r, Message.obtain(null, PULSE, milli(p?.first), milli(p?.second)))
                                delay(PULSE_MS)
                            }
                        }
                    } finally { AudioPulse.drop() }
                }
            }
        }
    }

    private fun milli(v: Float?) = if (v == null) -1 else (v * 1000).toInt()

    private fun songOf(t: Track?) = t?.id.hashCode()

    private fun message(what: Int, song: Int, arg: Int = 0, fill: Bundle.() -> Unit) = Message.obtain(null, what, arg, 0).apply {
        replyTo = inbox
        data = Bundle().apply { putInt("song", song); fill() }
    }

    private fun state(n: Now) = message(STATE, n.song, if (n.playing) 1 else 0) {
        putString("title", n.title); putString("artist", n.artist)
        putLong("duration", n.duration); putLong("position", n.position); putLong("at", n.at); putFloat("speed", n.speed)
        putString("theme", n.theme); putBoolean("translation", n.translation)
    }

    private fun words(song: Int, p: Packed) = message(LYRICS, song) {
        putIntArray("starts", p.starts); putStringArray("lines", p.lines); putStringArray("translations", p.translations)
    }

    internal class Packed(val starts: IntArray, val lines: Array<String>, val translations: Array<String>)

    /** The sung lines in order, each with its translation as the player shows it. Blank lines stay: they clear the one before. */
    internal fun pack(l: Lyrics): Packed {
        val lines = if (l.isPureMusic) emptyList() else l.lines.sortedBy { it.startMs }
        val sorted = l.copy(lines = lines)
        return Packed(IntArray(lines.size) { lines[it].startMs.toInt() }, Array(lines.size) { lines[it].text.trim() },
            Array(lines.size) { sorted.translationAt(it)?.trim().orEmpty() })
    }

    private fun send(to: Messenger, m: Message) { runCatching { to.send(m) } }

    /** The service of the wallpaper in use, if it is one of ours. */
    private fun wallpaper(app: Context): ComponentName? = runCatching {
        val wm = WallpaperManager.getInstance(app)
        val used = listOfNotNull(wm.wallpaperInfo, if (Build.VERSION.SDK_INT >= 34) wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK) else null)
        used.map { it.packageName }.distinct().firstNotNullOfOrNull { pkg ->
            if (app.packageManager.checkSignatures(app.packageName, pkg) != PackageManager.SIGNATURE_MATCH) null
            else app.packageManager.resolveService(Intent(ACTION).setPackage(pkg), 0)?.serviceInfo?.let { ComponentName(it.packageName, it.name) }
        }
    }.getOrNull()

    private fun bind(app: Context) {
        val to = wallpaper(app) ?: return
        // the wallpaper's process is kept by the system already; this must not raise it further
        bound = runCatching { app.bindService(Intent(ACTION).setComponent(to), connection, Context.BIND_AUTO_CREATE or Context.BIND_WAIVE_PRIORITY) }.getOrDefault(false)
        if (!bound) runCatching { app.unbindService(connection) }
    }

    private fun unbind(app: Context) {
        remote.value = null; seen.value = false; want.value = 0
        if (!bound) return
        bound = false
        runCatching { app.unbindService(connection) }
    }

    private lateinit var appContext: Context
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) { remote.value = Messenger(service) }
        override fun onServiceDisconnected(name: ComponentName) { remote.value = null; seen.value = false }
        // the wallpaper app was updated: let go, the next look binds the new one
        override fun onBindingDied(name: ComponentName) { unbind(appContext) }
        override fun onNullBinding(name: ComponentName) { unbind(appContext) }
    }

    private suspend fun cover(app: Context, song: Int, url: String, picture: Boolean): Message? {
        // the size that is needed is asked for, never the full picture; software pixels, to be read here
        val px = if (picture) COVER_PX else 120
        val b = runCatching {
            SingletonImageLoader.get(app).execute(ImageRequest.Builder(app).data(url.sized(px)).size(px).allowHardware(false).build()).image?.toBitmap()
        }.getOrNull() ?: return null
        return withContext(Dispatchers.Default) {
            val colors = mainColors(pixels(Bitmap.createScaledBitmap(b, 40, 40, true)))
            val jpeg = if (picture) ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 86, it) }.toByteArray() else null
            message(COVER, song) { putIntArray("colors", colors); putByteArray("jpeg", jpeg) }
        }
    }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    /**
     * The two colours a cover is remembered by: near-equal pixels are gathered (4 bits a channel), and a gathering counts
     * for its size, more if it is colourful, less if it is nearly black or white. The second is the best one clearly
     * different from the first; a cover of one colour gives that colour twice.
     */
    internal fun mainColors(px: IntArray): IntArray? {
        class Bin { var n = 0; var r = 0L; var g = 0L; var b = 0L }
        val bins = HashMap<Int, Bin>()
        for (c in px) {
            if (Color.alpha(c) < 128) continue
            val key = (Color.red(c) shr 4 shl 8) or (Color.green(c) shr 4 shl 4) or (Color.blue(c) shr 4)
            bins.getOrPut(key) { Bin() }.apply { n++; r += Color.red(c); g += Color.green(c); b += Color.blue(c) }
        }
        if (bins.isEmpty()) return null
        val ranked = bins.values.map { b ->
            val c = Color.rgb((b.r / b.n).toInt(), (b.g / b.n).toInt(), (b.b / b.n).toInt())
            val max = maxOf(Color.red(c), Color.green(c), Color.blue(c)) / 255f
            val min = minOf(Color.red(c), Color.green(c), Color.blue(c)) / 255f
            val light = (max + min) / 2
            c to b.n * (.25f + (max - min) * 2f) * (if (light < .08f || light > .94f) .35f else 1f)
        }.sortedByDescending { it.second }
        val first = ranked[0].first
        return intArrayOf(first, ranked.firstOrNull { apart(it.first, first) > 90 }?.first ?: first)
    }

    private fun apart(a: Int, b: Int) =
        kotlin.math.abs(Color.red(a) - Color.red(b)) + kotlin.math.abs(Color.green(a) - Color.green(b)) + kotlin.math.abs(Color.blue(a) - Color.blue(b))
}
