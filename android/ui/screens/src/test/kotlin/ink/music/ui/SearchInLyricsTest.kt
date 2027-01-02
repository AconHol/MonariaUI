package ink.music.ui

import android.os.SystemClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.core.testing.SampleData
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 搜索 → 歌词. */
@RunWith(RobolectricTestRunner::class)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w360dp-h900dp-mdpi")
class SearchInLyricsTest {
    private val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
    private val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics, fake.playback,
        fake.downloads, fake.settings, fake.comments, fake.local, fake.sources)

    private fun shown(words: String, line: String) = LyricWords(words).line(listOf(line))!!.excerpt().joinToString("") { (text, found) -> if (found) "[$text]" else text }.replace('\u00A0', ' ')

    @Test fun theWordsAreInSight() {
        assertEquals("[灯]火慢慢", shown("灯", "灯火慢慢")); assertEquals("一盏[灯火]", shown("灯火", "一盏灯火"))
        assertEquals("the [quiet river] runs", shown("quiet river", "the quiet river runs"))
        // a long line begins shortly before them, with a whole word
        assertEquals("…面才有要找的[那几个字]在这里", shown("那几个字", "这是一句特别特别长的歌词，写了很久很久，这一句的后面才有要找的那几个字在这里"))
        val english = "And all along the winding road we walked until the evening by the quiet river"
        assertEquals("…by the [quiet river]", shown("quiet river", english))
        // found at the beginning: nothing is cut away before them
        assertTrue(shown("And all", english).startsWith("[And all] along"))
    }

    @Test fun songsAreFoundByAPartOfALine() = onScreen(b, { val nav = remember { Nav() }; CompositionLocalProvider(LocalNav provides nav) { SearchPage(nav) } }) {
        pass(600)
        val line = SampleData.lyrics.lines.first { it.text.length >= 8 && it.text.all(Char::isLetter) }.text
        val words = line.substring(2, 6)
        val field = nodes().first { SemanticsActions.SetText in it.config }
        field.config[SemanticsActions.SetText].action!!(AnnotatedString(words)); pass(100)
        nodes().first { SemanticsActions.OnImeAction in it.config }.config[SemanticsActions.OnImeAction].action!!()
        until("no song is called that") { "没有找到“$words”" in shown() }
        press("歌词")
        until("found") { shown().count { it == words } >= 3 }
        assertTrue(shown().toString(), line.take(2) in shown() && line.drop(6) in shown())
        press(SampleData.tracks[1].name)
        until("plays") { fake.playback.state.value.context?.type == QueueContext.Type.SEARCH }
        assertTrue(fake.playback.state.value.queue.size >= 3)
        // and back: the songs by their names again
        press("单曲"); until("by name") { "没有找到“$words”" in shown() }
    }
}
