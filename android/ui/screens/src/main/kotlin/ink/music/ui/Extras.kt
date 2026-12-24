package ink.music.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.core.model.*
import ink.music.ui.theme.LocalInk

/**
 * A sheet's paper and padding. The rule along its top is the sheet's own (SheetHost): one drawn here too moved down
 * with the content when it was pulled past its top and sprang back, two rules for a moment.
 */
@Composable
private fun SheetColumn(content: @Composable ColumnScope.() -> Unit) {
    val p = LocalInk.current.palette
    Column(Modifier.fillMaxWidth().background(p.bg)
        .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp), content = content)
}

// ---------- 音乐回忆 ----------
/** 回忆坐标 for one song: when it was first heard, how often, the day it was played most. */
@Composable
fun MemorySheet(t: Track) {
    val ink = LocalInk.current; val p = ink.palette
    val memory by load(t.id) { discover.musicMemory(t.id) }
    SheetColumn {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            Cover(t.album.coverUrl, 44.dp)
            Column(Modifier.weight(1f)) { Txt(tx("音乐回忆"), 15.sp, weight = FontWeight.Bold, family = ink.headFont); Txt("${t.name} · ${t.artistText}", 11.sp, color = p.mu) }
        }
        Loading(memory) { m ->
            if (m.facts.isEmpty()) Txt(tx("还没有这首歌的回忆。多听几次，再来看看。"), 13.sp, color = p.mu, maxLines = 2, modifier = Modifier.padding(vertical = 12.dp))
            else Column {
                m.facts.forEachIndexed { i, f ->
                    // a timeline: a dot per fact on a thin line, the first one filled
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.width(22.dp).height(40.dp)) {
                            val x = size.width / 2; val r = 3.5.dp.toPx()
                            if (i > 0) drawRect(p.ln, Offset(x - .5.dp.toPx(), 0f), Size(1.dp.toPx(), size.height / 2 - r))
                            if (i < m.facts.lastIndex) drawRect(p.ln, Offset(x - .5.dp.toPx(), size.height / 2 + r), Size(1.dp.toPx(), size.height / 2 - r))
                            if (i == 0) drawCircle(p.fg, r, Offset(x, size.height / 2))
                            else drawCircle(p.fg, r, Offset(x, size.height / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2.dp.toPx()))
                        }
                        Txt(f, 13.5.sp, weight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2, modifier = Modifier.padding(start = 8.dp).weight(1f))
                    }
                }
            }
        }
    }
}
