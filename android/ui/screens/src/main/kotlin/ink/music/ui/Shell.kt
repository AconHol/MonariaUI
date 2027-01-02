package ink.music.ui

import kotlin.math.max
import kotlin.math.roundToInt
import ink.music.core.model.catalogKey
import ink.music.ui.theme.DeviceMotion
import ink.music.ui.theme.InkWashed
import ink.music.ui.theme.LocalWashHost
import ink.music.ui.theme.WashHost
import ink.music.ui.theme.InkMorphTuning
import ink.music.ui.theme.warmInkMorph
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

import ink.music.ui.theme.AppleEase
import ink.music.ui.theme.SHEET_IN_MS
import ink.music.ui.theme.SHEET_OUT_MS
import ink.music.ui.theme.deviceSim
import androidx.compose.ui.draw.clipToBounds
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import kotlinx.coroutines.flow.first
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.model.PlaylistSummary
import ink.music.core.model.AppError
import ink.music.core.model.AppSettings
import ink.music.core.model.PlaybackState
import ink.music.core.model.RepeatMode
import ink.music.core.model.ThemeId
import ink.music.core.model.Feature
import ink.music.core.model.Platform
import ink.music.core.model.features
import ink.music.core.model.platform
import ink.music.core.model.Track
import ink.music.ui.theme.*

// ---------- text helpers ----------
fun ts(size: TextUnit, weight: FontWeight = FontWeight.Normal, family: FontFamily = InkFonts.sans) =
    TextStyle(fontSize = size, fontWeight = weight, fontFamily = family, lineHeight = size * 1.4f)

@Composable fun Txt(s: String, size: TextUnit = 13.sp, modifier: Modifier = Modifier, weight: FontWeight = FontWeight.Normal,
                    color: Color = LocalInk.current.palette.fg, family: FontFamily = InkFonts.sans, maxLines: Int = 1,
                    align: androidx.compose.ui.text.style.TextAlign? = null) =
    InkText(s, ts(size, weight, family).let { if (align != null) it.copy(textAlign = align) else it }, modifier, color, maxLines)

/** Lets a text stand out of its place by up to [out] on either side: a word a little too long for the place is not broken in the middle.
 * For the fonts of A: the pixel font of C and D answers for its longest word with the width of the full text. */
fun Modifier.wholeWords(out: Dp = 7.dp) = layout { text, place ->
    val room = place.maxWidth
    val words = text.minIntrinsicWidth(place.maxHeight).coerceIn(room, room + 2 * out.roundToPx())
    val laid = text.measure(place.copy(minWidth = 0, maxWidth = words))
    val width = minOf(laid.width, room)
    layout(width, laid.height) { laid.place((width - laid.width) / 2, 0) }
}

fun Modifier.tap(onClick: () -> Unit) = this.then(KeyPlace()).clickable(interactionSource = null, indication = ink.music.ui.theme.InkPress, onClick = onClick)

/** Tap, plus a long press (track rows open their menu). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.tapHold(onClick: () -> Unit, onLongClick: () -> Unit) =
    this.menuKey(onLongClick).then(KeyPlace()).combinedClickable(interactionSource = null, indication = ink.music.ui.theme.InkPress, onLongClick = onLongClick, onClick = onClick)

/** 1px dotted rule like the C samples, solid elsewhere. */
fun Modifier.rule(color: Color, dotted: Boolean = false, bottom: Boolean = true) = drawBehind {
    val y = if (bottom) size.height - .5f else .5f
    if (!dotted) drawLine(color, Offset(0f, y), Offset(size.width, y), 1f)
    else drawLine(color, Offset(0f, y), Offset(size.width, y), 1f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx())))
}

// ---------- root ----------
enum class WindowKind { Phone, Landscape, Tablet }
val LocalWindow = staticCompositionLocalOf { WindowKind.Phone }
val LocalNav = staticCompositionLocalOf<Nav> { error("Nav not provided") }
val LocalEinkInfo = staticCompositionLocalOf { EinkDevice.Info(false, null) }

// One owner across page transitions, including when the outgoing player remains composed.
@Composable
private fun PlayerScreenAwake(backend: Backend, whenPaused: Boolean) {
    val state = backend.playback.state
    fun awake(s: ink.music.core.model.PlaybackState) = s.current != null && (s.isPlaying || whenPaused)
    val active by remember(state, whenPaused) { state.map(::awake).distinctUntilChanged() }
        .collectAsStateWithLifecycle(awake(state.value))
    if (!active) return
    val view = androidx.compose.ui.platform.LocalView.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(view, lifecycle) {
        val prior = view.keepScreenOn
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            view.keepScreenOn = prior || lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            view.keepScreenOn = prior
        }
    }
}

