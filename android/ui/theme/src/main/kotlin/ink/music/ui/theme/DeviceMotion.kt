package ink.music.ui.theme

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.sqrt

/**
 * How the phone is held and moved, in screen terms, for the ink effects that follow it (墨迹随方位, 封面粒子).
 * Shared by everything that wants it and listening only while someone does ([Track]) and the app is in front.
 *
 * - [fallX], [fallY], [fallZ]: the direction things fall, as a unit vector in the screen's frame — x to the right,
 *   y down the screen, z out of the glass towards the viewer. Held upright it is (0, 1, 0); lying flat face up,
 *   (0, 0, -1): into the paper.
 * - [accX], [accY]: the phone's own acceleration (gravity taken out) along the screen, m/s², x right, y down.
 *
 * Without sensors (an emulator, some tablets) it stays at a phone held a little tilted back, standing still.
 * Values are plain fields, read in draw code every frame; nothing recomposes when they change.
 *
 * For testing (Waydroid, whose own accelerometer only ever reports lying flat): if, when the sensors are switched on,
 * a file `motion.txt` is in the app's external files directory
 * (`/sdcard/Android/data/<package>/files/motion.txt`, writable over adb) holding `fx fy fz [ax ay]` stands in for the
 * sensors (gravity's fall direction, any length, and acceleration in m/s²); values glide to each new line. It is
 * polled only then (not where it is absent). Delete the file and reopen the app to go back to the sensors.
 */
object DeviceMotion {
    @Volatile var fallX = 0f; private set
    @Volatile var fallY = .6f; private set
    @Volatile var fallZ = -.8f; private set
    @Volatile var accX = 0f; private set
    @Volatile var accY = 0f; private set
    /** 墨迹随方位 is on: the ink transitions read the values above (Refresh's inkMorph). */
    @Volatile var inkFollows = false
    /** 墨迹随方位's strength (settings, 0.25..2). */
    @Volatile var inkLevel = 1f
    /** True while sensors are delivering. */
    @Volatile var live = false; private set

    private var users = 0
    private var fastUsers = 0       // users that want every movement (inertia); the rest are fine with a slower rate
    private var rate = -1
    private var sm: SensorManager? = null
    private var ctx: Context? = null
    private var hasLinear = false
    // low-passed accelerometer, standing in for the gravity sensor where there is none
    private val lp = FloatArray(3)
    // the last event's time per kind (ns): the smoothing follows the time between events, not their count (a fixed
    // share per event lagged by more than half a second at the slow rate)
    private var gravAt = 0L; private var accAt = 0L; private var linAt = 0L
    /** How much of the way to a new reading to go after [dtNs] with time constant [tauMs]. */
    private fun follow(dtNs: Long, tauMs: Float): Float =
        if (dtNs <= 0L || dtNs > 500_000_000L) 1f else (1f - kotlin.math.exp(-(dtNs / 1e6f) / tauMs))

