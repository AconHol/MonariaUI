package ink.music.ui

import ink.music.core.model.*
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 听歌时长 on paper: what some days are made of, what is under the finger, and what is said about them. */
class ListeningDaysTest {
    private val month = YearMonth.of(2026, 12)
    private val zero = month.atDay(1).toEpochDay() * 24 * HOUR_MS
    private fun at(day: Int, hour: Int, minute: Double) = zero + ((day - 1) * 24 + hour) * HOUR_MS + (minute * 60_000).toLong()
    private fun moment(day: Int, hour: Int, minute: Double, minutes: Double, track: Long = 1, counts: Boolean = true) = ListenedMoment(at(day, hour, minute), (minutes * 60_000).toLong(), track, counts)
    private fun song(name: String, artist: String, minutes: Int, id: Long = (name + artist).hashCode().toLong(), plays: Int = 1) =
        ListenedSong(Track(id, name, listOf(ArtistRef(artist.hashCode().toLong(), artist)), AlbumRef(1, "", null), 200_000, Fee.FREE, Quality.EXHIGH, true, null), minutes * 60_000L, plays)

    @Test fun aSongIsABandAndTheDaysAddUp() {
        val m = HeardDays(Period(month.atDay(1), 31), listOf(moment(1, 8, 10.0, 4.0), moment(1, 20, 0.0, .25), moment(1, 20, 5.0, .25, 2), moment(31, 23, 58.0, 2.0)))
        assertEquals(listOf(0, 0, 0, 30), m.spans.map { m.dayOf(it.at) })
        assertEquals(490f, m.minuteOf(m.spans[0].at), .01f); assertEquals(4f, m.lengthOf(m.spans[0]), .01f)
        assertEquals(listOf(5, 2), listOf(m.total[0], m.total[30]))
    }

    @Test fun theMostUnusualThingIsSaid() {
        assertNull(HeardDays(Period(month.atDay(1), 31), listOf(moment(1, 8, 0.0, 5.0))).mark())
        val plain = listOf(moment(2, 8, 0.0, 30.0, 1), moment(4, 8, 0.0, 50.0, 2))
        assertEquals(Mark.Longest(3, 50), HeardDays(Period(month.atDay(1), 31), plain).mark())
        assertEquals(Mark.Row(20, 14), HeardDays(Period(month.atDay(1), 31), plain + (8..21).map { moment(it, 18, 0.0, 10.0, it.toLong()) }).mark())
        assertEquals(200, (HeardDays(Period(month.atDay(1), 31), plain + (0..3).map { moment(9, 12 + it, 0.0, 50.0 + if (it < 3) 10 else 0, it.toLong()) }.dropLast(1) + moment(9, 15, 0.0, 20.0, 5)).mark() as Mark.OnEnd).minutes)
        assertEquals(Mark.Late(9, 192f), HeardDays(Period(month.atDay(1), 31), plain + moment(10, 3, 0.0, 12.0, 3)).mark())
        assertEquals(9, (HeardDays(Period(month.atDay(1), 31), plain + (0..8).map { moment(9, 12, it * 5.0, 4.0, if (it % 2 == 0) 3 else 3) } + moment(10, 3, 0.0, 12.0, 4)).mark() as Mark.Again).times)
    }

    @Test fun aWeekIsFromMondayAndNeedsLessToBeUnusual() {
        val now = LocalDate.of(2026, 12, 30); val last = Period.seven(now, now); assertEquals(LocalDate.of(2026, 12, 24) to now, last.from to last.day(6))
        assertEquals(last, Period.seven(last.from, now)); assertEquals(last.move(-1), Period.seven(last.from.minusDays(1), now)); assertEquals(last, Period.seven(last.move(-1).move(1).from, now))
        val w = Period.week(LocalDate.of(2027, 1, 1)); assertEquals(LocalDate.of(2026, 12, 28) to 7, w.from to w.days)
        assertEquals(w, Period.week(w.day(6))); assertEquals(LocalDate.of(2026, 12, 21), w.move(-1).from); assertEquals(7, w.move(-1).days)
        assertEquals(listOf("12 月 28 日 – 1 月 3 日", "2026 年 12 月 21 日 – 27 日"), listOf(periodText(w), periodText(w.move(-1), year = true)))
        val days = HeardDays(w, (0..5).map { moment(29, 12, it * 5.0, 4.0, 3) } + moment(27, 12, 0.0, 9.0) + moment(30, 1, 40.0, 5.0))
        assertEquals(listOf(0, 24, 5, 0, 0, 0, 0), days.total.toList())
        assertEquals(6, (days.mark() as Mark.Again).times)
        assertEquals(Mark.Row(6, 7), HeardDays(w, (28..34).map { moment(it, 12, 0.0, 9.0, it.toLong()) }).mark())
    }

