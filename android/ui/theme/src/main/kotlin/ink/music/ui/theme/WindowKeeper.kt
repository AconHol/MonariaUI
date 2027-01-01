package ink.music.ui.theme

import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager

/**
 * Android 10 only: a window that lost its surface gets a new one.
 *
 * There the system waits half a second for a free buffer of the window; when none comes (the processor or the graphics
 * chip is busy) it gives the window's surface up, lets go of it and never asks for another, so the window stands still
 * until it is left and opened again, though it still answers to touch. Android 11 waits four seconds and asks for
 * a new one by itself ("Surface lost, forcing relayout" in ThreadedRenderer.java). [lost] does what it does there.
 *
 * How it shows: before a window is drawn onPreDraw is called, and onDraw only when there is a surface to draw into.
 * An onPreDraw still without its onDraw once the main thread is free again is a picture that was not drawn.
 */
class WindowKeeper(
    private val view: View,
    // (out of sight, or with the screen off, nothing is drawn anyway)
    private val shown: () -> Boolean = { view.windowVisibility == View.VISIBLE && view.display?.state != Display.STATE_OFF },
    private val lost: () -> Unit,
) : ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnDrawListener {
    private var undrawn = false
    private var looking = false
    private var askedAt = -AGAIN_MS

    override fun onPreDraw(): Boolean {
        undrawn = true
        if (!looking) { looking = true; view.postDelayed(look, LOOK_MS) }
        return true
    }

    override fun onDraw() { undrawn = false }

    private val look: Runnable = Runnable {
        looking = false
        if (!undrawn || !view.isAttachedToWindow || !shown()) return@Runnable
        val now = SystemClock.uptimeMillis()
        if (now - askedAt >= AGAIN_MS) { askedAt = now; lost() }
        lookAgain()
    }

    private fun lookAgain() { looking = true; view.postDelayed(look, AGAIN_MS) }

    companion object { const val LOOK_MS = 100L; const val AGAIN_MS = 500L }
}

/** Keeps the window [this] is the root of drawing (see [WindowKeeper]): before or after it is shown. */
fun View.keepDrawing() {
    if (Build.VERSION.SDK_INT != 29) return
    val keeper = WindowKeeper(this) {
        val params = layoutParams as? WindowManager.LayoutParams
        // (its attributes set again, the same ones: the window is laid out anew, and is given its surface with that)
        if (params != null) runCatching { context.getSystemService(WindowManager::class.java)?.updateViewLayout(this, params) }
        android.util.Log.w("InkWindow", "surface lost, asked for a new one")
    }
    viewTreeObserver.addOnPreDrawListener(keeper)
    viewTreeObserver.addOnDrawListener(keeper)
}
