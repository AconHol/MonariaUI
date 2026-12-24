package ink.music.core.model

/**
 * How loud the music is right now and where its beat falls, for the 墨痕光团 background. The player feeds it the PCM
 * it is about to play ([feed], from its audio chain, ahead of the speaker); readers ask for the value due now ([read]).
 * Nothing is computed while no one wants it ([wanted]).
 */
object AudioPulse {
    private val lock = Any()
    @Volatile private var users = 0
    /** Something shows the pulse ([hold]); the player skips all work while nothing does. */
    val wanted get() = users > 0
    fun hold() { synchronized(lock) { users++ } }
    fun drop() { synchronized(lock) { if (users > 0) users-- } }
    private var lastAt = 0L
    private var lastLoud = 0f
    private var lastLow = 0f

    private const val N = 128
    private val due = LongArray(N)
    private val loud = FloatArray(N)
    private val low = FloatArray(N)
    private var head = 0
    private var count = 0
    private var nextDue = 0L

    /** Clears what is queued (a seek, a new song, a pause): the chain will start again from now. */
    fun reset() = synchronized(lock) { count = 0; nextDue = 0L; lastAt = 0L }

    /**
     * One block of audio measured: [rms] its loudness and [bass] the loudness of its low end (both 0..1), lasting
     * [durationNs]. [aheadNs] is how long the block waits in the output before it is heard.
     */
    fun feed(rms: Float, bass: Float, durationNs: Long, aheadNs: Long, nowNs: Long) = synchronized(lock) {
        // blocks arrive in bursts ahead of the speaker; each one is heard right after the one before it, unless the
        // chain fell behind (a pause, a stall): then it starts again a buffer ahead of now
        if (nextDue < nowNs + aheadNs / 4) nextDue = nowNs + aheadNs
        val i = (head + count) % N
        due[i] = nextDue; loud[i] = rms; low[i] = bass
        if (count < N) count++ else head = (head + 1) % N
        nextDue += durationNs
    }

    /**
     * The newest block heard by [nowNs]: (loudness, bass), or null when nothing has played in the last 0.3 s.
     * Any number of readers get the same answer.
     */
    fun read(nowNs: Long): Pair<Float, Float>? = synchronized(lock) {
        while (count > 0 && due[head] <= nowNs) { lastAt = due[head]; lastLoud = loud[head]; lastLow = low[head]; head = (head + 1) % N; count-- }
        if (lastAt == 0L || nowNs - lastAt > 300_000_000L) null else lastLoud to lastLow
    }
}
