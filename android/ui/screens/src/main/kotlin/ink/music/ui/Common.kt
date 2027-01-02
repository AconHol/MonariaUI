package ink.music.ui

import androidx.compose.ui.graphics.asAndroidBitmap
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import ink.music.ui.theme.AppleEase
import ink.music.ui.theme.SHEET_IN_MS
import ink.music.ui.theme.SHEET_OUT_MS
import kotlinx.coroutines.flow.first
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.graphics.drawscope.translate
import ink.music.ui.theme.live
import ink.music.ui.theme.Refresh
import ink.music.ui.theme.awaitEntered
import ink.music.ui.theme.EntrancePosition
import ink.music.ui.theme.ListEntranceStagger
import ink.music.ui.theme.LocalListEntranceStagger
import ink.music.ui.theme.inkGather
import ink.music.ui.theme.PictureEase
import coil3.compose.asPainter
import ink.music.ui.theme.PICTURE_MS
import ink.music.ui.theme.inkScatter
import ink.music.ui.theme.LocalPageLoads
import ink.music.ui.theme.LocalPageRefresh
import coil3.toBitmap
import coil3.request.allowHardware
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.ImageShader
import ink.music.ui.theme.InkStyle
import ink.music.ui.theme.Cell
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import ink.music.core.contract.*
import ink.music.core.model.CoverPress
import ink.music.core.model.Outcome
import ink.music.core.model.PlaybackState
import ink.music.core.model.catalogKey
import ink.music.core.model.sized
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.dotFieldBrush
import ink.music.ui.theme.pixelSnapped
import ink.music.ui.theme.LocalInkGlass
import ink.music.ui.theme.LocalMarkPictures
import ink.music.ui.theme.pictureMarker
import ink.music.ui.theme.pictureRect
import ink.music.ui.theme.morphPart
import ink.music.ui.theme.multiplyBlend
import ink.music.ui.theme.rememberMorphPart
import ink.music.ui.theme.rememberPanelPlace
import ink.music.ui.theme.grainFade
import ink.music.ui.theme.LocalPageHidden
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.ScreenVisibility
import ink.music.ui.theme.LocalPanelShade
import ink.music.ui.theme.LocalPictureMarked
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.composed
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.runtime.MutableState
import ink.music.core.model.Track
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.Alignment
import ink.music.ui.theme.panelPlace
import ink.music.ui.theme.simCell
import ink.music.ui.theme.pixelIcon
import kotlinx.coroutines.android.awaitFrame

/** Every contract interface the UI talks to. Built by the app from Hilt-injected instances. */
data class Backend(
    val auth: AuthRepository,
    val user: UserRepository,
    val discover: DiscoverRepository,
    val playlists: PlaylistRepository,
    val catalog: CatalogRepository,
    val search: SearchRepository,
    val lyrics: LyricsRepository,
    val playback: PlaybackController,
    val downloads: DownloadRepository,
    val settings: SettingsRepository,
    val comments: CommentRepository,
    val local: LocalLibrary,      // v16
    val sources: AudioSources,    // v16
    val updates: AppUpdates? = null,
    val record: ink.music.core.contract.ListeningRecord = ink.music.core.contract.NoListeningRecord,
    val usb: ink.music.core.contract.UsbExclusiveOutput = ink.music.core.contract.NoUsbExclusiveOutput,
)

val LocalBackend = staticCompositionLocalOf<Backend> { error("Backend not provided") }

/**
 * The id of the song playing, and nothing else of the playback state: a page that only marks the playing row reads
 * this, so the state's other changes (buffering, playing, a seek, each a new state several times per tap) leave it
 * alone. Reading the whole state, a long playlist recomposed every row on screen each time.
 */
@Composable
fun rememberPlayingId(b: Backend = LocalBackend.current): Long? = rememberPlayingIdState(b).value

@Composable
internal fun rememberPlayingIdState(b: Backend = LocalBackend.current): State<Long?> {
    val ids = remember(b) { b.playback.state.map { it.current?.id }.distinctUntilChanged() }
    return ids.collectAsStateWithLifecycle(b.playback.state.value.current?.id)
}

/** Style for text fields: the theme's own font (serif on A, the pixel font snapped to its grid on C and D). */
@Composable
fun fieldStyle(size: androidx.compose.ui.unit.TextUnit): androidx.compose.ui.text.TextStyle {
    val ink = LocalInk.current
    return pixelSnapped(ts(size, family = ink.textFamily).copy(color = ink.palette.fg), androidx.compose.ui.platform.LocalDensity.current)
}

/**
 * Bottom sheet host: the scrim fades, the panel comes in with the screen's physics (ScreenVisibility) and leaves the
 * same way, so a sheet never pops in or vanishes. The content stays composed while it animates out.
 */
@Composable
fun SheetHost(visible: Boolean, onClose: () -> Unit, scrollable: Boolean = true, content: @Composable () -> Unit) {
    val ink = LocalInk.current
    // above the keyboard when one is up (the app draws edge to edge, so the window does not shrink for it): typing a
    // new playlist's name in the add-to-playlist sheet used to happen behind the keyboard, the field out of sight
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val maxSheet = maxHeight * .88f
        // the scrim keeps time with the panel (same length, same curve)
        androidx.compose.animation.AnimatedVisibility(visible, Modifier.matchParentSize(),
            if (ink.instant) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(SHEET_IN_MS, easing = AppleEase)),
            if (ink.instant) androidx.compose.animation.ExitTransition.None else androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(SHEET_OUT_MS, easing = AppleEase))) {
            Box(Modifier.fillMaxSize().then(if (ink.dither) Modifier.drawBehind { drawRect(checkerBrush(ink.palette.fg, .25f)) } else Modifier.background(Color.Black.copy(alpha = if (ink.isA) 0f else .25f))).tap(onClose))
        }
        ScreenVisibility(visible, Modifier.align(Alignment.BottomCenter), sheet = true) {
            // At most 88% of the screen; longer content scrolls inside. Pulling down once the content is at its top
            // moves the panel with the finger (far enough or flung, it closes; else it settles back). The old drag
            // handler took every vertical drag, so a long list in a sheet (add to playlist) could not scroll at all.
            var drag by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            val closeAt = with(LocalDensity.current) { 96.dp.toPx() }
            val conn = remember(onClose) {
                object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                        if (drag > 0f && available.y < 0f) { val c = maxOf(available.y, -drag); drag += c; return Offset(0f, c) }
                        return Offset.Zero
                    }
                    override fun onPostScroll(consumed: Offset, available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                        if (available.y > 0f && source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) { drag += available.y; return Offset(0f, available.y) }
                        return Offset.Zero
                    }
                    override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                        if (drag <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                        if (drag > closeAt || available.y > 1800f) onClose()
                        else androidx.compose.animation.core.animate(drag, 0f, animationSpec = androidx.compose.animation.core.tween(320, easing = AppleEase)) { v, _ -> drag = v }
                        return available
                    }
                }
            }
            // The panel's own frame (its paper and the line along its top) belongs to the panel, not to what scrolls
            // inside it: a long sheet scrolled carried its top line away with the rows, and pushed past its end it
            // showed the page underneath where the rows had moved up. Drawn over the content's own (the same line in
            // the same place while it is at its top), and nothing inside is drawn past the panel's edges.
            val pal = ink.palette
            Box(Modifier.heightIn(max = maxSheet).graphicsLayer { translationY = drag }
                .nestedScroll(conn)
                .still()
                .background(pal.bg)
                .drawWithContent { drawContent(); drawRect(pal.fg, size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx())) }
                .clipToBounds().then(if (LocalTv.current) Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp) else Modifier)
                // above the navigation bar's three buttons; nothing for the gesture bar, which the content's own margin clears
                .windowInsetsPadding(WindowInsets.tappableElement.only(WindowInsetsSides.Bottom))) {
                Keys(visible, over = true) { if (scrollable) Box(Modifier.verticalScroll(rememberScrollState())) { content() } else content() }
            }
            LaunchedEffect(visible) { if (visible) drag = 0f }
        }
    }
}

/**
 * Drag or tap to seek. While the finger is down, [drag] holds where it will land (0..1) so the bar and the time can
 * follow the finger; the seek happens once, on release (a stream seek per pixel would stutter).
 */
fun Modifier.seekable(drag: MutableState<Float?>, durationMs: Long, onSeek: (Long) -> Unit): Modifier = this
    .pointerInput(durationMs) { detectTapGestures { onSeek((it.x / size.width * durationMs).toLong().coerceIn(0, durationMs)) } }
    .pointerInput(durationMs) {
        detectHorizontalDragGestures(
            onDragStart = { drag.value = (it.x / size.width).coerceIn(0f, 1f) },
            onDragEnd = { drag.value?.let { onSeek((it * durationMs).toLong()) }; drag.value = null },
            onDragCancel = { drag.value = null },
        ) { change, _ -> drag.value = (change.position.x / size.width).coerceIn(0f, 1f); change.consume() }
    }

/**
 * "Artist / Artist · Album" where every name is a link: an artist opens the artist page, the album its album page.
 */
