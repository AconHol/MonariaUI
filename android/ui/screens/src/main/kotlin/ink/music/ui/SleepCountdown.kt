package ink.music.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ink.music.core.model.PlaybackState
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.Refresh
import ink.music.ui.theme.SegText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

class SleepCountdownPreference(val enabled: Flow<Boolean>, val toggle: suspend () -> Unit)

internal val LocalSleepCountdownPreference = staticCompositionLocalOf<SleepCountdownPreference?> { null }

@Composable
internal fun showSleepCountdownEverywhere(): Boolean =
    LocalSleepCountdownPreference.current?.enabled?.collectAsStateWithLifecycle(false)?.value == true

private data class SleepReadoutState(val sleepMode: Boolean, val stopAt: Long?)

/** Independent of playback position, so a paused or buffering player keeps counting down. */
@Composable
internal fun SleepReadout(
    st: PlaybackState,
    enabled: Boolean = true,
    size: TextUnit = 11.sp,
    family: FontFamily? = null,
    inset: Dp = 0.dp,
    segmentHeight: Dp = 11.dp,
) {
    val status = SleepReadoutState(st.sleepMode, st.sleepTimerEndsAtElapsedMs)
        .takeIf { enabled && (it.sleepMode || it.stopAt != null) }
    val ink = LocalInk.current
    val color = if (ink.isD) ink.palette.fg else ink.palette.mu
    Refresh(status, animateSize = false, contentKey = { it?.let { status -> status.sleepMode to (status.stopAt != null) } }) { entry ->
        if (entry == null) return@Refresh
        val time = entry.stopAt?.let { sleepTime(remainingSleepSeconds(it)) }
        val description = when {
            time == null -> tx("清醒，正在检测静止")
            entry.sleepMode -> txf("已睡眠，剩余 %s", time)
            else -> txf("定时关闭，剩余 %s", time)
        }
        Row(Modifier.padding(start = inset).clearAndSetSemantics { contentDescription = description },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (ink.isD) {
                if (entry.sleepMode) SegText(if (time == null) "A" else "Z", segmentHeight)
            } else {
                val icon = when {
                    time == null -> Ic.awake
                    entry.sleepMode -> Ic.asleep
                    else -> Ic.timer
                }
                Icon(icon, size = if (size >= 14.sp) 15.dp else 13.dp, color = color)
            }
            if (time != null) {
                when {
                    ink.isD -> Refresh(time, animateSize = false) { SegText(it, segmentHeight) }
                    ink.isA -> Row {
                        time.forEachIndexed { index, digit ->
                            key(time.lastIndex - index) {
                                Refresh(digit, animateSize = false) {
                                    Txt(it.toString(), size, family = InkFonts.serif, color = color)
                                }
                            }
                        }
                    }
                    else -> Refresh(time, animateSize = false) { Txt(it, size, family = family ?: InkFonts.pixel, color = color) }
                }
            }
        }
    }
}

@Composable
internal fun remainingSleepSeconds(deadline: Long): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val seconds = remember(deadline) { mutableLongStateOf(secondsLeft(deadline - SystemClock.elapsedRealtime())) }
    LaunchedEffect(deadline, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                seconds.longValue = secondsLeft(remaining)
                if (remaining <= 0) break
                delay((remaining - 1) % 1_000 + 1)
            }
        }
    }
    return seconds.longValue
}

private fun secondsLeft(ms: Long) = (ms.coerceAtLeast(0) + 999) / 1_000

internal fun sleepTime(seconds: Long): String {
    val minutes = seconds / 60
    val tail = (seconds % 60).toString().padStart(2, '0')
    return if (minutes < 60) "${minutes.toString().padStart(2, '0')}:$tail"
    else "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$tail"
}
