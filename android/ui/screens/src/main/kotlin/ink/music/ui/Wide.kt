package ink.music.ui

import ink.music.core.model.Feature
import ink.music.core.model.features
import ink.music.core.model.Platform
import ink.music.core.model.platform

import ink.music.ui.theme.PixelText
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.Outcome
import ink.music.core.model.Quality
import ink.music.core.model.QueueContext
import ink.music.core.model.RepeatMode
import ink.music.ui.theme.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** C window body: side and bottom borders with a hard drop shadow. */
fun Modifier.cWindow(ink: InkStyle) = this.drawBehind {
    val w = 1.5.dp.toPx(); val sh = 4.dp.toPx()
    drawRect(Color.Black.copy(alpha = .12f), Offset(sh, sh), size)
    drawRect(ink.palette.bg, Offset.Zero, size)
    drawRect(ink.palette.fg, Offset.Zero, Size(w, size.height)); drawRect(ink.palette.fg, Offset(size.width - w, 0f), Size(w, size.height))
    drawRect(ink.palette.fg, Offset(0f, size.height - w), Size(size.width, w))
}.padding(start = 1.5.dp, end = 1.5.dp, bottom = 1.5.dp)

// ---------- A and C on wide screens ----------
/** Nav rail on the left, the page in the middle, now playing on the right (design-spec 5). */
@Composable
fun WideShellAC(nav: Nav) {
    val ink = LocalInk.current; val win = LocalWindow.current
    DisposableEffect(nav) { nav.playerWithLyrics = true; onDispose { nav.playerWithLyrics = false } }
    // main layout <-> player: the whole screen changes with the screen's own physics, as in portrait (it used to cut)
    PageHost(nav.top.inPlayer, nav.dir, Modifier.fillMaxSize()) { inPlayer -> Box(Modifier.fillMaxSize().background(ink.palette.bg)) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars).windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).tvEdges()) {
        if (inPlayer) {
            if (ink.isA) {
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val landscape = win == WindowKind.Landscape || maxWidth > maxHeight
                    Column(Modifier.fillMaxSize()) {
                        StatusA(appWide = false, playbackSource = landscape)
                        PageHost(nav.top.takeIf { it.inPlayer } ?: Route.Player, nav.dir, Modifier.weight(1f)) { r ->
                            Keys(nav.top == r) { Box(Modifier.fillMaxSize().background(ink.palette.bg)) {
                                WidePlayerA(nav, r == Route.Lyrics, landscape = landscape)
                            } }
                        }
                    }
                }
            } else {
                PageHost(Route.Player, nav.dir, Modifier.weight(1f)) {
                    Keys(nav.top.inPlayer) { Box(Modifier.fillMaxSize().background(ink.palette.bg)) { TuiPlayer(nav, nav.top == Route.Lyrics) } }
                }
            }
            return@Column
        }
        if (ink.isC) StatusC() else StatusA()
        Row(Modifier.weight(1f)) {
            NavRail(nav, railWidth(win))
            Column(Modifier.weight(1f).pane()) {
                if (ink.isC) TitleBarC(nav)
                // while the player covers the screen this page stays on the last page under it
                val under = remember { mutableStateOf(nav.top) }
                if (!nav.top.inPlayer) under.value = nav.top
                PageHost(under.value, nav.dir, Modifier.weight(1f)) { r ->
                    if (ink.isC) Box(Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, bottom = 12.dp).cWindow(ink)) { Page(nav, r) } else Box(Modifier.fillMaxSize().background(ink.palette.bg)) { Page(nav, r) }
                }
            }
            NowPlayingPanel(nav, rememberPanelWidth())
        }
    }
    } }
}

@Composable
private fun NavRail(nav: Nav, width: Dp) {
    val ink = LocalInk.current; val p = ink.palette
    val here = remember { FocusRequester() }
    Column(Modifier.width(width).fillMaxHeight().pane(here).drawBehind { if (!ink.isC) drawRect(p.ln, Offset(size.width - 1f, 0f), Size(1f, size.height)) }.padding(top = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Triple(Route.Home, Ic.home, tx("发现")), Triple(Route.Search, Ic.search, tx("搜索")), Triple(Route.Library, Ic.user, tx("我的"))).forEach { (r, icon, label) ->
            val on = nav.root == r
            val key = if (on) Modifier.focusRequester(here) else Modifier
            when {
                ink.isC -> {
                    val fg = if (on) p.bg else p.fg
                    Column(Modifier.padding(horizontal = 8.dp).fillMaxWidth().border(1.5.dp, p.fg).background(if (on) p.fg else Color.Transparent).then(key).tap { nav.tab(r) }.padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon, color = fg); Txt(label, 10.sp, color = fg) }
                }
                ink.isA -> Column(key.tap { nav.tab(r) }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt(label, 13.sp, family = InkFonts.serif, weight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) p.fg else p.mu)
                    Spacer(Modifier.height(5.dp)); Box(Modifier.width(22.dp).height(2.dp).background(if (on) p.fg else Color.Transparent))
                }
            }
        }
    }
}

/** The panel's two lyric lines: the one being sung ([i]) and the next. */
private data class PanelLines(val i: Int, val now: ink.music.core.model.LyricLine?, val next: String?)

