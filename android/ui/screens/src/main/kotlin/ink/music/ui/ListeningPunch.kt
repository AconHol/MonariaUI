package ink.music.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------- 听歌时长: a track for each day, a hole for what was heard, as on the paper of a player piano ----------

/** From [row] on, [rows] of them, [track] was what was heard most: one round hole, or a long one. [size]: 1 to 4 by the time of a whole day; 0: by the song. */
internal data class Punch(val row: Int, val rows: Int, val track: Long, val size: Int = 0)
/**
 * [step]: the minutes a row stands for (0: a row is a day). [days]: the holes of each track. [most]: the song heard longest on each,
 * of a month in each week. [from]: what the first track is: the month of a year, or the day of a month under the first weekday,
 * which may be before its first. [block]: the rows of each week, where the weeks of a month follow one another; else 0.
 */
internal class Punched(val step: Int, val rows: Int, val days: List<List<Punch>>, val most: List<Long?>, val from: Int = 0, val block: Int = 0) {
    /** 1 to 4: four is the song of the day, two any other. */
    fun size(track: Int, h: Punch) = if (h.size > 0) h.size else if (h.track == most[track]) 4 else 2
    /** The day of the week or month, or the month of the year, that this place is of. */
    fun part(track: Int, row: Int) = track + from + if (block > 0) row / block * 7 else 0
    /** Where a row of a month is when each day stands on the foot of its week. */
    fun stand(row: Int) = if (block == 0) row else row / block * block + block - 2 - row % block
    /** As the paper has them: days of a year with much in them, one after the other, are one long hole, any other day is a round one. */
    val joined: List<List<Punch>> by lazy {
        if (step > 0) days else days.map { l -> ArrayList<Punch>().also { out ->
            for (h in l) { val a = out.lastOrNull(); if (a != null && a.size > 2 && h.size > 2 && a.row + a.rows == h.row) out[out.lastIndex] = a.copy(rows = a.rows + 1) else out += h }
        } }
    }
}

private const val BREAK = 30 * 60_000L
private const val ROWS = 18
private const val WEEK = 6
private val STEPS = intArrayOf(5, 10, 15, 20, 30, 45, 60, 90)

/** The song heard longest on these [days]. */
internal fun HeardDays.most(days: IntRange): Long? = spans.filter { dayOf(it.at) in days }.groupBy(Span::track).maxByOrNull { (_, l) -> l.sumOf(Span::ms) }?.key

/** The weeks of a month, from Monday to Sunday: the first and the last may be shorter. */
internal fun Period.weeks(): List<IntRange> { val lead = from.dayOfWeek.value - 1; return List((lead + days + 6) / 7) { max(0, it * 7 - lead)..min(days - 1, it * 7 + 6 - lead) } }

/** The days of each month, counted from the first of the year. */
internal fun Period.months(): List<IntRange> = List(12) { m -> val f = from.plusMonths(m.toLong()); val a = (f.toEpochDay() - first).toInt(); a until a + f.lengthOfMonth() }

/** A year: a track for each month from the first with anything in it to the last, a hole for each day, one of four sizes. What the sizes stand for goes by how much is usual. */
private fun HeardDays.byMonth(): Punched {
    val some = total.filter { it > 0 }
    val unit = intArrayOf(10, 15, 20, 30, 45, 60, 90, 120).let { l -> l.firstOrNull { u -> some.count { it >= u * 6 } * 4 <= some.size } ?: l.last() }
    val all = period.months(); val used = all.indices.filter { m -> all[m].any { total[it] > 0 } }
    val months = if (used.isEmpty()) all else all.slice(used.first()..used.last())
    return Punched(0, 31, months.map { r -> r.mapNotNull { d -> total[d].takeIf { it > 0 }?.let { m -> Punch(d - r.first, 1, 0, if (m < unit) 1 else if (m < unit * 3) 2 else if (m < unit * 6) 3 else 4) } } }, months.map(::most), used.firstOrNull() ?: 0)
}

/** [l] by what was heard without a break of half an hour, one after the other. */
private fun HeardDays.sittings(l: List<Span>): List<List<Span>> {
    val out = ArrayList<ArrayList<Span>>()
    for (s in l) { val last = out.lastOrNull(); if (last != null && s.at - last.last().end < BREAK) last += s else out += arrayListOf(s) }
    return out
}