    @Test fun versionsOfOneSongAreOne() {
        val l = listOf(song("雾中慢车", "甲", 10, plays = 2), song("雾中慢车 (Live)", "甲", 30, plays = 5), song("雾中慢车（伴奏）", "甲", 1), song("雾中慢车", "乙", 20), song("(Live)", "甲", 3)).united().map { it.song }
        assertEquals(listOf("雾中慢车 (Live)" to 41, "雾中慢车" to 20, "(Live)" to 3), l.map { it.track.name to (it.ms / 60_000).toInt() })
        assertEquals(8, l[0].plays)
    }

    @Test fun theArtistsComeInThreeKinds() {
        val c = company(listOf(song("a", "常在", 60), song("b", "新人", 50), song("c", "旧友", 40), song("d", "路过", 2)),
            listOf(song("a", "常在", 9)), listOf(song("a", "常在", 9)), listOf(song("c", "旧友", 9)))!!
        assertEquals(listOf(listOf("常在"), listOf("新人"), listOf("旧友")), listOf(c.steady, c.new, c.back))
        assertNull(company(listOf(song("a", "常在", 60)), emptyList(), emptyList(), emptyList()))
    }

    @Test fun monthsAndYearsAreWholeOnes() {
        val now = LocalDate.of(2027, 1, 2); val m = Period.of(Reach.MONTH, LocalDate.of(2028, 2, 9), now); assertEquals(LocalDate.of(2028, 2, 1) to 29, m.from to m.days)
        assertEquals(Period.month(LocalDate.of(2028, 1, 31)), m.move(-1)); assertEquals(m, m.move(-3).move(3)); assertEquals("2028 年 2 月", periodText(m))
        val y = Period.of(Reach.YEAR, now, now); assertEquals(365, y.days); assertEquals(Period.year(LocalDate.of(2024, 7, 1)), y.move(-3)); assertEquals(366, y.move(-3).days); assertEquals("2027 年", periodText(y))
        assertEquals(listOf(0..30, 31..58, 334..364), y.months().let { listOf(it[0], it[1], it[11]) }); assertEquals(31..59, y.move(1).months()[1])
        assertEquals(Period.seven(now, now), Period.of(Reach.WEEK, now, now))
    }

    @Test fun aYearHasATrackForEachMonthAndAHoleForEachDay() {
        val y = Period.year(LocalDate.of(2026, 5, 5)); fun day(month: Int, day: Int, minutes: Double, track: Long = 1) = ListenedMoment(LocalDate.of(2026, month, day).toEpochDay() * 24 * HOUR_MS + 10 * HOUR_MS, (minutes * 60_000).toLong(), track, true)
        val p = HeardDays(y, listOf(day(1, 1, 5.0), day(1, 31, 40.0, 2), day(3, 9, 70.0), day(12, 31, 130.0)) + (1..12).map { day(6, it, 30.0) }).punched()
        assertEquals(12, p.days.size); assertEquals(31, p.rows)
        assertEquals(listOf(Punch(0, 1, 0, 1), Punch(30, 1, 0, 3)), p.days[0]); assertEquals(listOf(Punch(8, 1, 0, 4)), p.days[2]); assertEquals(listOf(Punch(30, 1, 0, 4)), p.days[11]); assertTrue(p.days[1].isEmpty())
        assertEquals(listOf(2L, null, 1L), p.most.take(3))
        // with two hours every day usual, the same ten minutes to an hour are little
        val much = HeardDays(y, (0 until 200).map { val d = LocalDate.of(2026, 1, 1).plusDays(it.toLong()); day(d.monthValue, d.dayOfMonth, 150.0 + it % 60) }).punched()
        assertEquals(setOf(3), much.days.flatten().map { it.size }.toSet())
    }

