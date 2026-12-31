package ink.music.playback

/**
 * Going on behind the places of a file that cannot be decoded, a little further with each failure. A song that fails
 * five times close together is given up.
 */
internal class DamagedPlaces {
    private var song: String? = null
    private var tries = 0
    private var last = 0L

    /** Where to go on after [song] (of [length] ms, 0: not known) failed at [at]; null to give it up, or with nothing left of it. */
    fun after(song: String, at: Long, length: Long): Long? {
        if (song != this.song || at !in last - NEAR..last + CALM) tries = 0
        if (tries == STEPS.size) return null
        val next = at + STEPS[tries++]
        this.song = song
        last = next
        return next.takeIf { length <= 0 || it < length - NEAR }
    }

    private companion object {
        const val NEAR = 1_000L
        const val CALM = 30_000L
        val STEPS = longArrayOf(500, 1_000, 2_000, 4_000, 8_000)
    }
}