/** The whole app. Phone layout per theme; wide layouts come next. */
@Composable
fun InkMusicApp(backend: Backend, nav: Nav = remember { Nav() }, entrance: Boolean = true, playStartup: Boolean = true,
               sleepCountdownPreference: SleepCountdownPreference? = null) {
    val settings by backend.settings.settings.collectAsStateWithLifecycle()
    if (nav.top.inPlayer && settings.keepScreenOn) PlayerScreenAwake(backend, settings.keepScreenOnPaused)
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(Unit) { HeartMode.notes.collect { android.widget.Toast.makeText(app, it, android.widget.Toast.LENGTH_SHORT).show() } }
    // the music stopped for want of a network: say so (not again when the page is made anew)
    LaunchedEffect(backend) {
        backend.playback.state.map { it.error == AppError.Offline }.distinctUntilChanged().drop(1).filter { it }
            .collect { android.widget.Toast.makeText(app, errorText(AppError.Offline), android.widget.Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(backend) { backend.downloads.exported.collect { android.widget.Toast.makeText(app, exportText(it), android.widget.Toast.LENGTH_SHORT).show() } }
    val eink = remember { EinkDevice.detect() }
    val full = remember { FullRefresh() }
    Lang.en = Lang.resolve(settings.language)
    // periodic full refresh on e-ink: every N page changes clears the ghosting partial updates leave behind
    val every = settings.autoFullRefreshEvery           // 0 = off
    val einkOn = settings.eink == ink.music.core.model.EinkMode.ON || (settings.eink == ink.music.core.model.EinkMode.AUTO && eink.detected)
    // only on e-ink, only when turned on, counted per page change (not by the bounded history)
    var changes by remember { mutableIntStateOf(0) }
    LaunchedEffect(nav.stack) { changes++; if (einkOn && every > 0 && changes > 1 && (changes - 1) % every == 0) full.now() }
    // data shown from the session memo belongs to one catalog: drop it when the catalog changes
    LaunchedEffect(settings.catalogKey) { clearMemo() }
    LyricPrefs.wordByWord = settings.wordByWordLyrics
    // (turned on only once the settings have surely been read: until then they say on, whatever was chosen)
    LaunchedEffect(settings.fullEffects) { if (settings.fullEffects) kotlinx.coroutines.delay(1500); ink.music.ui.theme.GlEffects.turn(settings.fullEffects) }
    // Android's overscroll stretch is replaced per screen (InkOverscrollFactory, set inside the theme below): the stretch
    // distorted the paper / LCD rendering drawn on top of the list.
    val pageStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val pageKeep = remember { ink.music.ui.theme.PageKeep() }
    // a page under the one on top keeps its place (going back from replies, the player, an album finds it as it was);
    // a page that leaves the stack forgets it, so opening it again starts from the top
    val keys = remember { KeyGroups() }; val focusMark = remember { FocusMark() }
    nav.forget = { r -> pageStates.removeState(r.toString()); pageKeep.drop(r.toString()); keys.left.remove(r.toString()) }
    val work = rememberCoroutineScope()
    remember(nav, work) { nav.work = work }
    val tv = remember { isTv(app) }
    val returning = remember(nav) { { nav.returned } }
    remember(backend) { OwnCovers.all = backend.settings.covers.pictures.value }
    LaunchedEffect(backend) { backend.settings.covers.pictures.collect { OwnCovers.all = it } }
    CompositionLocalProvider(LocalBackend provides backend, LocalNav provides nav, LocalFullRefresh provides full, LocalEinkInfo provides eink,
        LocalTv provides tv, LocalKeyGroups provides keys, LocalFocusMark provides focusMark,
        ink.music.ui.theme.LocalPageReturning provides returning, ink.music.ui.theme.LocalLegacyScreen provides (settings.legacyScreen || ink.music.ui.theme.glEffects),
        LocalSleepCountdownPreference provides sleepCountdownPreference,
        ink.music.ui.theme.LocalPageStates provides pageStates, ink.music.ui.theme.LocalPageKeep provides pageKeep) {
      key(Lang.en) {
        // the app's own DPI (settings: 显示大小) and text size (字体大小) on top of the system's; the window kind
        // below is worked out in the app's dp, so a lower DPI on a large phone can bring up the tablet layout
        val d = androidx.compose.ui.platform.LocalDensity.current
        val sysDpi = (d.density * 160).roundToInt()
        val dpi = settings.uiDpi.takeIf { it > 0 }?.coerceIn(dpiRange(sysDpi)) ?: sysDpi
        val appDensity = if (dpi == sysDpi) d.density else dpi / 160f
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(appDensity, d.fontScale * settings.fontScale.coerceIn(.8f, 1.5f)),
            LocalSystemDpi provides sysDpi) {
        InkTheme(settings, eink.detected) {
            val ink = LocalInk.current
            val overscrollScope = rememberCoroutineScope()
            val overscroll = remember(ink.theme, ink.instant) { InkOverscrollFactory(ink, overscrollScope) }
            CompositionLocalProvider(androidx.compose.foundation.LocalOverscrollFactory provides overscroll) {
            // back: closes a sheet, then goes back page by page, then from another tab's root to Home; only Home exits the app
            BackHandler(enabled = nav.stack.size > 1 || nav.picking != null || nav.pickInto != null || nav.slip != null || nav.root != Route.Home || nav.sheetQueue || nav.sheetPast || nav.historyMenu != null || nav.playlistMenu != null || nav.coverList != null || nav.menuTrack != null || nav.sheetQuality || nav.sheetSleep || nav.sheetSort || nav.sheetMode || nav.memoryTrack != null || nav.lyricShare != null) {
                when { nav.pickInto != null -> nav.pickInto = null; nav.slip != null -> nav.slip = null; nav.lyricShare != null -> nav.lyricShare = null; nav.historyMenu != null -> nav.historyMenu = null; nav.playlistMenu != null -> nav.playlistMenu = null; nav.coverList != null -> nav.coverList = null; nav.menuTrack != null -> nav.menuTrack = null; nav.sheetQuality -> nav.sheetQuality = false; nav.sheetSleep -> nav.sheetSleep = false; nav.sheetMode -> nav.sheetMode = false
                    nav.sheetSort -> nav.sheetSort = false; nav.sortList != null -> nav.sortList = null
                    nav.memoryTrack != null -> nav.memoryTrack = null
                    nav.sheetPast -> nav.sheetPast = false; nav.sheetQueue -> nav.sheetQueue = false
                    nav.picking != null -> nav.picking?.stop(); nav.stack.size > 1 -> nav.back(); else -> nav.tab(Route.Home) } }
            // true screen (settings): A and C simulate the whole panel; D only its dot-matrix screen (ShellD)
            // the whole screen is recorded into a layer, so a theme switch can capture the old picture (ThemeSwitch)
            val shotLayer = androidx.compose.ui.graphics.rememberGraphicsLayer()
            SideEffect { ThemeSwitch.layer = shotLayer }
            Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().deviceSim(ink.deviceSim && !ink.eink).drawWithContent { shotLayer.record { this@drawWithContent.drawContent() }; drawLayer(shotLayer) }) {
            TrueScreen(on = ink.trueScreen && !ink.isD && Entrance.gateOpen, Modifier.fillMaxSize(), inkTexture = ink.isA && !ink.eink) {
            // 墨迹随方位 / 封面粒子 read the phone's angle and motion; the sensors run only while one of them is on
            // 墨迹随方位 only needs to know how the phone is held (the slow rate); the cover dust tracks for itself, and
            // only while it plays (CoverDust)
            DeviceMotion.Track(settings.motionInk && ink.isA && ink.inkMorph && !ink.instant)
            // the ink morph's shaders compiled ahead, off the main thread
            LaunchedEffect(ink.isA && ink.inkMorph) { if (ink.isA && ink.inkMorph) warmInkMorph() }
            SideEffect { DeviceMotion.inkFollows = settings.motionInk && ink.isA && ink.inkMorph; DeviceMotion.inkLevel = settings.motionInkLevel; InkMorphTuning.spread = settings.inkSpread }
            BoxWithConstraints(Modifier.fillMaxSize().onFocusChanged { keys.any = it.hasFocus }.background(screenBackground(ink))) {
                // worked out from the pixels and the app's DPI itself: the scope's dp lagged a change of 显示大小
                // until the next page change
                val wDp = constraints.maxWidth / appDensity; val hDp = constraints.maxHeight / appDensity
                // (D on a television: its face beside the screen; one above the other they leave the pages too little height)
                val win = if (tv && ink.isD) WindowKind.Landscape else windowKind(wDp, hDp)
                KeepPlayerArt(settings, wDp.dp)
                val washHost = remember { WashHost() }
                CompositionLocalProvider(LocalWindow provides win, LocalWashHost provides washHost) {
                    // A: 墨韵律动 is a pass over the pages (InkWashed) that leaves every marked picture pixel alone, a page
                    // frozen mid-change included
                    InkWashed(washHost, Modifier.fillMaxSize().underSheets(keys), screenBackground(ink)) {
                        when {
                            win == WindowKind.Phone && ink.isA -> ShellA(nav)
                            win == WindowKind.Phone && ink.isC -> ShellC(nav)
                            win != WindowKind.Landscape && ink.isD -> ShellD(nav)   // D tablet: faceplate across the top
                            ink.isD -> WideShellD(nav)
                            else -> WideShellAC(nav)
                        }
                    }
                    // 墨韵律动: over the pages, under the sheets (a sheet is a clean surface on top; drawn over it, the
                    // wash also kept the holes of pictures the sheet hides). Inside the panel pass, quantised to its grays
                    // by the wash itself (dithered); pictures are left out, so their marker survives: on A handed to the
                    // pages' own pass, on C drawn over them with holes for the pictures on the page shown
                    if (settings.inkGlow && (ink.isC || ink.isA)) GlowLayer(settings.inkGlowLevel)
                    // sheets stay composed while they animate out; the menu remembers its track for that
                    SheetHost(nav.sheetQueue && !(ink.isC && win != WindowKind.Phone && nav.top.inPlayer), onClose = { nav.sheetQueue = false }, scrollable = false) { QueueSheet(onClose = { nav.sheetQueue = false }) }
                    SheetHost(nav.sheetPast, onClose = { nav.sheetPast = false }, scrollable = false) { PastQueueSheet(onClose = { nav.sheetPast = false }) }
                    var lastMenu by remember { mutableStateOf<Track?>(null) }
                    nav.menuTrack?.let { lastMenu = it }
                    SheetHost(nav.menuTrack != null, onClose = { nav.menuTrack = null }) { lastMenu?.let { TrackMenu(nav, it) } }
                    var lastHistory by remember { mutableStateOf<HistoryMenu?>(null) }
                    nav.historyMenu?.let { lastHistory = it }
                    SheetHost(nav.historyMenu != null,onClose = { nav.historyMenu = null }) {
                        lastHistory?.let { request -> key(request) {
                            HistorySheet(request,nav) { if (lastHistory === request) lastHistory = null }
                        } }
                    }
                    var lastList by remember { mutableStateOf<PlaylistMenu?>(null) }
                    nav.playlistMenu?.let { lastList = it }
                    SheetHost(nav.playlistMenu != null, onClose = { nav.playlistMenu = null }) {
                        lastList?.let { request -> key(request) {
                            PlaylistMenuSheet(request, nav) { if (lastList === request) lastList = null }
                        } }
                    }
                    var lastInto by remember { mutableStateOf<PickInto?>(null) }
                    nav.pickInto?.let { lastInto = it }
                    SheetHost(nav.pickInto != null, onClose = { nav.pickInto = null }) { lastInto?.let { into -> key(into) { PickIntoSheet(into, onClose = { nav.pickInto = null }) } } }
                    var lastCover by remember { mutableStateOf<PlaylistSummary?>(null) }
                    nav.coverList?.let { lastCover = it }
                    SheetHost(nav.coverList != null, onClose = { nav.coverList = null }) { lastCover?.let { ListCoverSheet(it, onClose = { nav.coverList = null }) } }
                    SheetHost(nav.sheetSleep, onClose = { nav.sheetSleep = false }) { SleepSheet(onClose = { nav.sheetSleep = false }) }
                    SheetHost(nav.sheetSort, onClose = { nav.sheetSort = false }) { LocalSortSheet(onClose = { nav.sheetSort = false }) }
                    var lastSort by remember { mutableLongStateOf(0) }
                    nav.sortList?.let { lastSort = it }
                    SheetHost(nav.sortList != null, onClose = { nav.sortList = null }) { SongSortSheet(lastSort, onClose = { nav.sortList = null }) }
                    SheetHost(nav.sheetMode, onClose = { nav.sheetMode = false }) { PlayModeSheet(onClose = { nav.sheetMode = false }) }
                    SheetHost(nav.sheetQuality, onClose = { nav.sheetQuality = false }) { QualitySheet(onClose = { nav.sheetQuality = false }) }
                    var lastMemory by remember { mutableStateOf<Track?>(null) }
                    nav.memoryTrack?.let { lastMemory = it }
                    SheetHost(nav.memoryTrack != null, onClose = { nav.memoryTrack = null }) { lastMemory?.let { MemorySheet(it) } }
                    var lastShare by remember { mutableStateOf<LyricShareReq?>(null) }
                    nav.lyricShare?.let { lastShare = it }
                    SheetHost(nav.lyricShare != null, onClose = { nav.lyricShare = null }, scrollable = false) { lastShare?.let { LyricShareSheet(it, onClose = { nav.lyricShare = null }) } }
                    var lastSlip by remember { mutableStateOf<Period?>(null) }
                    nav.slip?.let { lastSlip = it }
                    SheetHost(nav.slip != null, onClose = { nav.slip = null }, scrollable = false) { lastSlip?.let { if (LocalInk.current.isA) SlipSheet(it, onClose = { nav.slip = null }) else ReportSheet(it, onClose = { nav.slip = null }) } }
                    UpdateHost(nav)
                }
                PanelVeil()
                CoverFlightLayer()
                if (entrance) BootLayer(full, playStartup)
                FocusFrame(focusMark)
                FullRefreshLayer(full)
            }
            }
            }
            ThemeShotLayer()
            }
            }
        }
        }
      }
    }
}