    @Test fun anArtistHasAHoleForEveryFewDaysWithThem() {
        val today = LocalDate.of(2026, 12, 30); val week = Period.seven(today, today); val since = week.back()
        assertEquals(LocalDate.of(2026, 10, 8), since)
        val a = song("a", "常在", 60); val n = song("b", "新人", 50); val o = song("c", "旧友", 40); val day = 24 * ink.music.core.model.HOUR_MS
        fun at(s: ink.music.core.model.ListenedSong, d: Int) = ink.music.core.model.ListenedMoment((since.toEpochDay() + d) * day + 3_600_000, 600_000, s.track.id, true)
        val l = (0..83 step 3).map { at(a, it) } + listOf(80, 82).map { at(n, it) } + listOf(4, 5, 60, 81).map { at(o, it) }
        val r = artists(week, today, l, listOf(a, n, o), listOf(a, n, o), Company(listOf("常在"), listOf("新人"), listOf("旧友")))!!
        assertEquals(84, r.days); assertEquals(listOf(Bond.STEADY, Bond.NEW, Bond.BACK), r.list.map { it.bond })
        assertEquals(listOf((0..83 step 3).toList(), listOf(80, 82), listOf(4, 5, 60, 81)), r.list.map { it.on })
        assertEquals(listOf(12, 1, 3), r.list.map { h -> r.steps(h, 12).count { it } }); assertEquals(listOf(0, 8, 11), r.steps(r.list[2], 12).indices.filter { r.steps(r.list[2], 12)[it] })
        assertEquals(listOf(listOf(0..11), listOf(11..11), listOf(0..0, 8..8, 11..11)), r.list.map { r.runs(it, 12) })
        // a young record: from its first day, but never less than four weeks
        val young = artists(week, today, listOf(at(a, 70), at(a, 83)), listOf(a), listOf(a), null)!!
        assertEquals(28, young.days); assertEquals(Bond.MOST, young.list.single().bond); assertEquals(listOf(14, 27), young.list.single().on)
        assertNull(artists(week, today, emptyList(), emptyList(), emptyList(), null))
    }

    @Test fun aSongIsOneFromWhateverSource() {
        fun of(id: Long, name: String, artists: List<String>, minutes: Int, cover: String? = null, seconds: Int = 200) = ListenedSong(
            Track(id, name, artists.map { ArtistRef(1, it) }, AlbumRef(1, "", cover), seconds * 1000L, Fee.FREE, Quality.STANDARD, true, null), minutes * 60_000L, 1)
        val qq = QQ_ID_BASE + 7; val list = IMPORTED_ID_BASE + 7
        val l = listOf(of(7, "晴天 (feat. 乙)", listOf("甲", "乙"), 10), of(qq, "晴天", listOf("乙", "甲"), 5, "http://c"), of(-7, "晴天", listOf("未知歌手"), 3), of(list, "晴 天", listOf("甲 (Jia)"), 90),
            of(-8, "晴天", listOf("未知歌手"), 2, seconds = 90), of(8, "晴天", listOf("丙"), 1), of(9, "G.E.M. Song", listOf("G.E.M.邓紫棋"), 6), of(QQ_ID_BASE + 9, "G.E.M. song", listOf("G.E.M. 邓紫棋"), 6)).united()
        assertEquals(listOf(108L, 12L, 2L, 1L), l.map { it.song.ms / 60_000 })
        // named and played as the one heard most that is on a platform, with a cover from another
        assertEquals(listOf(7L, qq, -7L, list), l[0].all.map { it.id }); assertEquals(7L, l[0].song.track.id); assertEquals("http://c", l[0].song.track.album.coverUrl); assertEquals(4, l[0].song.plays)
        // a plugin gives all the artists as one name
        assertEquals(1, listOf(of(5, "千里之外", listOf("周某", "费某"), 9), of(MUSICFREE_ID_BASE + 5, "千里之外", listOf("周某/费某"), 9), of(KUGOU_ID_BASE + 5, "千里之外", listOf("周某、费某"), 9)).united().size)
        val m = listOf(7L, qq, -7L, list, 8L).mapIndexed { i, id -> ListenedMoment(i * 60_000L, 60_000, id, true) }.under(l)
        assertEquals(listOf(7L, 7L, 7L, 7L, 8L), m.map { it.trackId })
        // heard on after a change of source: still the same song on end
        assertEquals(1, HeardDays(Period(LocalDate.ofEpochDay(0), 7), m.take(4)).spans.size)
    }

