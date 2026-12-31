package ink.music.data.repo

import ink.music.core.model.*
import kotlinx.serialization.Serializable

/**
 * The listening record in a backup file. A year of it is tens of thousands of rows, so a play is one line of numbers;
 * songs, lists and ways of listening are written once and named by their place.
 *
 * A line of [plays]: `id song list end`, then for each of its stretches `at local ms counts start stop way`. [at] is
 * counted from the play's id, `local` is the clock's distance from world time in minutes; -1 for no list, `-` for no end.
 * A line of [hearts]: `at local track liked`.
 */
@Serializable
internal data class ListeningArchive(
    val songs: List<StoredTrack> = emptyList(), val lists: List<ArchivedList> = emptyList(), val ways: List<ArchivedWay> = emptyList(),
    val plays: List<String> = emptyList(), val hearts: List<String> = emptyList(),
)

@Serializable internal data class ArchivedList(val type: QueueContext.Type? = null, val id: Long? = null, val title: String = "")

/** (Names a later version may add are read as null.) */
@Serializable
internal data class ArchivedWay(
    val quality: Quality? = null, val origin: AudioOrigin? = null, val output: OutputKind? = null, val repeat: RepeatMode? = null, val speed: Float = 1f,
)

/** The file written from the listening page. A backup of the local account has the record under the same name. */
@Serializable internal class ListeningFile(val format: Int, val listening: ListeningArchive? = null)

internal class ListeningRows(
    val songs: List<ListenedTrack>, val plays: List<ListenedPlay>, val parts: List<ListenedPart>, val hearts: List<ListenedHeart>,
)

private const val MINUTE_MS = 60_000L
private inline fun <reified E : Enum<E>> named(name: String?): E? = name?.let { n -> enumValues<E>().find { it.name == n } }

internal fun archiveOf(songs: List<ListenedTrack>, plays: List<ListenedPlay>, parts: List<ListenedPart>, hearts: List<ListenedHeart>): ListeningArchive {
    val lists = LinkedHashMap<ArchivedList, Int>(); val ways = LinkedHashMap<ArchivedWay, Int>()
    val of = parts.groupBy { it.play }
    val readable = songs.mapNotNull { decodeStored<StoredTrack>(it.track)?.portable() }; val known = readable.mapTo(HashSet()) { it.id }
    val lines = plays.mapNotNull { p ->
        val own = of[p.id]?.takeIf { p.trackId in known } ?: return@mapNotNull null
        val list = if (p.listType == null) -1 else ArchivedList(named(p.listType), p.listId, p.listTitle.orEmpty()).let { lists.getOrPut(it) { lists.size } }
        buildString {
            append(p.id).append(' ').append(p.trackId).append(' ').append(list).append(' ').append(p.ended ?: "-")
            for (s in own) {
                val way = ArchivedWay(named(s.quality), named(s.origin), named(s.output), named(s.repeat), s.speed)
                for (n in longArrayOf(s.at - p.id, (s.local - s.at) / MINUTE_MS, s.ms, s.counts.toLong(), s.start, s.stop, ways.getOrPut(way) { ways.size }.toLong()))
                    append(' ').append(n)
            }
        }
    }
    return ListeningArchive(readable, lists.keys.toList(), ways.keys.toList(), lines,
        hearts.map { "${it.at} ${(it.local - it.at) / MINUTE_MS} ${it.trackId} ${if (it.liked) 1 else 0}" })
}

/** With some songs ([to], by the ids they have here) under other ids. */
internal fun ListeningArchive.named(to: Map<Long, StoredTrack>): ListeningArchive {
    if (to.all { (id, song) -> id == song.id }) return this
    fun String.with(place: Int) = split(' ').toMutableList().also { f -> f.getOrNull(place)?.toLongOrNull()?.let(to::get)?.let { f[place] = "${it.id}" } }.joinToString(" ")
    return copy(songs = songs.map { to[it.id] ?: it }.distinctBy { it.id }, plays = plays.map { it.with(1) }, hearts = hearts.map { it.with(2) })
}

/** The rows again. A file that does not hold together is refused as a whole. */
internal fun ListeningArchive.rows(): ListeningRows {
    val known = songs.mapTo(HashSet()) { it.id }
    val parts = ArrayList<ListenedPart>(plays.size + plays.size / 4)
    val rows = plays.map { line ->
        val f = line.split(' ')
        require(f.size > 4 && (f.size - 4) % 7 == 0)
        val id = f[0].toLong(); val song = f[1].toLong(); val list = f[2].toInt()
        require(id > 0 && song in known && list >= -1)
        for (i in 4 until f.size step 7) {
            val at = id + f[i].toLong(); val local = at + f[i + 1].toLong() * MINUTE_MS; val ms = f[i + 2].toLong(); val way = ways[f[i + 6].toInt()]
            require(at > 0 && Math.abs(local - at) <= 24 * HOUR_MS && ms in 1..HOUR_MS && way.speed > 0)
            parts += ListenedPart(at, local, id, ms, f[i + 3].toInt().also { require(it in 0..1) }, f[i + 4].toLong(), f[i + 5].toLong(),
                way.quality?.name, way.origin?.name, way.output?.name, way.repeat?.name, way.speed)
        }
        val from = if (list < 0) null else lists[list]
        ListenedPlay(id, song, from?.type?.name, from?.id, from?.title, named<ListenedEnd>(f[3])?.name)
    }
    return ListeningRows(songs.map { ListenedTrack(it.id, storageJson.encodeToString(it.portable())) }, rows, parts, hearts.map { line ->
        val f = line.split(' ').map(String::toLong)
        require(f.size == 4 && f[0] > 0 && Math.abs(f[1] * MINUTE_MS) <= 24 * HOUR_MS)
        ListenedHeart(f[0], f[0] + f[1] * MINUTE_MS, f[2], f[3] == 1L)
    })
}
