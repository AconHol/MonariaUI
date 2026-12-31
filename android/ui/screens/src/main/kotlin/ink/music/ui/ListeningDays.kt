package ink.music.ui

import ink.music.core.model.HOUR_MS
import ink.music.core.model.ListenedMoment
import ink.music.core.model.ListenedSong
import ink.music.core.model.Platform
import ink.music.core.model.Track
import ink.music.core.model.platform
import java.text.Normalizer
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// ---------- 听歌时长 on paper: what some days were made of ----------

private const val DAY = 24 * HOUR_MS
private const val MINUTE = 60_000L

/** How much is looked at together. */
internal enum class Reach { WEEK, MONTH, YEAR }

/** Days in a row looked at together: seven of them, a month or a year. */
internal data class Period(val from: LocalDate, val days: Int, val reach: Reach = Reach.WEEK) {
    val first get() = from.toEpochDay()
    val last get() = first + days - 1
    fun day(i: Int): LocalDate = from.plusDays(i.toLong())
    fun move(by: Int) = when (reach) { Reach.WEEK -> copy(from = from.plusDays(by.toLong() * days)); Reach.MONTH -> month(from.plusMonths(by.toLong())); Reach.YEAR -> year(from.plusYears(by.toLong())) }
    companion object {
        fun month(d: LocalDate) = Period(d.withDayOfMonth(1), d.lengthOfMonth(), Reach.MONTH)
        fun year(d: LocalDate) = Period(d.withDayOfYear(1), d.lengthOfYear(), Reach.YEAR)
        /** The one [d] is in. */
        fun of(reach: Reach, d: LocalDate, today: LocalDate) = when (reach) { Reach.WEEK -> seven(d, today); Reach.MONTH -> month(d); Reach.YEAR -> year(d) }
        fun week(d: LocalDate) = Period(d.minusDays(d.dayOfWeek.value - 1L), 7)
        /** The seven days up to [today], or those a number of times seven before them that [d] is one of: always whole, whatever the day. */
        fun seven(d: LocalDate, today: LocalDate) = Period(today.minusDays(6 + Math.floorDiv(today.toEpochDay() - d.toEpochDay(), 7L) * 7), 7)
    }
}

/** 12 月 21 日 – 27 日; [year]: with the year. A month and a year always have it. */
internal fun periodText(p: Period, year: Boolean = false): String {
    if (p.reach == Reach.YEAR) return if (Lang.en) "${p.from.year}" else "${p.from.year} 年"
    if (p.reach == Reach.MONTH) return if (Lang.en) "${p.from.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${p.from.year}" else "${p.from.year} 年 ${p.from.monthValue} 月"
    val a = p.from; val z = p.day(p.days - 1)
    if (Lang.en) return dayText(a) + " – " + (if (a.month == z.month) "${z.dayOfMonth}" else dayText(z)) + (if (year) ", ${z.year}" else "")
    return (if (year) "${a.year} 年 " else "") + dayText(a) + " – " + (if (a.month == z.month) "${z.dayOfMonth} 日" else dayText(z))
}

/** 周一, Mon. */
internal fun weekdayText(d: LocalDate) = if (Lang.en) d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) else "周" + "一二三四五六日"[d.dayOfWeek.value - 1]

/** One song heard on end: its repeats and short stops are part of it. [at], [end]: local time. */
internal class Span(val at: Long, var end: Long, var ms: Long, val track: Long, var plays: Int)

/** What was heard in [period], in order, song by song. */
internal class HeardDays(val period: Period, moments: List<ListenedMoment>) {
    private val first = period.first * DAY
    val days = period.days
    val spans: List<Span>
    /** Minutes of each day. */
    val total = IntArray(days)
    val sum: Int

    init {
        val l = moments.filter { it.at >= first && it.at < first + days * DAY }.sortedBy(ListenedMoment::at)
        spans = ArrayList<Span>().also { out ->
            for (m in l) {
                val last = out.lastOrNull()
                if (last != null && last.track == m.trackId && m.at - last.end < 90_000 && m.at / DAY == last.at / DAY) {
                    last.end = m.at + m.ms; last.ms += m.ms; if (m.counts) last.plays++
                } else out += Span(m.at, m.at + m.ms, m.ms, m.trackId, if (m.counts) 1 else 0)
            }
        }
        val ms = LongArray(days); for (m in l) ms[dayOf(m.at)] += m.ms
        for (i in ms.indices) total[i] = (ms[i] / 60_000.0).roundToInt()
        sum = total.sum()
    }

