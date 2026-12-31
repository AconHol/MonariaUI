package ink.music.ui

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.LocalInk
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Net { WIFI, CELL, NONE }

/** What the app's own status bars show (design-spec 5): real clock, battery and network. */
data class DeviceStatus(val time: String, val battery: Int, val charging: Boolean, val net: Net,
                        val full: Boolean = false, val saver: Boolean = false) {
    /** Low and not on the charger (Android's own warning level is 15%). */
    val low: Boolean get() = battery in 0..15 && !charging
}

@Composable
fun rememberDeviceStatus(): DeviceStatus {
    val ctx = LocalContext.current
    var time by remember { mutableStateOf(clock(ctx)) }
    var battery by remember { mutableIntStateOf(-1) }
    var charging by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    var saver by remember { mutableStateOf(false) }
    var net by remember { mutableStateOf(Net.NONE) }
    // the clock ticks on the minute, so e-ink panels redraw once a minute at most
    LaunchedEffect(Unit) { while (true) { time = clock(ctx); kotlinx.coroutines.delay(60_000 - System.currentTimeMillis() % 60_000 + 50) } }
    DisposableEffect(Unit) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                // (a television says it has none, or reports an empty one)
                battery = if (level >= 0 && i.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) level * 100 / scale.coerceAtLeast(1) else -1
                val s = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                charging = s == BatteryManager.BATTERY_STATUS_CHARGING || (plugged && s == BatteryManager.BATTERY_STATUS_FULL)
                full = s == BatteryManager.BATTERY_STATUS_FULL && plugged
                saver = runCatching { c.getSystemService(android.os.PowerManager::class.java).isPowerSaveMode }.getOrDefault(false)
            }
        }
        val sticky = runCatching { ctx.registerReceiver(rx, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        sticky?.let { rx.onReceive(ctx, it) }
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                net = when { c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Net.WIFI
                             c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Net.CELL; else -> Net.NONE }
            }
            override fun onLost(n: Network) { net = Net.NONE }
        }
        val netOk = runCatching { cm?.registerDefaultNetworkCallback(cb) }.isSuccess
        onDispose { runCatching { ctx.unregisterReceiver(rx) }; if (netOk) runCatching { cm?.unregisterNetworkCallback(cb) } }
    }
    return DeviceStatus(time, battery, charging, net, full, saver)
}

private fun clock(ctx: Context): String =
    SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(ctx)) "H:mm" else "h:mm", Locale.US).format(Date())

/**
 * The band where the system status bar would be. The system bar is hidden in every theme; this keeps its height
 * and moves the content clear of a corner punch hole (a centred hole sits between the two groups anyway).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusBand(modifier: Modifier = Modifier, minHeight: Dp = 26.dp, side: Dp = 22.dp, content: @Composable RowScope.() -> Unit) {
    val d = LocalDensity.current; val view = LocalView.current
    val top = with(d) { WindowInsets.statusBarsIgnoringVisibility.getTop(d).toDp() }
    var padL = side; var padR = side
    if (Build.VERSION.SDK_INT >= 28) view.rootWindowInsets?.displayCutout?.boundingRects?.forEach { r ->
        val w = view.width.takeIf { it > 0 } ?: return@forEach
        if (r.top > 0) return@forEach
        with(d) {
            if (r.centerX() < w / 3) padL = max(padL, r.right.toDp() + 6.dp)
            else if (r.centerX() > w * 2 / 3) padR = max(padR, (w - r.left).toDp() + 6.dp)
        }
    }
    Row(modifier.fillMaxWidth().height(max(minHeight, top)).cornerSafe(inner = side).padding(start = padL, end = padR),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

/**
 * Extra side padding so a row near a rounded screen corner is not cut off (Android 12+ reports the corners; the
 * cutout is handled separately). The row's content is taken to sit [half] above and below its centre line; [inner]
 * is the padding the row already has inside, which counts towards what the corner needs.
 */
fun Modifier.cornerSafe(inner: Dp = 0.dp, half: Dp = 7.dp, margin: Dp = 4.dp): Modifier = composed {
    if (Build.VERSION.SDK_INT < 31) return@composed this
    val view = LocalView.current; val d = LocalDensity.current
    var padL by remember { mutableIntStateOf(0) }; var padR by remember { mutableIntStateOf(0) }
    this.onGloballyPositioned { c ->
        val ins = view.rootWindowInsets ?: return@onGloballyPositioned
        val b = c.boundsInWindow()
        val h = with(d) { half.toPx() }; val extra = with(d) { (margin - inner).toPx() }
        val yTop = b.center.y - h; val yBottom = b.center.y + h
        fun intrusion(pos: Int, y: Float): Float {   // how far the corner's curve reaches in from its side at height y
            val rc = ins.getRoundedCorner(pos) ?: return 0f
            val r = rc.radius.toFloat(); val cy = rc.center.y.toFloat(); val cx = rc.center.x.toFloat()
            val top = pos == android.view.RoundedCorner.POSITION_TOP_LEFT || pos == android.view.RoundedCorner.POSITION_TOP_RIGHT
            val dy = if (top) cy - y else y - cy
            if (dy <= 0f) return 0f
            val dx = kotlin.math.sqrt((r * r - dy * dy).coerceAtLeast(0f))
            val left = pos == android.view.RoundedCorner.POSITION_TOP_LEFT || pos == android.view.RoundedCorner.POSITION_BOTTOM_LEFT
            return if (left) (cx - dx) - b.left else b.right - (cx + dx)
        }
        val l = maxOf(intrusion(android.view.RoundedCorner.POSITION_TOP_LEFT, yTop), intrusion(android.view.RoundedCorner.POSITION_BOTTOM_LEFT, yBottom))
        val r = maxOf(intrusion(android.view.RoundedCorner.POSITION_TOP_RIGHT, yTop), intrusion(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT, yBottom))
        val nl = if (l > 0f) (l + extra).coerceAtLeast(0f).toInt() else 0
        val nr = if (r > 0f) (r + extra).coerceAtLeast(0f).toInt() else 0
        if (nl != padL) padL = nl; if (nr != padR) padR = nr
    }.padding(start = with(d) { padL.toDp() }, end = with(d) { padR.toDp() })
}

