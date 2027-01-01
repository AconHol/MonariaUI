package ink.music

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.SettingsRepository
import ink.music.ui.InkGlowOverlayView
import ink.music.ui.theme.keepDrawing
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 墨韵律动 over other apps (设置 → 墨韵律动 → 在其他应用上显示): a full-screen window above other apps and the home
 * screen while Monaria is out of sight and the music plays. It never takes a touch: the window is not touchable and
 * not focusable, and is a little translucent, at most the opacity Android 12+ lets touches pass through (an untrusted
 * overlay more opaque than that would block them). Taken away once the music has stopped and the wash has faded, and
 * whenever the app is back in front.
 */
object InkGlowWindow {
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private val scope = MainScope()
    private var watch: Job? = null
    private var linger: Job? = null
    private val away = MutableStateFlow(false)

    /** Starts following the app's state (once; the window lives in the app's process, not in an activity). */
    fun follow(ctx: Context, playback: PlaybackController, settings: SettingsRepository) {
        if (watch != null) return
        val app = ctx.applicationContext
        watch = scope.launch {
            combine(away, playback.state.map { it.isPlaying }.distinctUntilChanged(),
                settings.settings.map { it.inkGlow && it.inkGlowOverlay }.distinctUntilChanged()) { a, p, on -> Triple(a, p, on) }
                .collect { (a, playing, on) ->
                    linger?.cancel()
                    val ok = a && on && ink.music.ui.theme.shaderEffects && Settings.canDrawOverlays(app)
                    when {
                        !ok -> hide(app)
                        playing -> show(app, playback, settings)
                        // stopped: the wash fades out by itself, then the window goes
                        else -> linger = launch { delay(2500); hide(app) }
                    }
                }
        }
    }

    /** The app went out of sight ([out]) or came back. */
    fun away(out: Boolean) { away.value = out }

    private fun show(app: Context, playback: PlaybackController, settings: SettingsRepository) {
        if (view != null) return
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        // touches pass through an untrusted overlay only up to this opacity (0.8 unless the system says otherwise)
        val most = if (Build.VERSION.SDK_INT >= 31)
            runCatching { app.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch }.getOrNull() ?: .8f else .8f
        val alpha = (minOf(.8f, most) - .01f).coerceAtLeast(0f)
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            this.alpha = alpha
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            }
            title = "Monaria ink pulse"
        }
        val o = OverlayOwner().also { it.start() }
        val v = ComposeView(app)
        v.setViewTreeLifecycleOwner(o); v.setViewTreeSavedStateRegistryOwner(o)
        v.setContent { InkGlowOverlayView(playback, settings, alpha) }
        runCatching { wm.addView(v, lp); view = v; owner = o; v.keepDrawing() }.onFailure { o.stop() }
    }

    private fun hide(app: Context) {
        val v = view ?: return
        runCatching { app.getSystemService(WindowManager::class.java)?.removeView(v) }
        owner?.stop(); view = null; owner = null
    }
}
