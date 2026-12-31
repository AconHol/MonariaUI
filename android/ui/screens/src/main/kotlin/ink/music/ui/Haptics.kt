package ink.music.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.core.graphics.luminance
import kotlin.math.abs

// ---------- a till printer, felt in the hand ----------

/** How firmly each of [lines] is felt as it is fed, the foot of the picture first: 0 blank paper, 1 some print, 2 much of it. */
internal fun printed(b: Bitmap, lines: Int): IntArray {
    val row = IntArray(b.width); val ink = FloatArray(lines); val ground = b.getPixel(b.width / 2, 2).luminance
    for (k in 0 until lines) {
        val from = b.height * (lines - 1 - k) / lines; val to = b.height * (lines - k) / lines; var n = 0; var all = 0
        for (y in from until to step 5) { b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            for (x in b.width / 16 until b.width - b.width / 16 step 3) { all++; if (abs(row[x].luminance - ground) > .3f) n++ } }
        ink[k] = n / all.coerceAtLeast(1).toFloat()
    }
    val most = ink.max().coerceAtLeast(.001f)
    return IntArray(lines) { if (ink[it] < most * .12f) 0 else if (ink[it] < most * .5f) 1 else 2 }
}

/**
 * The printer's motor: a short tick for a line, a heavy one where the paper is torn off. A linear motor plays the
 * phone's own primitives; without them its ready-made effects do, and a motor that knows only on and off is left alone
 * for most lines, or it would just hum. The system's switch for touch feedback applies.
 * `setprop debug.ink.motor 1` acts as if there were a linear motor: `dumpsys vibrator_manager` then lists what it was asked for.
 */
internal class PrinterFeel(private val ctx: Context) {
    private val pretend = switched("debug.ink.motor")
    private val motor: Vibrator? = (if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator))?.takeIf { pretend || it.hasVibrator() }
    private fun can(primitive: Int) = Build.VERSION.SDK_INT >= 30 && (pretend || motor?.areAllPrimitivesSupported(primitive) == true)
    private val ticks = Build.VERSION.SDK_INT >= 30 && can(VibrationEffect.Composition.PRIMITIVE_TICK) && can(VibrationEffect.Composition.PRIMITIVE_CLICK)
    private val thud = Build.VERSION.SDK_INT >= 31 && ticks && can(VibrationEffect.Composition.PRIMITIVE_THUD)
    private val levels = motor?.hasAmplitudeControl() == true
    private var skipped = 0

    fun line(level: Int) {
        motor ?: return
        if (ticks && Build.VERSION.SDK_INT >= 30) return play(VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, floatArrayOf(.4f, .65f, 1f)[level]).compose())
        if (level == 0) return
        if (!levels && skipped++ % 3 != 0) return
        play(if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK) else VibrationEffect.createOneShot(12, if (levels) 60 + 50 * level else VibrationEffect.DEFAULT_AMPLITUDE))
    }

    fun tear() {
        motor ?: return
        play(when {
            ticks && Build.VERSION.SDK_INT >= 31 && thud -> VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1f).addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, .7f, 50).compose()
            ticks && Build.VERSION.SDK_INT >= 30 -> VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1f).compose()
            Build.VERSION.SDK_INT >= 29 -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            else -> VibrationEffect.createOneShot(28, if (levels) 220 else VibrationEffect.DEFAULT_AMPLITUDE)
        })
    }

    private fun play(e: VibrationEffect) {
        val m = motor ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) m.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            else if (Settings.System.getInt(ctx.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0)
                @Suppress("DEPRECATION") m.vibrate(e, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        }
    }
}