@Composable
fun ArtistAlbumLine(t: Track, size: androidx.compose.ui.unit.TextUnit, color: Color, album: Boolean = true, family: androidx.compose.ui.text.font.FontFamily = InkFonts.sans) {
    val nav = LocalNav.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        t.artists.forEachIndexed { i, a ->
            if (i > 0) Txt(" / ", size, color = color, family = family)
            Txt(a.name, size, color = color, family = family, modifier = Modifier.tap { if (a.id > 0) nav.go(Route.Artist(a.id, a.name)) })
        }
        if (album && t.album.name.isNotBlank()) {
            Txt(" · ", size, color = color, family = family)
            Txt(t.album.name, size, color = color, family = family, modifier = Modifier.weight(1f, fill = false).tap { if (t.album.id > 0) nav.go(Route.Album(t.album.id, t.album.name)) })
        }
    }
}

/**
 * Scroll position indicator for lists (design-spec 8.11), each screen in its own idiom, shown while scrolling and
 * fading after (e-ink: appears and goes without fading): A a thin ink rule at the right edge; C a pixel scrollbar
 * with a dotted track and a solid thumb, like an old desktop; D a column of dots with the lit part as the thumb.
 */
fun Modifier.inkScrollbar(state: androidx.compose.foundation.lazy.LazyListState): Modifier = composed {
    val ink = LocalInk.current; val p = ink.palette
    val active = state.isScrollInProgress
    val alpha by androidx.compose.animation.core.animateFloatAsState(if (active) 1f else 0f,
        if (ink.instant) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(if (active) 160 else 500, delayMillis = if (active) 0 else 800), label = "bar")
    // Every row's measured height is remembered; rows not seen yet count as the median of those seen. Lists mix very
    // tall rows (headers, cover grids) with small ones, and estimating from the rows on screen alone made the thumb
    // jump in length, worst at the top of Home.
    val sizes = remember(state) { HashMap<Int, Int>() }
    val geo by remember(state) { derivedStateOf {
        val info = state.layoutInfo; val total = info.totalItemsCount
        info.visibleItemsInfo.forEach { sizes[it.index] = it.size }
        if (total == 0 || sizes.isEmpty()) return@derivedStateOf null
        val sorted = sizes.values.sorted(); val typical = sorted[sorted.size / 2].toFloat()
        var content = 0f; var above = 0f
        for (i in 0 until total) { val h = sizes[i]?.toFloat() ?: typical; content += h; if (i < state.firstVisibleItemIndex) above += h }
        val view = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
        content += info.beforeContentPadding + info.afterContentPadding
        if (content <= view * 1.05f) null
        else floatArrayOf(((above + state.firstVisibleItemScrollOffset) / (content - view)).coerceIn(0f, 1f), (view / content).coerceIn(.04f, 1f))
    } }
    val g = geo
    val smooth = if (ink.instant) androidx.compose.animation.core.snap<Float>() else androidx.compose.animation.core.tween(140)
    val frac = g?.get(0) ?: 0f       // follows the finger exactly; only the length eases (estimates settle as rows are seen)
    val share by androidx.compose.animation.core.animateFloatAsState(g?.get(1) ?: 1f, smooth, label = "barLen")
    drawWithContent {
        drawContent()
        if (alpha <= 0f || g == null) return@drawWithContent
        val thumb = (this.size.height * share).coerceAtLeast(28.dp.toPx())
        val y = (this.size.height - thumb) * frac
        when {
            ink.isA -> drawRect(p.fg, Offset(this.size.width - 3.dp.toPx(), y), Size(2.dp.toPx(), thumb), alpha = alpha * .7f)
            ink.isC -> {
                val w = 6.dp.toPx(); val x = this.size.width - w - 1.dp.toPx()
                var ty = 0f; while (ty < this.size.height) { drawRect(p.fg, Offset(x + w / 2 - .5.dp.toPx(), ty), Size(1.dp.toPx(), 1.dp.toPx()), alpha = alpha * .5f); ty += 3.dp.toPx() }
                drawRect(p.bg, Offset(x, y), Size(w, thumb), alpha = alpha); drawRect(p.fg, Offset(x, y), Size(w, thumb), alpha = alpha, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                drawRect(p.fg, Offset(x + 2.dp.toPx(), y + thumb / 2 - 2.dp.toPx()), Size(w - 4.dp.toPx(), 1.dp.toPx()), alpha = alpha)
                drawRect(p.fg, Offset(x + 2.dp.toPx(), y + thumb / 2 + 1.dp.toPx()), Size(w - 4.dp.toPx(), 1.dp.toPx()), alpha = alpha)
            }
            else -> {
                val step = 3.dp.toPx(); val x = this.size.width - 3.dp.toPx(); var ty = step / 2
                while (ty < this.size.height) { val on = ty in y..(y + thumb); drawCircle(p.fg, .9.dp.toPx(), Offset(x, ty), alpha = alpha * if (on) 1f else .18f); ty += step }
            }
        }
    }
}

/** A LazyColumn with the screen's scrollbar. */
@Composable
fun InkLazyColumn(modifier: Modifier = Modifier, state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
                  contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(0.dp),
                  refreshable: Boolean = true,
                  content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    val refresh = LocalPageRefresh.current
    val loads = LocalPageLoads.current
    val d = LocalDensity.current
    val pullMax = with(d) { 84.dp.toPx() }; val pullAt = with(d) { 56.dp.toPx() }
    var pull by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var refreshing by remember { mutableStateOf(false) }
    var speed by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }   // px per frame, for motion blur
    val view = androidx.compose.ui.platform.LocalView.current
    val frameHz = remember(view) { (view.display?.refreshRate ?: 60f).coerceAtLeast(30f) }
    val scope = rememberCoroutineScope()
    val conn = remember(refresh, refreshable) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                if (pull > 0f && available.y < 0f) { val c = maxOf(available.y, -pull); pull += c; return Offset(0f, c) }
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                speed = speed * .5f + kotlin.math.abs(consumed.y) * .5f
                // pulled down at the top: the list follows the finger with resistance (pull to refresh)
                if (refresh != null && refreshable && !refreshing && available.y > 0f && source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) {
                    pull = (pull + available.y * .5f).coerceAtMost(pullMax); return Offset(0f, available.y)
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (pull <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                if (pull >= pullAt && refresh != null) {
                    refreshing = true
                    scope.launch {
                        refresh.tick++
                        kotlinx.coroutines.delay(150)
                        kotlinx.coroutines.withTimeoutOrNull(8000) { androidx.compose.runtime.snapshotFlow { loads?.pending ?: 0 }.first { it == 0 } }
                        kotlinx.coroutines.delay(450)
                        refreshing = false
                        androidx.compose.animation.core.animate(pull, 0f, animationSpec = androidx.compose.animation.core.tween(if (ink.instant) 0 else 240)) { v, _ -> pull = v }
                    }
                    androidx.compose.animation.core.animate(pull, pullAt * .8f, animationSpec = androidx.compose.animation.core.tween(if (ink.instant) 0 else 160)) { v, _ -> pull = v }
                } else androidx.compose.animation.core.animate(pull, 0f, animationSpec = androidx.compose.animation.core.tween(if (ink.instant) 0 else 220)) { v, _ -> pull = v }
                return available
            }
        }
    }
    // motion blur (setting): the blur fades back as the scroll slows
    // at an end the content has stopped (the page may still bounce, but that is a short spring, not a smear): the blur
    // goes at once. The fling's last, fastest step used to keep it at full strength through the whole bounce, which
    // made text look bold and blurred while it settled
    if (ink.motionBlur && !ink.instant) LaunchedEffect(Unit) { while (true) {
        androidx.compose.runtime.withFrameNanos { }
        speed = if (!state.canScrollBackward || !state.canScrollForward) 0f else speed * .82f
    } }
    // A: content dissolves into the paper at the top edge once it scrolls under it (the bottom is cut cleanly) (setting 顶部过渡); at rest nothing
    // at the top is touched
    val edge = ink.isA && ink.edgeDissolve
    val bandPx = with(d) { 22.dp.toPx() }
    val fadeDistPx = with(d) { 24.dp.toPx() }
    val edgeBrush = remember(edge, bandPx) { if (edge) edgeMask(bandPx, false) else null }
    val edgeTint = remember(edge, p.bg) { if (edge) ColorFilter.tint(p.bg, BlendMode.SrcIn) else null }
    // pictures arriving while the list moves come in with a quick fade instead of the full morph (see Cover)
    val moving = remember(state) { { state.isScrollInProgress } }
    val stagger = if (ink.isA && ink.inkMorph && !ink.instant) remember(state) { ListEntranceStagger() } else null
    // the motion blur draws the list through a layer of its own; where pictures carry the colour marker (A, true screen)
    // that layer is drawn opaque (the paper inside it) and copied onto the page instead of blended over it: blended,
    // its pictures came out opaque, i.e. gray, for as long as the list moved
    val markedBlur = ink.isA && ink.motionBlur && !ink.instant && !ink.inkOnImages && LocalMarkPictures.current
    val paper = ink.palette.bg
    Box(modifier) {
        androidx.compose.runtime.CompositionLocalProvider(LocalListMoving provides moving, LocalListEntranceStagger provides stagger) {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().inkScrollbar(state)
            .nestedScroll(conn)
            .graphicsLayer {
                translationY = pull
                if (ink.motionBlur && !ink.instant && android.os.Build.VERSION.SDK_INT >= 31) {
                    // like a camera shutter open for a fraction of the frame: only the part of the per-frame travel the eye
                    // can't track is smeared, and never more than a couple of dp (a strong blur reads as smudge, not motion)
                    val travel = speed * 60f / frameHz
                    val r = ((travel - 10.dp.toPx()) * .09f).coerceIn(0f, 2f.dp.toPx())
                    renderEffect = if (r > .6f) androidx.compose.ui.graphics.BlurEffect(.01f, r, androidx.compose.ui.graphics.TileMode.Clamp) else null
                    blendMode = if (markedBlur && r > .6f) androidx.compose.ui.graphics.BlendMode.Src else androidx.compose.ui.graphics.BlendMode.SrcOver
                }
            }
            .then(if (markedBlur) Modifier.drawBehind {
                val travel = speed * 60f / frameHz
                if (((travel - 10.dp.toPx()) * .09f) > .6f) drawRect(paper)
            } else Modifier)
            .then(if (edgeBrush != null && edgeTint != null) Modifier.drawWithContent {
                drawContent()
                val topAmt = if (state.firstVisibleItemIndex > 0) 1f else (state.firstVisibleItemScrollOffset / fadeDistPx).coerceIn(0f, 1f)
                // paper-coloured dots over the content, not holes punched in an offscreen layer: such a layer composited
                // over the page turned the covers' "no toner" marker opaque again (toner on every picture)
                if (topAmt > 0f) drawRect(edgeBrush, Offset.Zero, Size(size.width, bandPx), alpha = topAmt, colorFilter = edgeTint)
            } else Modifier),
            state = state, contentPadding = contentPadding, content = content)
        }
        if (pull > 1f || refreshing) Box(Modifier.align(Alignment.TopCenter).height(with(d) { pull.toDp() }).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val label = when { refreshing -> tx("正在刷新…"); pull >= pullAt -> tx("松开刷新"); else -> tx("下拉刷新") }
            Refresh(label) { Txt(it, 11.sp, color = p.mu, family = if (ink.isA) InkFonts.serif else InkFonts.sans) }
        }
    }
}

