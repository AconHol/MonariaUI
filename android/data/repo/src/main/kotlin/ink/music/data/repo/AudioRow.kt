package ink.music.data.repo

import ink.music.core.model.*
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One audio file: what MediaStore says of it, and [tags] once the file itself has been read. */
internal data class AudioRow(
    val id: Long, val uri: String, val path: String, val filename: String, val duration: Long,
    val title: String?, val album: String?, val albumId: Long, val artist: String?, val artistId: Long,
    val mime: String?, val bitrate: Long, val sampleRate: Long = 0, val bits: Int = 0,
    val albumArtist: String? = null, val composer: String? = null, val genre: String? = null, val year: Int = 0,
    val track: Int = 0, val disc: Int = 0, val size: Long = 0, val modified: Long = 0, val addedMs: Long = 0,
    val tags: StoredTags? = null,
) {
    private fun String?.known() = this?.trim()?.takeUnless { it.isEmpty() || it == "<unknown>" }
    private val base get() = filename.substringBeforeLast('.')
    private val rate get() = maxOf(sampleRate.toInt(), tags?.rate ?: 0)
    private val depth get() = maxOf(bits, tags?.bits ?: 0)

    /** A file without tags is often called "歌手 - 歌名" (MediaStore then gives the file's name as the title). */
    private fun named(): Pair<String?, String>? {
        if (artist.known() != null || !tags?.artists.isNullOrEmpty() || title.known().let { it != null && it != base }) return null
        val (left, right) = base.split(" - ", limit = 2).takeIf { it.size == 2 } ?: return null
        if (right.isBlank()) return null
        return left.trim().takeUnless { it.isEmpty() || it.all(Char::isDigit) } to right.trim()
    }

    fun model(): Track {
        val named = named()
        val quality = when {
            rate > 48000 || depth > 16 -> Quality.HIRES
            tags?.codec in losslessCodecs || filename.substringAfterLast('.').lowercase() in lossless || mime in losslessMime -> Quality.LOSSLESS
            bitrate >= 256_000 -> Quality.EXHIGH
            bitrate >= 160_000 -> Quality.HIGHER
            else -> Quality.STANDARD
        }
        // the file may name them one by one, where MediaStore has one text
        val names = tags?.artists?.takeIf { it.size > 1 } ?: splitArtists(artist.known() ?: tags?.artists?.firstOrNull() ?: named?.first.orEmpty())
        return Track(-id, named?.second ?: title.known()?.takeIf { it != base } ?: tags?.title ?: title.known() ?: base,
            names.ifEmpty { listOf("未知歌手") }.map { ArtistRef(artistId(it), it) },
            AlbumRef(-albumId.coerceAtLeast(1), album.known() ?: "未知专辑", "monaria-local://art/-$id"),
            duration, Fee.FREE, quality, true, null, ref = uri)
    }

    fun info() = LocalInfo(
        albumArtist = tags?.albumArtist ?: albumArtist.known(),
        disc = tags?.disc ?: disc.takeIf { it > 0 }, number = tags?.number ?: track.takeIf { it > 0 }, total = tags?.total,
        date = tags?.date ?: year.takeIf { it > 0 }?.toString(),
        genres = tags?.genres.orEmpty().ifEmpty { genresOf(listOfNotNull(genre.known())) },
        composer = tags?.composer ?: composer.known(), lyricist = tags?.lyricist, arranger = tags?.arranger,
        label = tags?.label, copyright = tags?.copyright, isrc = tags?.isrc, language = tags?.language, bpm = tags?.bpm, comment = tags?.comment,
        gain = tags?.gain?.let { ReplayGain(it.getOrNull(0), it.getOrNull(1), it.getOrNull(2), it.getOrNull(3)) },
        codec = tags?.codec ?: filename.substringAfterLast('.', "").uppercase().takeIf { it.length in 2..5 },
        sampleRate = rate, bits = depth, channels = tags?.channels ?: 0, bitrate = bitrate, sizeBytes = size,
        folder = path, fileName = filename, addedMs = addedMs,
    )

    fun matches(tree: String): Boolean = path == tree || path.startsWith("$tree/")
    /** The place of a lyric file of this song among the kinds there are (the ones with word times first), or null for another file. */
    fun lyricMatch(name: String): Int? = lyricKinds.indexOf(name.substringAfterLast('.', "").lowercase())
        .takeIf { it >= 0 && name.substringBeforeLast('.').equals(base, true) }
    fun lyricNames() = lyricKinds.map { "$base.$it" }

    companion object {
        private val lossless = setOf("flac", "alac", "wav", "ape", "aiff", "aif", "wv")
        private val losslessMime = setOf("audio/flac", "audio/x-flac", "audio/alac", "audio/raw", "audio/x-wav", "audio/wav")
        private val losslessCodecs = setOf("FLAC", "ALAC", "WAV", "AIFF", "APE", "WavPack")
        private val lyricKinds = listOf("ttml", "lys", "yrc", "qrc", "krc", "lyricsfile", "yaml", "ass", "spl", "elrc", "lrc", "lrcx", "txt")
    }
}