    @Test fun anArtistIsOneFromWhateverSource() {
        fun of(id: Long, artist: Long, name: String, minutes: Int) = song("s$id", name, minutes, id).let { it.copy(track = it.track.copy(artists = listOf(ArtistRef(artist, name)))) }
        val now = listOf(of(IMPORTED_ID_BASE + 1, IMPORTED_ID_BASE + 2, "BTS (防弹少年团)", 50), of(KUGOU_ID_BASE + 1, KUGOU_ID_BASE, "BTS", 40), of(QQ_ID_BASE + 1, QQ_ID_BASE + 3, "bts", 30))
        val c = company(now, listOf(of(4, 5, "BTS", 9)), emptyList(), emptyList())!!
        assertEquals(listOf("BTS (防弹少年团)"), c.steady); assertTrue(c.new.isEmpty() && c.back.isEmpty())
        val today = LocalDate.of(2026, 12, 30); val a = artists(Period.seven(today, today), today, emptyList(), now, now, c)!!.list.single()
        assertEquals(120L, a.ms / 60_000); assertEquals(QQ_ID_BASE + 3, a.id)                    // the first of them that says who it is
    }

    @Test fun aPlaylistHasTheVersionsItsAccountCanTake() = kotlinx.coroutines.runBlocking {
        val fake = ink.music.core.testing.FakeBackend(latencyMs = 0); val asked = ArrayList<Pair<String, List<Long>>>()
        val lists = object : ink.music.core.contract.PlaylistRepository by fake.playlists {
            var gone = 0L
            override suspend fun create(name: String, private: Boolean) = fake.playlists.create(name, private).also { asked += "create" to emptyList() }
            override suspend fun addTracks(playlistId: Long, tracks: List<Track>): Outcome<Int> { val ids = tracks.map { it.id }; asked += "add" to ids; return if (gone in ids) Outcome.Failure(AppError.NotAvailable(Unavailable.REMOVED)) else Outcome.Success(ids.size) }
            override suspend fun delete(playlistId: Long): Outcome<Unit> { asked += "delete" to emptyList(); return Outcome.Success(Unit) }
        }
        val songs = listOf(song("a", "甲", 9, QQ_ID_BASE + 1), song("a", "甲", 5, 1), song("b", "乙", 4, 2), song("c", "丙", 3, -3)).united()
        assertEquals(1, (lists.saveAsList("x", songs, Platform.NETEASE) as Outcome.Success).value.second); assertEquals(listOf(1L, 2L), asked.last().second)
        asked.clear(); assertTrue(lists.saveAsList("x", songs.takeLast(1), Platform.NETEASE) is Outcome.Failure); assertTrue(asked.isEmpty())       // no empty list is left behind
        lists.gone = 2; assertTrue(lists.saveAsList("x", songs, Platform.NETEASE) is Outcome.Failure); assertEquals(listOf("create", "add", "delete"), asked.map { it.first })
        // the local account has room for all of them
        lists.gone = 0; asked.clear(); assertEquals(0, (lists.saveAsList("x", songs, Platform.LOCAL) as Outcome.Success).value.second); assertEquals(3, asked.last().second.size)
    }

    @Test fun theArtistOfASongOnThePhoneHasAPageAndOneOnlyInAListHasNone() {
        val today = LocalDate.of(2026, 12, 30); val week = Period.seven(today, today)
        fun page(id: Long, artist: Long) = artists(week, today, emptyList(), emptyList(), listOf(song("a", "某人", 60, id).let { it.copy(track = it.track.copy(artists = listOf(ArtistRef(artist, "某人")))) }), null)!!.list.single().id
        assertEquals(-7L, page(-5, -7)); assertEquals(7L, page(5, 7)); assertEquals(0L, page(IMPORTED_ID_BASE + 5, IMPORTED_ID_BASE + 7))
    }
}