private val edgeMasks = HashMap<String, androidx.compose.ui.graphics.ShaderBrush>()
/** A dithered ramp, opaque at the screen edge and clear [band] px in: content under it dissolves dot by dot. */
private fun edgeMask(band: Float, bottom: Boolean): androidx.compose.ui.graphics.ShaderBrush = edgeMasks.getOrPut("${band.toInt()}/$bottom") {
    val h = band.toInt().coerceAtLeast(4); val w = 4
    val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
    val px = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val t = if (bottom) (y + .5f) / h else 1f - (y + .5f) / h          // 1 at the edge
        if (t * t > (bayer[(y % 4) * 4 + x] + .5f) / 16f) android.graphics.Color.BLACK else 0
    }
    val bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
    androidx.compose.ui.graphics.ShaderBrush(androidx.compose.ui.graphics.ImageShader(bmp.asImageBitmap(), androidx.compose.ui.graphics.TileMode.Repeated, androidx.compose.ui.graphics.TileMode.Clamp))
}

/**
 * Two-tone shadow (design-spec 12, setting 二值阴影): a 50% checker of ink dots instead of a gray, so shadows stay in the
 * screen's two colours. Falls back to a soft gray when the setting is off.
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.inkShadow(ink: ink.music.ui.theme.InkStyle, topLeft: Offset, size: Size) {
    if (ink.dither) drawRect(checkerBrush(ink.palette.fg), topLeft, size) else drawRect(Color.Black.copy(alpha = .12f), topLeft, size)
}

private val checkerCache = HashMap<Int, androidx.compose.ui.graphics.ShaderBrush>()
fun checkerBrush(c: Color, density: Float = .5f): androidx.compose.ui.graphics.ShaderBrush = checkerCache.getOrPut(c.hashCode() * 31 + (density * 100).toInt()) {
    val on = android.graphics.Color.argb(255, (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
    val px = if (density >= .5f) intArrayOf(on, 0, 0, on) else intArrayOf(on, 0, 0, 0)
    val bmp = android.graphics.Bitmap.createBitmap(px, 2, 2, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
    androidx.compose.ui.graphics.ShaderBrush(androidx.compose.ui.graphics.ImageShader(bmp, androidx.compose.ui.graphics.TileMode.Repeated, androidx.compose.ui.graphics.TileMode.Repeated))
}

/**
 * Put the keyboard away and drop the text focus (after a search, a send, a "done"). Where the system hands a focus given
 * up to the first thing that takes one (before Android 9, and with keys or a remote instead of touches) that is the text
 * field again, and the keyboard came back with it over the results: there the field keeps its focus, without the keyboard.
 */
@Composable
fun rememberHideKeyboard(): () -> Unit {
    val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val view = androidx.compose.ui.platform.LocalView.current
    return remember(kb, focus, view) { {
        kb?.hide()
        // the platform call as well: Compose's hide() is ignored by some keyboards once focus is moving
        runCatching { view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0) }
        if (android.os.Build.VERSION.SDK_INT >= 28 && view.isInTouchMode) focus.clearFocus(force = true)
    } }
}

/**
 * Lifts a bottom field just enough to sit on the keyboard. The field may already be some way above the window bottom
 * (bottom bars, navigation bar): only the part of the keyboard that would cover it is added, never the full height
 * (which left a gap or pushed it off), and nothing when the keyboard is down.
 */
fun Modifier.aboveKeyboard(): Modifier = composed {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val ime = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(d)
    val view = androidx.compose.ui.platform.LocalView.current
    var gap by remember { androidx.compose.runtime.mutableIntStateOf(0) }   // field bottom to window bottom, keyboard down
    this.onGloballyPositioned { c -> if (ime == 0) gap = (view.rootView.height - c.boundsInWindow().bottom).toInt().coerceAtLeast(0) }
        .padding(bottom = with(d) { (ime - gap).coerceAtLeast(0).toDp() })
}

/** Last successful results in this process, so going back to a page is instant. */
private val memoCache = android.util.LruCache<String, Outcome.Success<*>>(48)
/** Forget everything remembered for the session (account changed). */
fun clearMemo() = memoCache.evictAll()

/** Cache already in the entering page, so its details can use the original local entrance. */
internal data class CachedArrival(val atMs: Long, val fromMemory: Boolean)

/** [checkingCache] is only a pending local lookup, not a known network miss. */
internal data class LoadDisplay<T>(val outcome: Outcome<T>?, val checkingCache: Boolean = false,
                                  val cachedArrival: CachedArrival? = null)

/**
 * Load once per key; null while loading. Memoized and disk results precede the background
 * network refresh, and survive a network failure. Pages with a staged entrance may let cached
 * results arrive after the page transition.
 */
@Composable
fun <T> load(vararg keys: Any?, memo: String? = null, cached: (suspend Backend.() -> T?)? = null, entrance: Boolean = true,
             block: suspend Backend.() -> Outcome<T>): State<Outcome<T>?> {
    val display = loadDisplay(*keys, memo = memo, cached = cached, entrance = entrance, block = block)
    return remember(display) { derivedStateOf { display.value.outcome } }
}

/**
 * With [cacheInEntrance], a memory hit is rendered from the first composition. The page host
 * can briefly await a disk probe, then animate the actual cached content (or the real loading
 * mark on a miss). Revalidation waits for that entrance and never tears down usable content.
 */
@Composable
internal fun <T> loadDisplay(vararg keys: Any?, memo: String? = null, cached: (suspend Backend.() -> T?)? = null,
                             entrance: Boolean = true, cacheInEntrance: Boolean = false,
                             block: suspend Backend.() -> Outcome<T>): State<LoadDisplay<T>> {
    val b = LocalBackend.current
    val tracker = ink.music.ui.theme.LocalPageLoads.current
    val source = if (memo != null) b.settings.settings.collectAsStateWithLifecycle().value.catalogKey else null
    val mk = memo?.let { "$source|$it" + keys.joinToString("|", prefix = "|") }
    @Suppress("UNCHECKED_CAST")
    val first = mk?.let { memoCache.get(it) as? Outcome.Success<T> }
    val tick = LocalPageRefresh.current?.tick ?: 0
    val keyList = keys.toList() + mk
    fun holding() = entrance && tracker != null && !androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { tracker.entered }
    // Stable across recompositions: rows first composed on a later scroll must not replay the entrance.
    val memoArrival = if (cacheInEntrance) remember(keyList, tracker) {
        CachedArrival(android.os.SystemClock.uptimeMillis(), fromMemory = true)
    } else null
    fun initial(value: Outcome.Success<T>?, hold: Boolean): LoadDisplay<T> =
        if (value != null && (!hold || cacheInEntrance)) LoadDisplay(value, cachedArrival = memoArrival.takeIf { hold })
        else LoadDisplay(null, checkingCache = cacheInEntrance && cached != null)
    val shownFirst = initial(first, holding())
    val st = produceState(keyList to shownFirst, *keys, mk, tick) {
        @Suppress("UNCHECKED_CAST")
        val mem = mk?.let { memoCache.get(it) as? Outcome.Success<T> }
        val hold = holding()
        value = keyList to initial(mem, hold)
        var shown = value.second.outcome is Outcome.Success
        var counted = false
        // Cache-first pages only ask PageHost to wait for the local lookup, not the network.
        if (!shown && tracker != null && (if (cacheInEntrance) cached != null else !hold)) {
            tracker.pending++; counted = true
        }
        fun ready() { if (counted) { counted = false; tracker?.let { it.pending-- } } }
        try {
            suspend fun unveil() {
                if (hold) { tracker.awaitEntered(); ink.music.ui.theme.DataRefresh.mark(tracker) }
            }
            if (hold && mem != null && !shown) {
                unveil(); value = keyList to LoadDisplay(mem); shown = true
            }
            if (!shown && cached != null) {
                val disk = try {
                    withContext(Dispatchers.Default) { b.cached() }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) { null }
                if (disk != null) {
                    if (!cacheInEntrance) unveil()
                    else if (tracker?.entered != false) ink.music.ui.theme.DataRefresh.mark(tracker)
                    val arrival = if (cacheInEntrance && hold) {
                        CachedArrival(android.os.SystemClock.uptimeMillis(), fromMemory = false)
                    } else null
                    value = keyList to LoadDisplay(Outcome.Success(disk), cachedArrival = arrival)
                    shown = true; ready()
                }
            }
            if (!shown) value = keyList to LoadDisplay(null)
            if (cacheInEntrance) {
                ready()
                // A cache miss can fetch while the loading animation plays. A hit must stay
                // on screen throughout the entrance, even if revalidation would be instant.
                if (shown && hold) tracker.awaitEntered()
            }
            val r = withContext(Dispatchers.Default) { b.block() }
            if (!shown) unveil()
            if (r is Outcome.Success) {
                if (shown && (value.second.outcome as? Outcome.Success)?.value != r.value) ink.music.ui.theme.DataRefresh.mark(tracker)
                value = keyList to LoadDisplay(r); mk?.let { memoCache.put(it, r) }
            } else if (!shown) value = keyList to LoadDisplay(r)
        } finally { ready() }
    }
    // A key change must not expose the previous route's data before its next producer starts.
    return remember(keyList, shownFirst) { derivedStateOf { st.value.let { (k, v) -> if (k == keyList) v else shownFirst } } }
}

