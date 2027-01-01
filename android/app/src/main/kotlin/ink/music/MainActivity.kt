package ink.music

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import ink.music.core.contract.*
import ink.music.core.model.ThemeId
import ink.music.ui.Backend
import ink.music.ui.CrashLog
import ink.music.ui.Entrance
import ink.music.ui.InkMusicApp
import ink.music.ui.theme.BundledFonts
import ink.music.ui.theme.keepDrawing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var auth: AuthRepository
    @Inject lateinit var user: UserRepository
    @Inject lateinit var discover: DiscoverRepository
    @Inject lateinit var playlists: PlaylistRepository
    @Inject lateinit var catalog: CatalogRepository
    @Inject lateinit var search: SearchRepository
    @Inject lateinit var lyrics: LyricsRepository
    @Inject lateinit var playback: PlaybackController
    @Inject lateinit var downloads: DownloadRepository
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var sleepCountdownPreference: ink.music.ui.SleepCountdownPreference
    @Inject lateinit var comments: CommentRepository
    @Inject lateinit var local: LocalLibrary
    @Inject lateinit var sources: AudioSources
    @Inject lateinit var updates: AppUpdates
    @Inject lateinit var record: ink.music.core.contract.ListeningRecord
    @Inject lateinit var usb: ink.music.core.contract.UsbExclusiveOutput
    
    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.opening = true
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        preferHighestRefreshRate()

        // The theme the user had last time. Settings load asynchronously (they start at the defaults), so the splash
        // stays up until they match, or 700 ms at most: the first frame is drawn in the right theme, no flash of A.
        // At the first start after an install it also covers the unpacking of the fonts (BundledFonts, from InkApp).
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        val lastTheme = prefs.getString("theme", ThemeId.A.name)
        val t0 = SystemClock.uptimeMillis()
        var fontsReady = BundledFonts.ready(this)
        splash.setKeepOnScreenCondition { !fontsReady || settings.settings.value.theme.name != lastTheme && SystemClock.uptimeMillis() - t0 < 700 }

        // The in-app entrance (BootLayer) waits until the splash is gone; a rotation replays nothing.
        val fresh = savedInstanceState == null
        if (fresh) {
            Entrance.gateOpen = false
            // which splash the system draws: the remembered theme on Android 13+, the manifest's A before that
            Entrance.splashTheme = if (Build.VERSION.SDK_INT >= 33) runCatching { ThemeId.valueOf(lastTheme ?: "A") }.getOrDefault(ThemeId.A) else ThemeId.A
            splash.setOnExitAnimationListener { p ->
                // Seamless hand-over: tell the app where the icon is, let it draw its copy of the splash for a frame,
                // then remove the system splash (nothing visibly changes) and start the entrance from there.
                runCatching {
                    val v = p.iconView; val loc = IntArray(2); v.getLocationInWindow(loc)
                    // Android 12+ draws an icon without a background at 1.5x its view (288 dp art in a 192 dp view)
                    val k = if (Build.VERSION.SDK_INT >= 31) 1.5f else 1f
                    val cx = loc[0] + v.width / 2f; val cy = loc[1] + v.height / 2f; val hw = v.width * k / 2f; val hh = v.height * k / 2f
                    if (v.width > 0) Entrance.iconRect = androidx.compose.ui.geometry.Rect(cx - hw, cy - hh, cx + hw, cy + hh)
                }
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                p.view.postOnAnimation { p.view.postOnAnimation { p.remove(); Entrance.open() } }
            }
        }

        val backend = Backend(
            auth, user, discover, playlists, catalog, search, lyrics, playback, downloads, settings, comments,
            local, sources, updates, record, usb,
        )
        // desktop lyric window: follows the setting (and the overlay permission, checked again on resume)
        lifecycleScope.launch {
            settings.settings.collect { s -> if (s.desktopLyrics) DesktopLyrics.show(this@MainActivity, playback, lyrics, settings) else DesktopLyrics.hide(this@MainActivity) }
        }
        // 墨韵律动 over other apps: shown while the app is out of sight and the music plays (onStart / onStop)
        InkGlowWindow.follow(this, playback, settings)
        // the live wallpaper Moongate, when it is the one in use, moves with the music
        WallpaperLink.follow(this, playback, lyrics, settings)
        // Every theme draws its own status bar (design-spec 5); the system one is hidden and comes back on a swipe.
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.isAppearanceLightStatusBars = true
        bars.isAppearanceLightNavigationBars = true
        bars.hide(WindowInsetsCompat.Type.statusBars())
        // Before Android 11 (see onWindowFocusChanged) the system may forget it only after the window has the focus back
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 30) window.decorView.run { setOnSystemUiVisibilityChangeListener { if (it and android.view.View.SYSTEM_UI_FLAG_FULLSCREEN == 0) post { if (hasWindowFocus()) bars.hide(WindowInsetsCompat.Type.statusBars()) } } }
        // Remember the theme for the next launch: the splash keeps until it matches, and on Android 13+ the system
        // splash itself is drawn in that theme's colours.
        lifecycleScope.launch {
            // start after the splash window: by then the stored settings have loaded (the first value may be defaults)
            kotlinx.coroutines.delay(700)
            settings.settings.map { it.theme }.distinctUntilChanged().collect { th ->
                prefs.edit().putString("theme", th.name).apply()
                if (Build.VERSION.SDK_INT >= 33) runCatching {
                    getSplashScreen().setSplashScreenTheme(when (th) { ThemeId.A -> R.style.Theme_Ink_Splash_A; ThemeId.C -> R.style.Theme_Ink_Splash_C; ThemeId.D -> R.style.Theme_Ink_Splash_D })
                }
            }
        }
        if (fresh) openFrom(intent)
        window.decorView.keepDrawing()
        fun show() {
            window.decorView.postDelayed({ CrashLog.opening = false }, 10_000)
            // safety net: some launches (from a notification, a widget, etc.) never show a splash
            if (fresh) window.decorView.postDelayed({ Entrance.open() }, 1500)
            setContent {
                InkMusicApp(backend, nav = nav, playStartup = fresh, sleepCountdownPreference = sleepCountdownPreference)
            }
        }
        if (fontsReady) show() else lifecycleScope.launch {
            withContext(Dispatchers.IO) { BundledFonts.prepare(applicationContext) }
            fontsReady = true
            show()
        }
    }

    /** The app's pages; held here so a widget's intent can open one (see [openFrom]). */
    private val nav = ink.music.ui.Nav()

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFrom(intent)
    }

    /** A widget asked for a page: a playlist (推荐歌单) or the player (the cover, the lyric lines). */
    private fun openFrom(intent: android.content.Intent?) {
        intent ?: return
        val id = intent.getLongExtra(Widgets.OPEN_PLAYLIST, 0L)
        when {
            id != 0L -> nav.go(ink.music.ui.Route.Playlist(id, intent.getStringExtra(Widgets.OPEN_TITLE) ?: ""))
            intent.getBooleanExtra(Widgets.OPEN_PLAYER, false) -> if (playback.state.value.current != null) nav.go(ink.music.ui.Route.Player)
        }
        // handled once: a rotation or a return from recents must not open it again
        intent.removeExtra(Widgets.OPEN_PLAYLIST); intent.removeExtra(Widgets.OPEN_PLAYER)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Before Android 11 the system forgets that its bar is hidden once another app or its own shade was in front,
        // and draws it over the app's own when this window is back
        if (hasFocus && Build.VERSION.SDK_INT < 30) WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.statusBars())
    }

    override fun onStart() {
        super.onStart()
        InkGlowWindow.away(false)
    }

    override fun onStop() {
        super.onStop()
        CrashLog.opening = false
        // out of sight (not a rotation, not the screen going off): 墨韵律动 can follow over other apps
        if (!isChangingConfigurations && getSystemService(android.os.PowerManager::class.java)?.isInteractive != false) InkGlowWindow.away(true)
    }

    /**
     * Ask for the display's fastest mode at the current resolution. Most phones give apps their top refresh rate on
     * their own, but several vendors cap apps at 60 Hz unless the window asks (or the app is on a whitelist).
     */
    private fun preferHighestRefreshRate() {
        val d = (if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay) ?: return
        val cur = d.mode
        val best = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        if (best.modeId != window.attributes.preferredDisplayModeId) {
            window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId }
        }
        // Android 15+: vote for the high category whenever the app draws (idle screens still drop to low rates)
        if (Build.VERSION.SDK_INT >= 35) runCatching { window.decorView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH }
    }

    override fun onResume() {
        super.onResume()
        // back from the overlay permission screen: show the desktop lyric if it is on
        if (settings.settings.value.desktopLyrics) DesktopLyrics.show(this, playback, lyrics, settings)
    }
}
