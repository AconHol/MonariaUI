package ink.music.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.PlaybackRateControl
import ink.music.core.contract.validPlaybackRate
import ink.music.core.model.*
import ink.music.data.repo.BackendScope
import ink.music.data.repo.decodeAppError
import ink.music.data.repo.storageJson
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Queues at least this long have their media items made off the main thread. */
private const val BUILD_OFF_MAIN = 40
/** How long the buttons wait for a new queue to come back from the service. */
private const val START_MS = 10_000L

@Singleton
@OptIn(UnstableApi::class)
internal class SessionPlaybackController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val buffer: PlaybackBuffer,
    private val auth: ink.music.core.contract.AuthRepository,
    private val sources: ink.music.core.contract.AudioSources,
    private val requests: QueueRequests,
    private val past: QueueHistory,
    @BackendScope scope: CoroutineScope,
) : PlaybackController, PlaybackRateControl {
    private val main = Handler(Looper.getMainLooper())
    private val ui = MutableStateFlow(emptyPlaybackState())
    override val state = ui.asStateFlow()
    private val selectedRate = MutableStateFlow(1f)
    override val playbackRate = selectedRate.asStateFlow()
    private var controller: MediaController? = null
    private var connecting = false
    private class StartingQueue(val firstId: String?, val size: Int, val fm: Boolean) { var acknowledged = false }
    private var starting: StartingQueue? = null

    init {
        main.post(::connect)
        scope.launch(Dispatchers.Main.immediate) {
            ui.map { it.current }.distinctUntilChanged().collectLatest { song ->
                if (song == null || !song.album.coverUrl.isNullOrBlank()) return@collectLatest
                val url = sources.picture(song) ?: return@collectLatest
                val now = ui.value
                if (now.current != song || now.queue !== shownQueue) return@collectLatest
                shownQueue = shownQueue.toMutableList().apply {
                    this[now.index] = song.copy(album = song.album.copy(coverUrl = url))
                }
                ui.value = now.copy(queue = shownQueue)
            }
        }
        scope.launch(Dispatchers.Main.immediate) {
            buffer.state.collect { sample ->
                if (sample != null && sample.mediaId == controller?.currentMediaItem?.mediaId) {
                    ui.value = ui.value.copy(bufferedMs = sample.bufferedMs)
                }
            }
        }
    }

    override fun play(queue: List<Track>, startIndex: Int, context: QueueContext) =
        withMediaItems(queue) { start(it, startIndex, context) }

    override val history get() = past.queues
    override fun forget(id: String) = past.forget(id)
    override fun resume(id: String) = commandAfter({
        past.read(id)?.takeIf { it.context != null }?.let { it to it.items.map { song -> song.model().mediaItem() } }
    }) { found ->
        val (queue, items) = found ?: return@commandAfter
        start(items, queue.index, queue.context!!.model(), queue.positionMs.coerceAtLeast(0))
    }

    private fun MediaController.start(items: List<MediaItem>, startIndex: Int, context: QueueContext, positionMs: Long = C.TIME_UNSET) {
        val id = requests.put(QueueStart(items, startIndex, SavedContext(context), positionMs))
        val queue = StartingQueue(items.firstOrNull()?.mediaId, items.size, context.type == QueueContext.Type.FM)
        starting = queue
        // Passing the items to MediaController.setMediaItems packed and unpacked every song on the UI thread.
        val result = sendCustomCommand(startQueue, Bundle().apply { putLong(QUEUE_REQUEST, id) })
        result.addListener({
            requests.take(id)
            if (starting === queue) {
                queue.acknowledged = runCatching { result.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                if (queue.acknowledged) finishStart(this)
                else {
                    starting = null
                    drain()
                }
            }
        }, Executor { main.post(it) })
        // (should the queue never come as it was sent, the buttons work again)
        main.postDelayed({ if (starting === queue) { starting = null; drain() } }, START_MS)
    }

    private fun finishStart(player: MediaController) {
        // A session command has no optimistic controller timeline. Give it time to catch up before a queued
        // skip, seek or toggle reads the controller's state.
        val queue = starting ?: return
        if (!queue.acknowledged || player.mediaItemCount < queue.size ||
            (!queue.fm && player.mediaItemCount != queue.size)) return
        if (queue.firstId != null && queue.firstId != player.getMediaItemAt(0).mediaId) return
        starting = null
        main.post(::drain)
    }

    override fun replaceQueue(queue: List<Track>, currentIndex: Int, context: QueueContext) = withMediaItems(queue) { items ->
        val same = currentIndex in queue.indices && mediaItemCount > 0 &&
            currentMediaItem?.track()?.id == queue[currentIndex].id
        if (!same) { start(items, currentIndex, context); return@withMediaItems }
        sendCustomCommand(setQueueContext, Bundle().apply { putString(CONTEXT, storageJson.encodeToString(SavedContext(context))) })
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            // a queue restored from the last session (or one that ended) is not prepared yet: swap the whole list in
            // one step at the same song and position (editing around an unprepared item could leave the old list)
            val at = currentPosition.coerceAtLeast(0)
            setMediaItems(items, currentIndex, at)
            if (playWhenReady) prepare()
            return@withMediaItems
        }
        // keep the playing item where it is and swap everything around it: no new source, no gap, same position
        val c = currentMediaItemIndex
        if (c + 1 < mediaItemCount) removeMediaItems(c + 1, mediaItemCount)
        if (c > 0) removeMediaItems(0, c)
        if (currentIndex > 0) addMediaItems(0, items.subList(0, currentIndex))
        if (currentIndex + 1 < items.size) addMediaItems(items.subList(currentIndex + 1, items.size))
    }

    override fun playNext(tracks: List<Track>) = withMediaItems(tracks) {
        addMediaItems(if (mediaItemCount == 0) 0 else (currentMediaItemIndex + 1).coerceAtMost(mediaItemCount), it)
    }

    override fun enqueue(tracks: List<Track>) = withMediaItems(tracks) { addMediaItems(it) }
    override fun skipTo(index: Int, resume: Boolean) = command {
        if (index in 0 until mediaItemCount) {
            seekToDefaultPosition(index)
            if (resume) goOn() else if (playbackState == Player.STATE_IDLE) prepare()
        }
    }

    override fun removeAt(index: Int) = command { if (index in 0 until mediaItemCount) removeMediaItem(index) }

    override fun move(from: Int, to: Int) = command {
        if (from in 0 until mediaItemCount && to in 0 until mediaItemCount) moveMediaItem(from, to)
    }

    override fun toggle() = command {
        if (playWhenReady) pause() else if (mediaItemCount > 0) {
            if (playbackState == Player.STATE_IDLE) prepare()
            if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
            play()
        }
    }

    override fun next() = command {
        if (hasNextMediaItem()) {
            seekToNextMediaItem()
            goOn()
        } else if (decode<SavedContext>(sessionExtras.getString(CONTEXT))?.type == QueueContext.Type.FM) {
            sendCustomCommand(requestFmNext, Bundle.EMPTY)
        }
    }

    override fun previous() = command {
        skipBack()
        if (mediaItemCount > 0) goOn()
    }

    override fun seekTo(positionMs: Long, resume: Boolean) = command {
        if (mediaItemCount == 0) return@command
        val at = positionMs.coerceAtLeast(0).let { if (duration >= 0) it.coerceAtMost(duration) else it }
        // a queue restored from the last session is not prepared until Play: its item does not count as seekable yet,
        // and the controller dropped a plain seek (the progress bar and the lyrics did nothing until Play was pressed).
        // A seek to the item itself is allowed then, and lands where the song will start
        if (playbackState == Player.STATE_IDLE || !isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) seekTo(currentMediaItemIndex, at)
        else seekTo(at)
        if (resume) goOn()
    }

    override fun setPlaybackRate(rate: Float) {
        val supported = validPlaybackRate(rate) ?: return
        command {
            // Set Sonic's tempo only; pitch stays at the original value.
            playbackParameters = PlaybackParameters(supported, 1f)
        }
    }

    override fun setRepeat(mode: RepeatMode) = command { setLoop(mode) }

    override fun reloadCurrent() = command {
        val item = currentMediaItem ?: return@command
        val index = currentMediaItemIndex
        val position = currentPosition
        // a replaced item gets a fresh source, which resolves the stream again with the current settings
        replaceMediaItem(index, item)
        seekTo(index, position)
        if (playbackState == Player.STATE_IDLE) prepare()
    }

    override fun setSleepTimer(minutes: Int?) = command {
        val end = minutes?.takeIf { it > 0 }?.let { SystemClock.elapsedRealtime() + it * 60_000L }
        sendCustomCommand(setSleepTimer, Bundle().apply { putLong(SLEEP_END, end ?: -1) })
    }

    override fun setSleepMode(on: Boolean) = command {
        sendCustomCommand(setSleepTimer, Bundle().apply { putLong(SLEEP_END, -1); putBoolean(SLEEP_MODE, on) })
    }

    // Commands run in the order they were given, on the main thread. One whose input is still being made elsewhere
    // ([commandAfter]) holds back those given after it until it is ready.
    private class Slot(var action: (MediaController.() -> Unit)?)
    private val slots = ArrayDeque<Slot>()
    private val builder = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "ink-queue").apply { isDaemon = true } }

    private fun command(action: MediaController.() -> Unit) {
        val owner = ownerId()
        main.post {
            slots.addLast(Slot { if (owner == ownerId()) action() })
            drain()
        }
    }

    private fun ownerId() = (auth.session.value as? Session.LoggedIn)?.profile?.id

    private fun withMediaItems(tracks: List<Track>, action: MediaController.(List<MediaItem>) -> Unit) {
        if (tracks.size < BUILD_OFF_MAIN) command { action(tracks.map { it.mediaItem() }) }
        else commandAfter({ tracks.map { it.mediaItem() } }, action)
    }

    /** [make] runs off the main thread; [action] then gets its result, in its turn among the other commands. */
    private fun <T> commandAfter(make: () -> T, action: MediaController.(T) -> Unit) {
        val owner = ownerId()
        main.post {
            val slot = Slot(null)
            slots.addLast(slot)
            builder.execute {
                val made = runCatching(make)
                main.post {
                    slot.action = { if (owner == ownerId()) made.onSuccess { action(it) } }
                    drain()
                }
            }
        }
    }

    private fun drain() {
        while (starting == null && slots.isNotEmpty()) {
            val action = slots.first().action ?: return
            val active = controller
            if (active == null || !active.isConnected) {
                connect()
                return
            }
            slots.removeFirst()
            active.action()
        }
    }

    private fun connect() {
        if (connecting || controller?.isConnected == true) return
        connecting = true
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).setListener(object : MediaController.Listener {
            override fun onExtrasChanged(controller: MediaController, extras: Bundle) = publish(controller, extras)
            override fun onDisconnected(controller: MediaController) {
                if (this@SessionPlaybackController.controller == controller) {
                    this@SessionPlaybackController.controller = null
                    starting = null
                    main.post(::drain)
                }
            }
        }).buildAsync()
        future.addListener({
            connecting = false
            val active = try {
                future.get()
            } catch (_: ExecutionException) {
                slots.clear()
                ui.value = ui.value.copy(error = AppError.Unknown(null))
                return@addListener
            }
            controller = active
            queueChanged = true
            active.addListener(object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) queueChanged = true
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                            Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAYBACK_STATE_CHANGED,
                            Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                            Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_PLAYER_ERROR)) publish(active)
                    if (events.contains(Player.EVENT_TIMELINE_CHANGED)) finishStart(active)
                }
            })
            publish(active)
            drain()
        }, Executor { main.post(it) })
    }

    // A seek, play/pause, or buffering keeps the queue as-is. A controller can also report a new timeline as a
    // playlist change when it only has updated source details, so keep the same list when the items match.
    private var queueChanged = true
    private var shownIds: List<String> = emptyList()
    private var shownQueue: List<Track> = emptyList()

    private fun publish(player: MediaController, extras: Bundle = player.sessionExtras) {
        selectedRate.value = player.playbackParameters.speed
        if (queueChanged) {
            val timeline = player.currentTimeline
            val window = Timeline.Window()
            val count = timeline.windowCount
            if (count != shownIds.size || shownIds.indices.any { timeline.getWindow(it, window).mediaItem.mediaId != shownIds[it] }) {
                val ids = ArrayList<String>(count)
                val tracks = ArrayList<Track>(count)
                for (i in 0 until count) {
                    val item = timeline.getWindow(i, window).mediaItem
                    ids.add(item.mediaId)
                    item.track()?.let(tracks::add)
                }
                shownIds = ids
                shownQueue = tracks
            }
            queueChanged = false
        }
        val queue = shownQueue
        val index = if (queue.isEmpty()) -1 else player.currentMediaItemIndex
        val duration = player.duration.takeIf { it >= 0 } ?: queue.getOrNull(index)?.durationMs ?: 0
        val bufferedMs = buffer.state.value?.takeIf { it.mediaId == player.currentMediaItem?.mediaId }?.bufferedMs
            ?: player.bufferedPosition.coerceAtLeast(0)
        // buffering after play is still playing as far as the screens go (the stream catching up is not a pause: the
        // play key used to flip to "play" for every stall); the position stands still meanwhile (speed 0 below)
        val buffering = player.playbackState == Player.STATE_BUFFERING
        ui.value = PlaybackState(queue, index, decode<SavedContext>(extras.getString(CONTEXT))?.model(),
            player.isPlaying || (buffering && player.playWhenReady), buffering,
            player.currentPosition.coerceAtLeast(0), SystemClock.elapsedRealtime(),
            if (player.isPlaying) player.playbackParameters.speed else 0f, duration, bufferedMs,
            player.repeat(), extras.getLong(SLEEP_END, -1).takeIf { it > 0 },
            Quality.entries.firstOrNull { it.name == extras.getString(QUALITY) }, decodeAppError(extras.getString(ERROR)),
            extras.getBoolean(SLEEP_MODE, false), upNext(player, index, queue, extras.getStringArray(FAILED)?.toSet().orEmpty()),
            lxSource = extras.getString(LX_SOURCE), fromFile = extras.getBoolean(FROM_FILE, false))
    }

    /**
     * What plays after the current item, in the player's own order: with shuffle on that is the shuffled order, which
     * the queue's list order says nothing about (the tablet's "up next" showed the songs after this one in the list).
     * Songs the player will skip are left out: those marked unplayable, and those that already failed in this queue
     * (no rights, VIP only): the player passes over them, so they are not "next".
     */
    private fun upNext(player: MediaController, index: Int, queue: List<Track>, failed: Set<String>): List<Int> {
        val timeline = player.currentTimeline
        if (index < 0 || timeline.isEmpty) return emptyList()
        val out = ArrayList<Int>()
        var i = index
        while (out.size < 60) {
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_ALL, player.shuffleModeEnabled)
            if (i == C.INDEX_UNSET || i == index) break
            if (player.getMediaItemAt(i).mediaId in failed) continue
            out += i
        }
        return out
    }
}
