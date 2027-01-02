package ink.music.ui

import ink.music.ui.theme.AgslInputs
import ink.music.ui.theme.ShaderInputs
import ink.music.ui.theme.glEffects
import ink.music.ui.theme.rememberGlLayer
import ink.music.ui.theme.runtimeShaders
import ink.music.ui.theme.warmGl
import ink.music.ui.theme.wholeBox
import ink.music.ui.theme.CoverDust
import kotlinx.coroutines.flow.first
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import coil3.request.allowHardware
import coil3.toBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.*
import ink.music.ui.theme.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

// ---------- lyrics state ----------
@Composable
fun rememberLyrics(track: Track?): Lyrics? {
    val trackId = track?.id
    val b = LocalBackend.current
    val order = b.settings.settings.collectAsStateWithLifecycle().value.enabledLyricSources
    val choice = lyricTuning(trackId)?.choice?.id
    val r by load(trackId, order, choice, memo = "lyrics", cached = { trackId?.let { lyrics.cachedLyrics(it)?.value } }, entrance = false) {
        track?.let { lyrics.lyrics(it) } ?: Outcome.Failure(AppError.Unknown("no track"))
    }
    // null only while loading; a failure becomes empty lyrics so the page can say there are none
    val ly = when (val x = r) { null -> null; is Outcome.Success -> x.value; is Outcome.Failure -> LYRICS_FAILED }
    // (other lyrics for the same song, 切换歌词: the ones before stay until they are here)
    val before = remember(trackId) { arrayOfNulls<Lyrics>(1) }
    if (ly != null) before[0] = ly
    return ly ?: before[0]
}

val NO_LYRICS = Lyrics(emptyList(), null, emptyList(), false)
/** Loading failed (offline, server): shown as such, not as "no lyrics". A separate instance, compared by identity. */
val LYRICS_FAILED = Lyrics(emptyList(), null, emptyList(), false)

/** What the lyric column shows when there is nothing to scroll: loading, pure music, or no lyrics. */
@Composable
private fun NoLyrics(ly: Lyrics?, modifier: Modifier) {
    val ink = LocalInk.current; val p = ink.palette
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (ly == null) { LoadingMark(); return@Column }
        val msg = when { ly === LYRICS_FAILED -> tx("歌词加载失败，连上网以后再试"); ly.isPureMusic -> tx("纯音乐，请欣赏"); else -> tx("暂无歌词") }
        when {
            ink.isC -> Row(verticalAlignment = Alignment.CenterVertically) { Txt("> $msg", 15.sp); Box(Modifier.padding(start = 3.dp).size(8.dp, 15.dp).background(p.fg)) }
            else -> Txt(msg, if (ink.isA) 20.sp else 17.sp, weight = FontWeight.SemiBold, family = ink.headFont, color = if (ink.isA) p.mu else p.fg)
        }
        ly.credits.take(4).forEach { Txt(it, 11.sp, color = p.mu, modifier = Modifier.padding(top = 6.dp)) }
    }
}

fun Lyrics.indexAt(ms: Long): Int = lines.indexOfLast { it.startMs <= ms }.coerceAtLeast(0)

/**
 * Before the first line, or in an interlude ([ink.music.core.model.LyricRest]): no line is lit, a three-dot count-in
 * shows instead.
 */
fun Lyrics.resting(ms: Long): Boolean = restAt(ms) != null
/** The count-in as text, for places that show one line: ○ ○ ○ -> ● ● ● over the last three seconds. */
fun countInText(step: Int): String = (0..2).joinToString("  ") { if (it < step) "●" else "○" }

/** The count-in step: how many dots are lit (0 to 3), or null while a line is sung. */
fun Lyrics.countInStep(ms: Long): Int? = restAt(ms)?.step(ms)

/**
 * The count-in on its own, apart from the lyric display: while it runs nothing else shows (no line, no
 * translation); null as soon as the line it counts in starts. Only the step is state, so nothing redraws in between.
 */
@Composable
fun rememberIntroStep(st: PlaybackState): Int? {
    val ly = rememberLyrics(st.current) ?: return null
    val posS = rememberLyricPosition(st)
    val step by remember(ly) { derivedStateOf { ly.countInStep(posS.value) } }
    return step
}

/** The count-in as a Refresh value: one content key for all its steps (a step lights in place, no change). */
internal data class CountIn(val step: Int)
internal fun countInKey(v: Any?): Any? = if (v is CountIn) CountIn::class else v
/** The same for the line under the cover and its translation. */
private fun coverLineKey(v: Any?): Any? = if (v is Pair<*, *>) (v.first as LyricLine?).changeKey() to v.second else countInKey(v)

/**
 * The count-in drawn: three dots, the first [step] of them lit. A dot switches on in one go (no fade, no refresh effect).
 * The dots and the lyric that takes their place change the screen's way, like any other change (v0.23.1, the user's
 * call: the switch used to be instant): callers show them through one Refresh keyed by [CountIn], whose step updates
 * in place.
 */
@Composable
fun IntroDots(step: Int, modifier: Modifier = Modifier, color: Color? = null, dot: androidx.compose.ui.unit.Dp = 7.dp) {
    val ink = LocalInk.current; val p = ink.palette
    Canvas(modifier.size(dot * 7.7f, dot * 2).live()) {
        val d = dot.toPx(); val gap = (size.width - 3 * d) / 2
        for (i in 0..2) {
            val c = (color ?: if (ink.isD) ink.accent else p.fg).copy(alpha = if (i < step) 1f else .22f)
            val o = Offset(i * (d + gap), (size.height - d) / 2)
            if (ink.isA) drawCircle(c, d / 2, Offset(o.x + d / 2, o.y + d / 2)) else drawRect(c, o, Size(d, d))
        }
    }
}

/** The translated line that goes with line [i] (same start time, within 0.3 s), or null. */
fun Lyrics.translationAt(i: Int): String? {
    val tr = translation ?: return null; val l = lines.getOrNull(i) ?: return null
    return tr.firstOrNull { kotlin.math.abs(it.startMs - l.startMs) < 300 }?.text?.takeIf { it.isNotBlank() }
}

/** Settings: show translations under the lyric lines. */
@Composable
fun showTranslation(): Boolean = LocalBackend.current.settings.settings.collectAsStateWithLifecycle().value.showTranslation

/**
 * A lyric shown on one line scrolls (marquee) when it is longer than the space, instead of being cut off. E-ink
 * devices would refresh for every step, so there it wraps onto a second line instead ([lyricLines]).
 */
@Composable
fun Modifier.lyricScroll(): Modifier {
    // (not under the screenshot tests: an endless marquee never lets the test clock go idle)
    if (LocalInk.current.instant || android.os.Build.FINGERPRINT == "robolectric") return this
    // text too long for its box scrolls, and its right end fades into the paper so it never meets the next thing hard
    var outer by remember { mutableIntStateOf(0) }; var inner by remember { mutableIntStateOf(0) }
    val over = inner > outer + 1
    return this.onSizeChanged { outer = it.width }.then(if (over) Modifier.live() else Modifier)
        .then(if (over) Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val f = 18.dp.toPx().coerceAtMost(size.width / 3f)
            drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = size.width - f, endX = size.width),
                topLeft = Offset(size.width - f, 0f), size = Size(f, size.height), blendMode = BlendMode.DstIn)
        } else Modifier)
        .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1500, repeatDelayMillis = 2000, velocity = 34.dp)
        .onSizeChanged { inner = it.width }
}

@Composable
fun lyricLines(): Int = if (LocalInk.current.instant) 2 else 1

/** Settings: follow every word (true) or treat a line as one unit. */
object LyricPrefs { var wordByWord = true }

/** Fraction of the line's letters already sung, from word timing when present (and wanted): long words take more of the line. */
fun LyricLine.progress(ms: Long): Float {
    val w = words.takeIf { LyricPrefs.wordByWord }
    if (w.isNullOrEmpty()) return ((ms - startMs).toFloat() / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    var sung = 0f; var all = 0
    for (word in w) {
        val n = word.text.length
        all += n
        if (ms > word.startMs) sung += n * ((ms - word.startMs).toFloat() / word.durationMs.coerceAtLeast(1)).coerceAtMost(1f)
    }
    return if (all == 0) 1f else (sung / all).coerceIn(0f, 1f)
}

/** The line being sung, or null without lyrics and during the intro or an interlude (the count-in shows by itself: rememberIntroStep / IntroDots). */
@Composable
fun currentLine(st: PlaybackState): LyricLine? {
    val ly = rememberLyrics(st.current) ?: return null
    val posS = rememberLyricPosition(st)
    val intro by remember(ly) { derivedStateOf { ly.resting(posS.value) } }
    val i by remember(ly) { derivedStateOf { ly.indexAt(posS.value) } }
    if (intro) return null
    return ly.lines.getOrNull(i)
}

/** This line is followed word by word: it has the words' own times, and 逐字 is on. */
val LyricLine.followed: Boolean get() = !words.isNullOrEmpty() && LyricPrefs.wordByWord

/** What a lyric line counts as in a change of lines: a followed one is its own even when the words repeat (its fill starts over). */
internal fun LyricLine?.changeKey(): Any? = if (this?.followed == true) startMs to text else this?.text

/**
 * How much of a followed [line] is sung. Before its start (another song, a jump back) it is on its way out, and leaves
 * as it was: turning unsung at once would show while it goes.
 */
@Composable
private fun rememberSung(line: LyricLine, pos: State<Long>): State<Float> = remember(line, pos) {
    var was = 0f
    derivedStateOf { val t = pos.value; if (t >= line.startMs) was = line.progress(t); was }
}

/**
 * The current lyric on a page that shows the cover (the player, the wide panel, D's faceplate): sung characters fill in
 * as on the lyric page. A line without the words' times shows whole, as it always did.
 */
@Composable
internal fun SungLine(line: LyricLine?, pos: State<Long>, size: androidx.compose.ui.unit.TextUnit, modifier: Modifier = Modifier,
                      weight: FontWeight = FontWeight.Medium, maxLines: Int = 2, align: TextAlign = TextAlign.Center) {
    val ink = LocalInk.current; val p = ink.palette
    if (line == null || !line.followed) { Txt(line?.text ?: "", size, weight = weight, family = ink.headFont, modifier = modifier, maxLines = maxLines, align = align); return }
    val n = line.text.length.coerceAtLeast(1)
    // C and an e-ink panel go by whole characters; A soaks each one in, D lights it column by column
    val steps = if (ink.isC || ink.eink) n else n * 16
    val done = rememberSung(line, pos)
    val sung = remember(done, steps) { derivedStateOf { (done.value * steps).toInt() / steps.toFloat() } }
    SungText(line.text, ts(size, weight, ink.headFont).copy(textAlign = align), if (ink.isA) modifier else modifier.graphicsLayer(),
        color = when { ink.isA -> p.mu; ink.isC -> p.fg; else -> p.fg.copy(alpha = .5f) },
        sungColor = if (ink.isC) p.bg else p.fg, sungBlock = if (ink.isC) p.fg else null, maxLines = maxLines) { sung.value }
}

/**
 * One line of a followed lyric that is longer than its space: it moves along with the singing, the sung end kept in
 * view (the marquee goes by time and could show the words before or after). Its ends fade into the panel.
 */
@Composable
internal fun Modifier.followSung(line: LyricLine, pos: State<Long>): Modifier {
    if (LocalInk.current.instant) return this      // wraps instead (lyricLines)
    var outer by remember { mutableIntStateOf(0) }; var inner by remember { mutableIntStateOf(0) }
    val over = inner > outer + 1
    val done = rememberSung(line, pos)
    val target by remember(done) { derivedStateOf {
        if (inner <= outer + 1) 0f else (inner * (done.value * 100).toInt() / 100f - outer * .45f).coerceIn(0f, (inner - outer).toFloat())
    } }
    val x = androidx.compose.animation.core.animateFloatAsState(target,
        androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessLow, visibilityThreshold = .5f), label = "follow")
    return this.onSizeChanged { outer = it.width }.then(if (over) Modifier.live() else Modifier)
        .then(if (over) Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val f = 18.dp.toPx().coerceAtMost(size.width / 3f)
            val left = (x.value / f).coerceIn(0f, 1f); val right = ((inner - outer - x.value) / f).coerceIn(0f, 1f)
            drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 1f - left), 1f to Color.Black, startX = 0f, endX = f), size = Size(f, size.height), blendMode = BlendMode.DstIn)
            drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Black.copy(alpha = 1f - right), startX = size.width - f, endX = size.width),
                topLeft = Offset(size.width - f, 0f), size = Size(f, size.height), blendMode = BlendMode.DstIn)
        } else Modifier)
        .layout { m, c ->
            val child = m.measure(c.copy(minWidth = 0, maxWidth = androidx.compose.ui.unit.Constraints.Infinity))
            layout(child.width.coerceIn(c.minWidth, c.maxWidth), child.height) { child.placeWithLayer(0, 0) { translationX = -x.value } }
        }
        .onSizeChanged { inner = it.width }
}