/**
 * Playback position that moves smoothly between player updates (contract: the player only reports changes,
 * the UI interpolates). Read it only where it is drawn, so ticking does not recompose whole pages.
 */
@Composable
fun rememberPosition(state: PlaybackState): State<Long> {
    // the first frame already shows where playback is: starting from the last report (often the song's start)
    // showed 0:00 on a page that had just opened, and on e-ink the page change froze that picture for a whole scan
    val pos = remember { mutableLongStateOf(state.positionNow()) }
    val slow = ink.music.ui.theme.LocalInk.current.eink // e-ink: once a second, every redraw flashes the panel
    LaunchedEffect(state.positionMs, state.positionAtElapsedMs, state.isPlaying, state.speed, slow) {
        while (true) {
            pos.longValue = state.positionNow()
            if (!state.isPlaying) break
            if (slow) kotlinx.coroutines.delay(1000 - (pos.longValue % 1000)) else awaitFrame()
        }
    }
    return pos
}

/** Where playback is right now, from the last report and the time since. */
fun PlaybackState.positionNow(): Long = if (isPlaying)
    (positionMs + ((android.os.SystemClock.elapsedRealtime() - positionAtElapsedMs) * speed).toLong()).let { if (durationMs > 0) it.coerceAtMost(durationMs) else it } else positionMs

/** "1:07" that changes once a second, read in its own small scope (and layer) so ticking never redraws the page. */
@Composable
fun TimeText(pos: State<Long>, size: androidx.compose.ui.unit.TextUnit, color: Color, family: androidx.compose.ui.text.font.FontFamily, modifier: Modifier = Modifier) {
    val sec by remember(pos) { derivedStateOf { pos.value / 1000 } }
    Txt(fmt(sec * 1000), size, color = color, family = family, modifier = modifier.live().graphicsLayer())
}

/**
 * Played fraction in [steps] steps. Progress bars read this in their draw code inside their own layer:
 * with 1000 steps a 4-minute song redraws its bar about four times a second instead of every frame.
 */
@Composable
fun rememberFraction(pos: State<Long>, durationMs: Long, steps: Int = 1000): State<Float> =
    remember(pos, durationMs, steps) { derivedStateOf { ((pos.value.toFloat() / durationMs.coerceAtLeast(1)) * steps).toInt().coerceIn(0, steps) / steps.toFloat() } }

/** Fraction of a lyric line sung, quantized to [steps] so the line recomposes only when it visibly changes. */
@Composable
fun rememberLineProgress(pos: State<Long>, line: ink.music.core.model.LyricLine, steps: Int = 64): Float {
    // no official word timing (or word-by-word off): the current line is simply emphasised as a whole, never faked
    if (line.words.isNullOrEmpty() || !LyricPrefs.wordByWord) return 1f
    val v by remember(pos, line, steps) { derivedStateOf { (line.progress(pos.value) * steps).toInt() / steps.toFloat() } }
    return v
}

fun fmt(ms: Long): String { val s = ms / 1000; return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }

// ---------- icons: the same 24-unit paths as the style samples ----------
object Ic {
    const val quote = "M5 17.5c0-4.6 1.4-7.6 4.6-9.6M5 13.5h4v4H5zM13 17.5c0-4.6 1.4-7.6 4.6-9.6M13 13.5h4v4h-4z"
    const val home = "M4 11 12 4.5l8 6.5M6.5 9.5v10h11v-10"
    const val search = "M10.5 4.5a6 6 0 1 0 0 12 6 6 0 1 0 0-12zM15 15l4.5 4.5"
    const val user = "M12 4.5a3.8 3.8 0 1 0 0 7.6 3.8 3.8 0 1 0 0-7.6zM5 19.5c1.2-3.3 3.8-5 7-5s5.8 1.7 7 5"
    const val play = "M8 5v14l11-7z"
    const val pause = "M7 5h3.6v14H7zM13.4 5H17v14h-3.4z"
    const val stop = "M6.5 6.5h11v11h-11z"
    const val prev = "M6.5 5.5v13M18 5.5 9 12l9 6.5z"
    const val next = "M17.5 5.5v13M6 5.5l9 6.5-9 6.5z"
    const val queue = "M4 6.5h16M4 11.5h16M4 16.5h9M16 14v6l4.5-3z"
    const val heart = "M12 19.5s-7-4.3-7-9.4A3.9 3.9 0 0 1 12 8a3.9 3.9 0 0 1 7 2.1c0 5.1-7 9.4-7 9.4z"
    /** 心动模式: the heart with a heartbeat trace across it (not the same mark as 收藏). */
    const val heartBeat = "M12 19.5s-7-4.3-7-9.4A3.9 3.9 0 0 1 12 8a3.9 3.9 0 0 1 7 2.1c0 5.1-7 9.4-7 9.4zM3 13h4.6l1.4-2.6 2.2 5 1.7-3.4 1 1H21"
    const val chevL = "M14.5 5.5 8 12l6.5 6.5"
    const val chevD = "M5.5 9 12 15.5 18.5 9"
    const val chevR = "M9.5 5.5 16 12l-6.5 6.5"
    const val wave = "M4 10v4M8 7v10M12 4v16M16 8v8M20 10.5v3"
    const val more = "M5 12h.01M12 12h.01M19 12h.01"
    const val gear = "M9.98 5.40 10.40 2.94 13.60 2.94 14.02 5.40 15.24 5.91 17.28 4.46 19.54 6.72 18.09 8.76 18.60 9.98 21.06 10.40 21.06 13.60 18.60 14.02 18.09 15.24 19.54 17.28 17.28 19.54 15.24 18.09 14.02 18.60 13.60 21.06 10.40 21.06 9.98 18.60 8.76 18.09 6.72 19.54 4.46 17.28 5.91 15.24 5.40 14.02 2.94 13.60 2.94 10.40 5.40 9.98 5.91 8.76 4.46 6.72 6.72 4.46 8.76 5.91z M12 9.1a2.9 2.9 0 1 0 0 5.8 2.9 2.9 0 1 0 0-5.8z"   // a cog with eight square teeth (the old rays read as a sun)
    const val loop = "M5 11V9a2.5 2.5 0 0 1 2.5-2.5H18M15.5 4 18 6.5 15.5 9M19 13v2a2.5 2.5 0 0 1-2.5 2.5H6M8.5 20 6 17.5 8.5 15"
    const val one = "M5 11V9a2.5 2.5 0 0 1 2.5-2.5H18M15.5 4 18 6.5 15.5 9M19 13v2a2.5 2.5 0 0 1-2.5 2.5H6M8.5 20 6 17.5 8.5 15M11.2 10.6l1.3-.9v4.6"
    const val shuf = "M4 7.5h3l9 9h4M4 16.5h3l2.6-2.6M13.4 10.1 16 7.5h4M17.5 5 20 7.5 17.5 10M17.5 14l2.5 2.5-2.5 2.5"
    const val download = "M12 4.5v10M7.5 10.5 12 15l4.5-4.5M5 19.5h14"
    const val comment = "M4.5 5.5h15v10h-9l-4 3.5v-3.5h-2z"
    const val awake = "M2 12Q12 2 22 12Q12 22 2 12zM12 10v4"
    const val asleep = "M3 10q9 10 18 0M7 13l-2 3M12 15v3M17 13l2 3"
    const val timer = "M12 6.5a6.5 6.5 0 1 0 0 13 6.5 6.5 0 1 0 0-13zM12 9.5V13l2.5 1.5M9.5 3.5h5"
    const val radio = "M4.5 9h15v10.5h-15zM7.5 9l9-4.5M9 12.5a2 2 0 1 0 0 4 2 2 0 1 0 0-4zM14 13h3M14 16h3"
    const val cloud = "M7.5 18a3.8 3.8 0 0 1-.4-7.6 5.2 5.2 0 0 1 10-.4A4 4 0 0 1 17 18z"
    const val folder = "M3.5 6.5v11.5a1 1 0 0 0 1 1h15a1 1 0 0 0 1-1V9a1 1 0 0 0-1-1h-7.8l-1.9-2.5H4.5a1 1 0 0 0-1 1zM10.8 16.6a1.6 1.6 0 1 1 0-.01M12.4 16.6v-5.4l3.1-.8"
    /** A calendar's days, more ink in some: 听歌时长. */
    const val grains = "M6 5.6a.6 .6 0 1 0 0 1.2.6 .6 0 1 0 0-1.2zM12 4.6a1.6 1.6 0 1 0 0 3.2 1.6 1.6 0 1 0 0-3.2zM18 5.4a.8 .8 0 1 0 0 1.6.8 .8 0 1 0 0-1.6zM6 10.2a1.8 1.8 0 1 0 0 3.6 1.8 1.8 0 1 0 0-3.6zM12 11.4a.6 .6 0 1 0 0 1.2.6 .6 0 1 0 0-1.2zM18 10.4a1.6 1.6 0 1 0 0 3.2 1.6 1.6 0 1 0 0-3.2zM6 17a.8 .8 0 1 0 0 1.6.8 .8 0 1 0 0-1.6zM12 15.9a1.9 1.9 0 1 0 0 3.8 1.9 1.9 0 1 0 0-3.8zM18 17.2a.6 .6 0 1 0 0 1.2.6 .6 0 1 0 0-1.2z"
    const val clock = "M12 4.5a7.5 7.5 0 1 0 0 15 7.5 7.5 0 1 0 0-15zM12 8v4.2l2.8 1.8"
    const val history = "M4.9 9.4a7.5 7.5 0 1 1-.3 4.4M4.6 5v4.5h4.5M12 8v4.2l2.8 1.8"   // a clock turned back
    const val lock = "M6.5 11h11v8.5h-11zM8.5 11V8.3a3.5 3.5 0 0 1 7 0V11M12 14v2.5"
    const val unlock = "M6.5 11h11v8.5h-11zM8.5 11V7.3a3.5 3.5 0 0 1 6.8-1.2"
    const val minus = "M5.5 12h13"
    const val plus = "M12 5.5v13M5.5 12h13"
    const val list = "M5 6.5h2M5 12h2M5 17.5h2M9.5 6.5h9.5M9.5 12h9.5M9.5 17.5h9.5"
    /** Several rows, each with its box. */
    const val pick = "M4.5 4.5h5v5h-5zM4.5 14.5h5v5h-5zM13 7h6.5M13 17h6.5"
    const val sort = "M4 6.5h9.5M4 12h6.5M4 17.5h4M17 5.5v13M13.5 15l3.5 3.5 3.5-3.5"
    /** The orders of a list: by title, by album, by year. */
    const val letter = "M6 19 12 5l6 14M8.4 14h7.2"
    const val disc = "M12 4.5a7.5 7.5 0 1 0 0 15 7.5 7.5 0 1 0 0-15zM12 10a2 2 0 1 0 0 4 2 2 0 1 0 0-4z"
    const val calendar = "M4.5 6.5h15v13h-15zM4.5 10.5h15M8.5 4v4M15.5 4v4"
    const val close = "M6.5 6.5l11 11M17.5 6.5l-11 11"
    const val trash = "M5 7h14M9.5 7V4.5h5V7M7 7l.9 12.5h8.2L17 7"
    const val share = "M12 4.5v10M8 8.5l4-4 4 4M5.5 13v6.5h13V13"
    const val picture = "M4.5 5.5h15v13h-15zM4.5 15.5l4.5-4.5 4.5 4.5 2.5-2.5 3.5 3.5M15 8a1.2 1.2 0 1 0 0 2.4 1.2 1.2 0 1 0 0-2.4z"
    const val undo = "M8.5 5l-4 4 4 4M4.5 9h10a5 5 0 0 1 0 10H9"
    const val locate = "M12 3.5v4M12 16.5v4M3.5 12h4M16.5 12h4M12 8.5a3.5 3.5 0 1 0 0 7 3.5 3.5 0 1 0 0-7z"
    const val output = "M4.5 6.5h15v9h-15zM9 19.5h6M12 15.5v4"
    const val lyrics = "M4.5 6.5h15M4.5 11.5h8M4.5 16.5h6M13.5 19l.6-2.8 4.8-4.8 2.2 2.2-4.8 4.8z"
    const val check = "M5.5 12.5 10 17l8.5-9.5"
    const val mic = "M12 3.5a3 3 0 0 0-3 3V11a3 3 0 0 0 6 0V6.5a3 3 0 0 0-3-3zM6 11a6 6 0 0 0 12 0M12 17v3M8.5 20.5h7"
    const val users = "M9 4.5a3.2 3.2 0 1 0 0 6.4 3.2 3.2 0 1 0 0-6.4zM3.5 19.5c.8-3 2.9-4.6 5.5-4.6s4.7 1.6 5.5 4.6M15.5 5a3 3 0 0 1 0 5.8M17 14.8c1.8.5 3 2 3.5 4.7"
    const val speed = "M4.5 17.5a7.5 7.5 0 1 1 15 0M7.3 13.3l1 1M12 9.5v1.5M12 17l4-4"
    const val translate = "M3.5 5.5h10M8.5 3.5v2M11.5 6.5c-1 4-3.5 6.7-8 8.5M5.5 8c1.2 2.4 3.1 4.3 5.5 5.5M12.5 20l4-9 4 9M14 17h5"
    const val desktopLyrics = "M4.5 5.5h15v10h-15zM8 9h8M8 12h5.5M9 19.5h6M12 15.5v4"
    const val memory = "M12 4.5a7.5 7.5 0 1 1-7.3 5.8M4.5 4.5v5.8h5.8M12 8.5V12l2.5 2"
}

private val pathCache = HashMap<String, Path>()
private fun pathOf(d: String) = pathCache.getOrPut(d) { PathParser().parsePathString(d).toPath() }

enum class IcStyle { Line, Fill, LineFill }

/** Stroke icon on a 24-unit grid. C uses square caps (pixel look), the others round. */
@Composable
fun Icon(d: String, modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = LocalInk.current.palette.fg,
         style: IcStyle = IcStyle.Line, weight: Float = 1.6f) {
    val ink = LocalInk.current
    if (ink.pixelIcons) {
        // C / D: the icon on the screen's pixel grid, cell for cell like the pixel font (settings: 图标风格)
        val dens = LocalDensity.current
        val px = with(dens) { size.roundToPx() }
        val place = rememberPanelPlace()
        val k = place.grid?.cell ?: simCell()
        val cell = if (place.grid == null) ink.cell else Cell.Solid   // the panel draws the seams (see PixelText)
        val img = remember(d, style, weight, px, k, cell) { pixelIcon(d, style != IcStyle.Line, style != IcStyle.Fill, weight, px, k, cell) }
        val tint = remember(color) { ColorFilter.tint(color, androidx.compose.ui.graphics.BlendMode.SrcIn) }
        Canvas(modifier.size(size).panelPlace(place)) {
            drawImage(img, place.snap(((this.size.width - img.width) / 2f).toInt().toFloat(), ((this.size.height - img.height) / 2f).toInt().toFloat()), colorFilter = tint)
        }
        return
    }
    val square = ink.isC
    Canvas(modifier.size(size)) {
        val k = this.size.minDimension / 24f
        scale(k, pivot = Offset.Zero) {
            val p = pathOf(d)
            if (style != IcStyle.Line) drawPath(p, color)
            if (style != IcStyle.Fill) drawPath(p, color, style = Stroke(weight, cap = if (square) StrokeCap.Square else StrokeCap.Round,
                join = if (square) StrokeJoin.Miter else StrokeJoin.Round))
        }
    }
}

// ---------- covers ----------
/**
 * NetEase often hands out http:// image links; Android blocks cleartext, so ask its CDNs for https.
 *
 * Its pictures also come from p1…p4.music.126.net, a different one in each answer for the same picture: the cached
 * page and the fresh one named the same cover by two addresses, which loaded it again and played its change
 * (old picture out, the very same picture in). One host for all of them: one address, one picture.
 */
fun secureUrl(u: String): String {
    val s = if (u.startsWith("http://") && (u.contains(".126.net") || u.contains(".163.com"))) "https://" + u.removePrefix("http://") else u
    return if (s.startsWith("https://p") && NETEASE_PIC.containsMatchIn(s)) NETEASE_PIC.replaceFirst(s, "https://p1.music.126.net/") else s
}
private val NETEASE_PIC = Regex("^https://p\\d+\\.music\\.126\\.net/")

/**
 * Full-resolution cover with a themed placeholder while it loads. With the tint on, the image also gets the
 * surface of the screen it sits on (design-spec 1): never pixelated, only light and texture.
 *
 * [shape]: a round picture (an avatar) is cut round here, under its entrance: cut round from outside, the ink that
 * spreads past the picture's edge as it comes in was cut away with the corners, and it simply faded in.
 *
 * [plain]: in its own colours whatever the screen (查看封面).
 */