private fun screenBackground(ink: InkStyle) = ink.palette.bg

@Composable
internal fun Page(nav: Nav, r: Route) = CompositionLocalProvider(LocalPageRoute provides r) {
    Keys(nav.top == r || r.inPlayer && nav.top.inPlayer, id = r.toString()) { PageBody(nav, r) }
}

/** The route of the page being composed: a page leaving during a change still knows what it is. */
val LocalPageRoute = staticCompositionLocalOf<Route?> { null }

@Composable
private fun CatalogPage(content: @Composable () -> Unit) {
    val settings by LocalBackend.current.settings.settings.collectAsStateWithLifecycle()
    androidx.compose.runtime.key(settings.catalogKey) { content() }
}

@Composable
private fun PageBody(nav: Nav, r: Route) = when (r) {
    Route.Home -> CatalogPage { HomePage(nav) }
    Route.Search -> CatalogPage { SearchPage(nav) }
    Route.Library -> CatalogPage { LibraryPage(nav) }
    is Route.Playlist -> PlaylistPage(nav, r); Route.Settings -> SettingsPage(nav)
    Route.Player -> PlayerPage(nav); Route.Lyrics -> LyricsPage(nav)
    is Route.Album -> AlbumPage(nav, r); is Route.Artist -> ArtistPage(nav, r); Route.Downloads -> DownloadsPage(nav); Route.Recent -> RecentPage(nav); is Route.Comments -> CommentsPage(nav, r)
    Route.Toplists -> CatalogPage { ToplistsPage(nav) }; Route.RecPlaylists -> CatalogPage { RecPlaylistsPage(nav) }; Route.DesktopLyricSettings -> DesktopLyricSettingsPage(nav); Route.Changelog -> ChangelogPage(nav); Route.NewSongs -> CatalogPage { NewSongsPage(nav) }; is Route.SettingsChoice -> SettingsChoicePage(nav, r); is Route.SettingsSection -> SettingsSectionPage(nav, r); Route.DisplaySize -> DisplaySizePage(nav)
    is Route.CommentReplies -> CommentRepliesPage(nav, r); is Route.Similar -> SimilarPage(nav, r); Route.Ranking -> RankingPage(nav); Route.Listening -> ListeningPage(nav); Route.Cloud -> CloudPage(nav); Route.About -> AboutPage(nav); Route.Debug -> DebugPage(nav); Route.HomeSections -> HomeSectionsPage(nav)
    Route.LyricSources -> LyricSourcesPage(nav); Route.PanelWidth -> PanelWidthPage(nav)
    Route.LocalPlayback -> LocalPlaybackPage(nav)
    is Route.Versions -> VersionPage(nav,r)
    is Route.LyricPick -> LyricPickPage(nav,r)
    is Route.CatalogSources -> CatalogSourcesPage(nav,r)
    Route.ListTools -> ListToolsPage(nav)
    Route.ImportPlaylist -> ListToolsPage(nav, importing = true)
    Route.Sources -> SourcesPage(nav); is Route.SourceLog -> SourceLogPage(nav,r.id); is Route.SourceVariables -> SourceVariablesPage(nav,r.id)
    Route.CrashLogs -> CrashLogPage(nav); is Route.CrashReport -> CrashReportPage(nav, r.id)
    Route.Local -> LocalPage(nav); Route.LocalSettings -> LocalSettingsPage(nav); Route.DownloadSettings -> DownloadSettingsPage(nav)
    is Route.LocalGroup -> LocalGroupPage(nav, r); is Route.SongInfo -> SongInfoPage(nav, r); is Route.CoverView -> CoverViewPage(nav, r)
}

// ---------- entrance ----------
/**
 * Startup handshake with the activity. While the splash screen is up the gate is shut and the entrance waits,
 * so it is never played (and wasted) underneath the splash. Open by default: tests, previews, theme switches.
 */
