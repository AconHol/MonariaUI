package ink.music.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.SessionCommand
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.model.*
import ink.music.data.repo.BackendScope
import ink.music.data.repo.StoredTrack
import ink.music.data.repo.storageJson
import java.io.IOException
import java.util.UUID
import kotlin.random.Random
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

internal const val TRACK = "ink.track"
internal const val CONTEXT = "ink.context"
internal const val SLEEP_END = "ink.sleepEnd"
internal const val SLEEP_MODE = "ink.sleepMode"
internal const val LX_SOURCE = "ink.lxSource"
internal const val FROM_FILE = "ink.fromFile"
internal const val QUALITY = "ink.quality"
internal const val ERROR = "ink.error"
/** Items that failed to play in this queue (the player skips them): their media ids. */
internal const val FAILED = "ink.failed"
internal const val QUEUE_REQUEST = "ink.queueRequest"
internal val startQueue = SessionCommand("ink.music.START_QUEUE", Bundle.EMPTY)
internal val requestFmNext = SessionCommand("ink.music.FM_NEXT", Bundle.EMPTY)
internal val setQueueContext = SessionCommand("ink.music.QUEUE_CONTEXT", Bundle.EMPTY)
internal val setSleepTimer = SessionCommand("ink.music.SLEEP_TIMER", Bundle.EMPTY)

internal data class QueueStart(val items: List<MediaItem>, val index: Int, val context: SavedContext, val positionMs: Long = C.TIME_UNSET)

/** The controller and service share a process. Only the request ID goes through the session command. */
@Singleton
internal class QueueRequests @Inject constructor() {
    private val nextId = java.util.concurrent.atomic.AtomicLong()
    private val pending = java.util.concurrent.ConcurrentHashMap<Long, QueueStart>()

    fun put(request: QueueStart): Long = nextId.incrementAndGet().also { pending[it] = request }
    fun take(id: Long): QueueStart? = pending.remove(id)
}

internal data class BufferSample(val mediaId: String, val bufferedMs: Long)

// ExoPlayer and the in-app controller run in the same process.
@Singleton
internal class PlaybackBuffer @Inject constructor() {
    private val samples = MutableStateFlow<BufferSample?>(null)
    val state = samples.asStateFlow()

    fun sample(player: Player) {
        samples.value = player.currentMediaItem?.let { BufferSample(it.mediaId, player.bufferedPosition.coerceAtLeast(0)) }
    }

    fun clear() {
        samples.value = null
    }
}

internal fun Track.mediaItem(id: String = UUID.randomUUID().toString()): MediaItem {
    val json = storageJson.encodeToString(StoredTrack(this))
    TrackMemo.put(id, json, this)
    // The song's details ride in the request metadata, which stays between the app's controller and its session. In
    // the media metadata's extras they went out with every item of the queue to the system's media session (and to
    // whatever watches it): a long playlist was several hundred kilobytes over binder on the main thread at every new
    // queue, and past the binder buffer the system dropped it ("only received 70 of 200").
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri("ink://track/${this.id}")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(name).setArtist(artistText).setAlbumTitle(album.name)
            .setArtworkUri(album.coverUrl?.let { if ("{size}" in it) it.sized(512) else it }?.let(Uri::parse)).setIsPlayable(playable)
            .build())
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setExtras(Bundle().apply { putString(TRACK, json) }).build())
        .build()
}

internal fun MediaItem.track(): Track? {
    val json = requestMetadata.extras?.getString(TRACK) ?: mediaMetadata.extras?.getString(TRACK) ?: return null
    TrackMemo.get(mediaId, json)?.let { return it }
    return decode<StoredTrack>(json)?.model()?.also { TrackMemo.put(mediaId, json, it) }
}

/**
 * Tracks already decoded from (or encoded into) a media item, by media id, with the text they came from: the queue is
 * read back from its items on every player event, in the controller and in the service (same process), and decoding
 * every song of a long playlist each time (several times per tap, on the main thread) froze the screen for half a
 * second. The text is compared, so an item whose song was replaced under the same id is decoded again.
 */
internal object TrackMemo {
    private class Entry(val json: String, val track: Track)
    private val map = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    fun put(id: String, json: String, track: Track) { if (map.size > 20_000) map.clear(); map[id] = Entry(json, track) }
    fun get(id: String, json: String): Track? = map[id]?.takeIf { it.json == json }?.track
}

