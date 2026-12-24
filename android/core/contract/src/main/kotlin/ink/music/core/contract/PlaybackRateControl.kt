package ink.music.core.contract

import kotlinx.coroutines.flow.StateFlow

const val MIN_PLAYBACK_RATE = 0.25f
const val MAX_PLAYBACK_RATE = 4f

/** Optional playback capability. Unlike PlaybackState.speed, this stays at the selected tempo while paused or buffering. */
interface PlaybackRateControl {
    val playbackRate: StateFlow<Float>
    fun setPlaybackRate(rate: Float)
}

fun validPlaybackRate(rate: Float): Float? =
    rate.takeIf { it.isFinite() }?.coerceIn(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
