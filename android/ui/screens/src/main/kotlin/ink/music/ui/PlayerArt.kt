package ink.music.ui

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.AppSettings
import ink.music.core.model.Track
import ink.music.core.model.sized
import ink.music.ui.theme.LocalInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The playing song's pictures (and the next one's), held while the app runs, for the player and the mini player.
 *
 * With them the player comes back with its cover already there: its picture made its entrance when it first arrived and
 * never plays it again for the page being opened (it did, each time: the page loads its picture anew). And a change of
 * song has the next picture in hand, so the cover changes once, from one picture to the other (see [rememberArtTrack]).
 *
 * Main thread only.
 */
internal object PlayerArt {
    private class Held(val value: Any, val bytes: Int)
    private val held = object : LruCache<String, Held>(20 shl 20) {
        override fun sizeOf(key: String, value: Held) = value.bytes.coerceAtLeast(1)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val loading = HashMap<String, Deferred<Any?>>()
    /** The sizes covers have been shown at lately (px), the newest last: what the next song's picture is loaded at. */
    private val sizes = LinkedHashSet<Int>()

    fun shownAt(px: Int) { if (sizes.remove(px) or sizes.add(px)) while (sizes.size > 3) sizes.remove(sizes.first()) }
    val shownSizes: List<Int> get() = sizes.toList()

    /** The picture of [url], [px] a side (or a larger one of it in hand). */
    fun picture(url: String, px: Int): coil3.Image? {
        val key = revealKey(url)
        held.get("$px:$key")?.let { return it.value as coil3.Image }
        val larger = sizes.filter { it > px }.sorted().firstOrNull { held.get("$it:$key") != null } ?: return null
        return held.get("$larger:$key")?.value as coil3.Image?
    }
    fun keep(url: String, px: Int, image: coil3.Image) { held.put("$px:" + revealKey(url), Held(image, image.size.toInt())) }

    /** The same picture for the covers a shader prints, and for 冲蚀下落's. */
    fun cover(url: String): CoverInk? = held.get("cover:" + revealKey(url))?.value as CoverInk?
    fun falling(url: String): FallInk? = held.get("fall:" + revealKey(url))?.value as FallInk?

    suspend fun loadPicture(context: Context, url: String, px: Int): coil3.Image? = picture(url, px) ?: load("$px:" + revealKey(url)) {
        val request = coil3.request.ImageRequest.Builder(context).data(secureUrl(url).sized(px)).size(px)
            .scale(coil3.size.Scale.FILL).precision(coil3.size.Precision.INEXACT).build()
        (coil3.SingletonImageLoader.get(context).execute(request) as? coil3.request.SuccessResult)?.image?.let { Held(it, it.size.toInt()) }
    } as coil3.Image?

    suspend fun loadCover(context: Context, url: String): CoverInk? = load("cover:" + revealKey(url), sampleCoverBitmap(url, 384)) {
        loadCoverBitmap(context, url, 1024)
    }.let { it as CoverInk? }

    suspend fun loadFalling(context: Context, url: String): FallInk? = load("fall:" + revealKey(url), sampleCoverBitmap(url, 384)) {
        loadCoverBitmap(context, url, 1024)
    }.let { it as FallInk? }

    private suspend fun load(name: String, sample: android.graphics.Bitmap?, bitmap: suspend () -> android.graphics.Bitmap?): Any? {
        suspend fun made(b: android.graphics.Bitmap): Held = withContext(Dispatchers.IO) {
            val key = name.substringAfter(':')
            Held(if (name.startsWith("fall:")) FallInk(key, b) else CoverInk(key, b), b.allocationByteCount)
        }
        // (sample art is drawn on the spot, by the caller's own dispatcher)
        if (sample != null) return held.get(name)?.value ?: made(sample).also { held.put(name, it) }.value
        return load(name) { bitmap()?.let { made(it) } }
    }

    /** One load at a time for each picture, whoever asks; a page that goes away does not stop it. */
    private suspend fun load(name: String, make: suspend () -> Held?): Any? {
        held.get(name)?.let { return it.value }
        return loading.getOrPut(name) {
            scope.async {
                try { make()?.also { held.put(name, it) }?.value } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                finally { loading.remove(name) }
            }
        }.await()
    }
}

/** Which of [PlayerArt]'s pictures the player's cover is made from: the shader's, 冲蚀下落's or the plain one. */
internal enum class ArtKind { COVER, FALLING, PICTURE }

internal fun AppSettings.artKind(paper: Boolean): ArtKind = when {
    !paper -> ArtKind.PICTURE
    coverDustBorderless && coverDustErosion -> ArtKind.FALLING
    coverDustBorderless || crumbleCovers(false) -> ArtKind.COVER
    else -> ArtKind.PICTURE
}

private suspend fun PlayerArt.loadKind(context: Context, kind: ArtKind, url: String, px: Int): Any? = when (kind) {
    ArtKind.COVER -> loadCover(context, url)
    ArtKind.FALLING -> loadFalling(context, url)
    ArtKind.PICTURE -> loadPicture(context, url, px)
}

private fun PlayerArt.kind(kind: ArtKind, url: String, px: Int): Any? = when (kind) {
    ArtKind.COVER -> cover(url)
    ArtKind.FALLING -> falling(url)
    ArtKind.PICTURE -> picture(url, px)
}

/** How long a cover waits for the next song's picture before it changes without it. */
private const val ART_WAIT_MS = 1_500L

/**
 * The song whose cover to show, [size] a side: [t], as soon as its picture is in hand. Until then the last one stays:
 * the cover used to change to an empty frame first, and to the picture after that, two changes for one song.
 */
@Composable
internal fun rememberArtTrack(t: Track, size: Dp, kind: ArtKind = ArtKind.PICTURE): Track {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }
    val shown = remember { arrayOf(t) }
    var waited by remember { mutableStateOf<String?>(null) }
    val url = t.album.coverUrl
    val ready = url == null || url == waited || shown[0].album.coverUrl?.let(::revealKey) == revealKey(url) ||
        url.startsWith("sample://") && kind == ArtKind.PICTURE || PlayerArt.kind(kind, url, px) != null
    if (ready) shown[0] = t
    LaunchedEffect(url, kind, px) {
        if (url == null || url == waited || PlayerArt.kind(kind, url, px) != null) return@LaunchedEffect
        withTimeoutOrNull(ART_WAIT_MS) { PlayerArt.loadKind(context, kind, url, px) }
        waited = url
    }
    return shown[0]
}

