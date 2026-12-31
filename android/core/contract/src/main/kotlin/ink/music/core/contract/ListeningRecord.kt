package ink.music.core.contract

import ink.music.core.model.ListenedHour
import ink.music.core.model.ListenedMoment
import ink.music.core.model.ListenedSong
import ink.music.core.model.Outcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** 本机的听歌时长统计，不联网，所有账号合在一起。日期都是 `LocalDate.toEpochDay()`，范围包含两端。 */
interface ListeningRecord {
    /** 每个小时听了多久，没听的小时不列出。 */
    fun hours(from: Long, to: Long): Flow<List<ListenedHour>>
    /** 听过的歌，听得最久的在前。 */
    fun songs(from: Long, to: Long): Flow<List<ListenedSong>>
    /** 每一段是什么时候听的，按时间排列。歌曲在 [songs] 里。 */
    fun moments(from: Long, to: Long): Flow<List<ListenedMoment>>
    suspend fun clear()
    suspend fun removeDay(day: Long)
    suspend fun removeSong(trackId: Long)
    /** [uri]：系统文件选择器给的地址。 */
    suspend fun export(uri: String): Outcome<Unit>
    /** 也接受本地账号的备份。只补上这里没有的记录，已有的不变。 */
    suspend fun restore(uri: String): Outcome<Unit>
}

object NoListeningRecord : ListeningRecord {
    override fun hours(from: Long, to: Long): Flow<List<ListenedHour>> = flowOf(emptyList())
    override fun songs(from: Long, to: Long): Flow<List<ListenedSong>> = flowOf(emptyList())
    override fun moments(from: Long, to: Long): Flow<List<ListenedMoment>> = flowOf(emptyList())
    override suspend fun clear() {}
    override suspend fun removeDay(day: Long) {}
    override suspend fun removeSong(trackId: Long) {}
    override suspend fun export(uri: String): Outcome<Unit> = Outcome.Success(Unit)
    override suspend fun restore(uri: String): Outcome<Unit> = Outcome.Success(Unit)
}