/**
 * The battery outline with its level, a lightning bolt over it while charging, and for low battery a level drawn
 * hollow-and-blinking (except on e-ink, which never blinks).
 */
@Composable
fun BatteryGlyph(s: DeviceStatus, modifier: Modifier) {
    val ink = LocalInk.current; val p = ink.palette
    val blink by produceState(true, s.low, ink.eink) { if (s.low && !ink.eink) while (true) { kotlinx.coroutines.delay(600); value = !value } else value = true }
    Canvas(modifier) {
        val w = 1.dp.toPx(); val body = Size(size.width - 2.5.dp.toPx(), size.height)
        drawRect(p.fg, style = Stroke(w), size = body)
        drawRect(p.fg, Offset(body.width, size.height * .3f), Size(2.dp.toPx(), size.height * .4f))
        val inset = 2.dp.toPx()
        if (blink) drawRect(p.fg, Offset(inset, inset), Size((body.width - inset * 2) * s.battery.coerceAtLeast(4) / 100f, body.height - inset * 2))
        if (s.charging) {
            // a bolt cut out of the level, in the paper colour, outlined in ink
            val cx = body.width / 2; val h = body.height
            val bolt = androidx.compose.ui.graphics.Path().apply {
                moveTo(cx + h * .1f, h * .08f); lineTo(cx - h * .32f, h * .56f); lineTo(cx - h * .02f, h * .56f)
                lineTo(cx - h * .12f, h * .92f); lineTo(cx + h * .32f, h * .44f); lineTo(cx + h * .02f, h * .44f); close()
            }
            drawPath(bolt, p.bg); drawPath(bolt, p.fg, style = Stroke(w * .8f))
        }
    }
}

/** A: a newspaper's running head. Serif time on the left; network and a thin battery on the right. */
@Composable
fun StatusA(playerLyrics: Boolean = false, appWide: Boolean = true, playbackSource: Boolean = false) {
    val ink = LocalInk.current; val p = ink.palette; val s = rememberDeviceStatus()
    val b = LocalBackend.current
    val playback by b.playback.state.collectAsStateWithLifecycle()
    val start: @Composable () -> Unit = {
        Txt(s.time, 11.sp, weight = androidx.compose.ui.text.font.FontWeight.SemiBold, family = InkFonts.serif)
        SleepReadout(playback, enabled = playerLyrics || (showSleepCountdownEverywhere() && appWide))
    }
    val end: @Composable () -> Unit = {
        Txt(when (s.net) { Net.WIFI -> "Wi-Fi"; Net.CELL -> tx("移动网络"); Net.NONE -> tx("离线") }, 10.sp, color = p.mu, family = InkFonts.serif)
        if (s.battery >= 0) {
            // charging / full / low / saver, said in words like a newspaper would
            val note = when { s.full -> tx("已充满"); s.charging -> tx("充电中"); s.low -> tx("电量低"); s.saver -> tx("省电"); else -> null }
            note?.let { Txt(it, 10.sp, color = if (s.low) p.fg else p.mu, weight = if (s.low) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal, family = InkFonts.serif) }
            Txt("${s.battery}%", 10.sp, color = if (s.low) p.fg else p.mu, family = InkFonts.serif)
            BatteryGlyph(s, Modifier.size(20.dp, 10.dp))
        }
    }
    if (!playbackSource || playback.current == null) {
        StatusBand { start(); Spacer(Modifier.weight(1f)); end() }
    } else {
        StatusBand {
            // Center in the safe status band, not in the remaining gap between unequal side clusters.
            Layout(content = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { start() }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { end() }
                Txt(
                    playback.context?.title?.takeIf { it.isNotBlank() } ?: tx("播放队列"),
                    11.sp, color = p.mu, family = InkFonts.serif, maxLines = 1,
                )
            }, modifier = Modifier.fillMaxSize()) { children, constraints ->
                val width = constraints.maxWidth
                val edge = constraints.copy(minWidth = 0, minHeight = 0, maxWidth = width / 2)
                val left = children[0].measure(edge)
                val right = children[1].measure(edge)
                val gap = 8.dp.roundToPx()
                val title = children[2].measure(edge.copy(maxWidth = (width - 2 * (maxOf(left.width, right.width) + gap)).coerceAtLeast(0)))
                val height = constraints.maxHeight
                layout(width, height) {
                    left.placeRelative(0, (height - left.height) / 2)
                    right.placeRelative(width - right.width, (height - right.height) / 2)
                    title.placeRelative((width - title.width) / 2, (height - title.height) / 2)
                }
            }
        }
    }
}