/** An artist has one id whatever other names stand beside it. Apart from the ids of MediaStore, which older lists still hold. */
internal const val LOCAL_ARTISTS = 1L shl 44
internal fun artistId(name: String): Long {
    var hash = -0x340d631b7bdddcdbL         // FNV-1a
    for (c in normalized(name)) hash = (hash xor c.code.toLong()) * 0x100000001b3L
    return -(LOCAL_ARTISTS + (hash and LOCAL_ARTISTS - 1))
}

private val artistBreak = Regex("""\s*[;；、\u0000]\s*|\s+/\s+|\s*//\s*|\s+(?:feat|ft|featuring)\.?\s+""", RegexOption.IGNORE_CASE)
private val featured = Regex("""\s*[(（\[](?:feat|ft|featuring)\.?\s+([^)）\]]+)[)）\]]""", RegexOption.IGNORE_CASE)
/** "A; B", "A / B", "A、B", "A feat. B", "甲/乙", but not "AC/DC", nor "Earth, Wind & Fire". */
internal fun splitArtists(text: String): List<String> = text.replace(featured, "; $1").split(artistBreak).flatMap { part ->
    val cells = part.split('/').map(String::trim)
    if (cells.size > 1 && cells.all { it.isNotEmpty() } && cells.any { it.length > 2 || it.any { c -> c.code > 0x2E80 } }) cells else listOf(part.trim())
}.filter { it.isNotEmpty() }.distinctBy(::normalized)

private val genreNumber = Regex("""^\(?\d+\)?""")
internal fun genresOf(values: List<String>) = values.flatMap { it.split(';', '；', '、') }
    .map { it.trim().replace(genreNumber, "").trim() }.filter { it.isNotEmpty() }.distinctBy(String::lowercase)

/** What is kept of a file's tags, so it is read once and not at every start. */
@Serializable
internal data class StoredTags(
    val title: String? = null, val artists: List<String> = emptyList(), val albumArtist: String? = null,
    val number: Int? = null, val total: Int? = null, val disc: Int? = null, val date: String? = null, val genres: List<String> = emptyList(),
    val composer: String? = null, val lyricist: String? = null, val arranger: String? = null, val label: String? = null,
    val copyright: String? = null, val isrc: String? = null, val language: String? = null, val bpm: Int? = null, val comment: String? = null,
    /** Track gain, track peak, album gain, album peak. */
    val gain: List<Float?>? = null,
    val codec: String? = null, val rate: Int = 0, val bits: Int = 0, val channels: Int = 0,
)

