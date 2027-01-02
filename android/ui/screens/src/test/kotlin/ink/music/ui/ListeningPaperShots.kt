package ink.music.ui

import android.graphics.Bitmap
import androidx.compose.runtime.remember
import com.github.takahirom.roborazzi.captureRoboImage
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.ui.theme.*
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The listening page and its receipt: a week, a month and a year on all three screens, and on wide ones. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h960dp-xhdpi")
class ListeningPaperShots {
    @Before fun now() { Counting = Dispatchers.Unconfined }
    @After fun later() { Counting = Dispatchers.Default }
    private fun shot(theme: ThemeId, reach: Reach, name: String = "listening", slip: Boolean = false, open: Boolean = false) {
        val fake = FakeBackend(clock = { android.os.SystemClock.elapsedRealtime() }, latencyMs = 0)
        runBlocking { fake.settings.update { AppSettings(theme = theme, language = AppLanguage.ZH, transition = Transition.NONE, eink = if (theme == ThemeId.A) EinkMode.AUTO else EinkMode.ON, einkFlash = false) } }
        fake.playback.toggle()
        val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics,
            fake.playback, fake.downloads, fake.settings, fake.comments, local = fake.local, sources = fake.sources, record = fake.record)
        captureRoboImage(System.getProperty("shots.dir") + "/${name}_${theme}_$reach.png") {
            InkMusicApp(b, entrance = false, nav = remember { Nav(listOf(Route.Library, Route.Listening)).also { it.reach = reach; if (open) it.slip = Period.of(reach, LocalDate.now(), LocalDate.now()) } })
        }
        if (!slip) return
        val now = Period.of(reach, LocalDate.now().minusDays(1), LocalDate.now())   // (nothing is heard yet early on the first day of a month)
        val app = RuntimeEnvironment.getApplication(); val ink = InkStyle.of(AppSettings(theme = theme)); val of = runBlocking { Slip.of(now, b.record.moments(now.first, now.last).first(), b.record.songs(now.first, now.last).first()) }
        val picture = if (theme == ThemeId.A) slipPicture(app, ink, of) else reportPicture(app, ink, of, sampleCoverBitmap(of.songs[0].track.album.coverUrl.orEmpty(), 256))
        java.io.File(System.getProperty("shots.dir"), (if (theme == ThemeId.A) "slip" else "report") + "_${theme}_$reach.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun a() = Reach.entries.forEach { shot(ThemeId.A, it, slip = true) }
    @Test fun c() = Reach.entries.forEach { shot(ThemeId.C, it, slip = true) }
    @Test fun d() = Reach.entries.forEach { shot(ThemeId.D, it, slip = true) }
    @Test fun opened() = ThemeId.entries.forEach { shot(it, Reach.WEEK, "open", open = true) }
    /** Long names, no cover, a first day with one song, and English. */
    @Test fun oddReports() {
        fun song(name: String, artist: String, minutes: Int, id: Long) = ListenedSong(Track(id, name, listOf(ArtistRef(id, artist)), AlbumRef(1, "", null), 200_000, Fee.FREE, Quality.EXHIGH, true, null), minutes * 60_000L, minutes / 3)
        val today = LocalDate.now(); val week = Period.of(Reach.WEEK, today, today); val year = Period.of(Reach.YEAR, today, today)
        val long = listOf(song("一首名字特别特别长长到两行也放不下的歌（现场版，和很多很多朋友一起）", "一个名字也很长的乐队 / 另一个名字很长的乐队 / 还有别人", 1230, 1), song("The Quick Brown Fox Jumps Over the Lazy Dog", "Someone", 70, 2), song("短", "甲", 2, 3))     // (the last one only begun)
        fun heard(p: Period, l: List<ListenedSong>) = l.flatMap { s -> (0 until (s.ms / 60_000 / 30 + 1)).map { ListenedMoment(p.first * 24 * HOUR_MS + it * 5 * HOUR_MS, minOf(s.ms, 30 * 60_000L), s.track.id, true) } }.filter { it.at / (24 * HOUR_MS) <= p.last }.sortedBy { it.at }
        try {
            for (theme in listOf(ThemeId.C, ThemeId.D)) listOf(Triple("long", year, long), Triple("one", week, long.takeLast(1)), Triple("english", week, long.drop(1))).forEach { (name, p, l) ->
                Lang.en = name == "english"
                val picture = reportPicture(RuntimeEnvironment.getApplication(), InkStyle.of(AppSettings(theme = theme)), Slip.of(p, heard(p, l), l), null)
                java.io.File(System.getProperty("shots.dir"), "odd_${theme}_$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        } finally { Lang.en = false }
    }
    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi") fun landscape() = ThemeId.entries.forEach { shot(it, Reach.WEEK, "land") }
    @Test @Config(sdk = [35], qualifiers = "w1032dp-h712dp-xhdpi") fun tablet() = ThemeId.entries.forEach { shot(it, Reach.MONTH, "tab") }
    @Test @Config(sdk = [35], qualifiers = "w820dp-h860dp-xhdpi") fun fold() = ThemeId.entries.forEach { shot(it, Reach.YEAR, "fold") }
}