object Entrance {
    var gateOpen by mutableStateOf(true)
    /** Called from outside composition (the splash callback): push the change through at once, not at the next apply. */
    fun open() { gateOpen = true; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
    /** D: how much of the dot-matrix screen is drawn (0..1); the screen scans in after the self test. */
    internal var reveal by mutableFloatStateOf(1f)
    /** Where the system drew the splash icon (window pixels) and in which theme, so the app can take over seamlessly. */
    var iconRect by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    var splashTheme: ink.music.core.model.ThemeId? = null
    internal var booted = false
}

/** Clips the page to the part of the screen that has "powered on" (D entrance). */
fun Modifier.bootReveal() = drawWithContent {
    val r = Entrance.reveal
    if (r >= 1f) drawContent() else if (r > 0f) clipRect(bottom = size.height * r) { this@drawWithContent.drawContent() }
}

/** D's faint dot field, one shader rect. */
@Composable
fun Modifier.dotField(): Modifier {
    val ink = LocalInk.current; val d = androidx.compose.ui.platform.LocalDensity.current.density
    val brush = remember(d, ink.palette.fg) { dotFieldBrush(d, ink.palette.fg.copy(alpha = .05f)) }
    return drawBehind { drawRect(brush) }
}

private class BootMemory { var lastTheme: ink.music.core.model.ThemeId? = null }

/**
 * Runs when the app starts (after the splash); a theme switch changes in place (a replayed entrance read as a flicker):
 * A refreshes (black, then the page develops in four gray steps), C's LCD powers up (content fades in with LCD lag),
 * D runs the power-on self test with every segment lit, then the matrix screen scans in from the top.
 * [playFirst] is false when the activity is only recreated (rotation): no entrance then.
 */
@Composable
private fun BootLayer(full: FullRefresh, playFirst: Boolean) {
    val ink = LocalInk.current; val p = ink.palette
    val mem = remember { BootMemory() }
    val play = remember(ink.theme) {
        val first = mem.lastTheme == null
        mem.lastTheme = ink.theme
        (if (first) playFirst else false).also { if (it && ink.isD && !ink.eink) { Entrance.reveal = 0f; SelfTestFlag.on = true } }
    }
    // The covering state is there from the very first frame, so the page never flashes before its entrance.
    // At launch it is a copy of the splash (phase 5): when the system removes its splash nothing changes on screen,
    // and the entrance starts from that picture.
    val replica = play && !Entrance.gateOpen
    var phase by remember(ink.theme) { mutableIntStateOf(if (!play) 0 else if (replica) 5 else if (ink.eink) 0 else if (ink.isA) 1 else if (ink.isC) 3 else 4) }
    var veil by remember(ink.theme) { mutableFloatStateOf(1f) }
    var open by remember { mutableFloatStateOf(0f) }      // splash square opening: 0 = the icon, 1 = the target
    var outside by remember { mutableFloatStateOf(1f) }   // splash colour around the square (C fades it at the end)
    LaunchedEffect(ink.theme) {
        if (!play) { Entrance.reveal = 1f; Entrance.booted = true; return@LaunchedEffect }
        snapshotFlow { Entrance.gateOpen }.first { it }
        // two frames: the covering state is really on screen before the clock starts
        withFrameNanos { }; withFrameNanos { }
        val fromSplash = phase == 5
        if (fromSplash) {
            // The content appears the way each screen shows things (design-spec 8.6): the splash copy goes away in the
            // screen's own manner over the finished page. A: three gray steps; C: a soft fade; D: wiped off top-down.
            Entrance.reveal = 1f
            when {
                ink.eink -> {}
                // every frame, at the display's own rate (it used to go in three 90 ms steps and read as stutter)
                ink.isA -> androidx.compose.animation.core.animate(1f, 0f, animationSpec = tween(420, easing = AppleEase)) { v, _ -> outside = v }
                ink.isC -> androidx.compose.animation.core.animate(1f, 0f, animationSpec = tween(320, easing = androidx.compose.animation.core.LinearOutSlowInEasing)) { v, _ -> outside = v }
                else -> androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(300, easing = AppleEase)) { v, _ -> open = v }
            }
            if (ink.eink) full.now()
            phase = 0; Entrance.reveal = 1f; Entrance.booted = true
            return@LaunchedEffect
        }
        if (ink.eink) { full.now(); phase = 0; Entrance.reveal = 1f; Entrance.booted = true; return@LaunchedEffect }
        when {
            ink.isA -> { kotlinx.coroutines.delay(90); phase = 2; veil = 1f; androidx.compose.animation.core.animate(1f, 0f, animationSpec = tween(420, easing = AppleEase)) { v, _ -> veil = v } }
            ink.isC -> { phase = 3; androidx.compose.animation.core.animate(1f, 0f, animationSpec = tween(620, easing = androidx.compose.animation.core.LinearOutSlowInEasing)) { v, _ -> veil = v } }
            else -> { kotlinx.coroutines.delay(650); phase = 0; androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(300, easing = AppleEase)) { v, _ -> Entrance.reveal = v } }
        }
        phase = 0; Entrance.reveal = 1f; Entrance.booted = true
    }
    if (phase == 5) {
        val st = Entrance.splashTheme ?: ink.theme
        val tick by produceState(0, st) { while (true) { kotlinx.coroutines.delay(if (st == ThemeId.C) 260L else 110L); value++ } }
        val dens = androidx.compose.ui.platform.LocalDensity.current
        Canvas(Modifier.fillMaxSize().still()) {
            val side = with(dens) { 160.dp.toPx() }
            val icon = Entrance.iconRect ?: androidx.compose.ui.geometry.Rect(center.x - side / 2, center.y - side / 2, center.x + side / 2, center.y + side / 2)
            // the splash copy, fading (A, C) or wiped off from the top (D, open = rows gone)
            clipRect(top = size.height * open) {
                drawRect(Logo.bg(st), alpha = outside)
                with(Logo) { drawSplashIcon(st, icon, tick, outside) }
            }
        }
    }
    when (phase) {
        1 -> Box(Modifier.fillMaxSize().background(Color(0xFF161616)).still())
        2 -> Box(Modifier.fillMaxSize().graphicsLayer { alpha = veil }.background(p.bg))
        // backlight on: it warms up from dark; off: the segments of a blank LCD darken into the page
        3 -> Box(Modifier.fillMaxSize().graphicsLayer { alpha = veil }.background(if (ink.backlight) Color(0xFF2A3236) else p.bg))
        else -> {}
    }
    SideEffect { SelfTestFlag.on = phase == 4 }
}

/** Read by the D faceplate through LocalSelfTest (set in ShellD). */
internal object SelfTestFlag { var on by mutableStateOf(false) }

// ---------- page area with bottom bars ----------
private fun wantsBars(r: Route) = !r.inPlayer

/**
 * The page area: pages, the bottom bars (mini player, tabs) and, on C, the window body (design-spec 8.9).
 * Only what changes moves:
 *  - Pages are opaque (screen colour, D's dot field), so a change never shows what is behind them.
 *  - Bars between two pages that both have them stay put over the pages; to and from the player they belong to their
 *    page and change with it (the sweep covers them going in and brings them back).
 *  - C's window body is never part of a page: it stays still between ordinary pages, and to and from the player
 *    (which has no window body) it morphs, borders and margins easing in and out, a window changing shape.
 * Page tree positions never change (no state loss, no reload flash).
 */