/** The translated current line, when translations are on. */
@Composable
fun currentTranslation(st: PlaybackState): String? {
    if (!showTranslation()) return null
    val ly = rememberLyrics(st.current) ?: return null
    val posS = rememberLyricPosition(st)
    val i by remember(ly) { derivedStateOf { ly.indexAt(posS.value) } }
    // during the intro (or an interlude) only the count-in shows: no translation of a line nobody is singing
    val intro by remember(ly) { derivedStateOf { ly.resting(posS.value) } }
    if (intro) return null
    return ly.translationAt(i)
}

// ---------- player ----------
/** The A player's heading: where the music comes from. */
@Composable
internal fun PlayerHeading(st: PlaybackState, modifier: Modifier = Modifier) {
    val p = LocalInk.current.palette
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { Txt(tx("正 在 播 放"), 10.sp, color = p.mu, family = InkFonts.serif); Txt(st.context?.title ?: tx("播放队列"), 12.5.sp, weight = FontWeight.Medium) }
}

/** Share the same corona and cover-edge colours between the portrait and wide player. */
@Composable
internal fun BoxWithConstraintsScope.PlayerCoverDust(
    coverUrl: String?, coverSize: androidx.compose.ui.unit.Dp, playing: Boolean, modifier: Modifier = Modifier, start: Boolean = false, framed: Boolean = true,
) {
    if (!LocalInk.current.isA || coverSize <= 0.dp) return
    val dust by LocalBackend.current.settings.settings.collectAsStateWithLifecycle()
    if (!dust.coverDust || dust.coverDustBorderless) return
    // Borderless modes own both the picture and the pixels that detach from it.
    // Only the framed cover still uses the separate radial field around its frame.
    val frame = with(LocalDensity.current) {
        val w = maxWidth.toPx(); val h = maxHeight.toPx()
        val half = (if (!framed) coverSize else coverSize + 8.dp).toPx() / 2
        val cx = if (start) half else w / 2
        androidx.compose.ui.geometry.Rect(cx - half, h / 2 - half, cx + half, h / 2 + half)
    }
    // a small copy of the cover for the grains' colours (its edge); the last one stays until the next is in
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var edge by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(coverUrl) {
        val url = coverUrl ?: run { edge = null; return@LaunchedEffect }
        sampleCoverBitmap(url, 24)?.let { edge = it; return@LaunchedEffect }
        edge = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val req = coil3.request.ImageRequest.Builder(ctx).data(secureUrl(url).sized(64)).size(24).allowHardware(false).build()
                (coil3.SingletonImageLoader.get(ctx).execute(req) as? coil3.request.SuccessResult)?.image?.toBitmap()
            }.getOrNull()
        }
    }
    CoverDust(frame, playing, dust.coverDustLevel, Modifier.matchParentSize().then(modifier), cover = edge)
}

/** In A, the player drops its frame whether or not ambient particles are enabled. */
@Composable
internal fun coverBorderless(): Boolean {
    if (!LocalInk.current.isA) return false
    val s by LocalBackend.current.settings.settings.collectAsStateWithLifecycle()
    return s.coverDustBorderless
}

/**
 * The player's cover in A. Framed or borderless (无边框), and changing covers by 封面切换: 墨迹过渡 (the usual ink
 * transition round the picture) or 碎裂下落 (the leaving cover crumbles and falls with gravity; 3D 沙盘: as one body of fine sand, in
 * perspective).
 * 冲蚀下落 keeps its own edge and its own change.
 */
@Composable
internal fun PlayerCoverA(
    t: Track, size: androidx.compose.ui.unit.Dp, borderless: Boolean, modifier: Modifier = Modifier,
    framed: Boolean = true, playing: Boolean = false, fallSpace: androidx.compose.ui.unit.Dp = 20.dp,
) {
    if (size <= 0.dp) return
    val s by LocalBackend.current.settings.settings.collectAsStateWithLifecycle()
    val url = t.cover
    val save = Modifier.coverLongPress(url)
    val crumble = s.crumbleCovers(borderless)
    if (borderless && s.coverDustErosion) {
        ErosionFallCover(url, size, playing, s.coverDust, s.coverDustLevel, modifier.then(save), fallSpace = fallSpace)
    } else if (borderless && crumble) {
        BorderlessPlayerCover(url, size, playing, s.coverDust, s.coverDustLevel, modifier.then(save), fallSpace = fallSpace,
            look = s.borderlessLook(), sand = s.coverSand3d)
    } else if (borderless) {
        // the framed cover's ink transition round the borderless picture: each cover is its own, keyed by its picture
        Refresh(rememberArtTrack(t, size, ArtKind.COVER), modifier, picture = true, contentKey = { it.cover ?: it.id }) { tr ->
            BorderlessPlayerCover(tr.cover, size, playing, s.coverDust, s.coverDustLevel, save, fallSpace = fallSpace,
                look = s.borderlessLook(), ownChange = false)
        }
    } else {
        val p = LocalInk.current.palette
        Box(if (framed) modifier.border(1.dp, p.fg).padding(4.dp) else modifier) {
            if (crumble) BorderlessPlayerCover(url, size, playing, particles = false, strength = 0f, modifier = save,
                fallSpace = fallSpace, hard = true, sand = s.coverSand3d)
            else Refresh(rememberArtTrack(t, size), picture = true, contentKey = { it.id }) { t -> Cover(t.cover, size, saveable = true, playing = true) }
        }
    }
}

@Composable
fun PlayerPage(nav: Nav) {
    val ink = LocalInk.current
    if (ink.isD) { LyricsPage(nav); return } // D: the faceplate already shows cover and time; the colour screen is all lyrics
    if (ink.isC) { TuiPlayer(nav, lyricsFocus = nav.top == Route.Lyrics); return } // C: one terminal window for player and lyrics
    val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val st by b.playback.state.collectAsStateWithLifecycle()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val t = st.current ?: return
    Column(Modifier.fillMaxSize()) {
        if (ink.isA) Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).tap { nav.back() }, contentAlignment = Alignment.Center) { Icon(Ic.chevD) }
            PlayerHeading(st, Modifier.weight(1f))
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Box(Modifier.size(38.dp).tap { shareTrack(ctx, t) }, contentAlignment = Alignment.Center) { Icon(Ic.share) }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val cs = minOf(maxWidth - 80.dp, maxHeight - 16.dp, 300.dp)
            PlayerCoverDust(t.cover, cs, st.isPlaying)
            if (ink.isA) PlayerCoverA(t, cs, coverBorderless(), Modifier.tap { nav.go(Route.Lyrics) }, playing = st.isPlaying, fallSpace = (maxHeight - cs) / 2)
            else Box(Modifier.tap { nav.go(Route.Lyrics) }.drawBehind { inkShadow(ink, Offset(7.dp.toPx(), 7.dp.toPx()), size) }.border(2.dp, p.fg)) {
                Refresh(rememberArtTrack(t, cs), picture = true, contentKey = { it.id }) { t -> Cover(t.cover, cs, saveable = true, playing = true) }
            }
        }
        Row(Modifier.padding(start = 26.dp, end = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            Refresh(t, Modifier.weight(1f), contentKey = { it.id }) { t ->
                Column {
                    Txt(t.name, if (ink.isA) 23.sp else 19.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.lyricScroll())
                    t.translation?.takeIf { showTranslation() }?.let { Txt(it, 13.sp, color = p.mu, family = ink.headFont, modifier = Modifier.lyricScroll()) }
                    ArtistAlbumLine(t, 12.sp, p.mu)
                }
            }
            val lk = t.id in liked
            if (ownTrack(t)) Box(Modifier.size(40.dp).tap { scope.launch { b.user.setLiked(t.id, !lk) } }, contentAlignment = Alignment.Center) {
                Refresh(lk) { Icon(Ic.heart, size = 24.dp, style = if (it) IcStyle.LineFill else IcStyle.Line) }
            }
        }
        ProgressBar(st, Modifier.padding(horizontal = 26.dp).padding(top = 12.dp), showSleep = true)
        Controls(st, nav, Modifier.padding(horizontal = 18.dp).padding(top = 6.dp))
        val cur = currentLine(st)
        val curTr = currentTranslation(st)
        val introStep = rememberIntroStep(st)
        val posS = rememberLyricPosition(st)
        Box(Modifier.fillMaxWidth().height(70.dp).padding(top = 8.dp).tap { nav.go(Route.Lyrics) }, contentAlignment = Alignment.TopCenter) {
            // the count-in and the line that follows it change the screen's way (the dots light in place); the dots
            // bigger here too, and centred in the lyric's box (they sat at its top edge, small)
            Refresh<Any>(if (introStep != null) CountIn(introStep) else (cur to curTr), Modifier.fillMaxWidth(), contentKey = ::coverLineKey) { v ->
                if (v is CountIn) Box(Modifier.fillMaxWidth().height(62.dp), contentAlignment = Alignment.Center) { IntroDots(v.step, dot = 10.dp) }
                else {
                    @Suppress("UNCHECKED_CAST") val (l, tr) = v as Pair<LyricLine?, String?>
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        SungLine(l, posS, 14.sp, Modifier.padding(horizontal = 26.dp))
                        tr?.let { Txt(it, 11.sp, color = p.mu, family = ink.headFont, modifier = Modifier.padding(horizontal = 26.dp).lyricScroll(), maxLines = 1) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 30.dp).padding(bottom = 18.dp), horizontalArrangement = Arrangement.SpaceAround) {
            // local songs have no download or comments; other platforms' songs show what their platform has
            val showC = Feature.COMMENTS in t.platform.features
            val count by load(t.id, memo = "ccount", entrance = false) { if (showC) comments.count(t.id) else Outcome.Failure(AppError.NotAvailable(Unavailable.REMOVED)) }
            val cLabel = (count as? Outcome.Success)?.value?.let { compactCount(it) } ?: tx("评论")
            (listOfNotNull((Ic.download to tx("下载")).takeIf { t.platform != Platform.LOCAL && t.platform != Platform.IMPORTED }, (Ic.comment to cLabel).takeIf { showC }, Ic.timer to (if (st.sleepMode) tx("睡眠中") else st.sleepTimerEndsAtElapsedMs?.let { tx("定时中") } ?: tx("定时")),
                (Ic.close to tx("不喜欢")).takeIf { t.platform == Platform.NETEASE && st.context?.type == QueueContext.Type.FM }) + listOf(Ic.more to tx("更多"))).forEach { (icon, l) ->
                Column(Modifier.width(46.dp).tap {
                    when (icon) { Ic.download -> scope.launch { b.downloads.enqueue(listOf(t)) }; Ic.timer -> nav.sheetSleep = true
                        Ic.comment -> nav.go(Route.Comments(t.id, t.name)); Ic.more -> nav.menuTrack = t
                        Ic.close -> scope.launch { b.discover.fmTrash(t.id); b.playback.next() } }
                }, horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon, color = p.mu); Txt(l, 9.5.sp, color = p.mu) }
            }
        }
    }
}

