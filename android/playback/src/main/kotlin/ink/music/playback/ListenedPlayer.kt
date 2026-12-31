package ink.music.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import ink.music.core.model.ListenedEnd

/** Tells [time] what [player] does. To be added before a listener that moves the player on itself, after an error say. */
internal class ListenedPlayer(private val player: Player, private val time: ListenedTime) : Player.Listener {
    /** Whether anything is recorded: 记录听歌时长. */
    var on = true
        set(value) {
            if (field == value) return
            if (field) time.finish(ListenedEnd.STOPPED)
            field = value
            look()
        }

    private fun look() { val item = player.currentMediaItem; time.update(item?.mediaId, item?.track(), on && player.isPlaying) }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        // (it comes before the transition, where there is one)
        if (reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT && reason != Player.DISCONTINUITY_REASON_INTERNAL &&
            reason != Player.DISCONTINUITY_REASON_SILENCE_SKIP) time.onJump(oldPosition.positionMs)
    }
    override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = time.onItemTransition(mediaItem?.mediaId, reason)
    override fun onPlaybackStateChanged(playbackState: Int) { if (playbackState == Player.STATE_ENDED) time.onEnd() }
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) time.onEnd()
    }
    override fun onPlayerError(error: PlaybackException) = time.onFailure()
    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)) look()
        if (events.containsAny(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) time.onWay()
    }
}
