package ink.music.playback

import androidx.media3.common.Player
import ink.music.core.model.ListenedEnd
import ink.music.core.model.ListenedStretch
import ink.music.core.model.ListenedWay
import ink.music.core.model.QueueContext
import ink.music.core.model.Track

/**
 * What is listened to, for the statistics kept on this phone (听歌时长). Separate from [ListeningTracker], whose plays
 * are for reports to a service: here every song counts, wherever it comes from.
 *
 * A stretch runs from play to pause, to a jump within the song, to the next song, or until the way of listening changes.
 * It is handed to [save] now and then while it runs, each time with the same beginning, and once more as it ends. The
 * last one of a play comes again with how the play ended.
 */
internal class ListenedTime(
    private val nowMs: () -> Long, private val clock: Clock, private val scene: Scene,
    private val saveEveryMs: Long = 30_000, private val save: (ListenedStretch) -> Unit,
) {
    /** The phone's clock: world time, and how much the local time is ahead of it. */
    interface Clock { fun utc(): Long; fun offset(utc: Long): Long }
    /** What plays now, and how. */
    interface Scene { val position: Long; val way: ListenedWay; val list: QueueContext? }

    private var mediaId: String? = null
    private var track: Track? = null
    private var play = 0L                 // this play: when it began (on the clock), the list it is from
    private var list: QueueContext? = null
    private var heardBefore = 0L          // of this play, in the stretches before this one
    private var counted = false           // this play has been counted, by a stretch before this one
    private var last: ListenedStretch? = null    // of this play, as it was handed over last
    private var failed = false; private var over = false
    private var since: Long? = null       // this stretch: when it began (monotonic), on the clock, in the song
    private var at = 0L; private var offset = 0L; private var from = 0L
    private var way = ListenedWay()
    private var savedAt = 0L

    fun onItemTransition(id: String?, reason: Int) {
        // a quality reload replaces the source but keeps the same queue entry
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && id == mediaId) return
        finish(when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> ListenedEnd.FINISHED
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> ListenedEnd.REPEATED
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> ListenedEnd.SKIPPED
            else -> ListenedEnd.CHANGED
        })
    }

    /** A jump away from [position], within the song or to another. After it comes [update]. */
    fun onJump(position: Long) = pause(position)

    /** It could not be played on; if it can after all, [update] says so. */
    fun onFailure() { failed = true }
    /** It stopped at the song's end, with no other song after it for now. */
    fun onEnd() { over = true }

    fun update(id: String?, song: Track?, playing: Boolean) {
        if (id != mediaId) finish(ListenedEnd.CHANGED)
        if (!playing) return pause()
        failed = false; over = false
        if (since == null && id != null && song != null) begin(id, song)
    }

    private fun begin(id: String, song: Track) {
        at = clock.utc(); offset = clock.offset(at)
        if (mediaId == null) { mediaId = id; track = song; play = at; list = scene.list }
        since = nowMs(); savedAt = nowMs(); from = scene.position; way = scene.way
    }

    /** The way of listening may have changed. */
    fun onWay() {
        val began = since ?: return; val id = mediaId ?: return; val song = track ?: return
        val now = scene.way
        if (now == way) return
        // (which output the music goes to is known a moment after it starts)
        if (nowMs() - began < SETTLE_MS) way = now else { pause(); begin(id, song) }
    }

    fun tick() {
        if (since == null) return
        onWay()
        if (nowMs() - savedAt < saveEveryMs) return
        savedAt = nowMs()
        put(scene.position)
    }

    fun finish(end: ListenedEnd) {
        val ended = if (failed) ListenedEnd.FAILED else if (over) ListenedEnd.FINISHED else end
        val before = last
        pause(end = ended)
        last?.takeIf { it === before }?.let { save(it.copy(end = ended)) }
        mediaId = null; track = null; list = null; heardBefore = 0; counted = false; last = null; failed = false; over = false
    }

    private fun pause(position: Long = if (since == null) 0 else scene.position, end: ListenedEnd? = null) {
        val began = since ?: return
        if (put(position, end)) counted = true
        heardBefore += nowMs() - began
        since = null
    }

    /** Whether the play counts now. */
    private fun put(position: Long, end: ListenedEnd? = null): Boolean {
        val began = since ?: return false; val song = track ?: return false
        val ms = nowMs() - began
        if (ms < SHORT_MS) return false
        val enough = if (song.durationMs > 0) minOf(ENOUGH_MS, song.durationMs / 2) else ENOUGH_MS
        val counts = !counted && heardBefore + ms >= enough
        last = ListenedStretch(at + offset, ms, song, counts, offset, play, from, position, way, list, end).also(save)
        return counts
    }

    private companion object { const val ENOUGH_MS = 30_000L; const val SHORT_MS = 1_000L; const val SETTLE_MS = 3_000L }
}