@Composable
fun ProgressBar(st: PlaybackState, modifier: Modifier = Modifier, showSleep: Boolean = false) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val posS = rememberPosition(st)
    val frac = rememberFraction(posS, st.durationMs)
    val drag = remember { mutableStateOf<Float?>(null) }
    // buffering: playing still, and a band of ink runs along the bar while the stream catches up
    val sweep = rememberBufferSweep(st.isBuffering && st.isPlaying)
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(28.dp).live().seekable(drag, st.durationMs) { b.playback.seekTo(it) }.seekKeys(b.playback, st) { posS.value }.graphicsLayer()) {
            val f = drag.value ?: frac.value; val y = size.height / 2
            val buf = (st.bufferedMs.toFloat() / st.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
            if (ink.isC) {
                var x = 0f; val c = 3.dp.toPx(); val g = 1.dp.toPx()
                while (x < size.width) {
                    drawRect(if (x < size.width * f) p.fg else if (x < size.width * buf) p.mu2 else p.fa, Offset(x, y - 2.dp.toPx()), Size(c, 4.dp.toPx()))
                    // the LCD's way: cells darken in a band running along, in whole steps
                    lcdStep(sweep.at((x + c / 2) / size.width)).takeIf { it > 0f }?.let { drawRect(p.fg.copy(alpha = it), Offset(x, y - 2.dp.toPx()), Size(c, 4.dp.toPx())) }
                    x += c + g
                }
                drawRect(p.fg, Offset(size.width * f - 3.dp.toPx(), y - 6.dp.toPx()), Size(6.dp.toPx(), 12.dp.toPx()))
            } else {
                drawRect(p.ln, Offset(0f, y - 1.dp.toPx()), Size(size.width, 2.dp.toPx()))
                drawRect(p.mu2, Offset(0f, y - 1.dp.toPx()), Size(size.width * buf, 2.dp.toPx()))      // buffered so far
                drawRect(p.fg, Offset(0f, y - 1.dp.toPx()), Size(size.width * f, 2.dp.toPx()))
                drawInkSweep(sweep, y, p.fg)
                drawCircle(p.fg, 5.dp.toPx(), Offset(size.width * f, y))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val fam = if (ink.isC) InkFonts.pixel else if (ink.isA) InkFonts.serif else InkFonts.sans
            drag.value?.let { Txt(fmt((it * st.durationMs).toLong()), if (ink.isC) 9.5.sp else 10.5.sp, color = p.fg, family = fam) } ?: TimeText(posS, if (ink.isC) 9.5.sp else 10.5.sp, p.mu, fam)
            if (showSleep) SleepReadout(st, inset = 9.dp)
            Spacer(Modifier.weight(1f))
            Box(contentAlignment = Alignment.Center) {
                // the badge's room is always kept, invisible while there is no badge: between two songs (the next
                // one's quality not known until its stream is found) and while buffering the row was lower, and the
                // bar above it dropped and came back up at every song change
                Box(Modifier.alpha(0f).padding(horizontal = 8.dp, vertical = 4.dp)) { Box(Modifier.border(1.dp, p.mu).padding(horizontal = 3.dp)) { Txt(qualityName(Quality.STANDARD), 9.sp, color = p.mu) } }
                if (st.isBuffering && st.isPlaying) BufferingNote(st)
                else st.quality?.let { q ->
                    val nav = LocalNav.current
                    // tap to choose the quality (nothing to choose for a song playing its own file); the touch area is
                    // bigger than the little badge
                    Box((if (st.canChooseQuality) Modifier.tap { nav.sheetQuality = true } else Modifier).padding(horizontal = 8.dp, vertical = 4.dp)) { Box(Modifier.border(1.dp, p.mu).padding(horizontal = 3.dp)) { Txt(qualityName(q), 9.sp, color = p.mu) } }
                }
            }
            Spacer(Modifier.weight(1f))
            Txt(fmt(st.durationMs), if (ink.isC) 9.5.sp else 10.5.sp, color = p.mu, family = fam)
        }
    }
}

private fun Modifier.pointerTapX(onX: (Float) -> Unit) = pointerInput(Unit) { detectTapGestures { onX(it.x) } }

@Composable
fun Controls(st: PlaybackState, nav: Nav, modifier: Modifier = Modifier, compact: Boolean = false) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val modeIcon = playModeIcon(st)
    @Composable fun key(icon: String, big: Boolean = false, fill: Boolean = false, muted: Boolean = false, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
        val shape = when {
            ink.isC -> Modifier.size(if (big) 66.dp else 46.dp, if (big) 48.dp else 40.dp).border(1.5.dp, p.fg).background(if (big) p.fg else Color.Transparent)
            ink.isD -> Modifier.size(if (big) 58.dp else 42.dp, if (big) 44.dp else 38.dp).border(if (big) 1.5.dp else 1.dp, if (big) p.fg else ink.faceLine)
            big -> Modifier.size(if (compact) 48.dp else 62.dp).background(p.fg)
            else -> Modifier.size(46.dp)
        }
        val m = if (big) shape.then(KeyPlace(begins = true)) else shape
        Box(if (onLong != null) m.tapHold(onClick, onLong) else m.tap(onClick), contentAlignment = Alignment.Center) {
            val c = if (big && !ink.isD) p.bg else if (muted) p.mu else p.fg
            // only the symbol changes (play / pause, repeat mode): the key itself stays put, the icon blurs across
            Refresh(icon) { Icon(it, size = if (big) 26.dp else 22.dp, color = c, style = if (fill) IcStyle.LineFill else IcStyle.Line) }
        }
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        key(modeIcon, muted = !st.heartOn(), onLong = { nav.sheetMode = true }) { cyclePlayMode(b, st) }
        key(Ic.prev, fill = true) { b.playback.previous() }
        key(if (st.isPlaying) Ic.pause else Ic.play, big = true, fill = true) { b.playback.toggle() }
        key(Ic.next, fill = true) { b.playback.next() }
        key(Ic.queue, muted = true) { nav.sheetQueue = true }
    }
}

// ---------- lyrics ----------
@Composable
fun LyricsPage(nav: Nav) {
    val ink = LocalInk.current
    when {
        ink.isA -> LyricsA(nav)
        ink.isC -> TuiPlayer(nav, lyricsFocus = nav.top == Route.Lyrics)
        else -> LyricsD(nav)
    }
}

/**
 * A: Apple-Music-like column. The current line sits at 26% of the height and ink soaks into each sung character.
 * Lines further away blur, and the blur is cut into diffused grain (design-spec 7.1).
 */
@Composable
internal fun LyricsA(nav: Nav, wide: Boolean = false, strip: Boolean = false, onBlank: (() -> Unit)? = null) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    val t = st.current ?: return
    val ly = rememberLyrics(t)
    val posS = rememberPosition(st); val lyS = rememberLyricPosition(st, posS)
    val idx by remember(ly) { derivedStateOf { ly?.indexAt(lyS.value) ?: 0 } }
    if (glEffects) LaunchedEffect(Unit) { warmGl(DITHER) }
    if (runtimeShaders && !ink.instant && ly?.lines?.isNotEmpty() == true) {
        val effects = rememberLyricDither(p.fg, p.mu)
        LaunchedEffect(effects) {
            // Let the lyric page draw first; shader preparation must not compete with its initial layout.
            withFrameNanos { }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                for (q in (3 * BLUR_STEPS) downTo 1) {
                    if (!isActive) break
                    effects.effect(q, past = false)
                    effects.effect(q, past = true)
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (!wide) Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(38.dp).tap { nav.back() }, contentAlignment = Alignment.Center) { Icon(Ic.chevD) }
            Cover(t.cover, 44.dp, playing = true)
            Column(Modifier.weight(1f)) { Txt(t.name, 15.sp, weight = FontWeight.SemiBold, family = InkFonts.serif, modifier = Modifier.lyricScroll()); ArtistAlbumLine(t, 11.sp, p.mu, album = false); BufferingNote(st) }
            // translation on/off, only when this song has one
            if (ly?.translation?.any { it.text.isNotBlank() } == true) {
                val on = showTranslation(); val scope = rememberCoroutineScope()
                Box(Modifier.size(38.dp).tap { scope.launch { b.settings.update { it.copy(showTranslation = !it.showTranslation) } } }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(24.dp).border(1.dp, p.fg).background(if (on) p.fg else Color.Transparent), contentAlignment = Alignment.Center) {
                        Txt(tx("译"), 12.sp, color = if (on) p.bg else p.fg, family = InkFonts.serif)
                    }
                }
            } else Box(Modifier.size(38.dp))
        }
        val trOn = showTranslation()
        // [strip]: the phone-landscape player's lyric band, a few lines between the title and the controls
        LyricColumn(ly, idx, anchor = if (strip) .36f else .26f, modifier = Modifier.weight(1f), lineGap = if (strip) 10.dp else 18.dp,
            onBlankTap = onBlank ?: { nav.toPlayer() }, pos = lyS) { i, line, d ->
            val size = if (strip) 21.sp else if (wide) 30.sp else 23.sp
            // balanced wrapping: a line just too long for the width broke with its last character alone on the next
            // line ("…对面的屋 / 顶"); now both lines are about as long
            val style = ts(size, FontWeight.Bold, InkFonts.serif).copy(lineHeight = size * 1.36f, lineBreak = androidx.compose.ui.text.style.LineBreak.Heading)
            // one blur modifier for both branches, so a line keeps its animation when it becomes (or stops being) current
            // a long press shares from this line (歌词分享)
            val m = Modifier.padding(start = if (strip) 2.dp else 26.dp, end = 26.dp).fingerOnly().tapHold({ b.seekTo(line) }, { nav.lyricShare = LyricShareReq(t, i) })
            // emphasis eases in and out with the glide (it used to switch at once): e 1 = the current line's colours
            val e by androidx.compose.animation.core.animateFloatAsState(if (d == 0) 1f else 0f,
                if (ink.instant) androidx.compose.animation.core.snap() else tween(600, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "emph")
            val base = if (d < 0) p.mu2.copy(alpha = .7f) else p.mu2
            // One text, laid out once, in the unsung colour; the sung part is painted over it at draw time, clipped to
            // the sung characters' boxes (the next one soaks in by alpha). It used to rebuild the line with one colour
            // span per character at every step: each span is drawn as its own run snapped to whole pixels, so as the
            // boundary moved the glyphs beside it shifted by a pixel and the whole line shimmered.
            val unsung = lerpColor(base, p.mu, e); val sung = lerpColor(base, p.fg, e)
            val words = !line.words.isNullOrEmpty() && LyricPrefs.wordByWord
            val n = line.text.length.coerceAtLeast(1)
            val prog = remember(lyS, line, d, words) { derivedStateOf {
                when { d < 0 -> 1f; d > 0 -> 0f; !words -> 1f
                    else -> (line.progress(lyS.value) * n * 16).toInt() / (n * 16f) }
            } }
            var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
            // (the line and its translation in one layer: they go in and out of focus together)
            val under = if (trOn) ly?.translationAt(i) else null
            val plain = remember(line.text, under) { oneInk(line.text) && (under == null || oneInk(under)) }
            val inks = if (plain && e == 0f && d != 0) LyricInks(base.copy(alpha = 1f), p.mu.copy(alpha = 1f), if (under == null) Int.MAX_VALUE else layout?.size?.height ?: 0) else null
            Column(Modifier.lyricBlur(d, inks)) {
            androidx.compose.foundation.text.BasicText(line.text, m.screenGlyphs(ink.theme).drawWithContent {
                drawContent()
                val l = layout ?: return@drawWithContent
                if (e <= 0f) return@drawWithContent
                drawSung(l, line.text.length, prog.value, sung)
            }, style.copy(color = unsung), onTextLayout = { layout = it })
            under?.let { tr ->
                InkText(tr, ts(if (strip) 13.sp else if (wide) 17.sp else 14.sp, FontWeight.Medium, InkFonts.serif), Modifier.padding(start = if (strip) 2.dp else 26.dp, end = 26.dp).padding(top = 4.dp), color = p.mu)
            }
            }
        }
        if (!wide) Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 18.dp, top = 4.dp)) {
            val frac = rememberFraction(posS, st.durationMs)
            val drag = remember { mutableStateOf<Float?>(null) }
            val sweep = rememberBufferSweep(st.isBuffering && st.isPlaying)
            Canvas(Modifier.fillMaxWidth().height(24.dp).live().seekable(drag, st.durationMs) { b.playback.seekTo(it) }.seekKeys(b.playback, st) { posS.value }.graphicsLayer()) {
                val y = size.height / 2; val f = drag.value ?: frac.value
                val buf = (st.bufferedMs.toFloat() / st.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
                drawRect(p.ln, Offset(0f, y - 1.dp.toPx()), Size(size.width, 2.dp.toPx())); drawRect(p.mu2, Offset(0f, y - 1.dp.toPx()), Size(size.width * buf, 2.dp.toPx()))
                drawRect(p.fg, Offset(0f, y - 1.dp.toPx()), Size(size.width * f, 2.dp.toPx()))
                drawInkSweep(sweep, y, p.fg, 5.5.dp.toPx())
                if (drag.value != null) drawRect(p.fg, Offset(size.width * f - 1.5.dp.toPx(), y - 7.dp.toPx()), Size(3.dp.toPx(), 14.dp.toPx()))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                drag.value?.let { Txt(fmt((it * st.durationMs).toLong()), 10.5.sp) } ?: TimeText(posS, 10.5.sp, p.mu, InkFonts.sans); Spacer(Modifier.weight(1f))
                Box(Modifier.size(42.dp).tap { b.playback.previous() }, contentAlignment = Alignment.Center) { Icon(Ic.prev, style = IcStyle.LineFill) }
                Box(Modifier.padding(horizontal = 30.dp).size(42.dp).border(1.5.dp, p.fg).tap { b.playback.toggle() }, contentAlignment = Alignment.Center) { Refresh(st.isPlaying) { Icon(if (it) Ic.pause else Ic.play, style = IcStyle.Fill) } }
                Box(Modifier.size(42.dp).tap { b.playback.next() }, contentAlignment = Alignment.Center) { Icon(Ic.next, style = IcStyle.LineFill) }
                Spacer(Modifier.weight(1f)); Txt(fmt(st.durationMs), 10.5.sp, color = p.mu)
            }
        }
    }
}