@Composable
fun Cover(url: String?, size: Dp, modifier: Modifier = Modifier, saveable: Boolean = false, shape: androidx.compose.ui.graphics.Shape? = null,
          playing: Boolean = false, plain: Boolean = false) {
    val ink = LocalInk.current
    val px = with(LocalDensity.current) { size.roundToPx() }
    // [playing]: the song playing. Its picture is held ([PlayerArt]): it is simply there when its page comes back
    if (playing) SideEffect { PlayerArt.shownAt(px) }
    val art = if (playing && url != null) remember(url, px) { PlayerArt.picture(url, px) } else null
    // the last picture this cover showed: while a new address loads (fresh data after the cached one, the next song)
    // it stays up as the placeholder, so the cover never goes blank and never plays its entrance again
    var shown by remember { mutableStateOf<coil3.memory.MemoryCache.Key?>(null) }
    var loaded by remember(url) { mutableStateOf(url != null && url.startsWith("sample://") || art != null) }
    // no picture to wait for: there is none, or its address brought none
    var failed by remember(url, px) { mutableStateOf(false) }
    val none = url.isNullOrBlank() || failed
    // pictures reveal themselves the screen's way only the first time they ever appear (design-spec 8.17)
    val reveal = remember { androidx.compose.animation.core.Animatable(1f) }
    val revealScope = rememberCoroutineScope()
    // the placeholder stays during the entrance and leaves the screen's way at the same time (it used to vanish at once)
    var leaving by remember { mutableStateOf(false) }
    // arrived while its list was moving: a short fade, not the 460 ms morph (a fling brings a dozen covers at once and
    // each morph is a shader plus a blur on its own layer; nobody can follow it on a moving list anyway)
    var quick by remember { mutableStateOf(false) }
    val moving = LocalListMoving.current
    val stagger = LocalListEntranceStagger.current
    val position = remember(stagger) { if (stagger != null && !moving()) EntrancePosition() else null }
    val hidden = LocalPageHidden.current
    // the ink change this cover sits in (a row coming in, the next song's cover arriving), if any
    val part = rememberMorphPart()
    // its own entrance, for the change it sits in: while that plays, its grains are out round its box
    remember(part) { part.inner = { reveal.value } }
    var revealJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // the picture shown until now: its address, and the picture itself (an image, or a sample cover's address). A new
    // address bringing a different picture (fresh data after the cached copy) changes the screen's way, the old picture
    // leaving as the new one arrives; it used to switch in one frame
    val last = remember { arrayOf<Any?>(if (art != null) url else null, art) }
    var swapFrom by remember { mutableStateOf<Any?>(null) }
    var uncovers by remember { mutableStateOf(false) }   // (it leaves the placeholder behind, not another picture)
    // the still placeholder has been up here: a picture that comes now always makes its entrance
    val stood = remember { booleanArrayOf(false) }
    val turn = remember { intArrayOf(0) }
    /** The entrance of what shows from now on: over the placeholder ([overPlaceholder]), or in the place of the picture [before]. */
    fun enter(overPlaceholder: Boolean, before: Any?, toPlaceholder: Boolean = false) {
        // undispatched: the picture is already at its starting state in the frame it arrives (no flash of the whole picture)
        // one entrance at a time: a newer picture (the address changed) takes over from one still waiting or playing
        revealJob?.cancel()
        val mine = ++turn[0]
        revealJob = revealScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            reveal.snapTo(0f); leaving = overPlaceholder; swapFrom = before; uncovers = toPlaceholder
            try {
            // One entrance, whenever the picture comes: it never plays its own over the change of what it sits in.
            // What it sits in has drawn once (so how its change stands is known; nothing of it shows yet if it is
            // arriving). Arriving there and not yet half in (or under the page's refresh, or going): the picture is
            // simply there and that change brings it in, exactly as if it had been there from the start. More than
            // half in: that change finishes first, then the picture takes the placeholder's place.
            val delayMs = if (position != null && stagger != null && !moving()) stagger.nextFrameDelay(position.bounds) else {
                androidx.compose.runtime.withFrameNanos { }
                0L
            }
            // under the page's refresh a first entrance is simply there (the refresh brings it in). A swap is not: the
            // old picture is up, often already uncovered by the scan while the rest of the page still changes (fresh
            // data landing mid-scan), and snapping there was a hard cut; it changes now, with the texts beside it
            if ((hidden() && before == null) || part.carried) { reveal.snapTo(1f); return@launch }
            if (part.changing) kotlinx.coroutines.withTimeoutOrNull(1500) { while (part.changing) androidx.compose.runtime.withFrameNanos { } }
            if (delayMs > 0 && !moving()) kotlinx.coroutines.delay(delayMs)
            quick = moving()
            when {
                quick -> reveal.animateTo(1f, androidx.compose.animation.core.tween(260, easing = PictureEase))
                // A with 墨迹消散: like a text change — the placeholder blurs away while the picture comes into focus
                // from the same blur, grains complementary — on the pictures' gentler curve; without it a cross-fade
                ink.isA && ink.inkMorph -> reveal.animateTo(1f, androidx.compose.animation.core.tween(PICTURE_MS, easing = PictureEase))
                ink.isA -> reveal.animateTo(1f, androidx.compose.animation.core.tween(440, easing = PictureEase))
                ink.isC -> reveal.animateTo(1f, androidx.compose.animation.core.tween(460, easing = PictureEase))
                else -> for (k in 1..8) { kotlinx.coroutines.delay(28); reveal.snapTo(k / 8f) }            // scans in, 8 rows
            // (one that was taken over leaves the newer one's state alone)
            } } finally { if (mine == turn[0]) { leaving = false; swapFrom = null } }
        }
    }
    fun arrived(key: coil3.memory.MemoryCache.Key?, fromMemory: Boolean, picture: Any?) {
        val stood0 = stood[0]; stood[0] = false
        val hadPlaceholder = last[1] == null && (stood0 || !loaded && shown == null)
        val before = last[1]; val beforeUrl = last[0] as String?
        val swap = !hadPlaceholder && url != null && before != null && beforeUrl != null && revealKey(beforeUrl) != revealKey(url)
        last[0] = url; last[1] = picture
        // a picture that had to be fetched (the placeholder was up) always makes its entrance, wherever it shows: the
        // next song's cover arriving after the change, a late avatar. Only one already in memory comes in as it is,
        // unless it has never been seen before in this run
        val first = hadPlaceholder && url != null && (stood0 || !fromMemory || Revealed.add(revealKey(url)))
        if (url != null) Revealed.add(revealKey(url))
        loaded = true; if (key != null) shown = key
        if (!(first || swap) || !ink.imageReveal || ink.instant) return
        enter(hadPlaceholder, if (swap) before else null)
    }
    /** The picture shown until now is no more and none comes instead: the placeholder takes its place the screen's way. */
    fun gone() {
        val before = last[1] ?: return
        last[0] = null; last[1] = null; shown = null
        if (ink.imageReveal && !ink.instant) enter(false, before, toPlaceholder = true)
    }
    // the placeholder moves while a picture is on its way and lies still when there is none to come (1). A picture from
    // the device is there at once: it only begins to move when one takes longer
    val rest = remember { androidx.compose.animation.core.Animatable(if (none) 1f else 0f) }
    LaunchedEffect(none, loaded) {
        val still = if (none) 1f else 0f
        if (none) stood[0] = true
        when {
            none && last[1] != null -> { gone(); rest.snapTo(1f) }
            loaded || rest.value == still -> Unit
            ink.instant -> rest.snapTo(still)
            else -> rest.animateTo(still, androidx.compose.animation.core.tween(240, delayMillis = if (none) 0 else 200))
        }
    }
    val surface = ink.coverTint && !plain
    // a sample cover's new address: its change starts in an effect, after this frame has drawn; until then the old
    // one stays whole and the new one hidden (the new one flashed whole for a frame, then the change began)
    // (exactly when that effect will start a swap, which recomposes this; otherwise the old one would stay up for good)
    // (a held picture the same)
    val comes = url != null && (art != null || url.startsWith("sample://") && android.os.Build.FINGERPRINT != "robolectric") && swapFrom == null &&
        ink.imageReveal && !ink.instant
    val samplePending = comes && last[1] != null && (last[0] as String?)?.let { revealKey(it) != revealKey(url!!) } == true
    // (the same after the still placeholder, which stays whole until then)
    val fromStill = comes && last[1] == null && stood[0]
    // (the same when none comes instead: see gone())
    val pending = samplePending || fromStill || none && swapFrom == null && last[1] != null
    val rv: () -> Float = if (pending) ({ 0f }) else ({ reveal.value })
    // A: keep the toner texture off pictures unless 图片墨色 is on (while it changes, only where it has ink: the paper
    // between the grains stays the panel's, see pictureMarker)
    // (not twice: inside a Refresh that marks its whole box already, a second mark would break the marker -> gray)
    // pictureRect: the 墨痕光团 glow leaves covers alone
    val cut = if (shape != null) Modifier.clip(shape) else Modifier
    Box(modifier.size(size).then(position?.modifier ?: Modifier).pictureRect().morphPart(true, part).then(if (saveable) Modifier.coverLongPress(url) else Modifier).pictureMarker(ink.isA && !ink.inkOnImages && LocalMarkPictures.current && !LocalPictureMarked.current, shape) { leaving || swapFrom != null || rv() < 1f }) {
        // fake data's sample covers have no load: they make the same first entrance when they first appear
        if (url != null && url.startsWith("sample://") && android.os.Build.FINGERPRINT != "robolectric") LaunchedEffect(url) { arrived(null, false, url) }
        else if (art != null) LaunchedEffect(url, art) { arrived(null, true, art) }
        val kept = last[1]
        if (!loaded && !none && shown == null && kept is coil3.Image) {
            // (a held picture, until the next one is in)
            val ctx = coil3.compose.LocalPlatformContext.current
            androidx.compose.foundation.Image(remember(kept) { kept.asPainter(ctx) }, null, Modifier.matchParentSize().then(cut).let { if (surface) it.coverSurface(ink) else it },
                contentScale = ContentScale.Crop, colorFilter = if (surface) ColorFilter.colorMatrix(surfaceMatrix(ink)) else null)
        } else if (!loaded && (none || shown == null)) CoverPlaceholder(Modifier.matchParentSize().then(cut), waiting = !none) { rest.value }
        else if (leaving || fromStill) CoverPlaceholder(Modifier.matchParentSize().then(when {
            ink.isA && ink.inkMorph && !quick -> Modifier.inkScatter { rv() }
            // A: grain by grain, never by alpha (a marked picture fading turned gray, see noToner)
            ink.isA -> Modifier.grainFade(true) { rv() }
            else -> Modifier                                      // C, D: the picture comes in over it
        }).then(cut), waiting = false) { rest.value }
        val filter = if (surface) ColorFilter.colorMatrix(surfaceMatrix(ink)) else null
        // the picture it showed before, leaving while the new one arrives (A: the morph's complementary grains, or
        // grain by grain; C and D: the new one comes in over it, or it uncovers the placeholder)
        (swapFrom ?: last[1].takeIf { pending })?.let { old ->
            val om = Modifier.matchParentSize().then(when {
                ink.isA && ink.inkMorph && !quick -> Modifier.inkScatter { rv() }
                ink.isA -> Modifier.grainFade(true) { rv() }
                uncovers && ink.isD && !quick -> Modifier.drawWithContent { clipRect(top = this.size.height * rv()) { this@drawWithContent.drawContent() } }
                uncovers -> Modifier.graphicsLayer { alpha = 1f - rv() }
                else -> Modifier
            }).then(cut).let { if (surface) it.coverSurface(ink) else it }
            when (old) {
                is String -> SampleCover(old.substringAfterLast('/').toIntOrNull() ?: 0, om, filter)
                is coil3.Image -> {
                    val ctx = coil3.compose.LocalPlatformContext.current
                    val painter = remember(old) { old.asPainter(ctx) }
                    androidx.compose.foundation.Image(painter, null, om, contentScale = ContentScale.Crop, colorFilter = filter)
                }
            }
        }
        if (url != null && !none) {
            val m = Modifier.matchParentSize()
                .then(when {
                    quick && ink.isA -> Modifier.grainFade(false) { 1f - rv() }
                    quick -> Modifier.graphicsLayer { alpha = rv() }
                    ink.isD -> Modifier.drawWithContent { val r = rv(); if (r >= 1f) drawContent() else if (r > 0f) clipRect(bottom = this.size.height * r) { this@drawWithContent.drawContent() } }
                    ink.isA && ink.inkMorph -> Modifier.inkGather { 1f - rv() }
                    ink.isA -> Modifier.grainFade(false) { 1f - rv() }
                    else -> Modifier.graphicsLayer { alpha = rv() }
                })
                .then(cut)
                // (only on a picture: laid on nothing it is a blank sheet, which hid the placeholder while one was loading)
                .let { if (surface) it.coverSurface(ink) { loaded || shown != null } else it }
            if (url.startsWith("sample://cover/")) SampleCover(url.substringAfterLast('/').toIntOrNull() ?: 0, m, filter)
            else if (art != null) {
                val ctx = coil3.compose.LocalPlatformContext.current
                androidx.compose.foundation.Image(remember(art) { art.asPainter(ctx) }, null, m, contentScale = ContentScale.Crop, colorFilter = filter)
            }
            else {
                val ctx = coil3.compose.LocalPlatformContext.current
                val req = remember(url, px) { coil3.request.ImageRequest.Builder(ctx).data(secureUrl(url).sized(px)).placeholderMemoryCacheKey(shown).build() }
                AsyncImage(model = req, contentDescription = null, modifier = m, contentScale = ContentScale.Crop,
                    colorFilter = filter, onSuccess = { if (playing) PlayerArt.keep(url, px, it.result.image); arrived(it.result.memoryCacheKey, it.result.dataSource == coil3.decode.DataSource.MEMORY_CACHE, it.result.image) },
                    onError = { loaded = false; failed = true })
            }
        }
    }
}