    fun dayOf(at: Long) = ((at - first) / DAY).toInt()
    fun minuteOf(at: Long) = (at - first - dayOf(at) * DAY) / MINUTE.toFloat()
    fun lengthOf(s: Span) = (s.end - s.at) / MINUTE.toFloat()
}

/** What sets these days apart: a day, a minute of it (null: the whole day), and what to say. */
internal sealed interface Mark {
    val day: Int; val minute: Float?
    /** One song again and again on one day. */
    data class Again(override val day: Int, override val minute: Float, val track: Long, val times: Int) : Mark
    /** Still listening at this minute after midnight. */
    data class Late(override val day: Int, override val minute: Float) : Mark
    /** Without a break. */
    data class OnEnd(override val day: Int, override val minute: Float, val minutes: Int) : Mark
    /** Days in a row, up to [day]. */
    data class Row(override val day: Int, val days: Int) : Mark { override val minute: Float? get() = null }
    /** The day with the most. */
    data class Longest(override val day: Int, val minutes: Int) : Mark { override val minute: Float? get() = null }
}

/** The most unusual thing about them; null with next to nothing in them. A week needs less for it than a month. */
internal fun HeardDays.mark(): Mark? {
    if (sum < 10) return null
    val week = days == 7
    // a song's plays on one day, wherever in it
    spans.groupBy { dayOf(it.at) to it.track }.maxByOrNull { (_, l) -> l.sumOf(Span::plays) }?.let { (k, l) ->
        val times = l.sumOf(Span::plays); val longest = l.maxBy(Span::ms)
        if (times >= (if (week) 5 else 8)) return Mark.Again(k.first, minuteOf(longest.at) + (longest.end - longest.at) / 2 / MINUTE.toFloat(), k.second, times)
    }
    spans.filter { minuteOf(it.at) < 300 }.maxByOrNull { minuteOf(it.at) + (it.end - it.at) / MINUTE.toFloat() }?.let { s ->
        val till = minuteOf(s.at) + (s.end - s.at) / MINUTE.toFloat()
        if (till >= 90) return Mark.Late(dayOf(s.at), till)
    }
    var from = 0; var best: Pair<Span, Span>? = null
    for (i in 1..spans.size) if (i == spans.size || spans[i].at - spans[i - 1].end > 5 * MINUTE) {
        val a = spans[from]; val b = spans[i - 1]
        if (best == null || b.end - a.at > best.second.end - best.first.at) best = a to b
        from = i
    }
    best?.let { (a, b) -> val m = ((b.end - a.at) / MINUTE).toInt(); if (m >= (if (week) 120 else 180)) return Mark.OnEnd(dayOf(a.at), minuteOf(a.at) + 4, m) }
    var run = 0; var most = 0; var till = 0
    for (i in total.indices) { run = if (total[i] > 0) run + 1 else 0; if (run > most) { most = run; till = i } }
    if (most >= (if (week) 7 else 10)) return Mark.Row(till, most)
    return total.indices.maxBy { total[it] }.let { Mark.Longest(it, total[it]) }
}

private val VERSION = Regex("""\s*[(（\[【][^)）\]】]*(live|remaster|version|ver\.|mix|demo|acoustic|instrumental|伴奏|现场|版|重制)[^)）\]】]*[)）\]】]\s*$""", RegexOption.IGNORE_CASE)

private val FEATURED = Regex("""\s*[(（\[【]\s*(?:feat|ft|featuring)\b[^)）\]】]*[)）\]】]""", RegexOption.IGNORE_CASE)
private val BRACKETS = Regex("""[(（\[【]([^)）\]】]*)[)）\]】]""")
private val NOBODY = setOf("", "unknown", "unknownartist", "未知歌手", "未知艺术家")

/** Without what the platforms and the tags of files write in different ways: case, width, spaces, points. */
private fun plain(t: String) = Normalizer.normalize(t, Normalizer.Form.NFKC).lowercase().let { n -> n.filter(Char::isLetterOrDigit).ifEmpty { n.trim() } }
private fun titleKey(name: String): String {
    var n = name.trim(); while (true) { val c = n.replace(VERSION, "").replace(FEATURED, ""); if (c == n || c.isBlank()) break; n = c }
    return plain(n)
}
/** What an artist goes by: "BTS (防弹少年团)" is BTS. */
internal fun artistKey(name: String) = plain(name.replace(BRACKETS, "").ifBlank { name })
private val AND = Regex("""\s*[/／、,，;；&＆]\s*|\s+(?:feat|ft)\.?\s+""", RegexOption.IGNORE_CASE)
/** All that would do for it: the name before the brackets, the one in them, and both; and each one where a plugin gives several as one. */
private fun artistKeys(name: String) = (BRACKETS.findAll(name).map { plain(it.groupValues[1]) } + artistKey(name) + plain(name) + name.replace(BRACKETS, "").split(AND).map(::plain)).filter { it !in NOBODY }.toSet()