@Composable
private fun ColumnScope.PageArea(
    nav: Nav,
    bars: @Composable ColumnScope.() -> Unit,
    windowBody: Boolean = false,
    pageBackground: Modifier = Modifier,
    merge: (Route) -> Route = { it },
    page: @Composable (Route) -> Unit,
) {
    val ink = LocalInk.current; val p = ink.palette
    val top = merge(nav.top)
    var settled by remember { mutableStateOf(top) }
    val steadyBars = wantsBars(top) && wantsBars(settled)
    var barsH by remember { mutableIntStateOf(0) }
    val d = androidx.compose.ui.platform.LocalDensity.current
    val bg = p.bg
    val barsDp = with(d) { barsH.toDp() }
    fun framed(r: Route) = windowBody && !r.inPlayer
    val smooth = if (ink.instant) androidx.compose.animation.core.snap() else tween<Float>(380, easing = androidx.compose.animation.core.CubicBezierEasing(.2f, .7f, .2f, 1f))
    val fp by androidx.compose.animation.core.animateFloatAsState(if (framed(top)) 1f else 0f, smooth, label = "frame")
    val fb by androidx.compose.animation.core.animateFloatAsState(if (wantsBars(top)) 1f else 0f, smooth, label = "frameBottom")
    // the window body rectangle for the current morph progress (page coordinates)
    fun androidx.compose.ui.graphics.drawscope.DrawScope.bodyRect(): androidx.compose.ui.geometry.Rect {
        val m = 10.dp.toPx() * fp
        return androidx.compose.ui.geometry.Rect(m, 0f, size.width - m, size.height - barsH * fb)
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        // C window body: one copy outside every page, morphing between "window" and "full screen"
        if (windowBody) androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val m = 10.dp.toPx() * fp; val w = 1.5.dp.toPx(); val sh = 4.dp.toPx() * fp
            val bottom = size.height - barsH * fb
            val rect = androidx.compose.ui.geometry.Size(size.width - m * 2, bottom)
            if (fp > .02f) inkShadow(ink, Offset(m + sh, sh), rect)
            drawRect(bg, Offset(m, 0f), rect)
            val c = p.fg.copy(alpha = fp)
            drawRect(c, Offset(m, 0f), Size(w, bottom)); drawRect(c, Offset(m + rect.width - w, 0f), Size(w, bottom))
            drawRect(c, Offset(m, bottom - w), Size(rect.width, w))
        }
        PageHost(top, nav.dir, Modifier.fillMaxSize(), onSettled = { settled = it },
            // C: to and from the player the window itself transforms, so the page only fades (no extra slide)
            fadeOnlyBetween = { a, b -> windowBody && framed(a) != framed(b) }) { r ->
            Column(Modifier.fillMaxSize()
                // the player page lives inside the morphing window: it grows out of the window and shrinks back into it
                .then(if (windowBody && !framed(r)) Modifier.drawWithContent { val b = bodyRect(); clipRect(b.left, b.top, b.right, b.bottom) { this@drawWithContent.drawContent() } } else Modifier)) {
                Box(Modifier.weight(1f).fillMaxWidth()
                    .then(if (framed(r)) Modifier.padding(start = 11.5.dp, end = 11.5.dp, bottom = 1.5.dp) else Modifier)
                    .background(bg).then(pageBackground)) { page(r) }
                if (wantsBars(r)) {
                    if (steadyBars) Spacer(Modifier.height(barsDp))
                    else Column(Modifier.fillMaxWidth().background(bg).onSizeChanged { barsH = it.height }, content = bars)
                }
            }
        }
        if (steadyBars) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(bg)
            .onSizeChanged { barsH = it.height }, content = bars)
    }
}

// ---------- A: e-ink ----------
@Composable
private fun ShellA(nav: Nav) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
        StatusA(playerLyrics = nav.top == Route.Lyrics, appWide = !nav.top.inPlayer)
        PageArea(nav, bars = { MiniPlayer(nav); TabsA(nav) }) { Page(nav, it) }
    }
}

@Composable
internal fun TabsA(nav: Nav) {
    val ink = LocalInk.current
    Row(Modifier.fillMaxWidth().rule(ink.palette.fg, bottom = false).padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 10.dp)) {
        listOf(Route.Home, Route.Search, Route.Library).forEach { r ->
            val on = nav.root == r && !nav.top.inPlayer
            Box(Modifier.weight(1f).tap { nav.tab(r) }, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt(r.title, 13.sp, weight = if (on) FontWeight.SemiBold else FontWeight.Medium, family = InkFonts.serif, color = if (on) ink.palette.fg else ink.palette.mu)
                    Spacer(Modifier.height(5.dp))
                    Box(Modifier.width(26.dp).height(2.dp).background(if (on) ink.palette.fg else Color.Transparent))
                }
            }
        }
    }
}

// ---------- C: gray LCD ----------
@Composable
private fun ShellC(nav: Nav) {
    val ink = LocalInk.current
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
        StatusC(appWide = !nav.top.inPlayer)
        TitleBarC(nav)
        PageArea(nav, bars = { MiniPlayer(nav); TabsC(nav) }, windowBody = true,
            // player and lyrics are one terminal window with two tabs: the window changes, the page does not
            merge = { if (it == Route.Lyrics) Route.Player else it }) { r -> Page(nav, r) }
    }
}

/** The app's own status bar (design-spec 5): pixel digits, square signal bars, segmented battery. All real values. */
@Composable
fun StatusC(appWide: Boolean = true) {
    val pb = LocalBackend.current.playback.state.collectAsStateWithLifecycle().value
    val s = rememberDeviceStatus()
    StatusBand(side = 26.dp) {
        Txt(s.time, 10.sp, family = InkFonts.pixel)
        Txt(if (pb.isPlaying) ">" else "II", 10.sp, family = InkFonts.pixel)
        SleepReadout(pb, enabled = showSleepCountdownEverywhere() && appWide, size = 10.sp)
        Spacer(Modifier.weight(1f))
        StatusIndicatorsC(s)
    }
}

/** Real device indicators shared by the portrait band and wide player header. */
@Composable
internal fun StatusIndicatorsC(s: DeviceStatus, compact: Boolean = false) {
    val ink = LocalInk.current
    when (s.net) {
        Net.WIFI -> Txt("WIFI", 10.sp, family = InkFonts.pixel)
        Net.CELL -> Canvas(Modifier.size(15.dp, 10.dp)) {
            val w = size.width / 5f
            for (i in 0..3) { val h = size.height * (i + 1) / 4f; drawRect(ink.palette.fg, Offset(i * w * 1.33f, size.height - h), Size(w, h)) }
        }
        Net.NONE -> Txt("OFF", 10.sp, family = InkFonts.pixel)
    }
    if (s.battery >= 0) {
        val lit = (s.battery + 12) / 25
        val blink by produceState(true, s.low, ink.eink) { if (s.low && !ink.eink) while (true) { kotlinx.coroutines.delay(600); value = !value } else value = true }
        if (!compact && s.charging) Txt(if (s.full) "FULL" else "CHG", 10.sp, family = InkFonts.pixel)
        else if (!compact && s.saver) Txt("ECO", 10.sp, family = InkFonts.pixel)
        Row(Modifier.border(1.5.dp, ink.palette.fg).padding(1.5.dp), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            repeat(4) { Box(Modifier.size(3.dp, 5.dp).background(ink.palette.fg.copy(alpha = if (it < lit.coerceAtLeast(if (s.low) 1 else 0) && blink) 1f else .15f))) }
        }
        Txt("${s.battery}", 10.sp, family = InkFonts.pixel)
    }
}

/**
 * Striped window title bar. Only two titles: where you came from (tap to go back) and where you are.
 * Moving forward slides the pair one slot left, going back slides it right; the stripes never move.
 */
