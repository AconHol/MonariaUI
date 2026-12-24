package ink.music.playback

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs

/**
 * 定时关闭 → 睡眠. An acceleration change of [moveThreshold] m/s² on any axis restarts the stillness
 * check. After [detectMs] of stillness the detector publishes a stop deadline [confirmMs] in the future.
 * Movement during that countdown clears the deadline and starts a fresh detection period. With the
 * defaults, [onAsleep] runs after 45 minutes without movement.
 *
 * The sensor and deadlines run on their own handler thread. State changes and callbacks are delivered
 * on the main thread. Sampling is limited to one check per second, including during confirmation.
 */
internal class SleepDetector(
    context: Context,
    private val detectMs: Long = 15 * 60_000L,
    private val confirmMs: Long = 30 * 60_000L,
    private val moveThreshold: Float = 1.0f,
    private val onVerdictChanged: () -> Unit,
    private val onAsleep: () -> Unit,
) {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val main = Handler(Looper.getMainLooper())
    private var run: Detection? = null

    val active get() = run != null
    var stopAtElapsedMs: Long? = null
        private set

    fun start() {
        stop()
        val sensor = accelerometer ?: return
        val detection = Detection()
        run = detection
        if (sensors?.registerListener(detection, sensor, SensorManager.SENSOR_DELAY_UI, detection.handler) == true) {
            detection.handler.post { detection.scheduleCheck() }
        } else stop()
    }

    fun stop() {
        val detection = run ?: return
        run = null
        stopAtElapsedMs = null
        sensors?.unregisterListener(detection)
        detection.handler.removeCallbacksAndMessages(null)
        detection.thread.quitSafely()
    }

    private inner class Detection : SensorEventListener {
        val thread = HandlerThread("sleepChecker").apply { start() }
        val handler = Handler(thread.looper)
        private val stillness = SleepStillness(SystemClock.elapsedRealtime(), detectMs, confirmMs, moveThreshold)
        private var finished = false
        private val check = Runnable {
            finished = stillness.advance(SystemClock.elapsedRealtime())
            if (finished) {
                main.post { if (run === this) { stop(); onAsleep() } }
            } else {
                publishVerdict()
                scheduleCheck()
            }
        }

        fun scheduleCheck() {
            handler.removeCallbacks(check)
            handler.postDelayed(check, (stillness.nextCheckMs - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }

        private fun publishVerdict() {
            val deadline = stillness.stopAtElapsedMs
            main.post {
                if (run === this && stopAtElapsedMs != deadline) {
                    stopAtElapsedMs = deadline
                    onVerdictChanged()
                }
            }
        }

        override fun onSensorChanged(event: SensorEvent) {
            if (finished) return
            val (x, y, z) = event.values
            val previousDeadline = stillness.stopAtElapsedMs
            if (stillness.sample(SystemClock.elapsedRealtime(), x, y, z)) {
                if (previousDeadline != null) publishVerdict()
                scheduleCheck()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
}

/** Stillness and confirmation use elapsed realtime. The caller serializes samples and deadline checks. */
internal class SleepStillness(
    startedAtMs: Long,
    private val detectMs: Long,
    private val confirmMs: Long,
    private val moveThreshold: Float,
) {
    var nextCheckMs: Long = startedAtMs + detectMs
        private set
    var stopAtElapsedMs: Long? = null
        private set
    private var lastSampleAt: Long? = null
    private var lastX = 0f
    private var lastY = 0f
    private var lastZ = 0f

    /** Returns true if movement has restarted detection. */
    fun sample(nowMs: Long, x: Float, y: Float, z: Float): Boolean {
        val last = lastSampleAt
        if (last != null && nowMs - last < 1_000L) return false
        val moved = last != null && (abs(x - lastX) >= moveThreshold ||
            abs(y - lastY) >= moveThreshold || abs(z - lastZ) >= moveThreshold)
        lastSampleAt = nowMs
        lastX = x
        lastY = y
        lastZ = z
        if (moved) {
            stopAtElapsedMs = null
            nextCheckMs = nowMs + detectMs
        }
        return moved
    }

    /** Returns true only when the confirmed stop deadline is due. */
    fun advance(nowMs: Long): Boolean {
        if (nowMs < nextCheckMs) return false
        if (stopAtElapsedMs != null) return true
        stopAtElapsedMs = nowMs + confirmMs
        nextCheckMs = nowMs + confirmMs
        return false
    }
}
