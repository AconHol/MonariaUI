package ink.music.core.testing

import ink.music.core.model.*

/**
 * The same sample library as design/style-samples (songs, playlists, lyrics are made up): the songs of the sample
 * plugin "catalog", and the two playlists kept on this device.
 */
object SampleData {
    const val LIKED_ID = -100L
    private const val BASE = MUSICFREE_ID_BASE

    private val albumNames = listOf("低频天气", "夜航", "显影", "薄荷公路", "便利店", "纸飞机", "雨季", "气泡")
    private fun album(i: Int) = AlbumRef(BASE + 100L + i, albumNames[i], "sample://cover/$i")

    private data class Row(val name: String, val artist: String, val album: Int, val sec: Int, val flag: String? = null)
    private val rows = listOf(
        Row("海边的无线电", "北方信号", 0, 263, "SQ"), Row("雾中慢车", "灰度乐队", 1, 218), Row("玻璃纸", "林间合唱", 2, 241),
        Row("午后三点十分", "北方信号", 0, 199), Row("薄荷公路", "夏日短波", 3, 226, "SQ"), Row("夜班便利店", "二十四小时", 4, 247, "VIP"),
        Row("纸飞机降落", "黄色信号弹", 5, 188), Row("雨季来信", "林间合唱", 6, 274, "SQ"), Row("冬日显影", "周末暗房", 2, 305),
        Row("回声练习", "灰度乐队", 1, 232), Row("气泡水", "粉色噪音", 7, 201, "VIP"), Row("末班车以后", "二十四小时", 4, 239),
        Row("晴天预报", "夏日短波", 3, 212), Row("慢慢变好", "粉色噪音", 7, 256),
    )
    private val artistIds = rows.map { it.artist }.distinct().withIndex().associate { (i, n) -> n to BASE + 200L + i }

    fun trackId(index: Int) = BASE + 1000L + index

    private val sampleTranslations = mapOf("薄荷公路" to "Mint Road", "晴天预报" to "Sunny Forecast", "海边的无线电" to "Radio by the Sea", "气泡水" to "Sparkling Water")

    val tracks: List<Track> = rows.mapIndexed { i, r ->
        Track(
            id = trackId(i), name = r.name, artists = listOf(ArtistRef(artistIds.getValue(r.artist), r.artist)),
            album = album(r.album), durationMs = r.sec * 1000L,
            fee = if (r.flag == "VIP") Fee.VIP else Fee.FREE,
            maxQuality = if (r.flag == "SQ") Quality.LOSSLESS else Quality.EXHIGH,
            playable = true, unavailable = null,
            translation = sampleTranslations[r.name], ref = "catalog:$i",
            songQuality = if (r.flag == "SQ") Quality.HIRES else if (i % 4 == 3) Quality.EXHIGH else Quality.LOSSLESS,
        )
    }

    val me = UserProfile(LOCAL_ACCOUNT_ID, "本地账号", null, null, null, null, 0, 0, 0)

    val radar by lazy {
        listOf("私人雷达" to 2, "时光雷达" to 4, "乐迷雷达" to 1, "宝藏雷达" to 5, "新歌雷达" to 7, "神秘雷达" to 3).mapIndexed { i, (name, cover) ->
            summary(BASE + 7000L + i, name, cover, 30, PlaylistKind.NORMAL, by = "示例曲库", plays = 1_200_000L * (i + 3))
        }
    }

    fun summary(id: Long, name: String, cover: Int?, count: Int, kind: PlaylistKind, by: String = "本地账号",
                plays: Long = 0, desc: String? = null, mine: Boolean = false) =
        PlaylistSummary(id, name, cover?.let { "sample://cover/$it" }, by, "sample://cover/6", count, plays, desc, kind, mine, !mine)

    private fun pl(id: Long, name: String, by: String, cover: Int, idx: List<Int>, desc: String, plays: Long, mine: Boolean = false) =
        PlaylistDetail(summary(id, name, cover, idx.size, PlaylistKind.NORMAL, by, plays, desc, mine), idx.map { tracks[it] })

    val commute = pl(-101, "通勤路上", "本地账号", 3, listOf(4, 12, 6, 0, 3, 10, 13, 1), "地铁二号线，四十分钟刚好", 32_000, mine = true)
    private val night = pl(BASE + 12, "深夜便利店", "二十四小时", 4, listOf(5, 11, 1, 9, 7, 2), "灯一直亮着", 861_000)
    private val rain = pl(-102, "雨天慢歌", "本地账号", 6, listOf(7, 2, 8, 1, 13, 9), "适合发呆", 5408, mine = true)
    private val weekly = pl(BASE + 14, "独立新声 · 周榜", "示例曲库", 5, listOf(6, 4, 10, 0, 11, 12, 3, 5), "每周四更新", 12_030_000)
    private val summer = pl(BASE + 15, "夏天的气泡", "粉色噪音", 7, listOf(10, 13, 12, 4, 6), "冰块碰杯的声音", 227_000)
    private val lowfreq = pl(BASE + 16, "低频天气", "北方信号", 0, listOf(0, 3), "专辑 · 2025", 98_000)