/** Pictures that have already made their entrance in this run (by address, size, scheme and NetEase host left out). */
private val Revealed = java.util.Collections.synchronizedSet(HashSet<String>())
internal fun revealKey(url: String) = secureUrl(url).substringAfter("://").substringBefore('?')

/** Colour response of each screen: A pigment on paper (softer, a little warmer), C/D a reflective panel. */
internal fun surfaceMatrix(ink: InkStyle): ColorMatrix {
    val sat = ColorMatrix().apply { setToSaturation(if (ink.isA) .78f else if (ink.backlight) .95f else .86f) }
    val (c, o) = when { ink.isA -> .9f to 18f; ink.backlight -> 1f to 4f; else -> .93f to 6f } // contrast and lift (0..255)
    val con = ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, o, 0f, c, 0f, 0f, o, 0f, 0f, c * .97f, 0f, o, 0f, 0f, 0f, 1f, 0f))
    return sat.apply { timesAssign(con) }
}

/** Light and texture on top of the image, once it is [there]. */
private fun Modifier.coverSurface(ink: InkStyle, there: () -> Boolean = { true }): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (!there()) return@drawWithContent
        val p = ink.palette
        if (!(ink.backlight && !ink.isA)) drawRect(p.bg, blendMode = multiplyBlend)
        when {
            ink.isA -> {
                // paper fibres: the grain darkens the ink a little where pigment pooled
                drawRect(paperGrainBrush(), blendMode = multiplyBlend)
            }
            else -> {
                val e = 3.dp.toPx()
                // the image sits below the glass: shadow along the top and left (C), all round (D)
                drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .22f), Color.Transparent), endY = e), size = androidx.compose.ui.geometry.Size(size.width, e))
                drawRect(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .18f), Color.Transparent), endX = e), size = androidx.compose.ui.geometry.Size(e, size.height))
                if (ink.isD) {
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .14f)), startY = size.height - e), topLeft = Offset(0f, size.height - e), size = androidx.compose.ui.geometry.Size(size.width, e))
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .12f)), startX = size.width - e), topLeft = Offset(size.width - e, 0f), size = androidx.compose.ui.geometry.Size(e, size.height))
                }
                // glass sheen: a soft diagonal reflection
                drawRect(Brush.linearGradient(0f to Color.White.copy(alpha = .16f), .38f to Color.White.copy(alpha = .04f), .39f to Color.Transparent, 1f to Color.Transparent,
                    start = Offset.Zero, end = Offset(size.width, size.height)), blendMode = BlendMode.Screen)
                if (ink.backlight) drawRect(Color.White.copy(alpha = .05f), blendMode = BlendMode.Screen)
            }
        }
    }

private var grainBitmap: androidx.compose.ui.graphics.ImageBitmap? = null
private var paperGrainBrushCache: ShaderBrush? = null
private fun paperGrain(): androidx.compose.ui.graphics.ImageBitmap = grainBitmap ?: run {
    val r = kotlin.random.Random(23); val n = PAPER_GRAIN_N
    val px = IntArray(n * n) { val v = r.nextFloat(); val g = (255 - (if (v < .5f) v * 22 else 11f + (v - .5f) * 6)).toInt(); (0xff shl 24) or (g shl 16) or (g shl 8) or g }
    android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap().also { grainBitmap = it }
}
/** The fibres' pixels (gray, [PAPER_GRAIN_N] px square, repeated), for drawing them on the CPU. */
internal fun paperGrainPixels(): IntArray = grainPixels ?: IntArray(PAPER_GRAIN_N * PAPER_GRAIN_N).also {
    paperGrain().asAndroidBitmap().getPixels(it, 0, PAPER_GRAIN_N, 0, 0, PAPER_GRAIN_N, PAPER_GRAIN_N); grainPixels = it
}
internal const val PAPER_GRAIN_N = 128
private var grainPixels: IntArray? = null
internal fun paperGrainBrush(): ShaderBrush = paperGrainBrushCache ?: ShaderBrush(ImageShader(paperGrain(), TileMode.Repeated, TileMode.Repeated)).also { paperGrainBrushCache = it }
internal fun paperGrainBitmap(): android.graphics.Bitmap = paperGrain().asAndroidBitmap()
/** The same fibres as a plain shader (for a runtime shader's input). */
internal fun paperGrainShader(): android.graphics.Shader = ImageShader(paperGrain(), TileMode.Repeated, TileMode.Repeated)

/**
 * Shown until the image arrives: hatched paper (A), an LCD with walking pixels (C), dot matrix with the disc indicator
 * (D). Where no image comes it lies still ([rest] 1): a disc on each of them.
 */
