package ink.music.ui

import android.os.SystemClock
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.core.testing.SampleData
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 历史播放列表: what the player keeps when one list follows another, and going back to one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueHistoryTest {
    private val songs = SampleData.tracks
    private fun list(id: Long) = QueueContext(QueueContext.Type.PLAYLIST, id, "list $id")
    private val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
    private val player = fake.playback
    private fun titles() = player.history.value.map { it.context.title }
    init { player.history.value.forEach { player.forget(it.id) }; player.play(songs.take(6), 2, list(1)); player.history.value.forEach { player.forget(it.id) } }

    @Test fun goingBackToAListTakesItUpWhereItWasLeft() {
        player.seekTo(30_000)
        player.play(songs.takeLast(4), 0, list(2))
        val left = player.history.value.single()
        assertEquals(listOf(list(1), 6, songs[2]), listOf(left.context, left.count, left.track))
        player.resume(left.id)
        val now = player.state.value
        assertEquals(listOf(songs.take(6), 2, list(1)), listOf(now.queue, now.index, now.context))
        assertEquals(30_000L, now.positionMs)
        assertEquals("the one left for it is history now, itself no more", listOf("list 2"), titles())
    }

    @Test fun anotherSongOfTheSameListIsNoHistory() {
        player.play(songs.take(6), 4, list(1))
        assertEquals(emptyList<String>(), titles())
        player.play(songs.take(3), 0, list(2)); player.play(songs.take(6), 0, list(1)); player.play(songs.take(3), 0, list(2))
        assertEquals("there once", listOf("list 1"), titles())
    }

    @Test fun heartModeKeepsTheListItCameFromAndGivesItBack() {
        val heart = QueueContext(QueueContext.Type.HEART, 9, "心动模式")
        player.replaceQueue(listOf(songs[2]) + songs.takeLast(3), 0, heart)
        assertEquals(listOf("list 1"), titles())
        player.replaceQueue(songs.take(6), 2, list(1))
        assertEquals("playing again, and heart mode is no list to go back to", emptyList<String>(), titles())
    }
}