@Serializable
internal data class SavedContext(val type: QueueContext.Type, val id: Long?, val title: String) {
    constructor(value: QueueContext) : this(value.type, value.id, value.title)
    fun model() = QueueContext(type, id, title)
}

@Serializable
internal data class SavedQueue(
    val items: List<StoredTrack>, val index: Int, val positionMs: Long,
    val context: SavedContext?, val repeat: RepeatMode, val fmOwnerId: Long? = null,
)

internal inline fun <reified T> decode(raw: String?): T? = try {
    raw?.let { storageJson.decodeFromString<T>(it) }
} catch (_: IllegalArgumentException) {
    null
}

internal fun Player.repeat(): RepeatMode = when {
    shuffleModeEnabled -> RepeatMode.SHUFFLE
    repeatMode == Player.REPEAT_MODE_ONE -> RepeatMode.ONE
    else -> RepeatMode.ALL
}

internal fun Player.setLoop(repeat: RepeatMode) {
    repeatMode = if (repeat == RepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_ALL
    shuffleModeEnabled = repeat == RepeatMode.SHUFFLE
}

internal fun emptyPlaybackState() = PlaybackState(
    emptyList(), -1, null, false, false, 0, SystemClock.elapsedRealtime(), 0f, 0, 0, RepeatMode.ALL, null, null, null,
)

private val Context.queuePreferences by preferencesDataStore("ink_playback")
// where in the queue playback is, kept apart: it changes every few seconds, the queue itself rarely (a long queue was
// encoded and written out whole every 2.5 s while music played)
private val Context.positionPreferences by preferencesDataStore("ink_playback_at")

@Singleton
internal class QueueStore @Inject constructor(
    @ApplicationContext context: Context, @BackendScope scope: CoroutineScope,
) {
    private val preferences = context.queuePreferences
    private val positions = context.positionPreferences
    private val pending = java.util.concurrent.ConcurrentHashMap<Long, SavedQueue>()
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val generations = mutableMapOf<Long, Long>()
    private val legacy = stringPreferencesKey("queue")

    init {
        scope.launch {
            for (write in writes) {
                while (true) {
                    try {
                        write()
                        break
                    } catch (_: IOException) {
                        delay(5_000)
                    }
                }
            }
        }
    }

    // Claim the pre-v16 queue once, for the account restored on the first launch after upgrading.
    suspend fun read(owner: Long): SavedQueue? = try {
        pending[owner] ?: readDisk(owner)
    } catch (_: IOException) {
        null
    }

    private suspend fun readDisk(owner: Long): SavedQueue? {
        val key = stringPreferencesKey("queue:$owner")
        val generation = longPreferencesKey("gen:$owner")
        val values = preferences.data.first()
        val old = values[legacy] != null && values[key] == null
        val queue = decode<SavedQueue>(values[if (old) legacy else key]) ?: return null
        val gen = values[if (old) longPreferencesKey("gen") else generation]
        val pos = positions.data.first()[stringPreferencesKey(if (old) "at" else "at:$owner")]
            ?.split(':')?.mapNotNull(String::toLongOrNull)
        val restored = if (pos?.size == 4 && pos[3] == gen && pos[0] == queue.index.toLong() &&
            pos[1] == queue.items.getOrNull(queue.index)?.id) queue.copy(positionMs = pos[2]) else queue
        if (old) preferences.edit {
            if (it.remove(legacy) != null && it[key] == null) it[key] = storageJson.encodeToString(restored)
            it.remove(longPreferencesKey("gen"))
        }
        return restored
    }

    // A single ordered writer keeps the final checkpoint for every account across rapid switches.
    fun save(owner: Long, queue: SavedQueue) {
        val generation = Random.nextLong()
        generations[owner] = generation
        pending[owner] = queue
        writes.trySend {
            val key = stringPreferencesKey("queue:$owner")
            preferences.edit { values ->
                if (queue.items.isEmpty()) values.remove(key)
                else values[key] = storageJson.encodeToString(queue)
                values[longPreferencesKey("gen:$owner")] = generation
            }
            pending.remove(owner, queue)
        }
    }

    fun savePosition(owner: Long, index: Int, trackId: Long, positionMs: Long) {
        val generation = generations[owner] ?: return
        writes.trySend {
            positions.edit { it[stringPreferencesKey("at:$owner")] = "$index:$trackId:$positionMs:$generation" }
        }
    }
}
