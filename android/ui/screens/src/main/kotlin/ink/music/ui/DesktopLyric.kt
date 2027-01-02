package ink.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.tween
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.drawBehind
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import ink.music.core.model.DesktopLyricStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.core.contract.LyricsRepository
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.SettingsRepository
import ink.music.core.model.Lyrics
import ink.music.core.model.Outcome
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.DeviceMotion
import androidx.compose.runtime.SideEffect
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.Refresh
import ink.music.ui.theme.ScreenVisibility
import kotlin.math.roundToInt
import ink.music.ui.theme.AppleEase
import ink.music.ui.theme.InkText
import ink.music.ui.theme.MORPH_MS

/**
 * The desktop lyric (settings: 桌面歌词): a small floating strip above other apps, in the current screen's style,
 * showing the line being sung (the count-in during an intro, the song name when there are no lyrics). Drag it
 * anywhere, unless its place is locked. A tap shows the size, playback and lock controls. An outside touch or four seconds of inactivity dismisses them.
 *
 * [onWidth]: the width the window should have, in px. The window's width is set from here instead of wrapping its
 * content: a wrapping overlay window measures its content within its current width, so while a line changed and the
 * strip narrowed, the old line was squeezed into the shrinking window (re-wrapped, cut with "…") and the window
 * resized again, a visible twitch on every line.
 *
 * [onScreen]: the screen turned or changed its size.
 */
@Composable
fun DesktopLyricView(playback: PlaybackController, lyrics: LyricsRepository, settings: SettingsRepository,
                     onMove: (Int, Int) -> Unit, onClose: () -> Unit, onWidth: (Int) -> Unit = {},
                     outsideTaps: Int = 0, onScreen: () -> Unit = {}) {
    val s by settings.settings.collectAsState()
    val st by playback.state.collectAsState()
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    LaunchedEffect(screen.screenWidthDp, screen.screenHeightDp) { onScreen() }
    InkTheme(s) {
        // 墨迹随方位 in the strip's ink changes: the app's own screen holds the sensors only while it is in front, so
        // with the app in the background the strip kept the angle the phone had when the user left it. The overlay
        // holds them itself while the music plays (lines change); the playback service keeps them delivering.
        val ink = LocalInk.current
        val follows = s.motionInk && ink.isA && ink.inkMorph
        DeviceMotion.Track(follows && !ink.instant && st.isPlaying)
        SideEffect {
            DeviceMotion.inkFollows = follows
            DeviceMotion.inkLevel = s.motionInkLevel
        }
        val t = st.current ?: return@InkTheme
        var ly by remember(t.id) { mutableStateOf<Lyrics?>(null) }
        val tuning = lyrics.tunings.collectAsState().value[t.id]
        LaunchedEffect(t.id, tuning?.choice?.id) {
            ly = runCatching { lyrics.cachedLyrics(t.id)?.value }.getOrNull()
                ?: (runCatching { lyrics.lyrics(t) }.getOrNull() as? Outcome.Success)?.value
        }
        val pos = rememberLyricPosition(rememberPosition(st), t.id, tuning)
        val line by remember(ly, t.id) { derivedStateOf {
            val l = ly
            when {
                l == null || l.lines.isEmpty() -> "${t.name} · ${t.artistText}"
                l.resting(pos.value) -> ""
                else -> l.lines.getOrNull(l.indexAt(pos.value))?.text?.ifBlank { "♪" } ?: ""
            }
        } }
        // the count-in on its own (no lyric, no translation; its steps light in place, while the dots and the lyric
        // change the screen's way: DesktopLyricStrip)
        val introStep by remember(ly) { derivedStateOf { ly?.countInStep(pos.value) } }
        val tr by remember(ly) { derivedStateOf { ly?.takeIf { !it.resting(pos.value) }?.let { it.translationAt(it.indexAt(pos.value)) } } }
        val scope = rememberCoroutineScope()
        var controls by remember { mutableStateOf(false) }
        var touched by remember { mutableStateOf(0L) }
        LaunchedEffect(outsideTaps) { controls = false }
        LaunchedEffect(controls, touched) {
            if (controls) {
                kotlinx.coroutines.delay(4000)
                controls = false
            }
        }
        val maxPx = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
        // Keep the last line's width during an intro so the window stays centered as the first line comes in.
        val lineW = remember { IntArray(1) }
        Column(Modifier.stableWidth(maxPx) { w -> if (introStep == null) { lineW[0] = w; onWidth(w) } else onWidth(maxOf(w, lineW[0])) }
            .pointerInput(Unit) { detectTapGestures { controls = false } },
            horizontalAlignment = Alignment.CenterHorizontally) {
            DesktopLyricStrip(line, s.desktopLyricStyle, null, introStep = introStep, translation = tr,
                modifier = (if (s.desktopLyricsLocked) Modifier else Modifier.pointerInput(Unit) { detectDragGestures { change, d ->
                    change.consume()
                    onMove(d.x.toInt(), d.y.toInt())
                } }).tap { controls = !controls; touched = System.nanoTime() })
            ScreenVisibility(controls) {
                LyricControls(s.desktopLyricStyle, st.isPlaying, s.desktopLyricsLocked, enabled = controls, onTouch = { touched = System.nanoTime() },
                    onSize = { step -> scope.launch {
                        settings.update { it.copy(desktopLyricStyle = it.desktopLyricStyle.stepSize(step)) }
                    } },
                    onPrev = { playback.previous() }, onToggle = { playback.toggle() }, onNext = { playback.next() },
                    onLock = { scope.launch { settings.update { it.copy(desktopLyricsLocked = !it.desktopLyricsLocked) } } }, onClose = onClose)
            }
        }
    }
}

