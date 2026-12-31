package ink.music.playback

import androidx.media3.common.Player
import ink.music.core.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListenedTimeTest {
    private var now = 0L
    private var place = 0L; private var playing = false
    private var way = ListenedWay(Quality.LOSSLESS, AudioOrigin.ONLINE, OutputKind.SPEAKER, RepeatMode.ALL)
    private var list: QueueContext? = QueueContext(QueueContext.Type.ALBUM, 7, "an album")
    private val saved = LinkedHashMap<Long, ListenedStretch>()      // by beginning, as the database keeps them
    private val time = ListenedTime({ now }, object : ListenedTime.Clock {
        override fun utc() = 1_000_000 + now
        override fun offset(utc: Long) = 8 * HOUR_MS
    }, object : ListenedTime.Scene {
        override val position get() = place
        override val way get() = this@ListenedTimeTest.way
        override val list get() = this@ListenedTimeTest.list
    }) { saved[it.at] = it }
    private fun song(id: Long, ms: Long = 200_000) = Track(id, "s$id", emptyList(), AlbumRef(0, "", null), ms, Fee.FREE, Quality.LOSSLESS, true, null)
    private fun go(ms: Long) { now += ms; if (playing) place += ms }
    private fun pass(ms: Long) { repeat((ms / 2_500).toInt()) { go(2_500); time.tick() }; go(ms % 2_500) }
    private fun play(id: String, song: Track) { playing = true; time.update(id, song, true) }
    private fun pause(id: String, song: Track) { playing = false; time.update(id, song, false) }
    /** As the player does it: first the jump, then the transition, then what plays now. */
    private fun next(id: String, song: Track, reason: Int) { time.onJump(place); place = 0; time.onItemTransition(id, reason); play(id, song) }
    private val all get() = saved.values.toList()

    @Test fun pausesSplitTheTimeAndTheListenCountsOnce() {
        play("a", song(1)); pass(20_000); pause("a", song(1))
        pass(600_000)                                   // paused for ten minutes
        play("a", song(1)); pass(40_000); pause("a", song(1))
        play("a", song(1)); pass(50_000); time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf(20_000L, 40_000L, 50_000L), all.map { it.ms })
        assertEquals(listOf(false, true, false), all.map { it.counts })
        assertEquals(listOf(0L to 20_000L, 20_000L to 60_000L, 60_000L to 110_000L), all.map { it.from to it.to })
        assertEquals(setOf(1_000_000L), all.map { it.play }.toSet())        // one play, in world time
        assertEquals(1_000_000 + 8 * HOUR_MS, all[0].at)
        assertEquals(listOf(null, null, ListenedEnd.STOPPED), all.map { it.end })
    }

    @Test fun whatIsPlayingIsSavedAsItGoes() {
        play("a", song(1)); pass(65_000)
        assertEquals(60_000L, all.single().ms)          // saved every half minute, were the app to go now
        assertEquals(60_000L, all.single().to)
        assertEquals(true, all.single().counts)
        assertNull(all.single().end)
        time.finish(ListenedEnd.STOPPED)
        assertEquals(65_000L, all.single().ms)
        assertEquals(true, all.single().counts)
        assertEquals(ListenedEnd.STOPPED, all.single().end)
    }

    @Test fun howAPlayEnded() {
        play("a", song(1)); pass(200_000)
        next("a", song(1), Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT); pass(200_000)
        next("b", song(2), Player.MEDIA_ITEM_TRANSITION_REASON_AUTO); pass(5_000)
        next("c", song(3), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK); pass(5_000)
        next("d", song(4), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED); pass(5_000)
        time.onFailure(); pause("d", song(4)); next("e", song(5), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK); pass(5_000)
        time.onFailure(); pause("e", song(5)); play("e", song(5)); pass(195_000)                                  // it got over it
        time.onEnd(); pause("e", song(5)); time.finish(ListenedEnd.STOPPED)                                       // stayed at the end
        assertEquals(listOf(1L, 1L, 2L, 3L, 4L, 5L, 5L), all.map { it.track.id })
        assertEquals(listOf(true, true, false, false, false, false, true), all.map { it.counts })
        assertEquals(listOf(ListenedEnd.REPEATED, ListenedEnd.FINISHED, ListenedEnd.SKIPPED, ListenedEnd.CHANGED, ListenedEnd.FAILED, null, ListenedEnd.FINISHED), all.map { it.end })
        assertEquals(200_000L, all[0].to)
        assertEquals(6, all.map { it.play }.toSet().size)
    }

    @Test fun aPausedSongThatIsLeftWasSkipped() {
        play("a", song(1)); pass(10_000); pause("a", song(1)); pass(60_000)
        next("b", song(2), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertEquals(ListenedEnd.SKIPPED, all.single().end)
        assertEquals(10_000L, all.single().ms)
    }

    @Test fun draggingIsTheSamePlayElsewhereInTheSong() {
        play("a", song(1)); pass(10_000); time.onJump(place); place = 150_000; play("a", song(1)); pass(10_000); time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf(0L to 10_000L, 150_000L to 160_000L), all.map { it.from to it.to })
        assertEquals(1, all.map { it.play }.toSet().size)
    }

    @Test fun anotherWayOfListeningStartsAnotherStretch() {
        val phone = way; val buds = way.copy(output = OutputKind.BLUETOOTH); val fast = buds.copy(speed = 1.5f)
        play("a", song(1)); go(1_000); way = buds; time.tick(); pass(20_000)             // known a moment late: no stretch of its own
        way = fast; pass(20_000); time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf(buds, fast), all.map { it.way })
        assertEquals(41_000L, all.sumOf { it.ms })
        assertEquals(1, all.count { it.counts })
        assertEquals(false, phone in all.map { it.way })
    }

    @Test fun theListIsTheOneThePlayBeganIn() {
        val album = list; val other = QueueContext(QueueContext.Type.PLAYLIST, 8, "a list")
        play("a", song(1)); pass(40_000); list = other; pass(40_000)                     // the next queue is announced while this one plays
        next("b", song(2), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED); pass(5_000); time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf(album, other), all.map { it.list })
    }

    @Test fun changingTheQualityIsNotANewListen() {
        play("a", song(1)); pass(50_000); pause("a", song(1))
        time.onItemTransition("a", Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        play("a", song(1)); pass(50_000); time.finish(ListenedEnd.STOPPED)
        assertEquals(1, all.count { it.counts })
        assertEquals(1, all.map { it.play }.toSet().size)
    }

    @Test fun shortSongsCountAtHalf() {
        play("a", song(1, ms = 20_000)); pass(10_000); time.finish(ListenedEnd.STOPPED)
        assertEquals(true, all.single().counts)
        saved.clear()
        play("b", song(2)); now += 400; time.finish(ListenedEnd.STOPPED)
        assertEquals(0, saved.size)                      // passed over at once
    }
}
