package ink.music.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.VibrationEffect
import ink.music.core.model.HOUR_MS
import ink.music.core.model.ListenedMoment
import java.time.LocalDate
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One paper with a track for each day: its holes, what the music box makes of them, and how the receipt is felt. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ListeningPunchTest {
    private val week = Period.seven(LocalDate.of(2026, 12, 30), LocalDate.of(2026, 12, 30))
    private fun moment(day: Int, minute: Double, minutes: Double, track: Long, counts: Boolean = true) =
        ListenedMoment(week.first * 24 * HOUR_MS + day * 24 * HOUR_MS + (minute * 60_000).toLong(), (minutes * 60_000).toLong(), track, counts)
    private fun of(l: List<ListenedMoment>) = HeardDays(week, l).punched()

    @Test fun oneSongOnEndIsOneLongHoleAndABreakLeavesARowBlank() {
        // half an hour of one song, twenty minutes of two others, an hour later ten of the first again
        val p = of((0 until 6).map { moment(1, 600 + it * 5.0, 5.0, 7) } + listOf(moment(1, 630.0, 10.0, 8), moment(1, 640.0, 10.0, 9), moment(1, 710.0, 10.0, 7)))
        assertEquals(10, p.step); assertEquals(7, p.rows)
        assertEquals(listOf(Punch(0, 3, 7), Punch(3, 1, 8), Punch(4, 1, 9), Punch(6, 1, 7)), p.days[1])
        assertEquals(7L, p.most[1]); assertNull(p.most[0]); assertTrue(p.days[0].isEmpty())
    }

    @Test fun aFewMinutesInPassingLeaveNoHoleUnlessTheyWereAll() {
        val p = of(listOf(moment(0, 600.0, 60.0, 1), moment(0, 800.0, 1.5, 2), moment(2, 500.0, 1.0, 3), moment(3, 500.0, .2, 3)))
        assertEquals(10, p.step); assertEquals(listOf(Punch(0, 6, 1)), p.days[0]); assertEquals(listOf(Punch(0, 1, 3)), p.days[2]); assertTrue(p.days[3].isEmpty())
        // with little heard all week a row is shorter
        assertEquals(5, of(listOf(moment(0, 600.0, 12.0, 1))).step)
        assertEquals(0, of(emptyList()).rows)
    }

    @Test fun aVeryLongDayStaysOnThePaper() {
        val p = of((0 until 140).map { moment(4, 300 + it * 4.0, 4.0, it % 9L) } + (0 until 9).map { moment(5, 60 + it * 120.0, 20.0, it.toLong()) } + moment(6, 600.0, 12.0, 1))
        assertTrue("${p.step} ${p.rows}", p.rows in 8..18 && p.step >= 30)
        for (d in p.days) assertTrue(d.zipWithNext().all { (a, b) -> b.row >= a.row + a.rows })
        assertEquals(1, p.days[6].size)
    }

    @Test fun aMonthIsWeeksUnderOneAnotherAndALongerDayALongerHole() {
        // July 2026 begins on a Wednesday
        val july = Period.month(LocalDate.of(2026, 7, 1)); fun at(d: Int, m: Double) = ListenedMoment((july.first + d - 1) * 24 * HOUR_MS + 600 * 60_000L, (m * 60_000).toLong(), d.toLong(), true)
        val p = HeardDays(july, (1..28).map { at(it, 20.0) } + at(31, 170.0)).punched()
        assertEquals(listOf(0..4, 5..11, 12..18, 19..25, 26..30), july.weeks()); assertEquals(7, p.days.size); assertEquals(29, p.rows)
        val wednesday = p.days[2]; assertEquals(listOf(0, 6, 12, 18), wednesday.map { it.row }); assertEquals(listOf(1, 8, 15, 22), wednesday.map { p.part(2, it.row) + 1 })
        assertEquals(listOf(6, 12, 18, 24), p.days[0].map { it.row }); assertEquals(5, p.days[4].last().rows); assertEquals(31, p.part(4, p.days[4].last().row) + 1)
        assertTrue(p.days.flatten().all { it.row % 6 + it.rows <= 5 })
        // on the foot of its week, not of the month
        assertEquals(listOf(4, 3, 0, 10), listOf(0, 1, 4, 6).map(p::stand)); assertEquals(5, p.most.size); assertEquals(31L, p.most[4])
    }

    @Test fun aDayOfAMonthIsOneHoleForEachTimeWithoutABreak() {
        val july = Period.month(LocalDate.of(2026, 7, 1)); fun at(d: Int, minute: Int, m: Double) = ListenedMoment((july.first + d - 1) * 24 * HOUR_MS + minute * 60_000L, (m * 60_000).toLong(), 1, true)
        // 80 minutes a day; on the 8th 20 and in the evening 80 at a stretch; on the 15th seven short times
        val p = HeardDays(july, (1..28).filter { it != 8 && it != 15 }.map { at(it, 600, 80.0) } + listOf(at(8, 480, 20.0), at(8, 1200, 80.0)) + (0 until 7).map { at(15, 300 + it * 90, 15.0) }).punched()
        assertEquals(20, p.step); val wednesday = p.days[2]
        assertEquals(listOf(Punch(6, 1, 0, 4), Punch(7, 4, 0, 4)), wednesday.filter { it.row in 6..11 })
        assertEquals(List(5) { Punch(12 + it, 1, 0, 4) }, wednesday.filter { it.row in 12..17 })
    }

    @Test fun aYearBeginsWithItsFirstMonthAndBigDaysInARowAreOneHole() {
        val year = Period.year(LocalDate.of(2026, 1, 1)); val june = LocalDate.of(2026, 6, 1).toEpochDay()
        fun at(d: Int, m: Double) = ListenedMoment((june + d) * 24 * HOUR_MS + 60_000L * 60, (m * 60_000).toLong(), 1, true)
        val p = HeardDays(year, listOf(0, 1, 2, 5).map { at(it, 90.0) } + (8..27).map { at(it, 5.0) } + at(70, 5.0)).punched()
        assertEquals(5, p.from); assertEquals(3, p.days.size); assertEquals(5, p.part(0, 3)); assertEquals(24, p.days[0].size)
        assertEquals(listOf(0 to 3, 5 to 1), p.joined[0].take(2).map { it.row to it.rows }); assertEquals(22, p.joined[0].size); assertTrue(p.days[1].isEmpty())
    }

    @Test fun theDaysSoundTogetherAndOneAloneHasANoteForEachSong() {
        val p = of((0 until 4).map { moment(0, it * 10.0, 10.0, 1) } + listOf(moment(4, 0.0, 10.0, 2), moment(4, 10.0, 10.0, 3), moment(4, 20.0, 10.0, 2)))
        val all = tune(p, -1)
        assertEquals(listOf(0, 0, 0, 0), all.filter { it.pitch == 0 }.map { it.pitch }); assertEquals(3, all.count { it.pitch == 4 }); assertEquals(listOf(false, true, true, true), all.filter { it.pitch == 0 }.map { it.again })
        assertEquals(4, all.map { it.at }.distinct().size); assertEquals(listOf(0, 1, 0), tune(p, 4).map { it.pitch }); assertTrue(tune(p, 2).isEmpty())
        val pcm = render(all); assertEquals(((all.last().at + 1.5f) * BOX_RATE).toInt() + 1, pcm.size)
        val peak = pcm.maxOf { abs(it.toInt()) }; assertTrue("$peak", peak in 19_000..20_000)
        assertTrue(abs(pcm.last().toInt()) < 400 && abs(pcm.first().toInt()) < 400); assertEquals(0, render(emptyList()).size)
    }

    @Test fun printIsFeltMoreThanBlankPaper() {
        val b = Bitmap.createBitmap(960, 1000, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(Color.WHITE); val ink = Paint().apply { color = Color.BLACK }
        c.drawRect(100f, 900f, 800f, 960f, ink); c.drawRect(100f, 520f, 300f, 560f, ink)
        // ten lines, the foot first
        assertEquals(listOf(2, 0, 0, 0, 1, 0, 0, 0, 0, 0), printed(b, 10).toList())
    }

    @Test fun aLineIsATickAndTheEndIsHeavier() {
        val ctx = RuntimeEnvironment.getApplication(); val motor = ctx.getSystemService(android.os.VibratorManager::class.java).defaultVibrator; val shadow = Shadows.shadowOf(motor)
        fun last() = shadow.primitiveSegmentsInPrimitiveEffects.map { it: Any -> it.javaClass.getField("id").get(it) as Int to it.javaClass.getField("scale").get(it) as Float }
        shadow.setHasVibrator(true); shadow.setSupportedPrimitives(listOf(VibrationEffect.Composition.PRIMITIVE_CLICK, VibrationEffect.Composition.PRIMITIVE_TICK, VibrationEffect.Composition.PRIMITIVE_THUD))
        val feel = PrinterFeel(ctx)
        feel.line(0); val soft = last().single(); feel.line(2); val firm = last().single()
        assertEquals(VibrationEffect.Composition.PRIMITIVE_TICK to VibrationEffect.Composition.PRIMITIVE_TICK, soft.first to firm.first); assertTrue(soft.second < firm.second)
        feel.tear(); assertEquals(listOf(VibrationEffect.Composition.PRIMITIVE_CLICK, VibrationEffect.Composition.PRIMITIVE_THUD), last().map { it.first })
        shadow.setHasVibrator(false); PrinterFeel(ctx).run { line(2); tear() }                        // no motor: nothing happens
    }
}