fun lerpColor(a: Color, b: Color, t: Float) = androidx.compose.ui.graphics.lerp(a, b, t)

/** True while the user is browsing the lyrics by hand: lines come into focus so every line is readable. */
val LocalLyricBrowsing = androidx.compose.runtime.compositionLocalOf { false }

/**
 * Scrolling lyric column: the current line glides to [anchor] (fraction of height). [centered] centres the line on the anchor.
 *
 * Lyrics can be dragged: while browsing (and 3 s after the finger lifts) the column stops following the song, a guide
 * line marks the anchor with that line's time and a play button that seeks there; then it glides back.
 */
@Composable
fun LyricColumn(ly: Lyrics?, idx: Int, anchor: Float, modifier: Modifier = Modifier, lineGap: androidx.compose.ui.unit.Dp = 0.dp,
                centered: Boolean = false, align: Alignment.Horizontal = Alignment.Start, durationMs: Int = 600,
                draggable: Boolean = true, onBlankTap: (() -> Unit)? = null, pos: androidx.compose.runtime.State<Long>? = null,
                line: @Composable (Int, LyricLine, Int) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var browsing by remember { mutableStateOf(false) }
    LaunchedEffect(dragged, list.isScrollInProgress) {
        if (dragged) browsing = true
        else if (browsing && !list.isScrollInProgress) { kotlinx.coroutines.delay(3000); browsing = false }
    }
    // a tap that no line takes (the space around and between lines) goes back to the cover
    val blank by rememberUpdatedState(onBlankTap)
    BoxWithConstraints(modifier.fillMaxWidth().then(if (onBlankTap != null) Modifier.pointerInput(Unit) {
        detectTapGestures { blank?.invoke() }
    } else Modifier)) {
        val top = maxHeight * anchor
        var placed by remember(ly) { mutableStateOf(false) }
        // while nobody sings no line is current: the count-in sits at the anchor, in list item 0 before the first line,
        // or under the line before it, in that line's item (line i is item i + 1). [cur]: the last line begun, -1 in the intro
        val rest by remember(ly, pos) { derivedStateOf { if (pos != null) ly?.restAt(pos.value) else null } }
        val resting = rest != null
        val cur = rest?.let { it.next - 1 } ?: idx
        val introStep by remember(ly, pos) { derivedStateOf { if (pos != null) ly?.countInStep(pos.value) else null } }
        val gaps = remember(ly) { ly?.lines?.indices?.filterTo(HashSet()) { ly.interludeAfter(it) != null }.orEmpty() }
        val dotsRoom = with(LocalDensity.current) { 40.dp.roundToPx() }; val underDots = with(LocalDensity.current) { (lineGap / 2).roundToPx() }
        LaunchedEffect(ly, cur, resting, browsing) {
            if (ly == null || ly.lines.isEmpty() || browsing) return@LaunchedEffect
            val target = cur + 1
            // centre the line on the anchor once its height is known; the first placement jumps, later ones glide
            // (an interlude's dots: the bottom of their line's item)
            fun half(): Int {
                val size = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.size ?: 0
                return if (resting && cur >= 0) (size - underDots - if (centered) dotsRoom / 2 else dotsRoom).coerceAtLeast(0) else if (centered) size / 2 else 0
            }
            if (!placed || ink.instant) { list.scrollToItem(target); list.scrollToItem(target, half()); placed = true; return@LaunchedEffect }
            // glide with one even ease-out (the default spring started fast and settled late)
            val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            if (info != null) list.animateScrollBy((info.offset + half()).toFloat(), tween(durationMs, easing = androidx.compose.animation.core.CubicBezierEasing(.3f, .0f, .2f, 1f)))
            else list.animateScrollToItem(target, half())
        }
        // the line under the guide while browsing: the one the guide runs through. Item offsets start at the top
        // padding, which is the guide itself (offset 0); measuring them against the padding's height again picked a
        // line further down, so play started from a later line than the one shown under the guide
        val aimed by remember(ly) { derivedStateOf {
            val items = list.layoutInfo.visibleItemsInfo.filter { it.index > 0 }
            val hit = items.firstOrNull { it.offset <= 0 && it.offset + it.size > 0 }
                ?: items.minByOrNull { kotlin.math.abs(it.offset + it.size / 2f) }
            ((hit?.index ?: (idx + 1)) - 1).coerceAtLeast(0)
        } }
        if (ly == null || ly.lines.isEmpty()) { NoLyrics(ly, Modifier.fillMaxSize()); return@BoxWithConstraints }
        val ahead = remember(list) { LyricAhead(list) }
        CompositionLocalProvider(LocalLyricBrowsing provides browsing, LocalLyricAhead provides ahead) {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), state = list, userScrollEnabled = draggable && !ink.eink,
                contentPadding = PaddingValues(top = top, bottom = maxHeight), horizontalAlignment = align) {
                val lines = ly?.lines.orEmpty()
                // the intro: the count-in sits at the anchor where the current line will be, the lines wait below it
                // (none lit yet). The dots are their own item, not a lyric line; they come and go the screen's way
                // (the dots light in place). A song with a count-in keeps the item's room all along: closing it as
                // the first line came would pull every line up under the glide to that line
                val hasIntro = lines.isNotEmpty() && lines[0].startMs > 0
                item(key = "intro") {
                    Box(Modifier.fillMaxWidth().height(if (hasIntro) 40.dp else 0.dp), contentAlignment = if (align == Alignment.CenterHorizontally) Alignment.Center else Alignment.CenterStart) {
                        // going, the dots keep their last look: all three lit (the count-in's end)
                        ScreenVisibility(rest?.next == 0) { IntroDots(introStep ?: 3, Modifier.padding(horizontal = 26.dp), dot = 11.dp) }
                    }
                }
                items(lines.size) { i -> Column(Modifier.padding(vertical = lineGap / 2), horizontalAlignment = align) {
                    // with nobody singing the line before the dots is a past one, and none is the current one
                    line(i, lines[i], if (resting && i <= cur) i - cur - 1 else i - cur)
                    // an interlude's dots, in room of their own that is there all along, like the intro's
                    if (i in gaps) Box(Modifier.fillMaxWidth().height(40.dp), contentAlignment = if (align == Alignment.CenterHorizontally) Alignment.Center else Alignment.CenterStart) {
                        ScreenVisibility(rest?.next == i + 1) { IntroDots(introStep ?: 3, Modifier.padding(horizontal = 26.dp), dot = 11.dp) }
                    }
                } }
            }
        }
        ScreenVisibility(browsing, Modifier.offset(y = top - 14.dp), fadeOnly = true) { ly.lines.getOrNull(aimed)?.let { l ->
            Row(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(fmt(b.timeOf(l)), 10.sp, color = p.mu, family = if (ink.isA) InkFonts.serif else InkFonts.pixel)
                Canvas(Modifier.weight(1f).height(1.dp).padding(horizontal = 6.dp)) {
                    var x = 0f; while (x < size.width) { drawRect(p.mu, Offset(x, 0f), Size(3.dp.toPx(), size.height)); x += 6.dp.toPx() }
                }
                Box(Modifier.size(28.dp).border(1.dp, p.fg).background(p.bg).tap {
                    b.seekTo(l); browsing = false
                }, contentAlignment = Alignment.Center) {
                    Icon(Ic.play, size = 14.dp, style = IcStyle.Fill)
                }
            }
        } }
    }
}

/**
 * E-ink blur (design-spec 7.1): the line is blurred, then thresholded against a fine noise so it is drawn with two
 * colours only, ink dots on paper. The distance to the current line is animated, so a line dissolves into dots (or
 * gathers back into solid type) over the same 0.6 s as the scroll, and neighbours stay close to the current line:
 *   distance 1: 0.55dp blur, 83% dots (close to the current line's gray);  2: 1.5dp, 66%;  3+: 2.85dp, 49%.
 * Needs RuntimeShader (Android 13+); older versions fall back to a light blur cut into grain.
 */
@Composable
internal fun Modifier.lyricBlur(distance: Int, inks: LyricInks? = null): Modifier {
    val ink = LocalInk.current
    val target = if (LocalLyricBrowsing.current) 0f else minOf(3, kotlin.math.abs(distance)).toFloat()
    val d = androidx.compose.animation.core.animateFloatAsState(target,
        if (ink.instant) androidx.compose.animation.core.snap() else tween(600, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "blur")
    return lyricBlurAt({ d.value }, distance < 0, inks.takeIf { rememberWorkedOut(it != null && !ink.instant) { d.value != target } })
}

/**
 * A line drawn in one colour ([line]; from [split] px down, its translation, in [under]): all its blur has to know is how
 * much ink covers a point, so it can be worked out ahead ([LEVEL]). Not the current line, whose words fill up, nor one
 * with emoji, which bring their own colours ([oneInk]).
 */
internal data class LyricInks(val line: Color, val under: Color, val split: Int)

/** Whether [text] is drawn in the text's own colour only: anything a colour font may take over is left out. */
internal fun oneInk(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text.codePointAt(i)
        if (c in 0x1F000..0x1FFFF || c in 0x2190..0x2BFF || c in 0xE0000..0xE0FFF || c in 0xFE00..0xFE0F || c == 0x20E3 || c == 0xA9 || c == 0xAE ||
            c == 0x203C || c == 0x2049 || c == 0x2122 || c == 0x2139 || c == 0x3030 || c == 0x303D || c == 0x3297 || c == 0x3299) return false
        i += Character.charCount(c)
    }
    return true
}

/**
 * Lets the lines of a lyric page work out their blur ahead, one a frame, while nothing moves: all at once they would
 * hold up a frame, and as the page opens or scrolls there is enough to draw.
 */
internal class LyricAhead(private val list: androidx.compose.foundation.lazy.LazyListState) {
    private val turn = kotlinx.coroutines.sync.Mutex()
    private var opened = false
    suspend fun myTurn(moving: () -> Boolean) = turn.withLock {
        if (!opened) { kotlinx.coroutines.delay(500); opened = true }
        do {
            snapshotFlow { list.isScrollInProgress || moving() }.first { !it }
            androidx.compose.runtime.withFrameNanos { }
        } while (list.isScrollInProgress || moving())
    }
}
internal val LocalLyricAhead = androidx.compose.runtime.staticCompositionLocalOf<LyricAhead?> { null }

