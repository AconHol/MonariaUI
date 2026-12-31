package ink.music.core.testing

import ink.music.core.contract.ListeningRecord
import ink.music.core.model.HOUR_MS
import ink.music.core.model.ListenedHour
import ink.music.core.model.ListenedMoment
import ink.music.core.model.ListenedSong
import ink.music.core.model.ListenedStretch
import ink.music.core.model.Outcome
import ink.music.core.model.Track
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Half a year of listening to [songs] up to [today], the same every time: commutes, evenings, a song each day turns around, a few empty days, a late-night bout. */
class FakeListeningRecord(private val today: LocalDate = LocalDate.now(), private val songs: List<Track> = SampleData.tracks) : ListeningRecord {
    private val artists = songs.map { it.artistText }.distinct()
    private val all = MutableStateFlow(sample())

    private fun sample(): List<ListenedStretch> {
        val out = ArrayList<ListenedStretch>()
        // nothing from later today
        val now = System.currentTimeMillis().let { it + java.util.TimeZone.getDefault().getOffset(it) }.takeIf { today == LocalDate.now() } ?: Long.MAX_VALUE
        for (back in 0..183L) {
            val date = today.minusDays(back)
            val r = Random(date.toEpochDay())
            if (r.nextInt(9) == 0 && back >= 21) continue
            val weekend = date.dayOfWeek.value >= 6
            val taste = Random(date.toEpochDay() / 9).nextInt(songs.size)      // what the week turns around
            val most = (date.toEpochDay() * 5 % songs.size).toInt()
            fun bout(minuteOfDay: Int, minutes: Int) {
                var at = date.toEpochDay() * 24 * HOUR_MS + minuteOfDay * 60_000L
                val end = at + minutes * 60_000L
                var last = -1
                while (at < end) {
                    var k: Int
                    do k = if (last != most && r.nextInt(3) == 0) most else (taste + r.nextInt(4) + r.nextInt(3) * r.nextInt(5)) % songs.size while (k == last || !around(k, back))
                    last = k; val t = songs[k]
                    val ms = if (r.nextInt(6) == 0) 20_000L else t.durationMs
                    out += ListenedStretch(at, ms, t, ms > 30_000)
                    at += ms + 1_000
                }
            }
            if (!weekend) { bout(7 * 60 + 40 + r.nextInt(20), 24 + r.nextInt(20)); bout(18 * 60 + 5 + r.nextInt(30), 20 + r.nextInt(30)) }
            else bout(10 * 60 + r.nextInt(120), 30 + r.nextInt(110))
            if (r.nextInt(3) > 0) bout(20 * 60 + 30 + r.nextInt(60), 15 + r.nextInt(90))
            if (r.nextInt(12) == 0) bout(23 * 60 + 10, 40)
            if (back == 0L && now < Long.MAX_VALUE) { val m = (now / 60_000 % 1440).toInt(); if (m < 8 * 60 + 30) bout(m * 2 / 3, m / 3) }
        }
        return out.filter { it.at + it.ms <= now }.flatMap(ListenedStretch::byHour).sortedBy { it.at }
    }

    /** One artist is new this month, one was away for a while. */
    private fun around(track: Int, back: Long) = when (artists.indexOf(songs[track].artistText)) { artists.size - 1 -> back < 24; artists.size - 2 -> back !in 25..125; else -> true }

    private fun within(from: Long, to: Long) = all.map { l -> l.filter { it.at >= from * 24 * HOUR_MS && it.at < (to + 1) * 24 * HOUR_MS } }

    override fun hours(from: Long, to: Long): Flow<List<ListenedHour>> = within(from, to).map { l ->
        l.groupBy { it.at / HOUR_MS }.map { (h, s) -> ListenedHour(h, s.sumOf(ListenedStretch::ms)) }.sortedBy(ListenedHour::hour)
    }

    override fun songs(from: Long, to: Long): Flow<List<ListenedSong>> = within(from, to).map { l ->
        l.groupBy { it.track }.map { (t, s) ->
            ListenedSong(t, s.sumOf(ListenedStretch::ms), s.count(ListenedStretch::counts))
        }.sortedByDescending(ListenedSong::ms)
    }

    override fun moments(from: Long, to: Long): Flow<List<ListenedMoment>> = within(from, to).map { l -> l.map { ListenedMoment(it.at, it.ms, it.track.id, it.counts) } }

    override suspend fun clear() { all.value = emptyList() }
    override suspend fun removeDay(day: Long) = all.update { l -> l.filterNot { Math.floorDiv(it.at, 24 * HOUR_MS) == day } }
    override suspend fun removeSong(trackId: Long) = all.update { l -> l.filterNot { it.track.id == trackId } }
    override suspend fun export(uri: String): Outcome<Unit> = Outcome.Success(Unit)
    override suspend fun restore(uri: String): Outcome<Unit> = Outcome.Success(Unit)
}