/**
 * Measures the content at the full screen width whatever the window's current width, and reports the width it needs
 * ([onWidth]); the content is centred in whatever width the window has meanwhile.
 */
private fun Modifier.stableWidth(maxPx: Int, onWidth: (Int) -> Unit): Modifier = this.layout { m, c ->
    val p = m.measure(androidx.compose.ui.unit.Constraints(maxWidth = maxPx, maxHeight = c.maxHeight))
    onWidth(p.width)
    val w = p.width.coerceIn(c.minWidth, c.maxWidth)
    layout(w, p.height.coerceIn(c.minHeight, c.maxHeight)) { p.place((w - p.width) / 2, 0) }
}

/** The overlay and its settings page share the same steps and bounds. */
internal fun DesktopLyricStyle.stepSize(step: Int) =
    copy(scale = ((scale * 10).roundToInt() + step).coerceIn(7, 18) / 10f)

@Composable
private fun LyricControls(
    style: DesktopLyricStyle, playing: Boolean, locked: Boolean, enabled: Boolean, onTouch: () -> Unit, onSize: (Int) -> Unit,
    onPrev: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onLock: () -> Unit, onClose: () -> Unit,
) {
    val ink = LocalInk.current
    val fg = if (style.followTheme) ink.palette.fg else Color(0xFFF2F1EC)
    val bg = if (style.followTheme) ink.palette.bg else Color(0xFF151515)
    val mu = if (style.followTheme) ink.palette.mu else Color(0xFFA9A8A2)
    Column(Modifier.padding(top = 6.dp).graphicsLayer { alpha = style.opacity.coerceIn(.6f, 1f) }.background(bg.copy(alpha = .94f))
        .then(if (style.frame) Modifier.border(if (ink.isA) 1.dp else 1.5.dp, fg) else Modifier)
        .padding(horizontal = 6.dp, vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        @Composable fun key(icon: String, color: Color, label: String, size: androidx.compose.ui.unit.Dp, action: () -> Unit) {
            Box(Modifier.size(40.dp).then(if (enabled) Modifier.semantics { contentDescription = label }.tap { onTouch(); action() } else Modifier),
                contentAlignment = Alignment.Center) { Icon(icon, size = size, color = color) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            key(Ic.minus, fg, tx("缩小歌词"), 16.dp) { onSize(-1) }
            Box(Modifier.width(64.dp), contentAlignment = Alignment.Center) {
                Refresh((style.scale * 100).roundToInt(), contentAlignment = Alignment.Center) {
                    Txt("$it%", 13.sp, color = fg, family = ink.headFont)
                }
            }
            key(Ic.plus, fg, tx("放大歌词"), 16.dp) { onSize(1) }
        }
        Box(Modifier.width(200.dp).height(1.dp).background(mu.copy(alpha = .5f)))
        Row(verticalAlignment = Alignment.CenterVertically) {
            key(Ic.prev, fg, tx("上一首"), 18.dp, onPrev)
            Refresh(playing) { p -> key(if (p) Ic.pause else Ic.play, fg, if (p) tx("暂停") else tx("播放"), 20.dp, onToggle) }
            key(Ic.next, fg, tx("下一首"), 18.dp, onNext)
            Refresh(locked) { l -> key(if (l) Ic.lock else Ic.unlock, fg, if (l) tx("解除锁定") else tx("锁定位置"), 18.dp, onLock) }
            key(Ic.close, mu, tx("关闭"), 14.dp, onClose)
        }
    }
}

private data class DesktopLyricLine(val text: String, val translation: String?, val introStep: Int?, val scale: Float)

/**
 * The strip itself, in the look chosen under 桌面歌词样式 (frame, background, opacity, size, width, colours), so the
 * settings page can show it live.
 */
@Composable
fun DesktopLyricStrip(line: String, style: DesktopLyricStyle, onClose: (() -> Unit)?, modifier: Modifier = Modifier,
                      translation: String? = null, introStep: Int? = null) {
    val ink = LocalInk.current
    // 跟随主题: the screen's own paper and ink; otherwise light type on a dark strip, readable on any wallpaper
    val fg = if (style.followTheme) ink.palette.fg else Color(0xFFF2F1EC)
    val bg = if (style.followTheme) ink.palette.bg else Color(0xFF151515)
    val mu = if (style.followTheme) ink.palette.mu else Color(0xFFA9A8A2)
    val scale = style.scale.coerceIn(.7f, 1.8f)
    val content = DesktopLyricLine(line, translation?.takeIf { style.translation && it.isNotBlank() }, introStep, scale)
    // The paper and the outline are drawn round the words at a size of their own, eased in floats and centred, and
    // never move the words: while a line changes, the strip's layout is simply as large as the larger of the two lines
    // (no animated layout size). An animated layout re-centred the words on every step, each time rounded to a whole
    // pixel at several levels (window, strip, line), so they jumped a pixel back and forth: the twitch while the frame
    // grew or shrank.
    val dens = androidx.compose.ui.platform.LocalDensity.current
    val padS = 14.dp; val padE = if (onClose != null) 4.dp else 14.dp; val padV = 8.dp
    val closeW = if (onClose != null) 30.dp else 0.dp
    var inner by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }   // the newest content's size
    val fw = remember { androidx.compose.animation.core.Animatable(-1f) }
    val fh = remember { androidx.compose.animation.core.Animatable(-1f) }
    LaunchedEffect(inner, style.autoWidth, onClose != null) {
        if (inner == androidx.compose.ui.unit.IntSize.Zero) return@LaunchedEffect
        val w = with(dens) { inner.width + (padS + padE + closeW).toPx() }
        val h = with(dens) { inner.height + (padV * 2).toPx() }
        val spec = tween<Float>(260, easing = AppleEase)
        // it grows at once (room for the coming line) and closes in only once the old content has gone: shrinking
        // with the change, the frame drew in round a line still coming apart and left its ink outside (the count-in's
        // three dots after a full line)
        // (the wait in the spec, not a coroutine delay: it keeps time with the change under the animator scale)
        val later = tween<Float>(260, delayMillis = if (ink.isA && ink.inkMorph) MORPH_MS else 360, easing = AppleEase)
        if (fw.value < 0f) { fw.snapTo(w); fh.snapTo(h) }
        else kotlinx.coroutines.coroutineScope {
            launch { fw.animateTo(w, if (w < fw.value) later else spec) }
            launch { fh.animateTo(h, if (h < fh.value) later else spec) }
        }
    }
    val bw = with(dens) { (if (ink.isA) 1.dp else 1.5.dp).toPx() }
    Row(modifier.graphicsLayer { alpha = style.opacity.coerceIn(.2f, 1f) }
        .then(if (!style.background && !style.frame) Modifier else Modifier.drawBehind {
            // fixed width: only the height changes. The width may be past the strip's own while it closes in after a
            // shorter line has come (the window shrinks only well after: DesktopLyrics.width)
            val box = this.size   // (the type size above shadows the scope's)
            val w = if (!style.autoWidth || fw.value < 0f) box.width else fw.value
            val h = if (fh.value < 0f) box.height else fh.value.coerceAtMost(box.height)
            val o = androidx.compose.ui.geometry.Offset((box.width - w) / 2f, (box.height - h) / 2f)
            val sz = androidx.compose.ui.geometry.Size(w, h)
            if (style.background) drawRect(bg.copy(alpha = .94f), o, sz)
            if (style.frame) drawRect(fg, o + androidx.compose.ui.geometry.Offset(bw / 2f, bw / 2f), androidx.compose.ui.geometry.Size(w - bw, h - bw),
                style = androidx.compose.ui.graphics.drawscope.Stroke(bw))
        })
        .padding(start = padS, end = padE, top = padV, bottom = padV), verticalAlignment = Alignment.CenterVertically) {
        // the count-in and the line that follows it change the screen's way, like the lines (the dots light in place)
        Refresh(content, Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center, animateSize = false,
            contentKey = { if (it.introStep == null) it else it.copy(introStep = 0) }) { v ->
            val sc = v.scale
            val padding = padS + padE + closeW
            val width = if (style.autoWidth) Modifier.widthIn(max = (360f * sc).dp - padding) else Modifier.width((300f * sc).dp - padding)
            val measure = width.onSizeChanged { if (v == content) inner = it }
            if (v.introStep != null) {
                Box(measure.height((22f * sc).dp), contentAlignment = Alignment.Center) { IntroDots(v.introStep, color = fg) }
            } else Column(measure, horizontalAlignment = Alignment.CenterHorizontally) {
                @Composable fun t(s: String, c: Color, sz: androidx.compose.ui.unit.TextUnit, w: FontWeight, m: Modifier = Modifier) = Txt(s, sz, weight = w, family = ink.headFont, color = c,
                    maxLines = if (style.autoWidth) 2 else 1, align = TextAlign.Center, modifier = if (style.autoWidth) m else m.lyricScroll())
                // no strip behind the words: an outline in the paper colour keeps them readable on anything. On vector
                // type (A) a real stroke round each glyph; four copies nudged 1 dp left a doubled, broken edge with
                // gaps at the corners. Pixel type (C, D) is outlined cell by cell, in all eight directions.
                @Composable fun outlined(s: String, c: Color, sz: androidx.compose.ui.unit.TextUnit, w: FontWeight) = Box(contentAlignment = Alignment.Center) {
                    if (!style.background) {
                        if (ink.isA) {
                            val stroke = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.graphics.drawscope.Stroke(width = (2.6f * sc.coerceAtLeast(1f)).dp.toPx(), join = androidx.compose.ui.graphics.StrokeJoin.Round, cap = androidx.compose.ui.graphics.StrokeCap.Round) }
                            InkText(s, ts(sz, w, ink.headFont).copy(textAlign = TextAlign.Center, drawStyle = stroke), color = bg.copy(alpha = .92f),
                                maxLines = if (style.autoWidth) 2 else 1, modifier = if (style.autoWidth) Modifier else Modifier.lyricScroll())
                        } else for (dx in -1..1) for (dy in -1..1) if (dx != 0 || dy != 0) t(s, bg, sz, w, Modifier.offset(dx.dp, dy.dp))
                    }
                    t(s, c, sz, w)
                }
                outlined(v.text, fg, (15f * sc).sp, FontWeight.Medium)
                v.translation?.let { outlined(it, if (style.background) mu else fg.copy(alpha = .85f), (11.5f * sc).sp, FontWeight.Normal) }
            }
        }
        if (onClose != null) Box(Modifier.size(30.dp).tap(onClose), contentAlignment = Alignment.Center) { Icon(Ic.close, size = 14.dp, color = mu) }
    }
}