@Composable
private fun rememberWorkedOut(can: Boolean, moving: () -> Boolean): Boolean {
    val ahead = LocalLyricAhead.current
    val busy by rememberUpdatedState(moving)
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(can, ahead) { if (!can) ready = false else if (ahead != null && !ready) { ahead.myTurn { busy() }; ready = true } }
    return can && ready
}

/**
 * [lyricBlur] at a given (possibly fractional) distance; split out so tests can render the in-between states.
 *
 * Without [inks] every step of the way blurs the line afresh and cuts it into dots: several passes a line. A page of
 * lines doing that at once (dragging brings all of them into focus) took several frames' time, so the list trailed
 * behind the finger. With [inks] the line's blurs are worked out once and kept (the inner layer, [LyricLevels]), and a
 * step only mixes them and cuts the dots (the outer one): the same picture at 0, 1, 2 and 3 lines' distance, and on the
 * way one that cannot be told from it.
 */
@Composable
internal fun Modifier.lyricBlurAt(dist: () -> Float, past: Boolean, inks: LyricInks? = null): Modifier {
    val p = LocalInk.current.palette
    if (runtimeShaders) {
        val effects = rememberLyricDither(p.fg, p.mu)
        val m = effects.margin
        val mixes = if (inks == null) null else remember(effects, inks) { effects.mixes(inks) }
        fun q() = (dist() * BLUR_STEPS).roundToInt().coerceIn(0, 3 * BLUR_STEPS)
        return this
            // (the outer layer has room for the blur all round: a layer keeps nothing past its own edges)
            .layout { content, c -> val r = content.measure(c.offset(2 * m, 2 * m)); layout(r.width - 2 * m, r.height - 2 * m) { r.place(-m, -m) } }
            .graphicsLayer {
                renderEffect = mixes?.effect(q(), past)
                clip = mixes != null
            }
            .layout { content, c -> val r = content.measure(c.offset(-2 * m, -2 * m)); layout(r.width + 2 * m, r.height + 2 * m) { r.place(m, m) } }
            .graphicsLayer {
                if (mixes != null) {
                    renderEffect = effects.levels
                    shape = effects.outline(3 * BLUR_STEPS)
                    clip = true
                    return@graphicsLayer
                }
                val q = q()
                renderEffect = if (q == 0) null else effects.effect(q, past)
                // A quantized step keeps the same outline between frames. The outline still follows the
                // layer size and the exact reach of that step, without recreating a Shape during every draw.
                shape = if (q == 0) androidx.compose.ui.graphics.RectangleShape else effects.outline(q)
                clip = q != 0
            }
    }
    if (glEffects) return glLyricBlur(dist, past)
    val level = dist().roundToInt()
    if (level <= 0) return this
    val radius = with(LocalDensity.current) { (listOf(0f, 1.0f, 2.2f, 3.4f)[level]).dp.toPx() }
    val tile = remember(level) { dissolveTile(listOf(0f, .1f, .24f, .4f)[level]) }
    return this.graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        if (Build.VERSION.SDK_INT >= 31 && radius > 0f) renderEffect = BlurEffect(radius, radius, TileMode.Decal)
    }.drawWithContent {
        drawContent()
        drawRect(ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)), blendMode = BlendMode.DstIn)
    }
}

/** The same by OpenGL (Android 10 to 12, see GlEffects). */
@androidx.annotation.RequiresApi(29)
@Composable
private fun Modifier.glLyricBlur(dist: () -> Float, past: Boolean): Modifier {
    val p = LocalInk.current.palette
    val gl = rememberGlLayer(ink.music.ui.theme.GlUse.Lyrics)
    val asked by rememberUpdatedState(dist)
    val step = remember { derivedStateOf { (asked() * BLUR_STEPS).roundToInt().coerceIn(0, 3 * BLUR_STEPS) } }
    val away = remember { derivedStateOf { step.value > 0 } }
    return this.graphicsLayer {
        val q = step.value
        if (q == 0) { gl.off(); return@graphicsLayer }
        val d = q / BLUR_STEPS.toFloat()
        val radius = lyricBlurRadius(d, density)
        val reach = blurReach(radius) + 1f
        gl.through(DITHER, if (radius < .3f) 0f else radius, wholeBox(-reach, -reach, size.width + reach, size.height + reach),
            margin = kotlin.math.ceil(blurReach(lyricBlurRadius(3f, density))).toInt() + 1, lively = true) {
            lyricDots(it, d, past, if (past) p.fg else p.mu, p.mu, density)
        }
    }.drawWithContent {
        if (!away.value) drawContent()
        else with(gl) {
            take { this@drawWithContent.drawContent() }
            // (a line that has only just come in, still without its first picture: not sharp for that moment)
            if (has) show() else if (refused || step.value < BLUR_STEPS / 2) drawContent()
        }
    }
}

/** Distance is quantized to 1/40, up to three lyric lines away. */
private const val BLUR_STEPS = 40

internal const val DITHER = """
uniform shader content;
uniform half4 ink;
uniform float gain;
uniform float dots;
uniform float cell;
uniform float sharp;   // 1 next to the current line: smooth coverage; 0: two-tone dots
half4 main(float2 p) {
    half4 c = content.eval(p);
    if (c.a <= 0.0) return half4(0);
    float a = clamp(float(c.a) * gain, 0.0, 1.0) * dots;
    float2 q = floor(p / cell);
    float t = fract(52.9829189 * fract(dot(q, float2(0.06711056, 0.00583715))));
    // the last stretch to the sharp line: the dots melt into the line's own smooth edges, and the ink turns into the
    // line's own colour, so nothing snaps when the effect lets go
    float k = mix(a > t ? 1.0 : 0.0, a, sharp);
    float3 own = c.a > 0.001 ? float3(c.rgb) / float(c.a) : float3(ink.rgb);
    return half4(half3(mix(float3(ink.rgb), own, sharp) * k), half(k));
}
"""

/** How much of a line covers a point: sharp (r), and blurred as 1, 2 and 3 lines from the current one (g, b, a). */
private const val LEVEL = """
uniform shader content;
uniform float4 to;
half4 main(float2 p) { return half4(to * float(content.eval(p).a)); }
"""

/** [DITHER] with the blur mixed from a line's worked out levels ([LEVEL]), and its own colours given. */
internal const val DITHER_LEVELS = """
uniform shader content;
uniform float4 level;  // how much of each
uniform float4 most;   // never more than this much of the next one up
uniform float margin;  // the line starts this far in (px)
uniform float split;   // its translation starts this far down it (px)
uniform half4 own;
uniform half4 under;
uniform half4 ink;
uniform float gain;
uniform float dots;
uniform float cell;
uniform float sharp;
half4 main(float2 p) {
    float4 l = float4(content.eval(p));
    float c = min(dot(l, level), dot(l, most));
    if (c <= 0.0) return half4(0);
    float a = clamp(c * gain, 0.0, 1.0) * dots;
    float2 at = p - margin;
    float2 q = floor(at / cell);
    float t = fract(52.9829189 * fract(dot(q, float2(0.06711056, 0.00583715))));
    float k = mix(a > t ? 1.0 : 0.0, a, sharp);
    float3 o = at.y < split ? float3(own.rgb) : float3(under.rgb);
    return half4(half3(mix(float3(ink.rgb), o, sharp) * k), half(k));
}
"""

private data class LyricDitherKey(val foreground: Color, val muted: Color, val density: Float)
private val lyricDithers = LinkedHashMap<LyricDitherKey, LyricDither>(4, .75f, true)

@Composable
private fun rememberLyricDither(foreground: Color, muted: Color): LyricDither {
    val density = LocalDensity.current.density
    return remember(foreground, muted, density) {
        val key = LyricDitherKey(foreground, muted, density)
        synchronized(lyricDithers) {
            lyricDithers.getOrPut(key) { LyricDither(key) }.also {
                if (lyricDithers.size > 4) lyricDithers.remove(lyricDithers.keys.first())
            }
        }
    }
}

private class LyricDither(private val key: LyricDitherKey) {
    private val count = 3 * BLUR_STEPS + 1
    private val effects = java.util.concurrent.atomic.AtomicReferenceArray<androidx.compose.ui.graphics.RenderEffect>(count * 2)
    private val outlines = Array(count) { q ->
        val d = q / BLUR_STEPS.toFloat()
        LyricBlurOutline(blurReach(lyricBlurRadius(d, key.density)) + 1f)
    }

    fun outline(q: Int): androidx.compose.ui.graphics.Shape = outlines[q]

    /** As far as any step's blur reaches (px). */
    val margin = kotlin.math.ceil(blurReach(lyricBlurRadius(3f, key.density))).toInt() + 1

    /** The line's blurs in one picture ([LEVEL]), the same for every step: the system keeps it while the line stays as it is. */
    @get:androidx.annotation.RequiresApi(33)
    val levels: androidx.compose.ui.graphics.RenderEffect by lazy {
        fun level(n: Int): android.graphics.RenderEffect {
            val sh = android.graphics.RuntimeShader(LEVEL).apply { setFloatUniform("to", FloatArray(4) { if (it == n) 1f else 0f }) }
            val only = android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content")
            val radius = lyricBlurRadius(n.toFloat(), key.density)
            return if (radius < .3f) only else android.graphics.RenderEffect.createChainEffect(only,
                android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.DECAL))
        }
        (1..3).fold(level(0)) { all, n -> android.graphics.RenderEffect.createBlendModeEffect(all, level(n), android.graphics.BlendMode.PLUS) }.asComposeRenderEffect()
    }

    private val mixed = object : android.util.LruCache<LyricInks, LyricMixes>(8) {}
    fun mixes(inks: LyricInks): LyricMixes = synchronized(mixed) { mixed.get(inks) ?: LyricMixes(key, inks).also { mixed.put(inks, it) } }

    @androidx.annotation.RequiresApi(33)
    fun effect(q: Int, past: Boolean): androidx.compose.ui.graphics.RenderEffect {
        val slot = q + if (past) count else 0
        effects.get(slot)?.let { return it }
        // No lock during native shader construction: a draw racing the background preparation
        // may build this one step itself, but never waits for the background thread.
        val ready = createLyricDither(q, past, if (past) key.foreground else key.muted, key.muted, key.density)
        return if (effects.compareAndSet(slot, null, ready)) ready else checkNotNull(effects.get(slot))
    }
}

/** [LyricDither]'s steps for a line whose blurs are worked out: each only mixes them and cuts the dots. */
private class LyricMixes(private val key: LyricDitherKey, private val inks: LyricInks) {
    private val effects = arrayOfNulls<androidx.compose.ui.graphics.RenderEffect>((3 * BLUR_STEPS + 1) * 2)
    private val margin = kotlin.math.ceil(blurReach(lyricBlurRadius(3f, key.density))).toInt() + 1
    // (one shader for all the steps: an effect keeps the values it was made with)
    @get:androidx.annotation.RequiresApi(33)
    private val sh by lazy(LazyThreadSafetyMode.NONE) { android.graphics.RuntimeShader(DITHER_LEVELS) }

    @androidx.annotation.RequiresApi(33)
    fun effect(q: Int, past: Boolean): androidx.compose.ui.graphics.RenderEffect = effects[2 * q + if (past) 1 else 0] ?: run {
        val d = q / BLUR_STEPS.toFloat()
        lyricDots(AgslInputs(sh), d, past, if (past) key.foreground else key.muted, key.muted, key.density)
        sh.setFloatUniform("level", lyricLevels(d, key.density))
        sh.setFloatUniform("most", lyricMost(d, key.density))
        sh.setFloatUniform("margin", margin.toFloat())
        sh.setFloatUniform("split", inks.split.toFloat())
        sh.setFloatUniform("own", inks.line.red, inks.line.green, inks.line.blue, 1f)
        sh.setFloatUniform("under", inks.under.red, inks.under.green, inks.under.blue, 1f)
        android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content").asComposeRenderEffect()
    }.also { effects[2 * q + if (past) 1 else 0] = it }
}

/** How wide the blur is [d] lines from the current one (px). */
internal fun lyricBlurRadius(d: Float, density: Float) = (.35f * d + .2f * d * d) * density