@Composable
internal fun TitleBarC(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette
    val prevTitle = nav.previous?.last()?.title
    val place = rememberPanelPlace()
    Row(Modifier.padding(horizontal = 10.dp).padding(top = 4.dp).fillMaxWidth().height(32.dp).border(1.5.dp, p.fg).panelPlace(place).drawBehind {
        drawRect(ink.titleBar)
        place.grid?.cell?.let { g ->
            // on the simulated panel the four stripes and the gaps between them are whole panel pixels, all alike
            fun cells(d: androidx.compose.ui.unit.Dp) = max(1, (d.toPx() / g).roundToInt()) * g.toFloat()
            val thick = cells(1.5.dp); val step = max(cells(4.dp), thick + g)
            val y = place.snap(0f, (size.height - step * 3 - thick) / 2).y
            for (i in 0..3) drawRect(p.fg, Offset(0f, y + i * step), Size(size.width, thick))
            return@drawBehind
        }
        val top = (size.height - 14.dp.toPx()) / 2; var y = top
        while (y < top + 14.dp.toPx()) { drawRect(p.fg, Offset(0f, y), Size(size.width, 1.5.dp.toPx())); y += 4.dp.toPx() }
    }, verticalAlignment = Alignment.CenterVertically) {
        Refresh(Pair(nav.stack.size > 1, nav.top.inPlayer), Modifier.fillMaxHeight().background(ink.titleBar).padding(horizontal = 3.dp)) { (canBack, player) ->
            Box(Modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
                if (canBack) Box(Modifier.size(30.dp, 26.dp).fingerOnly().tap { nav.back() }, contentAlignment = Alignment.Center) { Icon(if (player) Ic.chevD else Ic.chevL, size = 20.dp) }
                else Box(Modifier.padding(horizontal = 8.dp).size(14.dp).border(1.5.dp, p.fg))
            }
        }
        // the sliding pair
        val key = nav.trail.size to nav.stack
        var shown by remember { mutableStateOf(Pair(prevTitle, nav.top.title)) }
        val target = Pair(prevTitle, nav.top.title)
        var slide by remember { mutableFloatStateOf(0f) }
        var fade by remember { mutableFloatStateOf(1f) }
        LaunchedEffect(key) {
            if (shown == target) return@LaunchedEffect
            val fwd = target.first == shown.second
            val back = shown.first == target.second
            // titles and offset change in the same snapshot: no frame shows new titles at the old place (that flickered)
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                if (fwd || back) slide = if (fwd) 1f else -1f else fade = 0f
                shown = target
            }
            val ease = androidx.compose.animation.core.CubicBezierEasing(.2f, .8f, .2f, 1f)
            if (fwd || back) androidx.compose.animation.core.animate(slide, 0f, animationSpec = tween(if (ink.instant) 0 else 480, easing = ease)) { v, _ -> slide = v }
            else androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(if (ink.instant) 0 else 260, easing = ease)) { v, _ -> fade = v }
        }
        // the titles slide inside their own strip: clipped there, they never run over the icons at either end
        Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
            Row(Modifier.fillMaxHeight().graphicsLayer { translationX = slide * 64.dp.toPx(); alpha = fade },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                shown.first?.let { Box(Modifier.background(ink.titleBar).padding(horizontal = 8.dp).tap { nav.toPrevious() }) { Txt(it, 13.sp, weight = FontWeight.Bold, color = p.mu, maxLines = 1) } }
                Box(Modifier.background(ink.titleBar).padding(horizontal = 8.dp)) { Txt(shown.second, 13.sp, weight = FontWeight.Bold, maxLines = 1) }
            }
        }
        Box(Modifier.fillMaxHeight().background(ink.titleBar), contentAlignment = Alignment.Center) { PickToggle(nav.picks[nav.top], 30.dp, 26.dp) }
        Refresh(nav.top, Modifier.fillMaxHeight().background(ink.titleBar).padding(horizontal = 3.dp), contentKey = { it::class }) { top -> Box(Modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
            when (top) {
                Route.Home -> Box(Modifier.size(30.dp, 26.dp).tap { nav.tab(Route.Search) }, contentAlignment = Alignment.Center) { Icon(Ic.search) }
                Route.Library -> Box(Modifier.size(30.dp, 26.dp).tap { nav.go(Route.Settings) }, contentAlignment = Alignment.Center) { Icon(Ic.gear) }
                Route.Player -> Box(Modifier.size(30.dp, 26.dp).tap { nav.sheetQueue = true }, contentAlignment = Alignment.Center) { Icon(Ic.queue) }
                // track lists: find in this list (the page opens its search box)
                Route.Local -> Box(Modifier.size(30.dp, 26.dp).tap { nav.go(Route.LocalSettings) }, contentAlignment = Alignment.Center) { Icon(Ic.gear) }
                Route.Downloads -> Box(Modifier.size(30.dp, 26.dp).tap { nav.go(Route.DownloadSettings) }, contentAlignment = Alignment.Center) { Icon(Ic.gear) }
                is Route.Playlist, is Route.Album, is Route.LocalGroup -> Box(Modifier.size(30.dp, 26.dp).tap { nav.findTick++ }, contentAlignment = Alignment.Center) { Icon(Ic.search) }
                else -> Box(Modifier.padding(horizontal = 8.dp).size(14.dp).border(1.5.dp, p.fg))
            }
        } }
    }
}

@Composable
internal fun TabsC(nav: Nav) {
    val ink = LocalInk.current
    Row(Modifier.cornerSafe(half = 18.dp, margin = 6.dp).padding(horizontal = 10.dp).padding(top = 8.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Route.Home to Ic.home, Route.Search to Ic.search, Route.Library to Ic.user).forEach { (r, icon) ->
            val on = nav.root == r && !nav.top.inPlayer
            val fg = if (on) ink.palette.bg else ink.palette.fg
            Column(Modifier.weight(1f).border(1.5.dp, ink.palette.fg).background(if (on) ink.palette.fg else Color.Transparent).tap { nav.tab(r) }.padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, size = 20.dp, color = fg); Txt(r.title, 10.sp, color = fg)
            }
        }
    }
}

// ---------- shared mini player (A, C) ----------
@Composable
internal fun MiniPlayer(nav: Nav) {
    val ink = LocalInk.current; val b = LocalBackend.current
    val st by b.playback.state.collectAsStateWithLifecycle()
    val t = st.current ?: return
    val posS = rememberPosition(st)
    val frac = rememberFraction(posS, st.durationMs)
    val inverted = ink.isC
    val fg = if (inverted) ink.palette.bg else ink.palette.fg
    val mu = if (inverted) ink.palette.bg.copy(alpha = .65f) else ink.palette.mu
    Box(Modifier.then(if (inverted) Modifier.padding(horizontal = 10.dp).padding(top = 10.dp) else Modifier)
        .fillMaxWidth().height(if (inverted) 54.dp else 62.dp).background(if (inverted) ink.palette.fg else Color.Transparent)
        .then(if (!inverted) Modifier.rule(ink.palette.fg, bottom = false) else Modifier)
        // swipe left / right for next / previous, up to open the player; a tap opens it too
        .pointerInput(Unit) {
            var dx = 0f; var dy = 0f
            detectDragGestures(onDragStart = { dx = 0f; dy = 0f }, onDragEnd = {
                val lim = 56.dp.toPx()
                when {
                    -dy > lim && -dy > kotlin.math.abs(dx) -> { if (ink.isC) CoverFlight.launch(t.cover); nav.go(Route.Player) }
                    dx < -lim -> b.playback.next()
                    dx > lim -> b.playback.previous()
                }
            }) { change, drag -> dx += drag.x; dy += drag.y; change.consume() }
        }
        .tap { if (ink.isC) CoverFlight.launch(t.cover); nav.go(Route.Player) }) {
        val sweep = rememberBufferSweep(st.isBuffering && st.isPlaying)
        Canvas(Modifier.fillMaxWidth().height(2.dp).live().graphicsLayer()) {
            drawRect(fg, size = Size(size.width * frac.value, size.height))
            // buffering: ink runs along the line (C: its cells light up in steps)
            if (inverted) { var x = 0f; val c = 3.dp.toPx(); while (x < size.width) { lcdStep(sweep.at((x + c / 2) / size.width)).takeIf { it > 0f }?.let { drawRect(fg.copy(alpha = it), Offset(x, 0f), Size(c - 1.dp.toPx(), size.height)) }; x += c } }
            else drawInkSweep(sweep, size.height / 2, fg, 3.5.dp.toPx())
        }
        Row(Modifier.fillMaxSize().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // the cover and the words refresh apart: only the cover carries the picture marker (a marked text area
            // stayed paper-white under true screen)
            Box(Modifier.onGloballyPositioned { CoverFlight.miniRect = it.boundsInWindow() }) { Refresh(rememberArtTrack(t, 40.dp), picture = true, contentKey = { it.id }) { t -> Cover(t.cover, 40.dp, playing = true) } }
            Spacer(Modifier.width(10.dp))
            Refresh(t, Modifier.weight(1f), contentKey = { it.id }) { t ->
                Column { Txt(t.name, 13.sp, weight = FontWeight.SemiBold, color = fg, family = ink.headFont, modifier = Modifier.lyricScroll()); Txt(t.artistText, 11.sp, color = mu, modifier = Modifier.lyricScroll()) }
            }
            if (ink.isA) TimeText(posS, 11.sp, mu, InkFonts.serif, Modifier.padding(start = 12.dp, end = 4.dp))
            Box(Modifier.size(38.dp).tap { b.playback.toggle() }, contentAlignment = Alignment.Center) {
                Refresh(st.isPlaying) { playing -> Icon(if (playing) Ic.pause else Ic.play, color = fg, style = IcStyle.Fill) }
            }
            Box(Modifier.size(38.dp).tap { nav.sheetQueue = true }, contentAlignment = Alignment.Center) { Icon(Ic.queue, color = fg) }
        }
    }
}

