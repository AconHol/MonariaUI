package ink.music.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.SilenceMediaSource
import ink.music.core.model.*
import ink.music.core.testing.SampleData
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** The record of what a real player does, in the order it says so. Time stands still but for [run]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ListenedPlayerTest {
    /** It takes whatever comes; [broken] is a song that cannot be played on. */
    private inner class Ear : BaseRenderer(C.TRACK_TYPE_AUDIO) {
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        override fun getName() = "ear"
        override fun supportsFormat(format: Format) = RendererCapabilities.create(C.FORMAT_HANDLED)
        override fun isReady() = true
        override fun isEnded() = hasReadStreamToEnd()
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            if (broken) { broken = false; throw createRendererException(IllegalStateException(), null, PlaybackException.ERROR_CODE_DECODING_FAILED) }
            while (!hasReadStreamToEnd()) { buffer.clear(); if (readSource(formatHolder, buffer, 0) == C.RESULT_NOTHING_READ) return }
        }
    }
    private var broken = false

    private val saved = LinkedHashMap<Long, ListenedStretch>()
    private val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication(), RenderersFactory { _, _, _, _, _ -> arrayOf(Ear()) }).build()
    private val time = ListenedTime(android.os.SystemClock::elapsedRealtime, object : ListenedTime.Clock {
        override fun utc() = android.os.SystemClock.elapsedRealtime()
        override fun offset(utc: Long) = 0L
    }, object : ListenedTime.Scene {
        override val position get() = player.currentPosition
        override val way get() = ListenedWay(repeat = player.repeat(), speed = player.playbackParameters.speed)
        override val list get() = null
    }) { saved[it.at] = it }
    private val heard = ListenedPlayer(player, time).also(player::addListener)

    private fun source(name: String, ms: Long = 40_000) = SilenceMediaSource.Factory().setDurationUs(ms * 1000).createMediaSource()
        .also { it.updateMediaItem(item(name, ms)) }
    private fun item(name: String, ms: Long): MediaItem = SampleData.tracks[0].copy(id = name[0].code.toLong(), name = name, durationMs = ms).mediaItem(name)
        .buildUpon().setUri(android.net.Uri.EMPTY).build()
    private fun start(vararg names: String) { player.setMediaSources(names.map { source(it) }); player.setLoop(RepeatMode.ALL); player.prepare(); player.play(); run(20) }
    private fun run(ms: Long) {
        repeat((ms / 10).toInt()) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            shadowOf(player.playbackLooper).idle(); shadowOf(Looper.getMainLooper()).idle()
            if (it % 250 == 249) time.tick()
        }
    }
    /** Song, how it ended, and from where to where in seconds. */
    private val all get() = saved.values.map { "${it.track.name} ${it.end} ${"%.0f".format(it.from / 1000f)}-${"%.0f".format(it.to / 1000f)}" }

    @After fun end() = player.release()

    @Test fun playedOutLoopedAndPassedOver() {
        start("a", "b", "c")
        run(45_000)                                             // a to its end, b begun
        player.setLoop(RepeatMode.ONE); run(40_000)             // b again
        player.setLoop(RepeatMode.ALL); player.seekToNext(); run(5_000)
        player.setMediaSources(listOf(source("d"))); player.prepare(); run(5_000)
        player.pause(); run(60_000)
        time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf("a FINISHED 0-40", "b null 0-5", "b REPEATED 5-40", "b SKIPPED 0-5", "c CHANGED 0-5", "d STOPPED 0-5"), all)
        assertEquals(5, saved.values.map { it.play }.toSet().size)
        assertEquals(95.0, saved.values.sumOf { it.ms } / 1000.0, .5)
    }

    @Test fun draggedPausedAndFaster() {
        start("a", "b")
        run(10_000); player.seekTo(30_000); run(4_000)
        player.pause(); run(9_000); player.seekTo(2_000); player.play(); run(5_000)
        player.setPlaybackSpeed(2f); run(5_000)
        time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf("a null 0-10", "a null 30-34", "a null 2-7", "a STOPPED 7-17"), all)
        assertEquals(1, saved.values.map { it.play }.toSet().size)
        assertEquals(listOf(1f, 1f, 1f, 2f), saved.values.map { it.way.speed })
    }

    @Test fun aSongThatFailsWasNotPassedOver() {
        // as the service does it: on to the next one
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { player.seekToNext(); player.prepare() }
        })
        start("a", "b")
        run(5_000); broken = true; run(5_000)
        time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf("a FAILED 0-5", "b STOPPED 0-5"), all)
    }

    @Test fun nothingIsRecordedWhileItIsOff() {
        start("a", "b")
        run(5_000); heard.on = false; run(10_000); heard.on = true; run(5_000)
        time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf("a STOPPED 0-5", "a STOPPED 15-20"), all)
    }

    @Test fun stoppedAtTheEndByTheTimer() {
        start("a", "b")
        player.pauseAtEndOfMediaItems = true; run(45_000)
        time.finish(ListenedEnd.STOPPED)
        assertEquals(listOf("a FINISHED 0-40"), all)
    }
}