/** Always-visible now playing: cover, progress, controls and the current two lyric lines. */
@Composable
private fun NowPlayingPanel(nav: Nav, panel: PanelWidth) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val win = LocalWindow.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    val t = st.current ?: return
    val ly = rememberLyrics(t)
    val posS = rememberPosition(st)
    val idx by remember(ly) { derivedStateOf { ly?.indexAt(posS.value) ?: 0 } }
    BoxWithConstraints(Modifier.width(panel.live).fillMaxHeight().pane()) {
    val high = maxHeight
    Column(Modifier.fillMaxSize().drawBehind { if (!ink.isC) drawRect(p.ln, Offset.Zero, Size(1f, size.height)) }
        .padding(horizontal = if (win == WindowKind.Tablet) 22.dp else 16.dp, vertical = if (win == WindowKind.Tablet) 14.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (win == WindowKind.Tablet) 10.dp else 6.dp)) {
        // tablet: a cover that sits in the panel rather than filling it edge to edge (it dominated the screen); C's frame
        // goes round the picture itself (it ran the panel's width, with empty strips beside the cover)
        // A: the player's cover effects here too (封面粒子, 无边框), the grains kept within the panel and off the
        // title below (a little room round the cover for them)
        val dust = ink.isA
        val borderless = coverBorderless()
        // as much room above and below as the grains reach (with 10 dp they were cut off in a straight line); above, the
        // panel's own margin counts too
        val padTop = if (win == WindowKind.Tablet) 14.dp else 8.dp
        // as large as the panel's width gives; while that changes it is only scaled, and laid out anew once it is set
        val cs = panelCover(win, panel.rest, high)
        val grown = { panelCover(win, panel.live, high) / cs }
        val halo = coverHalo(cs)
        Box(Modifier.fillMaxWidth().then(if (dust) Modifier.drawWithContent {
            val m = (if (win == WindowKind.Tablet) 22.dp else 16.dp).toPx()
            clipRect(-m, -padTop.toPx(), size.width + m, size.height) { this@drawWithContent.drawContent() }
        }.padding(top = maxOf(10.dp, halo - padTop), bottom = maxOf(10.dp, halo)) else Modifier)) {
          // exactly the cover's height: the grains centre on this box (the column's whole height put them far below)
          BoxWithConstraints(Modifier.fillMaxWidth().scaledHeight(cs, start = win != WindowKind.Tablet, grown), contentAlignment = if (win == WindowKind.Tablet) Alignment.Center else Alignment.CenterStart) {
            if (dust) PlayerCoverDust(t.album.coverUrl, cs, st.isPlaying, start = win != WindowKind.Tablet, framed = false)
            if (ink.isA) PlayerCoverA(t, cs, borderless, Modifier.tap { nav.go(Route.Player) }, framed = false, playing = st.isPlaying, fallSpace = 10.dp)
            else Box(Modifier.tap { nav.go(Route.Player) }.then(if (ink.isC) Modifier.border(2.dp, p.fg) else Modifier)) {
                Refresh(rememberArtTrack(t, cs), picture = true, contentKey = { it.id }) { t -> Cover(t.album.coverUrl, cs, saveable = true, playing = true) }
            }
          }
        }
        // the title, and ♡ beside it as on the player (the panel had no way to like what plays)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Refresh(t, Modifier.weight(1f), contentKey = { it.id }) { t -> Column { Txt(t.name, 16.sp, weight = FontWeight.Bold, family = ink.headFont, modifier = Modifier.lyricScroll()); ArtistAlbumLine(t, 11.sp, p.mu) } }
            if (ownTrack(t)) LandscapePlayerHeart(t.id, box = 36.dp, icon = 18.dp)
        }
        ProgressBar(st)
        // five keys as on the player, ends lined up with the progress bar and play in the middle (four keys centred
        // as a group left play off-centre, with the mode key hanging on one side)
        // (a narrow panel: the touch areas give way, the symbols keep their size)
        val key = ((panel.live - (if (win == WindowKind.Tablet) 44.dp else 32.dp) - 48.dp) / 4).coerceAtMost(38.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            // the play mode, as on the phone player (tap cycles, long press lists every mode)
            Box(Modifier.size(key, 38.dp).tapHold({ cyclePlayMode(b, st) }, { nav.sheetMode = true }), contentAlignment = Alignment.Center) {
                Refresh(playModeIcon(st)) { Icon(it, size = 20.dp, color = if (st.heartOn()) p.fg else p.mu) }
            }
            Box(Modifier.size(key, 38.dp).tap { b.playback.previous() }, contentAlignment = Alignment.Center) { Icon(Ic.prev, style = IcStyle.LineFill, size = 22.dp) }
            Box(Modifier.size(48.dp).background(p.fg).tap { b.playback.toggle() }, contentAlignment = Alignment.Center) {
                Refresh(st.isPlaying) { Icon(if (it) Ic.pause else Ic.play, color = p.bg, style = IcStyle.Fill, size = 22.dp) }
            }
            Box(Modifier.size(key, 38.dp).tap { b.playback.next() }, contentAlignment = Alignment.Center) { Icon(Ic.next, style = IcStyle.LineFill, size = 22.dp) }
            Box(Modifier.size(key, 38.dp).tap { nav.sheetQueue = true }, contentAlignment = Alignment.Center) { Icon(Ic.queue, size = 20.dp, color = p.mu) }
        }
        // a tall panel (a tablet held upright) was mostly empty between the keys and the lyric lines: what plays next
        // fills it, as many songs as fit (one is enough: with two at least, a shorter panel showed none); tap one to
        // play it. 显示接下来播放 turns it off.
        val upNextOn = b.settings.settings.collectAsStateWithLifecycle().value.showUpNext
        if (upNextOn && win != WindowKind.Phone) BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
            val rowH = 50.dp
            val fit = ((maxHeight - 30.dp) / rowH).toInt().coerceAtLeast(0)
            // the player's real order (shuffled when shuffle is on); without it, the list order, but only when not shuffling
            val order = st.upNext ?: if (st.repeat == RepeatMode.SHUFFLE) emptyList() else (st.index + 1 until st.queue.size).toList()
            val next = order.take(fit).mapNotNull { i -> st.queue.getOrNull(i)?.let { IndexedValue(i, it) } }
            if (fit >= 1 && next.isNotEmpty()) Column {
                Txt(tx("接下来"), 12.sp, weight = FontWeight.SemiBold, color = p.mu, modifier = Modifier.height(30.dp).padding(top = 6.dp))
                next.forEach { (i, q) ->
                    Row(Modifier.fillMaxWidth().height(rowH).tap { b.playback.skipTo(i) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Cover(q.album.coverUrl, 38.dp)
                        Column(Modifier.weight(1f)) {
                            Txt(q.name, 13.sp, maxLines = 1)
                            Txt(q.artistText, 11.sp, color = p.mu, maxLines = 1)
                        }
                    }
                }
            }
        } else Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth().tap { nav.go(Route.Lyrics) }, horizontalAlignment = Alignment.CenterHorizontally) {
            val introStep by remember(ly) { derivedStateOf { ly?.countInStep(posS.value) } }
            // the count-in and the lines after it change the screen's way (the dots light in place). Both fill the
            // width, and the dots take the last lines' height: one in the other's place (a narrow, short dot row
            // and a wide two-line block, each where its own size put it, pushed the other aside as they changed)
            var linesH by remember { mutableIntStateOf(0) }
            val dens = androidx.compose.ui.platform.LocalDensity.current
            Refresh<Any>(introStep?.let { CountIn(it) } ?: PanelLines(idx, ly?.lines?.getOrNull(idx), ly?.lines?.getOrNull(idx + 1)?.text), Modifier.fillMaxWidth(),
                contentKey = { if (it is PanelLines) (if (it.now?.followed == true) it.i to it.now.changeKey() else it.i) else countInKey(it) }) { v ->
                if (v is CountIn) Box(Modifier.fillMaxWidth().then(if (linesH > 0) Modifier.height(with(dens) { linesH.toDp() }) else Modifier.padding(vertical = 6.dp)),
                    contentAlignment = Alignment.Center) { IntroDots(v.step) }
                else { v as PanelLines
                    Column(Modifier.fillMaxWidth().onSizeChanged { linesH = it.height }, horizontalAlignment = Alignment.CenterHorizontally) {
                        SungLine(v.now, posS, 14.sp)
                        Txt(v.next ?: "", 12.sp, color = p.mu, family = ink.headFont, modifier = Modifier.padding(top = 4.dp).lyricScroll(), maxLines = 1)
                    }
                }
            }
        }
    }
    PanelEdge(panel, grow = -1, line = !ink.isC)
    }
}