// ---------- D: walkman faceplate ----------
@Composable
private fun ShellD(nav: Nav) {
    val ink = LocalInk.current
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
        CompositionLocalProvider(LocalSelfTest provides SelfTestFlag.on) { Faceplate(nav, Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Top))) }
        Box(Modifier.fillMaxWidth().height(1.dp).background(ink.faceLine))
        // the dot-matrix screen with its frame
        Box(Modifier.weight(1f).padding(8.dp).border(1.dp, ink.faceLine)) {
            // pages are opaque and carry the dot field themselves, so a change never shows the frame behind
            TrueScreen(on = ink.trueScreen, Modifier.fillMaxSize()) { PageHost(nav.top, nav.dir, Modifier.bootReveal()) { Box(Modifier.fillMaxSize().background(ink.palette.bg).dotField()) { Page(nav, it) } } }
        }
        KeysD(nav)
    }
}

@Composable
fun Faceplate(nav: Nav, modifier: Modifier = Modifier) {
    val ink = LocalInk.current; val b = LocalBackend.current; val p = ink.palette
    val st by b.playback.state.collectAsStateWithLifecycle()
    val liked by b.user.likedIds.collectAsStateWithLifecycle()
    val t = st.current
    Column(modifier.fillMaxWidth().tap { nav.go(Route.Player) }.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // status row on the segment display; a narrow faceplate (a phone on its side) shows only the mode in use and
        // leaves out BUF / CHG, which otherwise pushed the clock over the other legends
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 380.dp
        Row(Modifier.fillMaxWidth().height(12.dp).cornerSafe(inner = 4.dp, half = 6.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Ic.play, size = 11.dp, style = IcStyle.Fill, color = p.fg.copy(alpha = if (st.isPlaying) 1f else .075f))
            Icon(Ic.pause, size = 11.dp, style = IcStyle.Fill, color = p.fg.copy(alpha = if (st.isPlaying) .075f else 1f))
            // the play-mode legends are the mode key too: tap cycles, long press lists every mode (heart mode included)
            Row(Modifier.fillMaxHeight().tapHold({ cyclePlayMode(b, st) }, { nav.sheetMode = true }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOfNotNull(PlayMode.LOOP to "ALL", PlayMode.ONE to "ONE", PlayMode.SHUFFLE to "SHUF", (PlayMode.HEART to "HEART").takeIf { Feature.HEART_MODE in features() }).forEach { (m, l) -> if (!narrow || st.playMode() == m) Legend(l, st.playMode() == m) }
            }
            Spacer(Modifier.weight(1f))
            Icon(Ic.heart, size = 11.dp, style = IcStyle.Fill, color = p.fg.copy(alpha = if (t != null && t.id in liked) 1f else .075f))
            Box(if (st.canChooseQuality) Modifier.tap { nav.sheetQuality = true } else Modifier) { Legend("SQ", (st.quality ?: t?.let { bestQuality(it) })?.ordinal?.let { it >= 3 } == true) }
            if (!narrow) Legend("BUF", st.isBuffering && st.isPlaying)
            val ds = rememberDeviceStatus()
            Legend(if (ds.net == Net.WIFI) "WIFI" else "NET", ds.net != Net.NONE)
            if (ds.battery >= 0) { if (!narrow) Legend(if (ds.full) "FULL" else "CHG", ds.charging); BatteryD(ds.battery, ds.low) }
            SegText(ds.time.padStart(5, ' '), 11.dp)
        }
        }
        val horizontal = LocalWindow.current == WindowKind.Tablet
        val big = LocalWindow.current != WindowKind.Phone
        @Composable fun artText(m: Modifier) = Row(m, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.border(1.dp, ink.faceLine).padding(3.dp)) { Cover(t?.cover, if (big) 84.dp else 64.dp, saveable = true, playing = true) }
            Column(Modifier.weight(1f).height(if (big) 92.dp else 72.dp).border(1.dp, ink.faceLine).padding(horizontal = 10.dp), verticalArrangement = Arrangement.Center) {
                Refresh(t, contentKey = { it?.id }) { t ->
                    Column {
                        Txt(t?.name ?: "—", 14.sp, weight = FontWeight.Bold, modifier = Modifier.lyricScroll())
                        Txt(listOfNotNull(t?.artistText, t?.album?.name).joinToString(" · "), 11.sp, color = p.mu)
                    }
                }
                FaceLyricOrSource(nav, st)
            }
        }
        val showSleep = nav.top.inPlayer || showSleepCountdownEverywhere()
        if (horizontal) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            artText(Modifier.weight(1.2f))
            Box(Modifier.weight(1f)) { TimeLevel(st, showSleep) }
        } else {
            artText(Modifier)
            TimeLevel(st, showSleep)
        }
    }
}

/** Segment-style battery: an outline and four bars, like a walkman. */
@Composable internal fun BatteryD(level: Int, low: Boolean = false) {
    val ink = LocalInk.current; val on = LocalSelfTest.current
    val blink by produceState(true, low, ink.eink) { if (low && !ink.eink) while (true) { kotlinx.coroutines.delay(600); value = !value } else value = true }
    Canvas(Modifier.size(19.dp, 9.dp)) {
        val c = ink.palette.fg; val w = 1.2.dp.toPx(); val body = Size(size.width - 2.dp.toPx(), size.height)
        drawRect(c, style = androidx.compose.ui.graphics.drawscope.Stroke(w), size = body)
        drawRect(c, Offset(body.width, size.height * .3f), Size(2.dp.toPx(), size.height * .4f))
        val n = 4; val g = 1.dp.toPx(); val inset = 2.dp.toPx(); val bw = (body.width - inset * 2 - g * (n - 1)) / n
        val lit = if (on) n else if (!blink) 0 else ((level + 12) / 25).coerceAtLeast(if (low) 1 else 0)
        for (i in 0 until n) drawRect(c.copy(alpha = if (i < lit) 1f else .075f), Offset(inset + i * (bw + g), inset), Size(bw, body.height - inset * 2))
    }
}