private fun lyricVariance(d: Float, density: Float) = lyricBlurRadius(d, density).let { r -> if (r < .3f) 0.0 else (.57735 * r + .5).let { it * it } }

/**
 * The next wider worked out blur, times the most a narrower one can be of it anywhere (the ratio of their variances): it
 * keeps what the fit leaves far outside the strokes, where nothing should be, from showing as single stray dots.
 */
internal fun lyricMost(d: Float, density: Float): FloatArray {
    val to = lyricVariance(d, density); val up = (0..3).first { lyricVariance(it.toFloat(), density) >= to || it == 3 }
    return FloatArray(4) { if (it == up && to > 0) (lyricVariance(up.toFloat(), density) / to).toFloat() else if (it == up) 1f else 0f }
}

/**
 * How much of each worked out blur (sharp, then 1, 2 and 3 lines away) makes up the blur [d] lines away. A blur is a
 * smooth function of its variance, so the four together, some of them taken away, come much closer to it than the two on
 * either side: the weights are the least-squares fit over the detail a stroke's edge has (its spectrum falls with the
 * square of the frequency). At 0, 1, 2 and 3 it is that blur alone.
 */
internal fun lyricLevels(d: Float, density: Float): FloatArray {
    val to = lyricVariance(d, density); val levels = DoubleArray(4) { lyricVariance(it.toFloat(), density) }
    levels.indexOfFirst { it == to }.let { same -> if (same >= 0) return FloatArray(4) { if (it == same) 1f else 0f } }
    // three unknowns: the last weight is what is left of 1, or the line would get lighter or darker
    val m = Array(3) { DoubleArray(4) }
    for (k in 0 until 48) {
        val w2 = ((k + .5) * Math.PI / 48).let { it * it }
        fun kept(v: Double) = kotlin.math.exp(-w2 * v / 2)
        val last = kept(levels[3]); val e = DoubleArray(4) { (if (it < 3) kept(levels[it]) else kept(to)) - last }
        for (r in 0..2) for (c in 0..3) m[r][c] += e[r] * e[c] / (w2 + .09)
    }
    for (r in 0..2) for (o in r + 1..2) { val f = m[o][r] / m[r][r]; for (c in r..3) m[o][c] -= f * m[r][c] }
    val x = DoubleArray(4)
    for (r in 2 downTo 0) x[r] = (m[r][3] - (r + 1..2).sumOf { m[r][it] * x[it] }) / m[r][r]
    x[3] = 1 - x[0] - x[1] - x[2]
    return FloatArray(4) { x[it].toFloat() }
}

private class LyricBlurOutline(private val reach: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        androidx.compose.ui.graphics.Outline.Rectangle(androidx.compose.ui.geometry.Rect(-reach, -reach, size.width + reach, size.height + reach))
}

@androidx.annotation.RequiresApi(33)
private fun createLyricDither(q: Int, past: Boolean, near: Color, far: Color, density: Float): androidx.compose.ui.graphics.RenderEffect {
        val d = q / BLUR_STEPS.toFloat()
        val radius = lyricBlurRadius(d, density)
        val sh = android.graphics.RuntimeShader(DITHER)
        lyricDots(AgslInputs(sh), d, past, near, far, density)
        val fx = android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content")
        return (if (radius < .3f) fx else android.graphics.RenderEffect.createChainEffect(fx,
            android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.DECAL))).asComposeRenderEffect()
}

/** The dots a line [d] lines away is cut into. */
private fun lyricDots(sh: ShaderInputs, d: Float, past: Boolean, near: Color, far: Color, density: Float) {
    val c = lerpColor(near, far, d.coerceAtMost(1f))
    sh.setFloatUniform("ink", c.red, c.green, c.blue, 1f)
    sh.setFloatUniform("gain", 1f + .35f * d.coerceAtMost(1f))                      // just enough to keep blurred strokes from thinning
    sh.setFloatUniform("dots", (1f - .17f * d) * (if (past) 1f - .12f * d.coerceAtMost(1f) else 1f))
    sh.setFloatUniform("cell", kotlin.math.max(1f, kotlin.math.round(density * .75f)))
    // the last stretch to the current line is a cross-fade from the smooth line, not a jump from dots to type
    sh.setFloatUniform("sharp", (1f - d / 1.1f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) })
}

private fun dissolveTile(holes: Float) = Random((holes * 100).toInt()).let { r ->
    val n = 64; val px = IntArray(n * n) { if (r.nextFloat() < holes) Color.Black.copy(alpha = .15f).toArgb() else Color.Black.toArgb() }
    android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** D: karaoke list on the colour screen; the sung part fills orange from left to right (design-spec 7.3). */
@Composable
internal fun LyricsD(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    val t = st.current ?: return
    val ly = rememberLyrics(t)
    val posS = rememberLyricPosition(st)
    val idx by remember(ly) { derivedStateOf { ly?.indexAt(posS.value) ?: 0 } }
    val trOn = showTranslation()
    Column(Modifier.fillMaxSize()) {
        LyricColumn(ly, idx, anchor = .46f, centered = true, align = Alignment.CenterHorizontally, durationMs = 500, lineGap = if (LocalWindow.current != WindowKind.Phone) 26.dp else 20.dp,
            modifier = Modifier.weight(1f).fadeEdges(), pos = posS) { i, line, d ->
            // a pixel panel does not zoom: the current line is drawn on a bigger grid instead. Lyrics use solid pixels:
            // small dotted glyphs were tiring to read line after line (the dot field behind still says "dot matrix")
            val wide = LocalWindow.current != WindowKind.Phone
            val size = if (d == 0) (if (wide) 28.sp else 22.sp) else (if (wide) 20.sp else 16.sp)
            val m = Modifier.padding(horizontal = 26.dp).fillMaxWidth().fingerOnly().tap { b.seekTo(line) }
            // becoming (or leaving) the current line steps over in the panel's own way instead of switching at once
            Refresh(d == 0, Modifier.fillMaxWidth()) { cur ->
                val sz = if (cur) (if (wide) 28.sp else 22.sp) else (if (wide) 20.sp else 16.sp)
                if (cur) {
                    val prog = rememberLineProgress(posS, line, 160)
                    // filled line by line (a wrapped lyric fills its first line, then the next)
                    PixelText(line.text, sz, p.fg, m.graphicsLayer(), maxLines = 4, cell = Cell.Solid, bold = true, align = TextAlign.Center, progress = prog, sungColor = ink.accent)
                } else PixelText(line.text, sz, p.fg.copy(alpha = if (d < 0) .5f else .72f), m, maxLines = 4, cell = Cell.Solid, align = TextAlign.Center)
            }
            if (trOn) ly?.translationAt(i)?.let { tr -> PixelText(tr, if (wide) 16.sp else 13.sp, p.fg.copy(alpha = if (d == 0) .8f else .5f), m.padding(top = 4.dp), maxLines = 2, cell = Cell.Solid, align = TextAlign.Center) }
        }
        BufferingNote(st, Modifier.align(Alignment.CenterHorizontally))
        Controls(st, nav, Modifier.padding(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 2.dp))
        TrackActions(t, nav, ly, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
    }
}

private fun Modifier.fadeEdges() = this.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    drawRect(Brush.verticalGradient(0f to Color.Transparent, .02f to Color.Transparent, .12f to Color.Black, .9f to Color.Black, .99f to Color.Transparent), blendMode = BlendMode.DstIn)
}

// ---------- actions every theme has (design-spec 8.11: same features everywhere) ----------
/**
 * Like, comments, download, sleep timer, translation, more: a row of small keys (D lyrics page, wide panels). [speed]:
 * the playback speed too (a tablet's player; it opens 更多 at its 播放速度 page, the rate shown on the key once it is not 1×).
 */
@Composable
fun TrackActions(t: Track, nav: Nav, ly: Lyrics?, modifier: Modifier = Modifier, like: Boolean = true, speed: Boolean = false) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val st by b.playback.state.collectAsStateWithLifecycle()
    val lk = t.id in liked
    val tr = showTranslation()
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        @Composable fun k(on: Boolean = false, onClick: () -> Unit, c: @Composable () -> Unit) =
            Box(Modifier.size(40.dp).tap(onClick), contentAlignment = Alignment.Center) { c() }
        if (like && ownTrack(t)) k(onClick = { scope.launch { b.user.setLiked(t.id, !lk) } }) { Refresh(lk) { Icon(Ic.heart, size = 18.dp, style = if (it) IcStyle.LineFill else IcStyle.Line) } }
        // no play-mode key here: the controls right above already have it (it showed twice)
        if (Feature.COMMENTS in t.platform.features) k(onClick = { nav.go(Route.Comments(t.id, t.name)) }) { Icon(Ic.comment, size = 18.dp) }
        if (t.platform != Platform.LOCAL && t.platform != Platform.IMPORTED) k(onClick = { scope.launch { b.downloads.enqueue(listOf(t)) } }) { Icon(Ic.download, size = 18.dp) }
        k(onClick = { nav.sheetSleep = true }) { Refresh(st.sleepTimerEndsAtElapsedMs != null || st.sleepMode) { Icon(Ic.timer, size = 18.dp, color = if (it) p.fg else p.mu) } }
        if (ly?.translation?.any { it.text.isNotBlank() } == true) k(onClick = { scope.launch { b.settings.update { it.copy(showTranslation = !it.showTranslation) } } }) {
            Refresh(tr) { on -> Box(Modifier.size(20.dp).border(1.dp, p.fg).background(if (on) p.fg else Color.Transparent), contentAlignment = Alignment.Center) { Txt(tx("译"), 10.sp, color = if (on) p.bg else p.fg) } }
        }
        if (t.platform == Platform.NETEASE && st.context?.type == QueueContext.Type.FM) k(onClick = { scope.launch { b.discover.fmTrash(t.id); b.playback.next() } }) { Icon(Ic.close, size = 18.dp) }
        val rates = b.playback as? ink.music.core.contract.PlaybackRateControl
        if (speed && rates != null && st.current?.id == t.id) {
            val rate by rates.playbackRate.collectAsStateWithLifecycle()
            k(onClick = { nav.menuRate = true; nav.menuTrack = t }) {
                Refresh(rate) { r -> if (r == 1f) Icon(Ic.speed, size = 18.dp, color = p.mu) else Txt(playbackRateLabel(r), 11.sp, weight = FontWeight.SemiBold) }
            }
        }
        val ctx = androidx.compose.ui.platform.LocalContext.current
        k(onClick = { openOutputSwitcher(ctx) }) { Icon(Ic.output, size = 18.dp) }
        k(onClick = { nav.menuTrack = t }) { Icon(Ic.more, size = 18.dp) }
    }
}

/**
 * Where the sound goes (phone, headphones, a speaker): the system's own output picker. Android 14 opens it directly;
 * 11 to 13 ask System UI for its media output dialog; otherwise the Bluetooth settings.
 */
fun openOutputSwitcher(ctx: android.content.Context) {
    if (android.os.Build.VERSION.SDK_INT >= 34 && runCatching { android.media.MediaRouter2.getInstance(ctx).showSystemOutputSwitcher() }.getOrDefault(false)) return
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        val ok = runCatching {
            ctx.sendBroadcast(android.content.Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG").setPackage("com.android.systemui")
                .putExtra("package_name", ctx.packageName)); true
        }.getOrDefault(false)
        if (ok) return
    }
    runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Sleep timer choices: a second-level choice instead of a blind 30-minute toggle. */
