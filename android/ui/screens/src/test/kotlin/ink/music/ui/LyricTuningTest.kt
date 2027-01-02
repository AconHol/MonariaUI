package ink.music.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.contract.offsetOf
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.core.testing.SampleData
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 歌词时间偏移 and 切换歌词. */
@RunWith(RobolectricTestRunner::class)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w360dp-h900dp-mdpi")
class LyricTuningTest {
    private val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
    private val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics, fake.playback,
        fake.downloads, fake.settings, fake.comments, fake.local, fake.sources)
    private val song = SampleData.tracks.first { it.id % 2 == 0L }

    private fun on(content: @Composable () -> Unit, test: TestScreen.() -> Unit) = onScreen(b, content, test)

    private fun playThenPause() {
        b.playback.play(listOf(song), 0, QueueContext(QueueContext.Type.CUSTOM, null, ""))
        if (b.playback.state.value.isPlaying) b.playback.toggle()
    }

    private fun offset() = b.lyrics.offsetOf(song.id)

    @Test fun keysMoveTheLyricsAndSeekingGoesAlong() {
        playThenPause()
        on({ Column { LyricTimingPanel(song) {} } }) {
            val line = SampleData.lyrics.lines[2]
            b.playback.seekTo(line.startMs + 100); until("the line there") { line.text in shown() }
            assertTrue("0 秒" in shown())
            // later: the line before is sung there now
            press("延后 0.5 秒"); until("the line before") { SampleData.lyrics.lines[1].text in shown() && line.text !in shown() }
            assertEquals(500L, offset()); assertTrue(shown().toString(), "延后 0.5 秒" in shown())
            press("提前 0.1 秒"); assertEquals(400L, offset())
            b.seekTo(line); pass(100)
            assertEquals(line.startMs + 400, b.playback.state.value.positionNow()); until("the line sought") { line.text in shown() }
            // held: it goes on, and lets go
            press("提前 0.5 秒") { offset() <= -2_600 }
            val now = offset(); Thread.sleep(400); pass(600); assertEquals(now, offset())
            press("延后 0.1 秒"); assertEquals("a tap after a hold is a tap", now + 100, offset())
            press("取消偏移"); assertEquals(0L, offset())
            assertEquals(0L, b.timeOf(LyricLine(0, 1, "", null)))
        }
    }

    @Test fun aNewOffsetIsSlidToAndAnotherSongHasItsOwn() {
        val pos = mutableLongStateOf(10_000); val state = mutableStateOf(1L to LyricTuning())
        val seen = mutableListOf<Long>()
        on({ val p by rememberLyricPosition(pos, state.value.first, state.value.second); seen += p }) {
            state.value = 1L to LyricTuning(1_000); pass(500)
            assertEquals(9_000L, seen.last()); assertTrue(seen.toString(), seen.size > 8 && seen.zipWithNext().all { (a, c) -> c <= a && a - c < 400 })
            seen.clear(); state.value = 2L to LyricTuning(-2_000); pass(500)
            assertEquals("at once", listOf(12_000L), seen.distinct())
            seen.clear(); state.value = 2L to LyricTuning(0, LyricChoice("a", "a", "a")); pass(500)
            assertEquals("other lyrics too", listOf(10_000L), seen.distinct())
        }
    }

    @Test fun lyricsAreChosenFromWhatIsFound() {
        playThenPause()
        val nav = Nav().apply { lyricTarget = song }
        fun choice() = b.lyrics.tunings.value[song.id]?.choice
        var followed: LyricLine? = null
        on({
            val st by b.playback.state.collectAsStateWithLifecycle()
            followed = currentLine(st)
            LyricPickPage(nav, Route.LyricPick(song.id))
        }) {
            until("everything found") { "5 条" in shown() }
            assertEquals(song.name + " " + song.artists.first().name, nodes().first { SemanticsActions.SetText in it.config }.config[SemanticsProperties.EditableText].text)
            runBlocking { b.lyrics.setOffset(song.id, 700) }
            // this one has none after all: said in its row, and nothing changes
            press("${fmt(song.durationMs)} · LX"); until("no lyrics there") { "这一条没有歌词" in shown().joinToString() }
            assertNull(choice()); assertEquals(700L, offset())
            val other = SampleData.lyricOptions(song)[1]
            val row = nodes().filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == other.song.name } }[1].boundsInRoot.center
            val now = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, row.x, row.y, 0)); pass(60)
            view.dispatchTouchEvent(MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, row.x, row.y, 0))
            until("the player has them") { followed?.text == other.lyrics!!.lines[0].text }
            assertEquals(other.id, choice()?.id); assertEquals("its own times", 0L, offset())
            press("自动选择"); until("automatic again") { followed?.text == SampleData.lyrics.lines[0].text }
            assertNull(choice())
            // asked again: no row goes away meanwhile
            fun rows() = shown().count { it.startsWith(song.name) && it.length < 12 }
            val all = rows(); press("搜索结果")
            nodes().first { SemanticsActions.OnImeAction in it.config }.config[SemanticsActions.OnImeAction].action!!()
            until("looking again") { "正在加载…" in shown() }
            until("found again") { assertEquals(all, rows()); "5 条" in shown() && "正在加载…" !in shown() }
            // other words
            nodes().first { SemanticsActions.SetText in it.config }.config[SemanticsActions.SetText].action!!(AnnotatedString("无")); pass(60)
            nodes().first { SemanticsActions.OnImeAction in it.config }.config[SemanticsActions.OnImeAction].action!!()
            until("nothing by those") { "没有找到" in shown() && "LX" !in shown().joinToString() }
        }
    }
}