/** [side] high, drawn [k] times as large as it is laid out, about its middle (or its start edge), and taking that much height. */
private fun Modifier.scaledHeight(side: Dp, start: Boolean, k: () -> Float) = this.layout { m, c ->
    val h = side.roundToPx(); val r = k(); val w = maxOf(c.maxWidth, h)
    val child = m.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
    val hh = (h * r).roundToInt()
    layout(c.maxWidth, hh) {
        if (r == 1f) child.place(0, 0) else child.placeWithLayer(if (start) 0 else (c.maxWidth - w) / 2, (hh - h) / 2) {
            scaleX = r; scaleY = r; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (start) 0f else .5f, .5f)
        }
    }
}

/** A player on wide screens: cover and controls on the left, the lyric column on the right. */
@Composable
internal fun WidePlayerA(nav: Nav, lyricsFocus: Boolean, landscape: Boolean? = null) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope(); val win = LocalWindow.current
    if (win == WindowKind.Landscape) { LandscapePlayerA(nav, lyricsFocus); return }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (landscape ?: (maxWidth > maxHeight)) {
            LandscapePlayerA(nav, lyricsFocus, tablet = true)
            return@BoxWithConstraints
        }
        val st by b.playback.state.collectAsStateWithLifecycle()
        val liked by b.user.likedIds.collectAsStateWithLifecycle()
        val t = st.current ?: return@BoxWithConstraints
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().height(if (win == WindowKind.Tablet) 48.dp else 40.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(38.dp).tap { nav.back() }, contentAlignment = Alignment.Center) { Icon(Ic.chevD) }
                    PlayerHeading(st, Modifier.weight(1f))
                    Spacer(Modifier.size(38.dp))   // the queue key is in the controls below (it showed twice); keeps the title centred
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val cap = if (win == WindowKind.Tablet) 280.dp else 340.dp
                    val halo = coverHalo(cap)
                    val cs = minOf(maxWidth - maxOf(60.dp, halo * 2), maxHeight - maxOf(12.dp, halo * 2), cap)
                    // Keep the particles away from the controls and the adjacent lyrics pane.
                    PlayerCoverDust(t.album.coverUrl, cs, st.isPlaying, Modifier.drawWithContent {
                        clipRect { this@drawWithContent.drawContent() }
                    })
                    PlayerCoverA(t, cs, coverBorderless(), Modifier.tap { if (!lyricsFocus) nav.go(Route.Lyrics) }, playing = st.isPlaying, fallSpace = (maxHeight - cs) / 2)
                }
                Row(Modifier.padding(start = 26.dp, end = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                    Refresh(t, Modifier.weight(1f), contentKey = { it.id }) { t -> Column {
                        Txt(t.name, 21.sp, weight = FontWeight.Bold, family = InkFonts.serif, modifier = Modifier.lyricScroll())
                        t.translation?.takeIf { showTranslation() }?.let { Txt(it, 13.sp, color = p.mu, family = InkFonts.serif, modifier = Modifier.lyricScroll()) }
                        ArtistAlbumLine(t, 12.sp, p.mu)
                    } }
                    val lk = t.id in liked
                    if (ownTrack(t)) Box(Modifier.size(40.dp).tap { scope.launch { b.user.setLiked(t.id, !lk) } }, contentAlignment = Alignment.Center) { Refresh(lk) { Icon(Ic.heart, size = 24.dp, style = if (it) IcStyle.LineFill else IcStyle.Line) } }
                }
                ProgressBar(st, Modifier.padding(horizontal = 26.dp).padding(top = 6.dp), showSleep = true)
                Controls(st, nav, Modifier.padding(horizontal = 18.dp).padding(top = 2.dp), compact = win != WindowKind.Tablet)
                // the same actions as the portrait player: like, comments, download, timer, translation, (FM: not this), more
                TrackActions(t, nav, rememberLyrics(t), Modifier.padding(horizontal = 12.dp).padding(bottom = if (win == WindowKind.Tablet) 12.dp else 4.dp), like = false,
                    speed = win == WindowKind.Tablet)
            }
            Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 24.dp).background(p.ln))
            Box(Modifier.weight(1.2f).fillMaxHeight()) { LyricsA(nav, wide = true) }
        }
    }
}

/** Space below the control keys, within the safe viewport after [WideShellAC] consumes system insets. */
internal fun landscapeControlGutter(height: Dp): Dp =
    ((height - 224.dp) * .22f).coerceIn(8.dp, 20.dp)