@Composable internal fun Legend(s: String, on: Boolean) {
    val ink = LocalInk.current
    Txt(s, 8.sp, family = InkFonts.pixel, color = if (on || LocalSelfTest.current) ink.palette.fg else ink.faceLine.copy(alpha = .32f))
}

/** Third line of the dot-matrix window: the current lyric, or "playlist · n / m" while the lyric screen is open. */
@Composable
internal fun FaceLyricOrSource(nav: Nav, st: PlaybackState) {
    val source = if (nav.top.inPlayer) "${st.context?.title ?: tx("播放队列")} · ${st.index + 1} / ${st.queue.size}" else null
    val line = if (source == null) currentLine(st) else null
    val posS = rememberLyricPosition(st)
    Refresh<Any?>(source ?: line, contentKey = { if (it is ink.music.core.model.LyricLine) it.changeKey() else it ?: "" }) { v ->
        val m = Modifier.padding(top = 2.dp); val l = v as? ink.music.core.model.LyricLine
        if (l?.followed == true) SungLine(l, posS, 12.sp, m.followSung(l, posS), maxLines = lyricLines(), align = androidx.compose.ui.text.style.TextAlign.Start)
        else Txt(l?.text ?: v as? String ?: "", 12.sp, modifier = m.lyricScroll(), maxLines = lyricLines())
    }
}

@Composable
internal fun TimeLevel(st: PlaybackState, showSleep: Boolean) {
    val ink = LocalInk.current; val p = ink.palette
    val posS = rememberPosition(st)
    val spec = rememberSpectrum(st.isPlaying && !LocalInk.current.eink)
    val on40 by remember(posS, st.durationMs) { derivedStateOf { (posS.value.toFloat() / st.durationMs.coerceAtLeast(1) * 40).toInt() } }
    val sweep = rememberBufferSweep(st.isBuffering && st.isPlaying)
    Column(Modifier.fillMaxWidth().border(1.dp, ink.faceLine).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.graphicsLayer(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val s by remember(posS) { derivedStateOf { posS.value / 1000 } }
            val colon by remember(posS, st.isPlaying) { derivedStateOf { !st.isPlaying || (posS.value % 1000) < 550 } }
            SegText((if (s / 60 < 10) " " else "") + "${s / 60}:${(s % 60).toString().padStart(2, '0')}", 34.dp, colonOn = colon)
            Canvas(Modifier.weight(1f).height(34.dp).graphicsLayer()) { drawSpectrum(spec.value, p.fg) }
            Column(Modifier.height(34.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                Refresh(st.sleepTimerEndsAtElapsedMs != null || st.sleepMode) { Legend("SLEEP", it) }
                Box(Modifier.height(16.dp), contentAlignment = Alignment.CenterEnd) {
                    SleepReadout(st, enabled = showSleep, segmentHeight = 16.dp)
                }
            }
        }
        val drag = remember { mutableStateOf<Float?>(null) }
        val b = LocalBackend.current
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // a 24 dp touch strip around the 6 dp bar; dragging lights the segments under the finger
            Canvas(Modifier.weight(1f).height(24.dp).live().seekable(drag, st.durationMs) { b.playback.seekTo(it) }.seekKeys(b.playback, st) { posS.value }.graphicsLayer()) {
                val n = 40; val gap = 1.5.dp.toPx(); val w = (size.width - gap * (n - 1)) / n
                val on = drag.value?.let { (it * n).toInt() } ?: on40
                val bufOn = (st.bufferedMs.toFloat() / st.durationMs.coerceAtLeast(1) * n).toInt()
                translate(top = (size.height - 6.dp.toPx()) / 2) {
                // buffering: the segments light up in a band running along (whole steps, the panel's way)
                for (i in 0 until n) drawRect(p.fg.copy(alpha = maxOf(if (i < on) 1f else if (i < bufOn) .3f else .08f, lcdStep(sweep.at((i + .5f) / n)))), Offset(i * (w + gap), 0f), Size(w, 6.dp.toPx()))
                }
            }
            SegText((st.index + 1).toString().padStart(2, '0'), 11.dp)
            SegText(st.queue.size.toString().padStart(2, '0'), 11.dp, color = p.fg.copy(alpha = .45f))
        }
    }
}

/** 20-band level meter that only animates while playing. */
@Composable
fun rememberSpectrum(playing: Boolean): State<FloatArray> {
    val s = remember { mutableStateOf(FloatArray(20)) }
    LaunchedEffect(playing) {
        // new targets every 70 ms as before, but the bars move every frame at the display's rate (they used to jump
        // 14 times a second); the per-frame easing is scaled by the frame time so 60 and 120 Hz look the same
        val v = FloatArray(20); val tg = FloatArray(20); var t = 0f; var next = 0f; var last = 0L
        while (true) {
            val now = androidx.compose.runtime.withFrameMillis { it }
            val dt = if (last == 0L) 16f else (now - last).toFloat().coerceIn(1f, 100f); last = now
            t += dt
            if (t >= next) {
                for (i in 0 until 20) tg[i] = if (playing) Math.pow(Math.random(), 1.5).toFloat() * (1 - i / 28f) * (.55f + .45f * kotlin.math.sin(t / 320f + i * .7f)) else 0f
                next = t + 70f
            }
            val up = 1f - Math.pow(.4, dt / 70.0).toFloat(); val down = 1f - Math.pow(.8, dt / 70.0).toFloat()
            for (i in 0 until 20) v[i] += (tg[i] - v[i]) * (if (tg[i] > v[i]) up else down)
            s.value = v.copyOf()
            if (!playing && v.all { it < .01f }) break
        }
    }
    return s
}

fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSpectrum(v: FloatArray, c: Color) {
    val n = v.size; val gap = 2.dp.toPx(); val w = (size.width - gap * (n - 1)) / n; val seg = 2.dp.toPx(); val pitch = 4.dp.toPx()
    for (i in 0 until n) {
        val x = i * (w + gap); var y = size.height - seg; val lit = size.height * (Math.round(v[i] * 6) / 6f)
        while (y > 0) { drawRect(c.copy(alpha = if (size.height - y <= lit) 1f else .07f), Offset(x, y), Size(w, seg)); y -= pitch }
    }
}

@Composable
internal fun KeysD(nav: Nav) {
    val ink = LocalInk.current
    Row(Modifier.cornerSafe(half = 18.dp, margin = 6.dp).padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Triple(Route.Home, Ic.home, tx("首页")), Triple(Route.Search, Ic.search, tx("搜索")), Triple(Route.Library, Ic.user, tx("我的")), Triple(Route.Player, Ic.play, tx("播放"))).forEach { (r, icon, label) ->
            val on = if (r == Route.Player) nav.top.inPlayer else !nav.top.inPlayer && nav.root == r
            val fg = if (on) ink.palette.bg else ink.palette.fg
            Column(Modifier.weight(1f).offset(y = if (on) 1.dp else 0.dp)
                .drawBehind { if (!on) drawRect(ink.faceLine, Offset(0f, 1.5.dp.toPx()), size) }
                .background(if (on) ink.palette.fg else ink.palette.bg).border(1.dp, ink.faceLine)
                .tap { if (r == Route.Player) nav.go(Route.Player) else nav.tab(r) }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(icon, size = 16.dp, color = fg); Txt(label, 11.sp, weight = FontWeight.SemiBold, color = fg)
            }
        }
    }
}

/** 墨韵律动 round the screen, following whether music plays. */
@Composable
private fun GlowLayer(level: Float) {
    val b = LocalBackend.current
    val playing by remember(b) { b.playback.state.map { it.isPlaying }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    ink.music.ui.theme.InkGlow(playing, level, Modifier.fillMaxSize())
}
