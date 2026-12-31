package ink.music.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.ui.theme.*
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

// ---------- 听歌时长: the time spent listening, kept on this phone ----------

/** "3 小时 10 分" */
internal fun listenedText(minutes: Int): String = when {
    minutes < 60 -> txf("%d 分钟", minutes)
    minutes % 60 == 0 -> txf("%d 小时", minutes / 60)
    else -> txf("%d 小时 %d 分", minutes / 60, minutes % 60)
}
internal fun dayText(d: LocalDate) = if (Lang.en) "${d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${d.dayOfMonth}" else "${d.monthValue} 月 ${d.dayOfMonth} 日"

/** A row that wants a second tap within three seconds. [about]: what it would remove; another one, and it starts over. */
@Composable
internal fun SureRow(label: String, sure: String, enabled: Boolean = true, about: Any? = null, onSure: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var asked by remember(about) { mutableStateOf(false) }
    LaunchedEffect(asked, about) { if (asked) { kotlinx.coroutines.delay(3000); asked = false } }
    SettingRow(label, value = if (asked && enabled) sure else null, enabled = enabled) { if (asked) { asked = false; scope.launch { onSure() } } else asked = true }
}

/** A week, a month, a year; the line under the one shown slides over. [side]: at the end of the same line. */
@Composable
internal fun ReachTabs(reach: Reach, onReach: (Reach) -> Unit, side: @Composable () -> Unit = {}) {
    val ink = LocalInk.current; val p = ink.palette; val wide = if (Lang.en) 66.dp else 52.dp
    val at by animateDpAsState(wide * reach.ordinal, if (ink.instant) snap() else tween(260), label = "tab")
    Box(Modifier.fillMaxWidth().padding(bottom = 4.dp).rule(p.ln)) {
        Row { listOf(tx("周"), tx("月"), tx("年")).forEachIndexed { i, l -> val on = i == reach.ordinal
            Box(Modifier.size(wide, 38.dp).tap { onReach(Reach.entries[i]) }, contentAlignment = Alignment.Center) { Txt(l, 15.sp, weight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) p.fg else p.mu, family = ink.headFont) }
        } }
        Box(Modifier.align(Alignment.CenterEnd)) { side() }
        Box(Modifier.align(Alignment.BottomStart).offset(x = at + 13.dp).size(wide - 26.dp, 2.dp).background(p.fg))
    }
}

/** The days shown, and the keys to those before and after them, with [play] between. */
@Composable
internal fun PeriodKeys(period: Period, last: Boolean, modifier: Modifier = Modifier, play: @Composable () -> Unit, onMove: (Int) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Refresh(period, if (modifier === Modifier) Modifier else Modifier.weight(1f)) { Txt(periodText(it, year = it.from.year != LocalDate.now().year), 14.sp, color = p.mu, family = ink.headFont) }
        Box(Modifier.size(40.dp, 36.dp).tap { onMove(-1) }, contentAlignment = Alignment.Center) { Icon(Ic.chevL, size = 18.dp) }
        Box(Modifier.size(40.dp, 36.dp)) { play() }
        Box(Modifier.size(40.dp, 36.dp).then(if (last) Modifier else Modifier.tap { onMove(1) }), contentAlignment = Alignment.Center) { Icon(Ic.chevR, size = 18.dp, color = if (last) p.fa else p.fg) }
    }
}

/** Their time (null: not known yet), and the key to their receipt, on C and D their report. */
@Composable
internal fun PeriodTime(minutes: Int?, low: Boolean, onSlip: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    Row(Modifier.fillMaxWidth().padding(bottom = if (low) 0.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Refresh(minutes, Modifier.weight(1f)) { Txt(it?.let(::listenedText) ?: " ", if (ink.isA && !low) 32.sp else 26.sp, weight = FontWeight.SemiBold, family = ink.headFont) }
        if (minutes != null && minutes > 0) Row(Modifier.height(36.dp).border(1.dp, p.fg).tap(onSlip).padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically) { Txt(if (ink.isA) tx("打印小票") else tx("听歌报告"), 13.sp) }
    }
}