/** Keep the cover on its own page, with the title above the lyrics rather than above the art. */
@Composable
private fun LandscapePlayerA(nav: Nav, lyricsFocus: Boolean, tablet: Boolean = false) {
    val p = LocalInk.current.palette
    val st by LocalBackend.current.playback.state.collectAsStateWithLifecycle()
    val t = st.current ?: return
    val borderless = coverBorderless()
    val translated = showTranslation()
    val toLyrics = { if (lyricsFocus) nav.toPlayer() else nav.go(Route.Lyrics) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(end = 18.dp)) {
        val bottomGutter = landscapeControlGutter(maxHeight)
        val coverPage = minOf(maxHeight, maxWidth * .56f)
        val headingHeight = if (tablet) 72.dp else if (maxHeight < 290.dp) 50.dp else 62.dp
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.then(if (tablet) Modifier.weight(1f) else Modifier.width(coverPage)).fillMaxHeight()) {
                if (tablet) {
                    Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                        LandscapePlayerBack(nav)
                    }
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().drawWithContent {
                    clipRect { this@drawWithContent.drawContent() }
                }, contentAlignment = Alignment.Center) {
                    // The old square phone page and its 52/60 dp allowance; the back key sits in the heading
                    // beside the title (over the cover's corner it crowded the picture and its grains). Never less
                    // room round it than its grains reach: this box cut them off in a straight line.
                    val halo = coverHalo(if (tablet) 280.dp else minOf(maxWidth, maxHeight))
                    val cs = if (tablet) minOf(maxWidth - maxOf(60.dp, halo * 2), maxHeight - maxOf(12.dp, halo * 2), 280.dp)
                        else minOf(maxWidth, maxHeight) - maxOf(if (borderless) 52.dp else 60.dp, halo * 2)
                    if (cs > 0.dp) {
                        PlayerCoverDust(t.album.coverUrl, cs, st.isPlaying)
                        PlayerCoverA(t, cs, borderless, Modifier.tap(toLyrics), playing = st.isPlaying,
                            fallSpace = (maxHeight - cs) / 2)
                    }
                }
                if (tablet) {
                    ProgressBar(st, Modifier.padding(horizontal = 26.dp).padding(top = 6.dp), showSleep = true)
                    Controls(st, nav, Modifier.padding(horizontal = 18.dp).padding(top = 2.dp))
                    // a tablet has the room: the keys the phone folds into 更多 (comments, download, timer, 译, speed,
                    // output) in a row under the controls, as on the portrait player; ♡ is beside the title
                    TrackActions(t, nav, rememberLyrics(t), Modifier.padding(horizontal = 12.dp).padding(bottom = bottomGutter), like = false, speed = true)
                }
            }
            if (tablet) Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 24.dp).background(p.ln))
            Column(Modifier.weight(if (tablet) 1.2f else 1f).fillMaxHeight().padding(start = if (tablet) 22.dp else 6.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = headingHeight), verticalAlignment = Alignment.CenterVertically) {
                    if (!tablet) { LandscapePlayerBack(nav, Modifier.offset(x = (-8).dp)); Spacer(Modifier.width(2.dp)) }
                    Refresh(t, Modifier.weight(1f), contentKey = { it.id }) { song ->
                        Column(Modifier.padding(vertical = 2.dp)) {
                            Txt(song.name, if (tablet) 26.sp else 22.sp, weight = FontWeight.Bold,
                                family = InkFonts.serif, modifier = Modifier.lyricScroll())
                            ArtistAlbumLine(song, if (tablet) 13.sp else 11.sp, p.mu, album = false)
                            if (translated && headingHeight >= 62.dp) song.translation?.takeIf { it.isNotBlank() }?.let {
                                Txt(it, 11.sp, color = p.mu, family = InkFonts.serif, modifier = Modifier.lyricScroll())
                            }
                        }
                    }
                    if (ownTrack(t)) LandscapePlayerHeart(t.id)
                    // (a tablet's ⋯ is in its row of keys)
                    if (!tablet) {
                        val more = tx("更多")
                        Box(Modifier.size(44.dp).semantics { contentDescription = more }.tap { nav.menuTrack = t },
                            contentAlignment = Alignment.Center) { Icon(Ic.more, size = 20.dp) }
                    }
                }
                Canvas(Modifier.fillMaxWidth().height(5.dp)) {
                    drawRect(p.fg, Offset.Zero, Size(size.width, 1.3.dp.toPx()))
                    drawRect(p.fg, Offset(0f, 3.5.dp.toPx()), Size(size.width, .65.dp.toPx()))
                }
                val band = Modifier.weight(1f).fillMaxWidth().then(if (tablet) Modifier.padding(top = 4.dp) else Modifier.inkFadeEnds(16.dp))
                Box(band) { LyricsA(nav, wide = true, strip = !tablet, onBlank = toLyrics) }
                if (!tablet) {
                    ProgressBar(st, Modifier.padding(horizontal = 4.dp), showSleep = true)
                    Controls(st, nav, Modifier.padding(bottom = bottomGutter), compact = true)
                }
            }
        }
    }
}

/** The current track's ♡ (landscape player, the wide panel), not a second like state. */
@Composable
private fun LandscapePlayerHeart(trackId: Long, box: Dp = 44.dp, icon: Dp = 22.dp) {
    val user = LocalBackend.current.user
    val allLiked by user.likedIds.collectAsStateWithLifecycle()
    val liked = trackId in allLiked
    val label = tx("喜欢")
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var pending by remember(trackId) { mutableStateOf(false) }
    Box(Modifier.size(box).semantics { contentDescription = label }.toggleable(
        value = liked, interactionSource = null, indication = InkPress,
        enabled = !pending, role = Role.Checkbox,
    ) { selected ->
        pending = true
        scope.launch {
            try {
                val result = user.setLiked(trackId, selected)
                if (result is Outcome.Failure) {
                    android.widget.Toast.makeText(context, errorText(result.error), android.widget.Toast.LENGTH_SHORT).show()
                }
            } finally {
                pending = false
            }
        }
    }, contentAlignment = Alignment.Center) {
        Refresh(liked) { on ->
            Icon(Ic.heart, size = icon, style = if (on) IcStyle.LineFill else IcStyle.Line)
        }
    }
}

@Composable
private fun LandscapePlayerBack(nav: Nav, modifier: Modifier = Modifier) {
    val back = tx("返回")
    Box(modifier.size(38.dp).semantics { contentDescription = back }.fingerOnly().tap { nav.back() },
        contentAlignment = Alignment.Center) { Icon(Ic.chevD) }
}

// ---------- C: the whole player is a text UI ----------
/**
 * Boxed panes like a terminal music player (design-spec 7.2): now playing, lyrics (sung characters in reverse video)
 * and the queue; a status line and key hints that are also buttons. Hardware keys work too.
 */