/** Loads the playing song's picture for the player before it is opened, and the next song's before it plays. */
@Composable
internal fun KeepPlayerArt(settings: AppSettings, width: Dp) {
    val context = LocalContext.current.applicationContext
    val ink = LocalInk.current
    val density = LocalDensity.current
    val st by LocalBackend.current.playback.state.collectAsStateWithLifecycle()
    val kind = settings.artKind(ink.isA)
    val now = st.current?.album?.coverUrl
    val next = (st.upNext?.firstOrNull() ?: (st.index + 1)).let(st.queue::getOrNull)?.album?.coverUrl
    // (the framed cover's own size on a phone, see PlayerPage)
    val px = with(density) { minOf(width - 80.dp, 300.dp).roundToPx() }
    LaunchedEffect(now, next, kind, px) {
        suspend fun hold(url: String) {
            if (url.startsWith("sample://")) return
            if (kind != ArtKind.PICTURE) PlayerArt.loadKind(context, kind, url, 0)
            for (size in (PlayerArt.shownSizes + if (ink.isA && kind == ArtKind.PICTURE) listOf(px) else emptyList()).distinct())
                PlayerArt.loadPicture(context, url, size)
        }
        now?.let { hold(it) }
        // (the song itself first)
        delay(1_500)
        next?.takeIf { it != now }?.let { hold(it) }
    }
}