/** A song, from wherever it was heard: [song] adds up [all] its versions, and is named and played as one of them. */
internal class OneSong(val song: ListenedSong, val all: List<Track>)

/**
 * The same song from several platforms, from the phone, from a plugin or in another version is one. Named and played as the
 * one heard longest that belongs somewhere; a cover it lacks comes from another.
 */
internal fun List<ListenedSong>.united(): List<OneSong> = groupBy { titleKey(it.track.name) }.values.flatMap { same ->
    val groups = ArrayList<Pair<HashSet<String>, ArrayList<ListenedSong>>>(); val nameless = ArrayList<ListenedSong>()
    for (s in same) {
        val keys = s.track.artists.flatMapTo(HashSet()) { artistKeys(it.name) }
        if (keys.isEmpty()) { nameless += s; continue }
        val (hit, rest) = groups.partition { g -> g.first.any { it in keys } }
        groups.clear(); groups += rest; groups += HashSet(keys).also { k -> hit.forEach { k += it.first } } to ArrayList(hit.flatMap { it.second }).also { it += s }
    }
    // a file without an artist is the song as long as it
    for (s in nameless) (groups.filter { g -> g.second.any { abs(it.track.durationMs - s.track.durationMs) <= 3_000 } }.maxByOrNull { g -> g.second.sumOf(ListenedSong::ms) } ?: (HashSet<String>() to ArrayList<ListenedSong>()).also { groups += it }).second += s
    groups.map { (_, l) ->
        val order = l.sortedWith(compareBy<ListenedSong> { it.track.platform == Platform.IMPORTED }.thenByDescending(ListenedSong::ms)); val t = order.first().track
        val cover = t.album.coverUrl ?: order.firstNotNullOfOrNull { it.track.album.coverUrl }
        OneSong(ListenedSong(if (cover == t.album.coverUrl) t else t.copy(album = t.album.copy(coverUrl = cover)), l.sumOf(ListenedSong::ms), l.sumOf(ListenedSong::plays)), order.map { it.track })
    }
}.sortedByDescending { it.song.ms }

/** These with every version of a song under the one it is played as. */
internal fun List<ListenedMoment>.under(songs: List<OneSong>): List<ListenedMoment> {
    val of = HashMap<Long, Long>(); for (s in songs) for (t in s.all) if (t.id != s.song.track.id) of[t.id] = s.song.track.id
    return if (of.isEmpty()) this else map { m -> of[m.trackId]?.let { m.copy(trackId = it) } ?: m }
}

/** The artists of a week or month: there before too, met in it, and back after a time away. */
internal class Company(val steady: List<String>, val new: List<String>, val back: List<String>)

/**
 * [last] and [before]: the two weeks or months before this one; [older]: everything before those. Null where the record is too
 * young to tell (every artist would be new).
 */
internal fun company(now: List<ListenedSong>, last: List<ListenedSong>, before: List<ListenedSong>, older: List<ListenedSong>): Company? {
    if (last.isEmpty() && before.isEmpty()) return null
    fun List<ListenedSong>.names() = flatMap { s -> s.track.artists.map { artistKey(it.name) } }.toSet()
    val a = last.names(); val b = before.names(); val c = older.names()
    // (each by the name it has with the song heard longest)
    val name = HashMap<String, String>(); val ms = LinkedHashMap<String, Long>()
    for (s in now.sortedByDescending(ListenedSong::ms)) for (x in s.track.artists) artistKey(x.name).takeIf { it !in NOBODY }?.let { k -> name.putIfAbsent(k, x.name); ms.merge(k, s.ms, Long::plus) }
    val here = ms.filterValues { it >= 5 * MINUTE }.entries.sortedByDescending { it.value }.map { it.key }
    fun of(test: (String) -> Boolean) = here.filter(test).map { name.getValue(it) }
    return Company(of { it in a && (it in b || b.isEmpty()) }, of { it !in a && it !in b && it !in c }, of { it !in a && it !in b && it in c })
}