@Composable
internal fun TuiPlayer(nav: Nav, lyricsFocus: Boolean) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope(); val win = LocalWindow.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val t = st.current ?: return
    val ly = rememberLyrics(t)
    val posS = rememberPosition(st)
    val idx by remember(ly) { derivedStateOf { ly?.indexAt(posS.value) ?: 0 } }
    val tab = win == WindowKind.Tablet
    val portrait = win == WindowKind.Phone
    val term = InkFonts.term
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val lk = t.id in liked
    val canLike = ownTrack(t)
    fun like() = scope.launch { if (canLike) b.user.setLiked(t.id, !lk) }
    // the mode key reads 循环; a tap fades it to the mode it switched to, and after a moment back to 循环
    var flash by remember { mutableIntStateOf(0) }
    var flashing by remember { mutableStateOf(false) }
    LaunchedEffect(flash) { if (flash > 0) { flashing = true; kotlinx.coroutines.delay(1800); flashing = false } }
    fun cycle() { cyclePlayMode(b, st); flash++ }
    val modeKey = if (flashing) playModeShort(st) else tx("循环")
    val status = rememberDeviceStatus()

    @Composable fun nowPlaying(m: Modifier) = Pane(tx("正在播放"), m, fill = !portrait) {
        if (tab) {
            // The narrow tablet stacks this pane over the queue. Fit the cover after reserving room for metadata.
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                val w = minOf(maxWidth, maxHeight, 220.dp)
                if (w > 0.dp) Box(Modifier.border(1.5.dp, p.fg)) { Cover(t.album.coverUrl, w, saveable = true, playing = true) }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!tab) Box(Modifier.border(1.5.dp, p.fg)) { Cover(t.album.coverUrl, if (portrait) 72.dp else 84.dp, saveable = !portrait, playing = true) }
            Column(Modifier.weight(1f)) {
                Txt(t.name, if (tab) 18.sp else 14.sp, weight = FontWeight.Bold, maxLines = 2); ArtistAlbumLine(t, 11.5.sp, p.mu, album = false); Txt(t.album.name, 11.5.sp, color = p.mu, modifier = Modifier.tap { if (t.album.id > 0) nav.go(Route.Album(t.album.id, t.album.name)) })
                if (portrait) {
                    Spacer(Modifier.height(4.dp))
                    if (ownTrack(t)) Row(Modifier.tap { like() }) { Txt(if (lk) tx("[x] 已喜欢") else tx("[ ] 加到喜欢"), 13.sp) }
                }
            }
            if (portrait) {
                val spec = rememberSpectrum(st.isPlaying && !ink.eink)
                Canvas(Modifier.width(64.dp).height(56.dp).graphicsLayer()) { drawSpectrum(spec.value, p.fg) }
            }
        }
        if (!portrait) {
            Spacer(Modifier.height(8.dp))
            val rows = listOf(tx("音质") to qualityName(st.quality ?: bestQuality(t)) + if (st.canChooseQuality) " >" else "", tx("来源") to (st.context?.title ?: tx("播放队列")),
                tx("循环") to playModeName(st))
            rows.forEachIndexed { i, (k, v) -> Row(if (i == 0 && st.canChooseQuality) Modifier.tap { nav.sheetQuality = true } else Modifier) { Txt(k, 12.sp, color = p.mu, modifier = Modifier.width(if (Lang.en) 60.dp else 36.dp)); Txt(v, 12.sp) } }
            if (ownTrack(t)) Row(Modifier.tap { like() }) { Txt(tx("喜欢"), 12.sp, color = p.mu, modifier = Modifier.width(if (Lang.en) 60.dp else 36.dp)); Txt(if (lk) tx("[x] 已喜欢") else tx("[ ] 加到喜欢"), 13.sp) }
            if (!tab) Spacer(Modifier.weight(1f))
            val spec = rememberSpectrum(st.isPlaying && !ink.eink)
            Canvas(Modifier.fillMaxWidth().height(if (tab) 44.dp else 24.dp).graphicsLayer()) { drawSpectrum(spec.value, p.fg) }
        }
    }

    val trOn = showTranslation()
    @Composable fun fullLyrics() {
        val size = when { tab && lyricsFocus -> 22.sp; tab -> 18.sp; lyricsFocus -> 17.sp; else -> 14.sp }
        LyricColumn(ly, idx, anchor = .45f, centered = true, durationMs = 320, modifier = Modifier.fillMaxSize(), pos = posS) { i, line, d ->
            Row(Modifier.fingerOnly().tap { b.playback.seekTo(line.startMs) }.padding(vertical = (size.value * .45f).dp), verticalAlignment = Alignment.Top) {
                // the current line comes and goes with the LCD's lag (it used to switch at once)
                Refresh(d == 0, Modifier.weight(1f)) { cur -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Txt(if (cur) ">" else (i + 1).toString().padStart(2, '0'), 15.sp, family = term, color = if (cur) p.fg else p.mu, modifier = Modifier.width(28.dp))
                if (cur) {
                    // sung characters in reverse video, the cursor block right after them
                    val n = (rememberLineProgress(posS, line, line.text.length) * line.text.length).toInt()
                    // sung characters in reverse video, line after line: a long lyric wraps instead of being cut
                    PixelText(line.text, size, p.fg, Modifier.weight(1f).graphicsLayer(), maxLines = 3, cell = ink.cell,
                        progress = if (line.text.isEmpty()) 0f else n / line.text.length.toFloat(), sungColor = p.bg, sungBlock = p.fg)
                } else Txt(line.text, size, color = if (d < 0) p.mu2 else p.mu, maxLines = 3, modifier = Modifier.weight(1f))
                } }
            }
            if (trOn) ly?.translationAt(i)?.let { Txt(it, size * .78f, color = if (d == 0) p.fg.copy(alpha = .75f) else p.mu2, modifier = Modifier.padding(start = 28.dp, bottom = 4.dp), maxLines = 3) }
        }
    }

    // portrait: a tall now-playing pane with a big centred cover, and a three-line lyric pane under it
    @Composable fun lyricsPane(m: Modifier) = Pane(tx("歌词"), m, focused = lyricsFocus) { fullLyrics() }
    @Composable fun nowPlayingTall(m: Modifier) = Pane(tx("正在播放"), m) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth * .74f, maxHeight - 64.dp).coerceAtLeast(96.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // the flying mini-player cover lands here (CoverFlight); the real one shows once it has landed
                Box(Modifier.border(1.5.dp, p.fg).padding(3.dp).border(1.dp, p.fg)) {
                    Box(Modifier.onGloballyPositioned { if (CoverFlight.active) CoverFlight.to = it.boundsInWindow() }.graphicsLayer { alpha = if (CoverFlight.active) 0f else 1f }) { Cover(t.album.coverUrl, side, saveable = true, playing = true) }
                }
                Spacer(Modifier.height(10.dp))
                Txt(t.name, 17.sp, weight = FontWeight.Bold, maxLines = 1, modifier = Modifier.lyricScroll())
                ArtistAlbumLine(t, 12.sp, p.mu)
            }
        }
        val rows = listOf(tx("音质") to qualityName(st.quality ?: bestQuality(t)) + if (st.canChooseQuality) " >" else "", tx("来源") to (st.context?.title ?: tx("播放队列")),
            tx("循环") to playModeName(st))
        rows.forEachIndexed { i, (k, v) -> Row(if (i == 0 && st.canChooseQuality) Modifier.tap { nav.sheetQuality = true } else Modifier) { Txt(k, 12.sp, color = p.mu, modifier = Modifier.width(if (Lang.en) 60.dp else 40.dp)); Txt(v, 12.sp) } }
        if (ownTrack(t)) Row(Modifier.tap { like() }) { Txt(tx("喜欢"), 12.sp, color = p.mu, modifier = Modifier.width(if (Lang.en) 60.dp else 40.dp)); Txt(if (lk) tx("[x] 已喜欢") else tx("[ ] 加到喜欢"), 13.sp) }
        val spec = rememberSpectrum(st.isPlaying && !ink.eink)
        Canvas(Modifier.padding(top = 6.dp).fillMaxWidth().height(28.dp).graphicsLayer()) { drawSpectrum(spec.value, p.fg) }
    }
    @Composable fun previewLines() = Column(Modifier.fillMaxWidth().tap { nav.go(Route.Lyrics) }) {
        val lines = ly?.lines.orEmpty()
        ly?.countInStep(posS.value)?.let { Txt(countInText(it), 14.sp, modifier = Modifier.padding(vertical = 8.dp)); return@Column }
        lines.getOrNull(idx - 1)?.let { Txt(it.text, 12.sp, color = p.mu2, modifier = Modifier.lyricScroll()) } ?: Spacer(Modifier.height(16.dp))
        lines.getOrNull(idx)?.let { line ->
            val n = (rememberLineProgress(posS, line, line.text.length) * line.text.length).toInt()
            Row(Modifier.graphicsLayer().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                Txt("> ", 14.sp, family = term)
                PixelText(line.text, 14.sp, p.fg, Modifier.weight(1f), maxLines = 2, cell = ink.cell,
                    progress = if (line.text.isEmpty()) 0f else n / line.text.length.toFloat(), sungColor = p.bg, sungBlock = p.fg)
            }
            if (showTranslation()) ly?.translationAt(idx)?.let { Txt("  $it", 11.sp, color = p.mu, modifier = Modifier.lyricScroll()) }
        } ?: Txt(tx("暂无歌词"), 12.sp, color = p.mu)
        lines.getOrNull(idx + 1)?.let { Txt(it.text, 12.sp, color = p.mu, modifier = Modifier.lyricScroll()) }
    }

    @Composable fun queuePane(m: Modifier) = Pane(txf("队列 %d/%d", st.index + 1, st.queue.size), m, key = { PastKey(34.dp, 16.dp) { nav.sheetPast = true } }) {
        val rows = rememberTrackRows(st.queue, st.context)
        val list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (st.index - 1).coerceAtLeast(0))
        LaunchedEffect(st.index) { list.animateScrollToItem((st.index - 1).coerceAtLeast(0)) }
        val removeLabel = tx("移除")
        androidx.compose.foundation.lazy.LazyColumn(state = list) {
            items(rows, key = { it.key }) { row ->
                val q = row.item; val i = row.index
                val on = !row.leaving && i == st.index
                val fg = if (on) p.bg else p.fg
                LeavingRow(row) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 34.dp).background(if (on) p.fg else Color.Transparent),
                        verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min = 34.dp)
                            .then(if (row.leaving) Modifier else Modifier.tap { b.playback.skipTo(i) })
                            .padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Txt(if (on) ">" else (i + 1).toString().padStart(2, '0'), 15.sp, family = term, color = fg, modifier = Modifier.width(22.dp))
                            Txt(q.name, if (tab) 14.sp else 12.5.sp, color = fg, modifier = Modifier.weight(1f), maxLines = 2)
                            Txt(fmt(q.durationMs), 13.sp, family = term, color = if (on) fg else p.mu)
                        }
                        Box(Modifier.size(34.dp)
                            .then(if (row.leaving) Modifier else Modifier.semantics { contentDescription = removeLabel + " " + q.name }.tap { b.playback.removeAt(i) }),
                            contentAlignment = Alignment.Center) {
                            Icon(Ic.close, size = 12.dp, color = if (on) fg else p.mu)
                        }
                    }
                }
            }
        }
    }

    // on a television the arrows move the choice among the keys below, as everywhere; the song's own are on the remote
    val tv = LocalTv.current
    Column(Modifier.fillMaxSize().focusRequester(focus).focusable(!tv).onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.Spacebar -> b.playback.toggle()
            Key.DirectionLeft -> if (tv) return@onKeyEvent false else b.playback.previous()
            Key.DirectionRight -> if (tv) return@onKeyEvent false else b.playback.next()
            Key.M -> cycle(); Key.L -> like(); Key.Escape -> nav.back(); Key.Q -> if (st.canChooseQuality) nav.sheetQuality = true
            Key.One -> if (lyricsFocus) nav.toPlayer(); Key.Two -> if (!lyricsFocus) nav.go(Route.Lyrics)
            else -> return@onKeyEvent false
        }
        true
    }.then(if (portrait) Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
           else Modifier.padding(start = if (tab) 30.dp else 40.dp, end = if (tab) 30.dp else 28.dp, top = if (tab) 20.dp else 12.dp, bottom = if (tab) 22.dp else 13.dp)),
        verticalArrangement = Arrangement.spacedBy(if (tab) 12.dp else 7.dp)) {
        // top bar (portrait: the C status bar above already shows the clock)
        Row(Modifier.height(20.dp).cornerSafe(half = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!portrait) { Box(Modifier.background(p.fg).padding(horizontal = 7.dp)) { Txt("MONARIA", 15.sp, color = p.bg, family = term) }; Spacer(Modifier.width(6.dp)) }
            TuiTab("1", tx("播放"), !lyricsFocus) { if (lyricsFocus) nav.toPlayer() }
            TuiTab("2", tx("歌词"), lyricsFocus) { if (!lyricsFocus) nav.go(Route.Lyrics) }
            Spacer(Modifier.weight(1f))
            SleepReadout(st, size = 15.sp, family = term)
            Txt(if (st.isBuffering && st.isPlaying) "~ BUFFER" else if (st.isPlaying) "> PLAYING" else "II PAUSED", 15.sp, family = term)
            if (!portrait) {
                Spacer(Modifier.width(6.dp))
                Txt(status.time, 14.sp, family = term)
                StatusIndicatorsC(status, compact = true)
            }
        }
        // switching tabs resizes the windows smoothly (a window change, so a smooth transform, design-spec 8.9)
        val swift = androidx.compose.animation.core.CubicBezierEasing(.2f, .7f, .2f, 1f)
        val f by androidx.compose.animation.core.animateFloatAsState(if (lyricsFocus) 1f else 0f,
            if (ink.instant) androidx.compose.animation.core.snap() else tween(380, easing = swift), label = "tab")
        if (portrait) BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // the now-playing window keeps its size and slides up out of view; one lyric window grows under it,
            // only its contents cross-fade (no doubled borders, no re-layout of the cover every frame)
            val gap = if (tab) 12.dp else 7.dp
            val npFull = (maxHeight - gap) * (1f / 1.3f)
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.height(npFull * (1f - f)).fillMaxWidth().clipToBounds()) {
                    nowPlayingTall(Modifier.requiredHeight(npFull).fillMaxWidth().align(Alignment.BottomCenter))
                }
                Spacer(Modifier.height(gap * (1f - f)))
                Pane(tx("歌词"), Modifier.weight(1f).fillMaxWidth()) {
                    androidx.compose.animation.Crossfade(lyricsFocus, Modifier.fillMaxSize(), animationSpec = tween(if (ink.instant) 0 else 220), label = "lyr") { focus ->
                        if (focus) Box(Modifier.fillMaxSize()) { fullLyrics() } else previewLines()
                    }
                }
            }
        } else if (tab && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics.density / androidx.compose.ui.platform.LocalDensity.current.density < 1000) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            // a tablet held upright: three columns left the lyrics a sliver (lines broke every few characters), so
            // now playing and the queue share the left column and the lyrics get the rest
            Column(Modifier.width(300.dp - 80.dp * f).fillMaxHeight()) {
                nowPlaying(Modifier.fillMaxWidth().weight(1.15f))
                val queueFraction = 1f - f
                if (queueFraction > .01f) {
                    Spacer(Modifier.height(14.dp * queueFraction))
                    Box(Modifier.fillMaxWidth().weight(queueFraction).clipToBounds().graphicsLayer { alpha = queueFraction }) {
                        queuePane(Modifier.fillMaxSize())
                    }
                }
            }
            lyricsPane(Modifier.weight(1f).fillMaxHeight())
        } else Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(if (tab) 14.dp else 10.dp)) {
            nowPlaying(Modifier.width(if (tab) 268.dp else 200.dp).fillMaxHeight())
            lyricsPane(Modifier.weight(1f).fillMaxHeight())
            val qw = (if (tab) 270.dp else 196.dp) * (1f - f)
            if (f < .99f) Box(Modifier.width(qw).fillMaxHeight().clipToBounds().graphicsLayer { alpha = 1f - f }) {
                queuePane(Modifier.requiredWidth(if (tab) 270.dp else 196.dp).fillMaxHeight())
            }
        }
        // status line
        Row(Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(if (st.isPlaying) ">" else "II", 15.sp, family = term); TimeText(posS, 15.sp, p.fg, term)
            val n = if (tab) 56 else if (portrait) 20 else 34
            val frac = rememberFraction(posS, st.durationMs, n)
            val drag = remember { mutableStateOf<Float?>(null) }
            val sweep = rememberBufferSweep(st.isBuffering && st.isPlaying)
            Canvas(Modifier.weight(1f).height(26.dp).live().seekable(drag, st.durationMs) { b.playback.seekTo(it) }.seekKeys(b.playback, st) { posS.value }.padding(vertical = 6.5.dp).border(1.5.dp, p.fg).padding(2.dp).graphicsLayer()) {
                val g = 2.dp.toPx(); val w = (size.width - g * (n - 1)) / n; val on = ((drag.value ?: frac.value) * n).toInt()
                val bufOn = (st.bufferedMs.toFloat() / st.durationMs.coerceAtLeast(1) * n).toInt()
                for (i in 0 until n) drawRect(p.fg.copy(alpha = maxOf(if (i < on) 1f else if (i < bufOn) .35f else .1f, lcdStep(sweep.at((i + .5f) / n)))), Offset(i * (w + g), 0f), Size(w, size.height))
            }
            Txt(fmt(st.durationMs), 15.sp, family = term)
            Txt("[${when (st.playMode()) { PlayMode.LOOP -> "ALL"; PlayMode.ONE -> "ONE"; PlayMode.SHUFFLE -> "SHUF"; PlayMode.HEART -> "HEART" }}]", 15.sp, family = term)
            if (!portrait) { Txt("VOL ||||||", 15.sp, family = term); Txt("||", 15.sp, family = term, color = p.fg.copy(alpha = .25f)) }
        }
        // key hints, also buttons. Portrait gets two rows of big, equal buttons (fingers, not keyboards).
        val trAvail = ly?.translation?.any { it.text.isNotBlank() } == true
        fun toggleTr() = scope.launch { b.settings.update { it.copy(showTranslation = !it.showTranslation) } }
        if (portrait) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TuiButton("<", tx("上一首"), Modifier.weight(1f)) { b.playback.previous() }
                TuiButton(tx("空格"), if (st.isPlaying) tx("暂停") else tx("播放"), Modifier.weight(1.3f), primary = true) { b.playback.toggle() }
                TuiButton(">", tx("下一首"), Modifier.weight(1f)) { b.playback.next() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TuiButton("M", modeKey, Modifier.weight(1f), fade = true, onLong = { nav.sheetMode = true }) { cycle() }
                if (ownTrack(t)) TuiButton("L", if (lk) tx("已喜欢") else tx("喜欢"), Modifier.weight(1f)) { like() }
                if (trAvail) TuiButton("T", if (trOn) tx("原文") else tx("翻译"), Modifier.weight(1f)) { toggleTr() }
                if (Feature.COMMENTS in t.platform.features) TuiButton("C", tx("评论"), Modifier.weight(1f)) { nav.go(Route.Comments(t.id, t.name)) }
                TuiButton("F", tx("更多"), Modifier.weight(1f)) { nav.menuTrack = t }
            }
            // the rest of what the landscape key row has, so portrait misses nothing
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TuiButton("S", if (st.sleepMode) tx("睡眠中") else if (st.sleepTimerEndsAtElapsedMs != null) tx("定时中") else tx("定时"), Modifier.weight(1f)) { nav.sheetSleep = true }
                if (t.platform != Platform.LOCAL && t.platform != Platform.IMPORTED) TuiButton("D", tx("下载"), Modifier.weight(1f)) { scope.launch { b.downloads.enqueue(listOf(t)) } }
                if (st.canChooseQuality) TuiButton("Q", tx("音质"), Modifier.weight(1f)) { nav.sheetQuality = true }
                if (t.platform == Platform.NETEASE && st.context?.type == QueueContext.Type.FM) TuiButton("X", tx("不喜欢"), Modifier.weight(1f)) { scope.launch { b.discover.fmTrash(t.id); b.playback.next() } }
                val ctxP = androidx.compose.ui.platform.LocalContext.current
                TuiButton("O", tx("设备"), Modifier.weight(1f)) { openOutputSwitcher(ctxP) }
            }
        } else @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TuiKey(tx("空格"), if (st.isPlaying) tx("暂停") else tx("播放"), begins = true) { b.playback.toggle() }
            TuiKey("<", tx("上一首")) { b.playback.previous() }
            TuiKey(">", tx("下一首")) { b.playback.next() }
            TuiKey("M", modeKey, fade = true, onLong = { nav.sheetMode = true }) { cycle() }
            if (ownTrack(t)) TuiKey("L", tx("喜欢")) { like() }
            if (trAvail) TuiKey("T", if (trOn) tx("原文") else tx("翻译")) { toggleTr() }
            if (Feature.COMMENTS in t.platform.features) TuiKey("C", tx("评论")) { nav.go(Route.Comments(t.id, t.name)) }
            if (t.platform != Platform.LOCAL && t.platform != Platform.IMPORTED) TuiKey("D", tx("下载")) { scope.launch { b.downloads.enqueue(listOf(t)) } }
            if (t.platform == Platform.NETEASE && st.context?.type == QueueContext.Type.FM) TuiKey("X", tx("不喜欢")) { scope.launch { b.discover.fmTrash(t.id); b.playback.next() } }
            TuiKey("S", tx("定时")) { nav.sheetSleep = true }
            if (st.canChooseQuality) TuiKey("Q", tx("音质")) { nav.sheetQuality = true }
            val ctxO = androidx.compose.ui.platform.LocalContext.current
            TuiKey("O", tx("设备")) { openOutputSwitcher(ctxO) }
            TuiKey("F", tx("更多")) { nav.menuTrack = t }
            TuiKey("Esc", tx("返回")) { nav.back() }
        }
    }
}

