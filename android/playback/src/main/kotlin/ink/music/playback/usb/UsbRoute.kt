package ink.music.playback.usb

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.log10
import kotlin.math.pow

/**
 * Moves the player between the normal way and the DAC, as it comes and goes, and holds the DAC's volume. The way can
 * only change while the player rests: it is stopped for a moment and goes on from the same place. Main thread.
 */
@OptIn(UnstableApi::class)
internal class UsbRoute(private val context: Context, private val player: ExoPlayer, private val output: UsbOutput, private val exclusive: UsbExclusive,
    private val pauseWhenGone: () -> Boolean, private val showVolume: (Int?) -> Unit,
    private val stillThere: (UsbTarget) -> Boolean = { exclusive.look(); exclusive.target.value === it }) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val playback = Handler(player.playbackLooper)
    private val levels = context.getSharedPreferences("usb_volume", Context.MODE_PRIVATE)
    // the system keeps the phone awake for the music it plays itself, not for this
    private val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "monaria:usb").apply { setReferenceCounted(false) }

    private var using: UsbTarget? = null
    /** The DAC is taken over. */
    var held = false
        private set
    private var retriedAt = Long.MIN_VALUE / 2
    private var step = 0
    private val moving get() = player.playWhenReady && (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)

    init { player.addListener(this) }

    /** Another DAC, or none. */
    fun use(target: UsbTarget?) {
        if (target === using) return
        val pulledOut = held && target == null && exclusive.on
        using = target
        if (pulledOut && player.playWhenReady && pauseWhenGone()) player.pause()
        output.source = target?.let(::source)
        if (target != null) changeVolume(levels.getInt(target.key, -1).takeIf { it >= 0 } ?: gentle(), keep = false)
        restart()
    }

    private fun source(target: UsbTarget) = UsbSource { target.open() }

    private fun restart() {
        val goOn = moving
        if (moving || player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING) player.stop()
        playback.post(output::giveBack)
        if (goOn) player.prepare()
    }

    fun on(from: UsbSource, event: UsbOutput.Event) {
        when (event) {
            is UsbOutput.Event.Playing -> if (from === output.source) {
                hold(true)
                exclusive.active(event.bits, event.rate)
                rest()
            }
            UsbOutput.Event.GivenBack -> { hold(false); exclusive.rest() }
            UsbOutput.Event.Lost -> {
                val target = using
                if (from !== output.source || target == null) { hold(false); return }   // not the one in question any more
                if (!stillThere(target)) return   // pulled out: [use] has it from here
                hold(false)
                val now = SystemClock.elapsedRealtime()
                if (now - retriedAt > 15_000) { retriedAt = now; output.source = source(target) } else exclusive.failed()
                restart()
            }
        }
    }

    private fun hold(now: Boolean) {
        held = now
        if (now) awake.acquire() else awake.release()
        showVolume(step.takeIf { now })
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) rest()
    }

    /** A minute without music: the DAC goes back to the system. The song waits where it was. */
    private fun rest() {
        main.removeCallbacks(giveUp)
        if (held && !moving) main.postDelayed(giveUp, REST_MS)
    }
    private val giveUp = Runnable {
        if (!held || moving) return@Runnable
        if (player.playbackState != Player.STATE_ENDED) player.stop()
        playback.post(output::giveBack)
    }

    fun changeVolume(to: Int, keep: Boolean = true) {
        step = to.coerceIn(0, VOLUME_STEPS)
        val level = usbLevel(step)
        playback.post { output.level = level }
        if (keep) using?.let { levels.edit().putInt(it.key, step).apply() }
        if (held) showVolume(step)
    }
    fun volumeUp() = changeVolume(step + 1)
    fun volumeDown() = changeVolume(step - 1)

    /** A DAC never used before starts no louder than the phone was, and quiet in any case. */
    private fun gentle(): Int {
        val audio = context.getSystemService(AudioManager::class.java)
        val at = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val db = if (Build.VERSION.SDK_INT >= 28) audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, at, AudioDeviceInfo.TYPE_USB_HEADSET)
            else 40 * log10(at.toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1))
        return gentleStep(db)
    }

    /** The service ends. */
    fun close() {
        main.removeCallbacksAndMessages(null)
        player.removeListener(this)
        output.source = null
        awake.release()
        showVolume(null)
        exclusive.rest()
    }

    private companion object { const val REST_MS = 60_000L }
}

internal const val VOLUME_STEPS = 40
private const val STEP_DB = 1.5f

internal fun usbLevel(step: Int): Float = if (step <= 0) 0f else if (step >= VOLUME_STEPS) 1f else 10f.pow((step - VOLUME_STEPS) * STEP_DB / 20)
internal fun gentleStep(db: Float): Int = VOLUME_STEPS + ((if (db.isNaN()) -30f else db.coerceIn(-45f, -20f)) / STEP_DB).toInt() - 1
