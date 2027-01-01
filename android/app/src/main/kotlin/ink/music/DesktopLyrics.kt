package ink.music

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import ink.music.core.contract.LyricsRepository
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.SettingsRepository
import ink.music.ui.DesktopLyricView
import ink.music.ui.theme.keepDrawing
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * The floating desktop lyric window. It belongs to the app process, not to an activity, so it stays while the user
 * is in other apps (the playback service keeps the process alive while music plays). Needs the overlay permission.
 */
object DesktopLyrics {
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private val scope = MainScope()

    fun show(ctx: Context, playback: PlaybackController, lyrics: LyricsRepository, settings: SettingsRepository) {
        if (view != null) return
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(ctx)) return
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        // the width is set from what the strip needs (onWidth), not wrapped: see DesktopLyricView
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }
        val kept = app.getSharedPreferences("desktop_lyrics", Context.MODE_PRIVATE)
        at = IntOffset(kept.getInt("x", 0), kept.getInt("y", (app.resources.displayMetrics.heightPixels * .12f).toInt()))
        place(app, lp)
        val o = OverlayOwner().also { it.start() }
        val v = ComposeView(app)
        val outsideTaps = mutableIntStateOf(0)
        v.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0) {
                outsideTaps.intValue++
                true
            } else false
        }
        v.setViewTreeLifecycleOwner(o); v.setViewTreeSavedStateRegistryOwner(o)
        v.setContent {
            DesktopLyricView(playback, lyrics, settings,
                onMove = { dx, dy ->
                    at = IntOffset(lp.x + dx, lp.y + dy)
                    lp.x = at.x; lp.y = at.y
                    runCatching { wm.updateViewLayout(v, lp) }
                    keep?.cancel()
                    keep = scope.launch { kotlinx.coroutines.delay(400); kept.edit().putInt("x", at.x).putInt("y", at.y).apply() }
                },
                onScreen = { place(app, lp); if (view === v) runCatching { wm.updateViewLayout(v, lp) } },
                onClose = { scope.launch { settings.update { it.copy(desktopLyrics = false) } } },
                onWidth = { w -> width(wm, v, lp, w) }, outsideTaps = outsideTaps.intValue)
        }
        runCatching { wm.addView(v, lp); view = v; owner = o; v.keepDrawing() }.onFailure { o.stop() }
    }

    // where the user put it, kept for the next time; on a screen turned the other way it stays within that screen, and
    // goes back once the screen turns back (locked, it could not be fetched from outside the screen)
    private var at = IntOffset.Zero
    private var keep: kotlinx.coroutines.Job? = null
    private fun place(ctx: Context, lp: WindowManager.LayoutParams) {
        val m = ctx.resources.displayMetrics
        val edge = (64 * m.density).toInt()
        lp.x = at.x.coerceIn(-(m.widthPixels / 2 - edge).coerceAtLeast(0), (m.widthPixels / 2 - edge).coerceAtLeast(0))
        lp.y = at.y.coerceIn(0, (m.heightPixels - edge).coerceAtLeast(0))
    }

    private var want = 0
    private var shrink: kotlinx.coroutines.Job? = null

    /**
     * Grows the window at once to what the strip needs; shrinks it only once the strip has settled (a line change
     * animates its width), so the window never resizes under a running change. The strip is centred in it.
     */
    private fun width(wm: WindowManager, v: ComposeView, lp: WindowManager.LayoutParams, w: Int) {
        if (w <= 0 || w == want) return
        want = w
        val cur = if (lp.width > 0) lp.width else 0
        // (reported from inside a layout pass: the window is changed after it, a change made during it was dropped)
        // every resize can show a frame out of step with the content on some screens, so resize rarely: grow with some
        // room to spare, shrink only once lines have settled and the window is much wider than needed
        val step = (48 * v.resources.displayMetrics.density).toInt()
        val maxW = v.resources.displayMetrics.widthPixels
        shrink?.cancel()
        if (w > cur) {
            v.post { if (want > lp.width) { lp.width = (want + step).coerceAtMost(maxW).coerceAtLeast(want); runCatching { wm.updateViewLayout(v, lp) } } }
        } else if (cur - w > 2 * step) {
            shrink = scope.launch {
                kotlinx.coroutines.delay(1500)
                if (lp.width - want > 2 * step) { lp.width = (want + step).coerceAtMost(maxW); runCatching { wm.updateViewLayout(v, lp) } }
            }
        }
    }

    fun hide(ctx: Context) {
        val v = view ?: return
        runCatching { ctx.applicationContext.getSystemService(WindowManager::class.java)?.removeView(v) }
        owner?.stop(); view = null; owner = null; want = 0; shrink?.cancel()
    }
}

/** Lifecycle and saved state for a ComposeView in an overlay window (there is no activity to lend them). */
internal class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    fun start() { saved.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
    fun stop() { registry.currentState = Lifecycle.State.DESTROYED }
}