/**
 * A function key in the style of htop / Midnight Commander footers: the key in plain text, the action in a reverse-video
 * block that fills the rest. 40 dp tall so it is a real touch target. Pressed, the block flips back for a moment.
 */
@Composable
private fun TuiButton(k: String, label: String, modifier: Modifier, primary: Boolean = false, fade: Boolean = false, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    val p = LocalInk.current.palette
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val inv = pressed != primary   // primary starts flipped (the play key stands out), any key flips while pressed
    @OptIn(ExperimentalFoundationApi::class)
    Row(modifier.height(40.dp).combinedClickable(src, null, onLongClick = onLong, onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Txt(k, if (k.any { it.code > 0x7E }) 12.sp else 15.sp, family = InkFonts.term, modifier = Modifier.padding(end = 2.dp))
        Box(Modifier.weight(1f).fillMaxHeight().background(if (inv) p.bg else p.fg).then(if (inv) Modifier.border(1.dp, p.fg) else Modifier),
            contentAlignment = Alignment.CenterStart) {
            if (fade) androidx.compose.animation.Crossfade(label, animationSpec = tween(280), label = "key") { Txt(it, 12.sp, color = if (inv) p.fg else p.bg, modifier = Modifier.padding(horizontal = 4.dp)) }
            else Txt(label, 12.sp, color = if (inv) p.fg else p.bg, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

@Composable
private fun Pane(title: String, modifier: Modifier, focused: Boolean = false, fill: Boolean = true, key: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalInk.current.palette
    Box(modifier) {
        Column(Modifier.fillMaxWidth().then(if (fill) Modifier.fillMaxHeight() else Modifier).then(if (focused) Modifier.border(4.dp, p.fg).padding(4.dp).border(1.dp, p.fg) else Modifier.border(1.5.dp, p.fg))
            .padding(start = 10.dp, end = 10.dp, top = if (key != null) 34.dp else 21.dp, bottom = 8.dp), content = content)
        Box(Modifier.padding(start = 8.dp).background(p.fg).padding(horizontal = 6.dp)) { Txt(title, 11.sp, weight = FontWeight.Bold, color = p.bg) }
        if (key != null) Box(Modifier.align(Alignment.TopEnd).padding(end = 10.dp)) { key() }
    }
}

@Composable
private fun TuiTab(n: String, label: String, on: Boolean, onClick: () -> Unit) {
    val p = LocalInk.current.palette
    Row(Modifier.height(20.dp).border(1.5.dp, if (on) p.fg else Color.Transparent).tap(onClick).padding(start = 2.dp, end = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.background(p.fg).padding(horizontal = 4.dp)) { Txt(n, if (n.any { it.code > 0x7E }) 12.sp else 15.sp, family = InkFonts.term, color = p.bg) }
        Spacer(Modifier.width(5.dp)); Txt(label, 12.sp)
    }
}

@Composable
private fun TuiKey(k: String, label: String, fade: Boolean = false, begins: Boolean = false, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    val p = LocalInk.current.palette
    Row(Modifier.heightIn(min = 36.dp).then(if (begins) KeyPlace(begins = true) else Modifier).then(if (onLong != null) Modifier.tapHold(onClick, onLong) else Modifier.tap(onClick)).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.background(p.fg).padding(horizontal = 4.dp)) { Txt(k, if (k.any { it.code > 0x7E }) 12.sp else 15.sp, family = InkFonts.term, color = p.bg) }
        Spacer(Modifier.width(5.dp))
        if (fade) androidx.compose.animation.Crossfade(label, animationSpec = tween(280), label = "key") { Txt(it, 12.sp) } else Txt(label, 12.sp)
    }
}

// ---------- D on landscape phones ----------
/** Faceplate and keys on the left, the dot-matrix screen on the right. */
@Composable
fun WideShellD(nav: Nav) {
    val ink = LocalInk.current
    val panel = rememberPanelWidth()
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars).windowInsetsPadding(WindowInsets.displayCutout).tvEdges()) {
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(panel.live).fillMaxHeight().pane()) {
            CompositionLocalProvider(LocalSelfTest provides SelfTestFlag.on) { Faceplate(nav, Modifier.weight(1f).padding(start = 18.dp)) }
            Box(Modifier.padding(start = 18.dp)) { KeysD(nav) }
        }
        Box(Modifier.weight(1f).fillMaxHeight().padding(10.dp).border(1.dp, ink.faceLine).pane()) { TrueScreen(on = ink.trueScreen, Modifier.fillMaxSize()) { PageHost(nav.top, nav.dir, Modifier.bootReveal()) { Box(Modifier.fillMaxSize().background(ink.palette.bg).dotField()) { Page(nav, it) } } } }
    }
    PanelEdge(panel, grow = 1, Modifier.offset(x = panel.live - 6.dp))
    }
}