@Composable
fun SleepSheet(onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val wait = b.settings.settings.collectAsStateWithLifecycle().value.sleepWaitSong
    val deadline = st.sleepTimerEndsAtElapsedMs
    val chosen = remember(deadline, st.sleepMode) {
        deadline?.takeUnless { st.sleepMode }?.let { ((it - android.os.SystemClock.elapsedRealtime() + 59_999) / 60_000).toInt() }
    }
    @Composable fun tick(on: Boolean) { if (on) Icon(Ic.check, size = 16.dp, color = if (ink.isD) ink.accent else p.fg) }
    Column(Modifier.fillMaxWidth().background(p.bg).padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp)) {
        Txt(tx("定时关闭"), 15.sp, weight = FontWeight.Bold, family = ink.headFont)
        SleepSheetStatus(st, Modifier.padding(bottom = 6.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).rule(p.fa, dotted = ink.isC).tap { b.playback.setSleepMode(!st.sleepMode); onClose() },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp).padding(end = 14.dp)) {
                Txt(tx("睡眠"), 14.sp, weight = if (st.sleepMode) FontWeight.SemiBold else FontWeight.Normal)
                Txt(tx("手机静止 15 分钟后开始 30 分钟倒计时；到点前移动手机会重新检测"), 11.sp, color = p.mu, maxLines = 3)
            }
            tick(st.sleepMode)
        }
        listOf(10, 20, 30, 60, 90).forEach { m ->
            Row(Modifier.fillMaxWidth().height(46.dp).rule(p.fa, dotted = ink.isC).tap { b.playback.setSleepTimer(m); onClose() }, verticalAlignment = Alignment.CenterVertically) {
                Txt(txf("%d 分钟", m), 14.sp, modifier = Modifier.weight(1f))
            }
        }
        // any length: 5 minutes to 4 hours in steps of 5
        var custom by remember { androidx.compose.runtime.mutableIntStateOf(chosen?.coerceIn(5, 240) ?: 45) }
        Row(Modifier.fillMaxWidth().height(52.dp).rule(p.fa, dotted = ink.isC), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Txt(tx("自定义"), 14.sp, modifier = Modifier.weight(1f))
            Box(Modifier.size(34.dp).border(1.dp, p.fg).tap { custom = (custom - 5).coerceAtLeast(5) }, contentAlignment = Alignment.Center) { Txt("−", 16.sp) }
            Refresh(custom, Modifier.width(72.dp)) { m -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Txt(if (m >= 60) txf("%d 小时 %d 分", m / 60, m % 60) else txf("%d 分钟", m), 13.sp) } }
            Box(Modifier.size(34.dp).border(1.dp, p.fg).tap { custom = (custom + 5).coerceAtMost(240) }, contentAlignment = Alignment.Center) { Txt("+", 16.sp) }
            Box(Modifier.background(p.fg).tap { b.playback.setSleepTimer(custom); onClose() }.padding(horizontal = 12.dp, vertical = 7.dp)) { Txt(tx("开始"), 13.sp, color = p.bg) }
        }
        if (st.sleepTimerEndsAtElapsedMs != null || st.sleepMode) Row(Modifier.fillMaxWidth().height(46.dp).rule(p.fa, dotted = ink.isC).tap { b.playback.setSleepTimer(null); onClose() }, verticalAlignment = Alignment.CenterVertically) {
            Txt(tx("关闭定时"), 14.sp, weight = FontWeight.SemiBold)
        }
        // 播完整首再停, for the countdown and 睡眠 alike
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).tap { scope.launch { b.settings.update { it.copy(sleepWaitSong = !it.sleepWaitSong) } } },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp).padding(end = 14.dp)) {
                Txt(tx("播完整首再停"), 14.sp)
                Txt(tx("到点后等当前这首播完再停止；关闭则立即暂停"), 11.sp, color = p.mu, maxLines = 2)
            }
            Refresh(wait) { on ->
                Box(Modifier.size(36.dp, 20.dp).border(1.5.dp, p.fg).background(if (on) p.fg else Color.Transparent).padding(2.dp), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
                    Box(Modifier.size(13.dp).background(if (on) p.bg else p.fg))
                }
            }
        }
    }
}

@Composable
private fun SleepSheetStatus(st: PlaybackState, modifier: Modifier) {
    val time = st.sleepTimerEndsAtElapsedMs?.let { txf("%d 分钟", (remainingSleepSeconds(it) + 59) / 60) }
    val status = when {
        st.sleepMode && time == null -> tx("清醒，正在检测静止")
        st.sleepMode -> txf("已睡眠，剩余 %s", time.orEmpty())
        time != null -> txf("定时关闭，剩余 %s", time)
        else -> tx("未开启")
    }
    Refresh(status, modifier, animateSize = false) { Txt(it, 11.sp, color = LocalInk.current.palette.mu) }
}

private fun qualityNote(q: Quality) = when (q) { Quality.STANDARD -> "128 kbps"; Quality.HIGHER -> "192 kbps"; Quality.EXHIGH -> "320 kbps"; Quality.LOSSLESS -> "FLAC"; Quality.HIRES -> "24 bit" }

/**
 * Online quality, chosen from the player: it becomes the setting (在线播放音质) and the current song is fetched again
 * at it, carrying on from the same spot. Qualities this song does not have are shown but cannot be picked.
 */
@Composable
fun QualitySheet(onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val st by b.playback.state.collectAsStateWithLifecycle()
    val chosen = b.settings.settings.collectAsStateWithLifecycle().value.streamQuality
    val t = st.current
    // the next song plays its own file: nothing to choose any more
    LaunchedEffect(st.canChooseQuality) { if (!st.canChooseQuality) onClose() }
    val local by remember(t?.id) { t?.let { b.downloads.isDownloaded(it.id) } ?: kotlinx.coroutines.flow.flowOf(false) }.collectAsStateWithLifecycle(false)
    val top = t?.let { bestQuality(it) } ?: Quality.HIRES
    val source = st.lxSource?.let { sourceLabel(it, b.sources.scripts.collectAsStateWithLifecycle().value) { it } }
    Column(Modifier.fillMaxWidth().background(p.bg).padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp)) {
        Txt(tx("音质"), 15.sp, weight = FontWeight.Bold, family = ink.headFont)
        val playing = st.quality
        Txt(when {
            local -> tx("这首已经下载，播放的是下载的文件")
            playing != null -> txf("正在播放：%s。换了以后接着现在的位置播", listOfNotNull(qualityName(playing), source).joinToString(" · "))
            else -> tx("换了以后接着现在的位置播")
        }, 11.sp, color = p.mu, maxLines = 2, modifier = Modifier.padding(bottom = 6.dp))
        Quality.entries.forEach { q ->
            val has = q <= top
            Row(Modifier.fillMaxWidth().height(50.dp).rule(p.fa, dotted = ink.isC).then(if (has) Modifier.tap {
                    scope.launch { b.settings.update { it.copy(streamQuality = q) }; if (!local) b.playback.reloadCurrent() }; onClose()
                } else Modifier),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(14.dp).border(1.5.dp, if (has) p.fg else p.mu2).padding(3.dp)) { if (q == chosen) Box(Modifier.fillMaxSize().background(p.fg)) }
                Column(Modifier.weight(1f)) {
                    Txt(qualityName(q), 14.sp, weight = if (q == chosen) FontWeight.SemiBold else FontWeight.Normal, color = if (has) p.fg else p.mu2)
                    Txt(if (has) qualityNote(q) else tx("这首没有这个音质"), 10.5.sp, color = if (has) p.mu else p.mu2)
                }
                if (q == playing) Txt(tx("播放中"), 10.5.sp, color = p.mu)
            }
        }
    }
}

/** "Buffering" in the screen's words, shown while the stream catches up. */
@Composable
fun BufferingNote(st: PlaybackState, modifier: Modifier = Modifier) {
    val ink = LocalInk.current; val p = ink.palette
    ScreenVisibility(st.isBuffering && st.isPlaying, modifier, fadeOnly = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!ink.isA) Txt("BUF", 10.sp, family = InkFonts.pixel)
            Txt(tx("缓冲中…"), 10.5.sp, color = p.mu, family = if (ink.isA) InkFonts.serif else InkFonts.sans)
        }
    }
}

// ---------- queue ----------
/** The queue, and behind the history key the lists played before it (in this account), to go back to. */
@Composable
fun QueueSheet(onClose: () -> Unit) {
    var past by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = past) { past = false }
    Box(Modifier.fillMaxWidth().fillMaxHeight(.64f).background(LocalInk.current.palette.bg).still()) {
        Refresh(past, Modifier.fillMaxSize()) { shown ->
            if (shown) PastQueues(onBack = { past = false }, onClose = onClose) { past = false }
            else QueueRows(onPast = { past = true }, onClose = onClose)
        }
    }
}

/** 历史播放列表 on its own (C's wide player, whose queue is a pane and not a sheet). */
@Composable
fun PastQueueSheet(onClose: () -> Unit) {
    Box(Modifier.fillMaxWidth().fillMaxHeight(.64f).background(LocalInk.current.palette.bg).still()) { PastQueues(onBack = null, onClose = onClose, onPicked = onClose) }
}

@Composable
private fun QueueRows(onPast: () -> Unit, onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(bottom = 22.dp)) {
        Row(Modifier.fillMaxWidth().rule(p.fa).padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(tx("播放队列"), 15.sp, weight = FontWeight.Bold, family = ink.headFont); Txt(txf("%d 首", st.queue.size), 11.sp, color = p.mu, modifier = Modifier.weight(1f))
            val qNav = LocalNav.current
            Refresh(playModeName(st), Modifier.tapHold({ cyclePlayMode(b, st) }, { qNav.sheetMode = true })) { name -> Row(verticalAlignment = Alignment.CenterVertically) { Icon(playModeIcon(st), size = 16.dp, color = p.mu); Txt(name, 11.sp, color = p.mu) } }
            Row {
                PastKey(38.dp, 18.dp, onPast)
                Box(Modifier.size(38.dp).tap(onClose), contentAlignment = Alignment.Center) { Icon(Ic.chevD) }
            }
        }
        // a song taken out of the queue goes the screen's way where it stood, then the rows below close up (keyed by
        // the song, not its place: every row after it used to change at once)
        val rows = rememberLeaving(st.queue) { it.id }
        InkLazyColumn(Modifier.padding(start = 18.dp, end = 4.dp)) {
            items(rows, key = { it.key }) { r ->
                val t = r.item; val i = r.index
                val on = !r.leaving && i == st.index
                LeavingRow(r) {
                    val remove = { if (!r.leaving) b.playback.removeAt(i) }
                    Row(Modifier.fillMaxWidth().height(44.dp).rule(p.fa, dotted = ink.isC).then(if (on) KeyPlace(begins = true) else Modifier).tapRemove(remove) { if (!r.leaving) b.playback.skipTo(i) }, verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(18.dp)) { if (on) Txt("♪", 12.sp) }
                        Txt(t.name, 13.sp, weight = if (on) FontWeight.Bold else FontWeight.Medium)
                        Txt(" · ${t.artistText}", 11.sp, color = p.mu, modifier = Modifier.weight(1f))
                        Box(Modifier.size(34.dp).fingerOnly().tap(remove), contentAlignment = Alignment.Center) { Icon(Ic.close, size = 14.dp, color = p.mu) }
                    }
                }
            }
        }
    }
}

/** To the lists played before. */
@Composable
internal fun PastKey(size: androidx.compose.ui.unit.Dp, icon: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val label = tx("历史播放列表")
    Box(Modifier.size(size).semantics { contentDescription = label }.tap(onClick), contentAlignment = Alignment.Center) { Icon(Ic.history, size = icon) }
}

/** The lists played before this one, newest first: a tap goes back to where it was left ([onPicked] after), × forgets it. */
@Composable
private fun PastQueues(onBack: (() -> Unit)?, onClose: () -> Unit, onPicked: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val past by b.playback.history.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(bottom = 22.dp)) {
        Row(Modifier.fillMaxWidth().rule(p.fa).padding(start = if (onBack == null) 18.dp else 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onBack != null) Box(Modifier.size(38.dp).tap(onBack), contentAlignment = Alignment.Center) { Icon(Ic.chevL) }
            Txt(tx("历史播放列表"), 15.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.weight(1f))
            Box(Modifier.size(38.dp).tap(onClose), contentAlignment = Alignment.Center) { Icon(Ic.chevD) }
        }
        val rows = rememberLeaving(past) { it.id }
        val remove = tx("移除")
        InkLazyColumn(Modifier.padding(start = 18.dp, end = 4.dp)) {
            items(rows, key = { it.key }) { r ->
                val q = r.item
                LeavingRow(r) {
                    val forget = { if (!r.leaving) b.playback.forget(q.id) }
                    Row(Modifier.fillMaxWidth().height(58.dp).rule(p.fa, dotted = ink.isC).tapRemove(forget) { if (!r.leaving) { b.playback.resume(q.id); onPicked() } },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(q.track.cover, 40.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Txt(q.context.title.ifBlank { tx("播放队列") }, 13.5.sp, weight = FontWeight.Medium)
                            Txt(txf("%d 首", q.count) + " · " + txf("听到 %s", q.track.name), 11.sp, color = p.mu)
                        }
                        Txt(timeAgo(q.atMs), 10.5.sp, color = p.mu)
                        Box(Modifier.size(34.dp).semantics { contentDescription = remove + " " + q.context.title }.fingerOnly().tap(forget), contentAlignment = Alignment.Center) { Icon(Ic.close, size = 14.dp, color = p.mu) }
                    }
                }
            }
            item { Refresh(rows.isEmpty()) { none -> if (none) Txt(tx("暂无历史播放列表"), 12.sp, color = p.mu, modifier = Modifier.padding(vertical = 20.dp)) } }
        }
    }
}


