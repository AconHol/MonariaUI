package ink.music.core.model

/**
 * 听歌时长统计。只存在本机，所有账号合在一起。时间用听歌时手机上的本地时间（年月日时分照当时的时区），
 * 换了时区以后，过去的一天仍是当时的那一天。
 */
data class ListenedHour(
    /** 从 1970-01-01 00:00 起的第几个小时（本地时间）。 */
    val hour: Long,
    val ms: Long,
) {
    /** `LocalDate.toEpochDay()`。 */
    val day: Long get() = Math.floorDiv(hour, 24L)
    val hourOfDay: Int get() = Math.floorMod(hour, 24)
}

/** 一段时间里听过的一首歌。[plays]：听了半分钟以上（短歌为一半）的次数。 */
data class ListenedSong(val track: Track, val ms: Long, val plays: Int)

/** 连续听的一段，不跨整点。[at]：开始时的本地时间。[counts]：这一段里听够了一次。 */
data class ListenedMoment(val at: Long, val ms: Long, val trackId: Long, val counts: Boolean)

/**
 * 一次播放怎么结束的：放完，放完后单曲循环，切到队列里的另一首，换了别的列表，播放失败，应用退出或停止记录。
 * 名称写进数据库和备份，不能改。
 */
enum class ListenedEnd { FINISHED, REPEATED, SKIPPED, CHANGED, FAILED, STOPPED }

/** 声音从哪里来：在线播放、下载的文件、手机里的歌。名称写进数据库和备份，不能改。 */
enum class AudioOrigin { ONLINE, DOWNLOAD, LOCAL }

/** 用什么听，只分种类，不记设备名。名称写进数据库和备份，不能改。 */
enum class OutputKind { SPEAKER, WIRED, BLUETOOTH, USB, OTHER }

/** 听的方式。中途变了就另起一段。 */
data class ListenedWay(
    val quality: Quality? = null, val origin: AudioOrigin? = null, val output: OutputKind? = null,
    val repeat: RepeatMode? = null, val speed: Float = 1f,
)

/**
 * 连续播放的一段，中间没有暂停、拖动，[way] 也没有变。一次播放有一段或几段，[play] 相同。
 *
 * [at]：开始时的本地时间，比世界时间多 [offset]。[counts]：这一段里，这首歌听够了一次。
 * [play]：这次播放开始的世界时间。[from]、[to]：歌曲里的位置。[list]：从哪个列表放的。
 * [end]：这次播放怎么结束的，还没结束（或应用被系统中止）时为 null。
 */
data class ListenedStretch(
    val at: Long, val ms: Long, val track: Track, val counts: Boolean,
    val offset: Long = 0, val play: Long = at - offset, val from: Long = 0, val to: Long = from + ms,
    val way: ListenedWay = ListenedWay(), val list: QueueContext? = null, val end: ListenedEnd? = null,
) {
    /** 去掉开头的 [cut] 毫秒。 */
    fun after(cut: Long) = copy(at = at + cut, ms = ms - cut, from = from + (to - from) * cut / ms)

    /** 按整点切开，每一份都在一个小时以内。 */
    fun byHour(): List<ListenedStretch> {
        val parts = ArrayList<ListenedStretch>()
        var rest = this
        while (rest.ms > 0) {
            val first = minOf(rest.ms, (Math.floorDiv(rest.at, HOUR_MS) + 1) * HOUR_MS - rest.at)
            val next = rest.after(first)
            parts += rest.copy(ms = first, to = next.from, counts = counts && parts.isEmpty())
            rest = next
        }
        return parts
    }
}

const val HOUR_MS = 3_600_000L
