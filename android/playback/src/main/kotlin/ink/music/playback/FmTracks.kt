package ink.music.playback

import ink.music.core.model.*

/** Keep the recommendation order without adding unavailable or repeated tracks. */
internal fun freshFmTracks(batch: List<Track>, queuedIds: Set<Long>): List<Track> {
    val seen = queuedIds.toMutableSet()
    return batch.filter { it.playable && seen.add(it.id) }
}