@Composable
fun CoverPlaceholder(modifier: Modifier, waiting: Boolean = true, rest: () -> Float = { if (waiting) 0f else 1f }) {
    val ink = LocalInk.current
    // inside a cover that carries the picture marker (A, True Screen) it skips the panel pass with the picture: drawn
    // in the grays the panel would give it, not in the paper's own lighter colours (a white square round the landing
    // picture)
    val shade = if (ink.isA && !ink.inkOnImages && LocalMarkPictures.current) LocalPanelShade.current else null
    val p = if (shade == null) ink.palette else ink.palette.let { q -> q.copy(bg = shade(q.bg), fa = shade(q.fa), ln = shade(q.ln), mu = shade(q.mu), mu2 = shade(q.mu2)) }
    val tick by produceState(0, ink.eink, ink.isA, waiting) { if (waiting && !ink.eink && !ink.isA) while (true) { kotlinx.coroutines.delay(if (ink.isD) 110L else 260L); value++ } }
    val field: androidx.compose.ui.graphics.Brush? = if (ink.isD) dotFieldBrush(androidx.compose.ui.platform.LocalDensity.current.density, p.fg.copy(alpha = .1f)) else null
    Canvas(modifier.clipToBounds().graphicsLayer()) {
        val w = size.width; val h = size.height
        when {
            ink.isA -> {
                drawRect(p.fa)
                val step = 6.dp.toPx(); var x = -h
                while (x < w) { drawLine(p.ln, Offset(x, h), Offset(x + h, 0f), 1f); x += step }
                drawCircle(p.bg, w * .16f, Offset(w / 2, h / 2)); drawCircle(p.mu2, w * .16f, Offset(w / 2, h / 2), style = Stroke(1.2f))
                drawCircle(p.mu, w * .025f, Offset(w / 2, h / 2))
            }
            ink.isC -> {
                val still = rest()
                drawRect(p.bg); drawRect(p.fg.copy(alpha = .1f))   // (its own ground: some covers stand on a dark bar)
                val c = (w / 14).coerceAtLeast(3f)
                if (still > 0f) {
                    val u = kotlin.math.round(c); val x = kotlin.math.round(w / 2 - u * 2.5f); val y = kotlin.math.round(h / 2 - u * 2.5f)
                    for (i in DISC.indices) if (DISC[i] == '#') drawRect(p.fg.copy(alpha = .5f * still), Offset(x + i % 5 * u, y + i / 5 * u), androidx.compose.ui.geometry.Size(u, u))
                }
                if (still < 1f) for (i in 0 until 3) drawRect(p.fg.copy(alpha = (if ((tick % 3) == i) .9f else .25f) * (1f - still)), Offset(w / 2 - c * 2.5f + i * c * 2, h / 2 - c / 2), androidx.compose.ui.geometry.Size(c, c))
            }
            else -> {
                val still = rest()
                drawRect(p.bg); drawRect(brush = field!!)
                val r = w * .18f; val cx = w / 2; val cy = h / 2
                for (k in 0 until 8) {
                    val a = Math.toRadians(k * 45.0); val on = k == tick % 8 || k == (tick + 7) % 8
                    val dx = kotlin.math.sin(a).toFloat(); val dy = -kotlin.math.cos(a).toFloat()
                    drawLine(p.fg.copy(alpha = (if (on) .9f else .12f) * (1f - still) + .5f * still), Offset(cx + dx * r * .55f, cy + dy * r * .55f), Offset(cx + dx * r, cy + dy * r), w * .05f)
                }
            }
        }
    }
}

/** C's disc, pixel by pixel. */
private const val DISC = ".###." + "#...#" + "#.#.#" + "#...#" + ".###."

/** Stand-in art for sample data: simple colour fields in the spirit of the style-sample covers. */
@Composable
private fun SampleCover(n: Int, modifier: Modifier, filter: ColorFilter?) {
    Image(painter = remember(n) { SampleArtPainter(sampleColours(n)) }, contentDescription = null, modifier = modifier, colorFilter = filter, contentScale = ContentScale.Crop)
}

/** A sample cover (the fake backend's) as a small bitmap, for what reads a cover's pixels (the cover grains' colours). */
/**
 * The player's cover as a software bitmap of [px] for the cover effects, loaded again when a load fails: over a bad
 * network the first try could fail, and the borderless and 冲蚀下落 covers then drew nothing (no picture, no grains)
 * until the next song. Tries again after 1.5, 4 and 10 s; null if every try fails.
 */
internal suspend fun loadCoverBitmap(context: android.content.Context, url: String, px: Int): android.graphics.Bitmap? {
    for (wait in longArrayOf(0L, 1_500L, 4_000L, 10_000L)) {
        if (wait > 0) kotlinx.coroutines.delay(wait)
        val got = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val req = coil3.request.ImageRequest.Builder(context).data(secureUrl(url).sized(px)).size(px).allowHardware(false).build()
                (coil3.SingletonImageLoader.get(context).execute(req) as? coil3.request.SuccessResult)?.image?.toBitmap()
            }.getOrNull()
        }
        if (got != null) return got
    }
    return null
}

internal fun sampleCoverBitmap(url: String, px: Int): android.graphics.Bitmap? {
    if (!url.startsWith("sample://cover/")) return null
    val bmp = androidx.compose.ui.graphics.ImageBitmap(px, px)
    val painter = SampleArtPainter(sampleColours(url.substringAfterLast('/').toIntOrNull() ?: 0))
    androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(androidx.compose.ui.unit.Density(1f), androidx.compose.ui.unit.LayoutDirection.Ltr,
        androidx.compose.ui.graphics.Canvas(bmp), androidx.compose.ui.geometry.Size(px.toFloat(), px.toFloat())) { with(painter) { draw(size) } }
    return bmp.asAndroidBitmap()
}

private fun sampleColours(n: Int): List<Color> {
    val sets = listOf(
        listOf(0xFF1D2A6B, 0xFF7A3C95, 0xFFE8607A, 0xFFFFB066), listOf(0xFF050B2E, 0xFF2451A0, 0xFF8FB4E8, 0xFFFFE3A0),
        listOf(0xFFE9E4D8, 0xFFB9C7C9, 0xFF6D8A93, 0xFF2E3B44), listOf(0xFF9CCBB0, 0xFF5FA584, 0xFF2F7A5C, 0xFF3A3F45),
        listOf(0xFF0E1530, 0xFF263D6E, 0xFF39B37A, 0xFFF29A38), listOf(0xFFF3C843, 0xFFE2B336, 0xFFFFFFFF, 0xFF2C2C2C),
        listOf(0xFF8597A8, 0xFF5E6F80, 0xFFD94A3A, 0xFF2D3540), listOf(0xFFF08AC8, 0xFFC17AE0, 0xFF8C6CE0, 0xFFFFE3F1),
    )
    return sets[n.mod(sets.size)].map { Color(it) }
}

private class SampleArtPainter(val c: List<Color>) : androidx.compose.ui.graphics.painter.Painter() {
    override val intrinsicSize = androidx.compose.ui.geometry.Size(128f, 128f)
    override fun androidx.compose.ui.graphics.drawscope.DrawScope.onDraw() {
        val w = size.width; val h = size.height
        drawRect(Brush.verticalGradient(listOf(c[0], c[1]), endY = h * .66f))
        drawCircle(c[3], radius = w * .14f, center = Offset(w * .66f, h * .36f))
        val hill = Path().apply { moveTo(0f, h * .72f); lineTo(w * .35f, h * .5f); lineTo(w * .62f, h * .64f); lineTo(w, h * .46f); lineTo(w, h); lineTo(0f, h); close() }
        drawPath(hill, c[2])
        drawRect(c[2].copy(alpha = .55f), topLeft = Offset(0f, h * .84f), size = androidx.compose.ui.geometry.Size(w, h * .16f))
    }
}


/**
 * Long press on a cover: what 长按封面 in the settings says (save the picture to Pictures/Monaria, look at it, nothing).
 * A short tap still reaches whatever the picture sits in (open lyrics, open the album): only a press held past the
 * long-press time is taken here.
 */
fun Modifier.coverLongPress(url: String?): Modifier = if (url == null) this else composed {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val nav = LocalNav.current
    val press = LocalBackend.current.settings.settings.collectAsStateWithLifecycle().value.coverPress
    if (press == CoverPress.OFF) Modifier else Modifier.onLongPress(url, press) {
        if (press == CoverPress.VIEW) nav.go(Route.CoverView(url)) else scope.launch { saveImage(ctx, url) }
    }
}

/** A press held past the long-press time; the rest of it is swallowed, so the tap underneath does not fire too. */
internal fun Modifier.onLongPress(vararg keys: Any?, act: () -> Unit): Modifier = pointerInput(*keys) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        val held = try { withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }; false }
            catch (_: androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException) { true }
        if (held) {
            act()
            do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
        }
    }
}

suspend fun saveImage(ctx: android.content.Context, url: String) {
    fun say(t: String) = android.widget.Toast.makeText(ctx, t, android.widget.Toast.LENGTH_SHORT).show()
    if (url.startsWith("sample://")) { say(tx("示例图片不能保存")); return }
    val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val req = coil3.request.ImageRequest.Builder(ctx).data(secureUrl(url)).allowHardware(false).build()
            (coil3.SingletonImageLoader.get(ctx).execute(req) as? coil3.request.SuccessResult)?.image?.toBitmap()
        }.getOrNull()
    } ?: run { say(tx("图片保存失败")); return }
    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val name = "Monaria_${System.currentTimeMillis()}.jpg"
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Monaria")
                }
                val uri = ctx.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return@runCatching false
                ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) } ?: false
            } else {
                val dir = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: return@runCatching false
                java.io.File(dir, name).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
            }
        }.getOrDefault(false)
    }
    say(if (ok) tx("已保存到相册") else tx("图片保存失败"))
}

/** Whether the list this sits in is moving right now (false outside a list). */
val LocalListMoving = androidx.compose.runtime.staticCompositionLocalOf<() -> Boolean> { { false } }