/**
 * 心动模式 is the list loop of a heart-mode queue. While one is being fetched the key already says 心动模式
 * ([HeartMode.pending]), so a tap is seen at once instead of seeming to do nothing.
 */
fun PlaybackState.heartOn(): Boolean = HeartMode.pending.value || (heartQueue() && repeat == RepeatMode.ALL)
/** A heart-mode queue, and not one already on its way out ([HeartMode.leaving]). */
private fun PlaybackState.heartQueue() = context?.type == QueueContext.Type.HEART && !HeartMode.leaving.value

/**
 * Heart mode's own state: what was playing before it started (so leaving it brings that list back, with the song
 * playing kept going) and the fetch in flight. Lives as long as the process: the work must not die with the sheet
 * or page that asked for it.
 */
object HeartMode {
    val pending = androidx.compose.runtime.mutableStateOf(false)
    /** Set from asking for the old list until the player shows it: a long one takes a moment, and a tap in between
     *  used to leave a second time, with the old list already given back and so lost. */
    internal val leaving = androidx.compose.runtime.mutableStateOf(false)
    internal var exit: kotlinx.coroutines.Job? = null
    /** Why heart mode did not start, for the user ([InkMusicApp] shows it). */
    val notes = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    internal var saved: Saved? = null
    internal class Saved(val queue: List<Track>, val index: Int, val context: QueueContext?)
    internal val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    /** Remember the list a heart-mode queue is about to replace, but only a real one (not an older heart-mode queue). */
    internal fun remember(now: PlaybackState) { if (now.context?.type != QueueContext.Type.HEART) saved = Saved(now.queue, now.index, now.context) }
}

private fun signedIn(b: Backend) = b.auth.session.value is Session.LoggedIn && Feature.HEART_MODE in b.auth.features.value

/**
 * The play-mode key: list loop -> single loop -> shuffle -> heart mode (signed in only: continues from the song
 * playing, out of 我喜欢的音乐) -> list loop (back to the list played before heart mode). When heart mode can't start
 * the key goes on to list loop: back on shuffle, the next tap only tried heart mode again and list loop was out of reach.
 */
fun cyclePlayMode(b: Backend, st: PlaybackState) {
    val next = when (st.playMode()) {
        PlayMode.LOOP -> PlayMode.ONE; PlayMode.ONE -> PlayMode.SHUFFLE
        PlayMode.SHUFFLE -> if (signedIn(b)) PlayMode.HEART else PlayMode.LOOP
        PlayMode.HEART -> PlayMode.LOOP
    }
    setPlayMode(b, st, next, orElse = RepeatMode.ALL)
}

/** The play modes in the order of the key's cycle, for the chooser (long press on the key). */
enum class PlayMode { LOOP, ONE, SHUFFLE, HEART }
fun PlaybackState.playMode(): PlayMode = if (heartOn()) PlayMode.HEART else when (repeat) { RepeatMode.ALL -> PlayMode.LOOP; RepeatMode.ONE -> PlayMode.ONE; RepeatMode.SHUFFLE -> PlayMode.SHUFFLE }
fun PlayMode.icon(): String = when (this) { PlayMode.LOOP -> Ic.loop; PlayMode.ONE -> Ic.one; PlayMode.SHUFFLE -> Ic.shuf; PlayMode.HEART -> Ic.heartBeat }
fun PlayMode.label(): String = when (this) { PlayMode.LOOP -> tx("列表循环"); PlayMode.ONE -> tx("单曲循环"); PlayMode.SHUFFLE -> tx("随机播放"); PlayMode.HEART -> tx("心动模式") }

/**
 * Straight to [mode], whatever the current one. Leaving a heart-mode queue for any other mode puts the list from
 * before heart mode back first (the song playing keeps playing); list loop is never heart mode in disguise.
 * [orElse] is the mode to take when heart mode can't start; without one the mode stays as it was.
 */
fun setPlayMode(b: Backend, st: PlaybackState, mode: PlayMode, orElse: RepeatMode? = null) {
    if (HeartMode.pending.value || st.playMode() == mode) return
    val heart = st.heartQueue()
    if (mode == PlayMode.HEART) {
        // already a heart-mode queue (its loop was changed, e.g. from the notification): just loop it again
        if (heart) b.playback.setRepeat(RepeatMode.ALL) else startHeart(b, orElse)
        return
    }
    if (heart) leaveHeart(b, st)
    b.playback.setRepeat(when (mode) { PlayMode.ONE -> RepeatMode.ONE; PlayMode.SHUFFLE -> RepeatMode.SHUFFLE; else -> RepeatMode.ALL })
}

/** Back to the list from before heart mode, the song playing kept (put after where the old list was, if new). */
private fun leaveHeart(b: Backend, st: PlaybackState) {
    val cur = st.current ?: return
    val saved = HeartMode.saved; HeartMode.saved = null
    HeartMode.leaving.value = true
    if (saved == null || saved.queue.isEmpty()) {
        // nothing remembered (the app restarted meanwhile): the same songs, just no longer a heart-mode queue
        b.playback.replaceQueue(st.queue, st.index, QueueContext(QueueContext.Type.CUSTOM, null, tx("播放队列")))
    } else {
        val at = saved.queue.indexOfFirst { it.id == cur.id }
        val (q, k) = if (at >= 0) saved.queue to at
            else (saved.index + 1).coerceIn(0, saved.queue.size).let { k -> saved.queue.toMutableList().apply { add(k, cur) } to k }
        b.playback.replaceQueue(q, k, saved.context ?: QueueContext(QueueContext.Type.CUSTOM, null, tx("播放队列")))
    }
    HeartMode.exit = HeartMode.scope.launch {
        try { kotlinx.coroutines.withTimeoutOrNull(5000) { b.playback.state.first { it.context?.type != QueueContext.Type.HEART } } }
        finally { HeartMode.leaving.value = false }
    }
}

private fun startHeart(b: Backend, orElse: RepeatMode?) {
    if (b.playback.state.value.current == null || !signedIn(b)) return
    HeartMode.pending.value = true
    HeartMode.scope.launch {
        try {
            val problem = enterHeart(b) ?: return@launch
            orElse?.let(b.playback::setRepeat)
            HeartMode.notes.tryEmit(problem)
        } finally { HeartMode.pending.value = false }
    }
}

/** Fetches a heart-mode queue and puts it around the song playing; what to tell the user when that can't be done. */
private suspend fun enterHeart(b: Backend): String? {
    HeartMode.exit?.join()          // the queue it replaces must be the old list, not the heart-mode one still leaving
    val lists = when (val mine = b.user.myPlaylists()) {
        is Outcome.Success -> mine.value
        is Outcome.Failure -> b.user.cachedMyPlaylists()?.value ?: return errorText(mine.error)
    }
    val liked = lists.firstOrNull { it.kind == PlaylistKind.LIKED } ?: return tx("没找到“我喜欢的音乐”")
    // from the song playing; one of another platform (a file on the phone, say) means nothing to the account's heart
    // mode, and some songs have no picks: then from a liked one
    val playing = b.playback.state.value.current?.id
    val own = platformOf(liked.id)
    val seeds = listOfNotNull(playing, b.user.likedIds.value.filter { it != playing && platformOf(it) == own }.randomOrNull())
        .filter { platformOf(it) == own }
    var picks = emptyList<Track>(); var error: AppError? = null
    for (seed in seeds) {
        when (val hm = b.discover.heartMode(seed, liked.id)) {
            is Outcome.Success -> picks = hm.value
            is Outcome.Failure -> error = hm.error
        }
        if (picks.any { it.id != playing } || error in setOf(AppError.Offline, AppError.RateLimited)) break
    }
    // the song playing by now stays at the head and keeps going: no restart, no jump back to 0:00
    val now = b.playback.state.value
    val head = now.current ?: return null
    val rest = picks.filter { it.id != head.id }
    if (rest.isEmpty()) return error?.let(::errorText) ?: tx("心动模式暂时没有推荐")
    HeartMode.remember(now)
    val queue = listOf(head) + rest
    val ctx = QueueContext(QueueContext.Type.HEART, liked.id, tx("心动模式"))
    b.playback.replaceQueue(queue, 0, ctx)
    b.playback.setRepeat(RepeatMode.ALL)
    // make sure it took: right after launch (a queue restored from last time) the swap was sometimes
    // lost and the key fell back to the old mode; then put the list in again at the same position
    val took = kotlinx.coroutines.withTimeoutOrNull(2500) {
        b.playback.state.first { it.context?.type == QueueContext.Type.HEART && it.queue.size == queue.size && it.repeat == RepeatMode.ALL }
    } != null
    if (!took) {
        val pos = b.playback.state.value.positionNow()
        val wasPlaying = b.playback.state.value.isPlaying
        b.playback.play(queue, 0, ctx); b.playback.seekTo(pos); b.playback.setRepeat(RepeatMode.ALL)
        if (!wasPlaying) b.playback.toggle()
    }
    return null
}

/** Long press on the play-mode key: every mode in one list, the current one ticked. */
@Composable
fun PlayModeSheet(onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    val signedIn = b.auth.session.collectAsStateWithLifecycle().value is Session.LoggedIn
    Column(Modifier.fillMaxWidth().background(p.bg).padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp)) {
        Txt(tx("播放模式"), 15.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.padding(bottom = 6.dp))
        val modes = features()
        PlayMode.entries.filter { it != PlayMode.HEART || Feature.HEART_MODE in modes }.forEach { m ->
            val on = st.playMode() == m
            val usable = m != PlayMode.HEART || signedIn
            Row(Modifier.fillMaxWidth().height(50.dp).rule(p.fa, dotted = ink.isC).then(if (usable) Modifier.tap { setPlayMode(b, st, m); onClose() } else Modifier),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(m.icon(), size = 20.dp, color = if (usable) p.fg else p.mu)
                Column(Modifier.weight(1f)) {
                    Txt(m.label(), 14.sp, weight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (usable) p.fg else p.mu)
                    if (m == PlayMode.HEART) Txt(if (signedIn) tx("从正在播放的歌开始，按“我喜欢的音乐”智能续播") else tx("未开启"), 10.5.sp, color = p.mu, maxLines = 2)
                }
                if (on) Icon(Ic.check, size = 16.dp, color = if (ink.isD) ink.accent else p.fg)
            }
        }
    }
}

fun playModeIcon(st: PlaybackState): String = if (st.heartOn()) Ic.heartBeat else when (st.repeat) { RepeatMode.ALL -> Ic.loop; RepeatMode.ONE -> Ic.one; RepeatMode.SHUFFLE -> Ic.shuf }
/** Two-character mode names, for keys with little room. */
fun playModeShort(st: PlaybackState): String = when (st.playMode()) { PlayMode.LOOP -> tx("列表"); PlayMode.ONE -> if (Lang.en) "One" else "单曲"; PlayMode.SHUFFLE -> tx("随机"); PlayMode.HEART -> tx("心动") }
fun playModeName(st: PlaybackState): String = if (st.heartOn()) tx("心动模式") else when (st.repeat) { RepeatMode.ALL -> tx("列表循环"); RepeatMode.ONE -> tx("单曲循环"); RepeatMode.SHUFFLE -> tx("随机播放") }