    val allPlaylists = listOf(commute, night, rain, weekly, summer, lowfreq)
    val mine = listOf(commute.summary, rain.summary)
    val recommended = listOf(night, weekly, summer, lowfreq).map { it.summary }
    val daily = listOf(4, 10, 1, 7, 12, 5, 2, 13, 0, 9).map { tracks[it] }
    fun likedPlaylist(count: Int) = summary(LIKED_ID, "我喜欢的音乐", null, count, PlaylistKind.LIKED, mine = true)

    fun comments(sort: CommentSort): List<Comment> {
        val now = 1_795_600_000_000L
        val rows = listOf(
            Triple("北方的雾", "第一句就把我拉回了那年夏天的海边。", 8_431), Triple("夜航船长", "凌晨两点的地铁站，耳机里刚好放到这首。", 5_102),
            Triple("纸飞机", "副歌的鼓点像海浪一样一层一层推过来。", 2_877), Triple("便利店店员", "店里一直循环这张专辑，客人都问是谁唱的。", 1_204),
            Triple("晚风", "收音机的杂音做得太好了，像真的在调频。", 640), Triple("小林", "歌词写得好克制。", 87),
        )
        val list = rows.mapIndexed { i, (u, t, n) -> Comment(5000L + i, u, "sample://cover/${i % 8}", t, now - i * 3_600_000L * (i + 1), n, false, if (i == 3) "副歌的鼓点像海浪一样" else null) }
        return if (sort == CommentSort.HOT) list.sortedByDescending { it.likedCount } else list.sortedByDescending { it.timeMs }
    }

    private val lyricText = listOf(
        "调到没有人的频率", "海浪替我说完那一句", "灯塔一闪一闪", "像一条没回的消息", "把夜晚拧小一点", "让杂音落进耳机",
        "你在很远的地方", "也在听这片海吗", "信号慢慢变清楚", "我把名字留在噪声里", "天亮以前", "别关掉收音机",
    )

    /** English lines for the translation display (lyrics pages). */
    private val translationText = listOf(
        "Tuned to a frequency where no one is", "The waves finish that sentence for me", "The lighthouse blinks and blinks",
        "Like a message never answered", "Turning the night down a little", "Letting the static fall into my headphones",
        "You are somewhere far away", "Are you listening to this sea too", "The signal slowly comes clear",
        "I left my name in the noise", "Before the sky turns light", "Don't switch the radio off",
    )

    /** 9 s per line; words spread over the first 82% of the line, like the samples. */
    val lyrics: Lyrics = Lyrics(
        lines = lyricText.mapIndexed { i, text ->
            val start = i * 9000L
            val chars = text.toList()
            val step = (9000 * 0.82 / chars.size).toLong()
            LyricLine(start, 9000, text, chars.mapIndexed { k, c -> LyricWord(start + k * step, step, c.toString()) })
        },
        translation = lyricText.indices.map { i -> LyricLine(i * 9000L, 9000, translationText.getOrElse(i) { "" }, null) },
        credits = listOf("作词：示例", "作曲：示例"), isPureMusic = false,
    )

    /** The same lyrics after a 6 s intro, with a 10 s interlude after the third line (every other sample track): both have a count-in. */
    val lyricsWithIntro: Lyrics = lyrics.copy(
        lines = lyrics.lines.mapIndexed { i, l -> val by = later(i); l.copy(startMs = l.startMs + by, words = l.words?.map { it.copy(startMs = it.startMs + by) }) },
        translation = lyrics.translation?.mapIndexed { i, l -> l.copy(startMs = l.startMs + later(i)) },
    )
    private fun later(line: Int) = if (line < 3) 6_000L else 16_000L

    fun lyrics(trackId: Long) = if (trackId % 2L == 1L) lyricsWithIntro else lyrics

    /** 切换歌词: what is found for a song. One has other lines, one has no lyrics after all. */
    fun lyricOptions(track: Track): List<LyricOption> {
        fun row(id: Long, name: String, ms: Long, lyrics: Lyrics?, source: String = "LRCLIB") = LyricOption(source, track.copy(id = id, name = name, durationMs = ms), lyrics)
        val byLine = lyrics.copy(lines = lyrics.lines.map { it.copy(words = null) }, translation = null)
        val other = byLine.copy(lines = byLine.lines.mapIndexed { i, l -> l.copy(text = "另一版歌词的第 ${i + 1} 行") })
        return listOf(row(1, track.name, track.durationMs, lyrics), row(2, track.name, track.durationMs + 1_000, other), row(3, track.name, track.durationMs, null, "LX"),
            row(4, track.name + "（现场）", track.durationMs + 24_000, lyricsWithIntro), row(5, track.name, 0, byLine.copy(lines = byLine.lines.map { it.copy(startMs = 0) })))
    }

}