internal fun AudioTags.stored(): StoredTags {
    fun decimal(name: String) = first(name)?.trim()?.replace(',', '.')?.let { Regex("""^[+-]?\d+(?:\.\d+)?""").find(it)?.value?.toFloatOrNull() }
    // Opus counts from 5 dB lower, in 256ths
    fun r128(name: String) = first(name)?.toIntOrNull()?.let { it / 256f + 5f }
    val gain = listOf(decimal("TRACKGAIN") ?: r128("R128TRACK"), decimal("TRACKPEAK"), decimal("ALBUMGAIN") ?: r128("R128ALBUM"), decimal("ALBUMPEAK"))
    fun joined(name: String) = all(name).joinToString(" / ").ifEmpty { null }
    return StoredTags(
        title = first("TITLE"), artists = all("ARTISTS").ifEmpty { all("ARTIST") }, albumArtist = joined("ALBUMARTIST"),
        number = number("TRACK"), total = number("TRACK", 1) ?: number("TRACKS"), disc = number("DISC"),
        date = first("DATE")?.take(10)?.takeIf { it.take(4).toIntOrNull()?.let { y -> y > 0 } == true }, genres = genresOf(all("GENRE")),
        composer = joined("COMPOSER"), lyricist = joined("LYRICIST"), arranger = joined("ARRANGER"), label = joined("LABEL"),
        copyright = first("COPYRIGHT"), isrc = first("ISRC"), language = first("LANGUAGE"), bpm = decimal("BPM")?.toInt()?.takeIf { it > 0 },
        comment = first("COMMENT"), gain = gain.takeIf { it[0] != null || it[2] != null },
        codec = codec, rate = sampleRate, bits = bits, channels = channels,
    )
}

/** The tags read so far, by song. A file that has changed since is read again. */
internal class TagIndex(private val file: File) {
    @Serializable private data class Entry(val modified: Long, val size: Long, val tags: StoredTags)
    private val entries = ConcurrentHashMap<Long, Entry>()
    private var loaded = false

    @Synchronized fun load() {
        if (loaded) return
        loaded = true
        runCatching { entries.putAll(json.decodeFromString<Map<Long, Entry>>(file.readText())) }
    }
    fun of(row: AudioRow) = entries[row.id]?.takeIf { it.modified == row.modified && it.size == row.size }?.tags
    fun put(row: AudioRow, tags: StoredTags) { entries[row.id] = Entry(row.modified, row.size, tags) }

    /** Keeps only the songs that are still there. */
    @Synchronized fun save(present: Set<Long>) {
        entries.keys.retainAll(present)
        runCatching {
            val fresh = File(file.path + ".new")
            fresh.writeText(json.encodeToString(entries.toMap()))
            if (!fresh.renameTo(file)) fresh.delete()
        }
    }

    private companion object { val json = Json { ignoreUnknownKeys = true } }
}

internal fun List<AudioRow>.included(minSec: Int, excluded: Set<String>) =
    filter { row -> row.duration >= minSec * 1000L && excluded.none(row::matches) }.map(AudioRow::model).let { tracks ->
        // (by pinyin for Chinese titles)
        val alphabet = java.text.Collator.getInstance(java.util.Locale.CHINA)
        tracks.map { it to alphabet.getCollationKey(it.name) }.sortedBy { it.second }.map { it.first }
    }

/** The order of an album: its discs, their songs, and those without a number last. */
internal fun List<Track>.inAlbumOrder(info: (Long) -> LocalInfo?) = map { it to info(it.id) }
    .sortedWith(compareBy({ it.second?.disc ?: 1 }, { it.second?.number ?: Int.MAX_VALUE }, { it.first.name })).map { it.first }

/** The best of several texts: with the words' times, then with the lines', then any; the first of equals. */
internal fun bestLyrics(texts: List<String>, duration: Long): Lyrics? = texts.filter(String::isNotBlank).map { plainOrLrc(it, duration) }
    .maxByOrNull { l -> when { l.lines.any { it.words != null } -> 3; l.isPureMusic || l.lines.size > 1 || l.lines.any { it.startMs > 0 } -> 2; else -> 1 } }