    // the stand-in values from motion.txt, and whether they are in charge
    private var fake: FloatArray? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var fakeFile: java.io.File? = null
    private var fakeStamp = 0L
    private val poll = object : Runnable {
        override fun run() {
            if (users == 0) return
            val f = fakeFile
            if (f != null && f.exists()) {
                if (f.lastModified() != fakeStamp) {
                    fakeStamp = f.lastModified()
                    runCatching { f.readText().trim().split(Regex("[\\s,]+")).map { it.toFloat() } }.getOrNull()?.takeIf { it.size >= 3 }?.let { v ->
                        fake = floatArrayOf(v[0], v[1], v[2], v.getOrElse(3) { 0f }, v.getOrElse(4) { 0f })
                    }
                }
                fake?.let { v ->
                    // glide towards the file's values (a scripted change is continuous, like a real hand)
                    val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).coerceAtLeast(.01f)
                    fallX += (v[0] / n - fallX) * .35f; fallY += (v[1] / n - fallY) * .35f; fallZ += (v[2] / n - fallZ) * .35f
                    accX += (v[3] - accX) * .5f; accY += (v[4] - accY) * .5f
                    live = true
                }
                main.postDelayed(this, 33)
            } else {
                if (fake != null) { fake = null; accX = 0f; accY = 0f }
                main.postDelayed(this, 2000)
            }
        }
    }

    private val listener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        override fun onSensorChanged(e: SensorEvent) {
            if (fake != null) return
            val v = e.values
            // a light smoothing only (sensor jitter would make the ink shiver): a few tens of ms, so the ink turns with
            // the hand instead of after it
            when (e.sensor.type) {
                Sensor.TYPE_GRAVITY -> { val k = follow(e.timestamp - gravAt, 30f); gravAt = e.timestamp; setFall(v[0], v[1], v[2], k) }
                Sensor.TYPE_LINEAR_ACCELERATION -> { val k = follow(e.timestamp - linAt, 25f); linAt = e.timestamp; setAcc(v[0], v[1], k) }
                Sensor.TYPE_ACCELEROMETER -> {
                    // gravity is what stays: the accelerometer low-passed (no gravity sensor), short enough to follow a
                    // turn of the phone at once, long enough to leave a shake out of it
                    val dt = e.timestamp - accAt; accAt = e.timestamp
                    val k = follow(dt, 90f)
                    for (i in 0..2) lp[i] += (v[i] - lp[i]) * k
                    setFall(lp[0], lp[1], lp[2], 1f)
                    if (!hasLinear) setAcc(v[0] - lp[0], v[1] - lp[1], follow(dt, 25f))
                }
            }
            live = true
        }
    }

    /**
     * How the screen is turned. Asked of the display itself: the application context has no display of its own
     * (Context.display throws there), which left every phone turned sideways read as upright and the ink falling
     * across the screen instead of down it.
     */
    private fun rotation(): Int {
        // looked up at most twice a second (sensor events come up to a few hundred times a second)
        val now = android.os.SystemClock.uptimeMillis()
        if (now - rotAt < 500) return rot
        rotAt = now
        rot = runCatching {
            val c = ctx ?: return 0
            val dm = c.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: 0
        }.getOrDefault(0)
        return rot
    }
    private var rot = 0
    private var rotAt = -1000L

    /** Device axes to the screen's (x right, y up), for the way the screen is turned. */
    private fun toScreen(x: Float, y: Float): Pair<Float, Float> = when (rotation()) {
        // turned a quarter anticlockwise (top to the left): the screen's right is the device's -y, its up the device's x
        android.view.Surface.ROTATION_90 -> -y to x
        android.view.Surface.ROTATION_180 -> -x to -y
        android.view.Surface.ROTATION_270 -> y to -x
        else -> x to y
    }

    private fun setFall(gx: Float, gy: Float, gz: Float, k: Float) {
        val n = sqrt(gx * gx + gy * gy + gz * gz).takeIf { it > .5f } ?: return
        val (x, y) = toScreen(gx, gy)
        // gravity sensors report "up" (what holds the phone); things fall the other way. Screen y runs down.
        fallX += (-x / n - fallX) * k; fallY += (y / n - fallY) * k; fallZ += (-gz / n - fallZ) * k
    }

    private fun setAcc(ax: Float, ay: Float, k: Float) {
        val (x, y) = toScreen(ax, ay)
        accX += (x - accX) * k; accY += (-y - accY) * k
    }

    /**
     * Starts listening for one more user. [fast]: it follows every movement (the cover dust's inertia); both get the
     * game rate now (see [register]).
     */
    fun acquire(context: Context, fast: Boolean = false) {
        users++; if (fast) fastUsers++
        if (users == 1) {
            ctx = context.applicationContext
            sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        }
        register()
    }

    /** One user fewer; the last one stops the sensors. */
    fun release(fast: Boolean = false) {
        if (users == 0) return
        users--; if (fast && fastUsers > 0) fastUsers--
        if (users > 0) { register(); return }
        sm?.unregisterListener(listener); sm = null; rate = -1
        main.removeCallbacks(poll); fake = null; fakeFile = null
        live = false; accX = 0f; accY = 0f
    }

    /**
     * (Re)registers the sensors; no sensors at all: the test file stands in. Every user gets the game rate (about
     * 50 a second): at the UI rate (about 16) a turn of the phone reached the ink a good part of a second late.
     */
    private fun register() {
        val want = SensorManager.SENSOR_DELAY_GAME
        if (want == rate) return
        rate = want
        val m = sm
        val grav = m?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val lin = m?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val acc = m?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        // the stand-in file wins whenever it is there and holds a reading (Waydroid's own accelerometer is a stub,
        // which left the file unread); nothing but adb puts it in the app's own folder
        val stand = runCatching { java.io.File(ctx?.getExternalFilesDir(null), "motion.txt") }.getOrNull()?.takeIf { f ->
            runCatching { f.exists() && f.readText().trim().split(Regex("[\\s,]+")).count { it.toFloatOrNull() != null } >= 3 }.getOrDefault(false)
        }
        if (m == null || (grav == null && acc == null) || stand != null) {
            if (fakeFile == null) {
                fakeFile = stand ?: runCatching { java.io.File(ctx?.getExternalFilesDir(null), "motion.txt") }.getOrNull()
                fakeStamp = 0L
                main.removeCallbacks(poll); main.post(poll)
            }
            return
        }
        m.unregisterListener(listener)
        gravAt = 0L; accAt = 0L; linAt = 0L
        hasLinear = lin != null
        if (grav != null) m.registerListener(listener, grav, want)
        if (lin != null) m.registerListener(listener, lin, want)
        if (grav == null || lin == null) acc?.let { m.registerListener(listener, it, want) }
    }

    /** Keeps the sensors on while [on] and the app is in front (resumed); [fast] see [acquire]. */
    @Composable
    fun Track(on: Boolean, fast: Boolean = false) {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        DisposableEffect(on, fast, owner) {
            if (!on) return@DisposableEffect onDispose { }
            var held = false
            fun hold(want: Boolean) { if (want && !held) { acquire(context, fast); held = true } else if (!want && held) { release(fast); held = false } }
            val obs = LifecycleEventObserver { _, _ -> hold(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs); hold(false) }
        }
    }
}