/**
 * A month: a longer paper of a week. A track for each day of the week, the weeks one after the other; of each day one to five
 * rows by its time, those without a break as one hole.
 */
private fun HeardDays.byWeek(): Punched {
    val some = total.filter { it > 0 }; val weeks = period.weeks(); val lead = period.from.dayOfWeek.value - 1; val by = spans.groupBy { dayOf(it.at) }
    val unit = STEPS.firstOrNull { u -> some.count { it > u * (WEEK - 2) } * 5 <= some.size } ?: STEPS.last()
    fun day(d: Int, top: Int): List<Punch> {
        val rows = ((total[d] + unit - 1) / unit).coerceIn(1, WEEK - 1); val all = sittings(by[d].orEmpty()).map { l -> l.sumOf(Span::ms) }
        // the longest have a row each, and what is left goes to the one that has the least for its time
        val kept = all.indices.sortedByDescending { all[it] }.take(rows).sorted(); val n = IntArray(kept.size) { 1 }
        repeat(rows - kept.size) { n[kept.indices.maxBy { all[kept[it]] / n[it].toFloat() }]++ }
        var at = top; return n.map { Punch(at, it, 0, 4).also { h -> at += h.rows } }
    }
    return Punched(unit, weeks.size * WEEK - 1, List(7) { t -> weeks.indices.flatMap { w -> (w * 7 + t - lead).takeIf { it in weeks[w] && total[it] > 0 }?.let { day(it, w * WEEK) }.orEmpty() } }, weeks.map(::most), -lead, WEEK)
}

internal fun HeardDays.punched(): Punched = when (period.reach) { Reach.WEEK -> byDay(); Reach.MONTH -> byWeek(); Reach.YEAR -> byMonth() }

/** Every day punched on one grid: rows of listening in order, a blank one where it stopped for half an hour, one song on end as one long hole. */
private fun HeardDays.byDay(): Punched {
    val byDay = spans.groupBy { dayOf(it.at) }
    val most = List(days) { d -> byDay[d]?.groupBy(Span::track)?.maxByOrNull { (_, l) -> l.sumOf(Span::ms) }?.key }
    val sittings = List(days) { sittings(byDay[it].orEmpty()) }
    fun day(d: Int, step: Int): List<Punch> {
        val out = ArrayList<Punch>(); var row = 0
        for (sit in sittings[d]) {
            val ms = sit.sumOf(Span::ms); val n = (ms / (step * 60_000f)).roundToInt()
            // a few minutes in passing leave no hole, unless they were all of the day
            val rows = if (n > 0) n else if (ms * 4 >= step * 60_000L || sittings[d].size == 1 && ms >= 30_000) 1 else continue
            if (out.isNotEmpty()) row++
            for (k in 0 until rows) {
                val lo = ms * k / rows; val hi = ms * (k + 1) / rows; val t = HashMap<Long, Long>(); var at = 0L
                for (s in sit) { val v = min(hi, at + s.ms) - max(lo, at); if (v > 0) t.merge(s.track, v, Long::plus); at += s.ms }
                val song = t.entries.maxWithOrNull(compareBy<Map.Entry<Long, Long>> { it.value }.thenBy { it.key == most[d] })?.key ?: continue
                val last = out.lastOrNull()
                if (k > 0 && last != null && last.track == song) out[out.lastIndex] = last.copy(rows = last.rows + 1) else out += Punch(row, 1, song)
                row++
            }
        }
        return out
    }
    fun all(step: Int) = List(days) { day(it, step) }
    fun rows(l: List<List<Punch>>) = l.maxOf { d -> d.lastOrNull()?.let { it.row + it.rows } ?: 0 }
    val longest = byDay.values.maxOfOrNull { l -> l.sumOf(Span::ms) } ?: 0L
    val step = STEPS.firstOrNull { (it >= 10 || longest < 40 * 60_000L) && rows(all(it)) <= ROWS } ?: STEPS.last()
    val punched = all(step)
    return Punched(step, rows(punched), punched, most)
}
