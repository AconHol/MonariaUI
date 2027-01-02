package ink.music.playback

import kotlinx.coroutines.flow.*

import android.app.PendingIntent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import ink.music.core.contract.AuthRepository
import ink.music.core.contract.DiscoverRepository
import ink.music.core.contract.LyricsRepository
import ink.music.core.contract.SettingsRepository
import ink.music.core.contract.offsetOf
import ink.music.core.contract.UserRepository
import ink.music.core.model.*
import ink.music.data.repo.encodeAppError
import ink.music.data.repo.LocalListeningHistory
import ink.music.data.repo.StoredTrack
import ink.music.data.repo.storageJson
import ink.music.playback.usb.UsbOutput
import ink.music.playback.usb.UsbRoute
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The commands that go to another song or place. */
private val MOVES = setOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_BACK)

@AndroidEntryPoint
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    @Inject internal lateinit var resolver: TrackResolver
    @Inject internal lateinit var queues: QueueStore
    @Inject internal lateinit var buffer: PlaybackBuffer
    @Inject internal lateinit var requests: QueueRequests
    @Inject internal lateinit var past: QueueHistory
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var user: UserRepository
    @Inject lateinit var history: LocalListeningHistory
    @Inject lateinit var record: ink.music.data.repo.LocalListeningRecord
    @Inject @ink.music.data.repo.BackendScope lateinit var backend: CoroutineScope
    @Inject lateinit var lyricsRepository: LyricsRepository
    @Inject lateinit var discover: DiscoverRepository
    @Inject lateinit var auth: AuthRepository
    @Inject lateinit var local: ink.music.core.contract.LocalLibrary
    @Inject lateinit var exclusive: ink.music.playback.usb.UsbExclusive

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var sessionPlayer: SessionArtworkPlayer
    private lateinit var session: MediaSession
    private lateinit var notification: PlaybackNotification
    private val notificationLikeLock = Mutex()
    private var context: SavedContext? = null
    private var fmOwnerId: Long? = null
    private var repeatBeforeFm: RepeatMode? = null
    private var fmJob: Job? = null
    private var fmRequestedAt: String? = null
    private var fmAdvanceFrom: String? = null
    private var fmQueueGeneration = 0L
    private var sleepEnd: Long? = null
    private var sleepJob: Job? = null
    private var error: AppError? = null
    private var hasQueueSnapshot = false
    private var queueOwner: Long? = null
    private var queueChanged = false
    private val resolvedVersions = mutableMapOf<String, SongVersion>()
    private val qualityByItem = mutableMapOf<String, Playing>()
    private val failedItems = mutableSetOf<String>()
    private var lastExtras = SessionInfo(null, null, null, null, false, emptySet())
    /** The song last noted as played: once each time it comes on, not each time it goes on after a pause. */
    private var noted: String? = null
    // (written one after the other, on the application's scope: the last stretch is saved as the service goes)
    private val stretches = Channel<ListenedStretch>(Channel.UNLIMITED)
    private val listened = ListenedTime(SystemClock::elapsedRealtime, object : ListenedTime.Clock {
        override fun utc() = System.currentTimeMillis()
        override fun offset(utc: Long) = java.util.TimeZone.getDefault().getOffset(utc).toLong()
    }, object : ListenedTime.Scene {
        override val position get() = player.currentPosition
        override val list get() = context?.model()
        override val way get() = listeningWay()
    }) { stretches.trySend(it); outputs.settle() }
    private lateinit var heard: ListenedPlayer
    private var bufferUpdatePending = false
    private lateinit var sleepDetector: SleepDetector
    private var closingAtEnd = false
    private lateinit var usb: UsbRoute
    private lateinit var outputs: OutputWatch
    private var persistent = false
    private val damaged = DamagedPlaces()
    private var withOthers = false
    private var notificationLyrics = false
    private var lyricTrack: Long? = null
    private var lyricOrder: List<LyricSource> = LyricSource.entries
    private var lyricLines: List<LyricLine> = emptyList()
    private var lyricChoice: LyricChoice? = null
    private var lyricJob: Job? = null
    private var lyricClock: Job? = null
    private lateinit var levels: Levelling

    override fun onCreate() {
        super.onCreate()
        val scout = LoudnessScout(this, scope, resolver::near, resolver::length, { id, whole -> near(id) && levels.wants(id, whole) }, { player.isLoading && player.totalBufferedDuration < 10_000 }) { id, loudness -> levels.found(id, loudness) }
        levels = Levelling(java.io.File(noBackupFilesDir, "loudness"), backend, scout::ask)
        val sources = TrackSourceFactory(resolver, scope) { item, audio ->
            val id = item.mediaId
            item.track()?.let { levels.about(id, it, audio) }
            scope.launch {
                if (audio.version == null) resolvedVersions.remove(id) else resolvedVersions[id] = audio.version
                qualityByItem[id] = Playing(audio.quality, audio.lxSource, audio.file)
                publish()
            }
        }
        val main = Handler(Looper.getMainLooper())
        val dac = UsbOutput({ from, event -> main.post { usb.on(from, event) } })
        player = ExoPlayer.Builder(this, PulseRenderersFactory(this, dac, levels, SystemRate(this) { settings.settings.value.speakerRate }), sources).setUseLazyPreparation(true).build().apply {
            setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, !settings.settings.value.playWithOthers)
            setHandleAudioBecomingNoisy(true)
            setLoop(RepeatMode.ALL)
        }
        notification = PlaybackNotification(this)
        notification.applySettings(settings.settings.value)
        setMediaNotificationProvider(notification)
        sessionPlayer = SessionArtworkPlayer(player)
        sessionPlayer.applySettings(settings.settings.value)
        usb = UsbRoute(this, player, dac, exclusive, { settings.settings.value.pauseOnUnplug }, { step -> sessionPlayer.setUsbVolume(step, usb) })
        outputs = OutputWatch(this, { usb.held }) { if (settings.settings.value.pauseOnUnplug && player.playWhenReady) player.pause() }
        outputs.start()
        val builder = MediaSession.Builder(this, sessionPlayer).setCallback(callback)
            .setBitmapLoader(sessionBitmapLoader(this, local))
            // Controllers interpolate from timestamped playback state. Skip background position broadcasts.
            .setPeriodicPositionUpdateEnabled(false)
            .setMediaButtonPreferences(notification.buttons(false, player.repeat()))
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            builder.setSessionActivity(PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE))
        }
        session = builder.build()
        heard = ListenedPlayer(player, listened).also(player::addListener)
        player.addListener(listener)
        scope.launch { exclusive.target.collect(usb::use) }
        scope.launch {
            val owner = LOCAL_ACCOUNT_ID
            queueOwner = owner
            past.open(owner)
            val saved = queues.read(owner)
            if (!queueChanged && saved != null && saved.items.isNotEmpty()) {
                val items = withContext(Dispatchers.Default) { saved.items.map { it.model().mediaItem() } }
                if (!queueChanged) {
                    context = saved.context
                    fmOwnerId = if (isFm()) saved.fmOwnerId else null
                    if (isFm()) {
                        repeatBeforeFm = saved.repeat
                        setSequentialFm()
                    } else player.setLoop(saved.repeat)
                    player.setMediaItems(items, saved.index.coerceIn(items.indices), saved.positionMs.coerceAtLeast(0))
                    publish()
                }
            }
            queueNeedsSave = true
            hasQueueSnapshot = true
            checkpoint()
        }
        // 睡眠: ~45 minutes without movement, then the same close as a countdown reaching zero, and the mode ends
        sleepDetector = SleepDetector(this, onVerdictChanged = ::publish) { autoClose(); publish() }
        backend.launch { for (stretch in stretches) record.save(stretch) }
        scope.launch { settings.settings.collect(::applySettings) }
        scope.launch { settings.covers.pictures.collect(sessionPlayer::setCovers) }
        scope.launch { lyricsRepository.tunings.collect { followLyric() } }
        scope.launch { user.likedIds.collect { updateMediaButtons() } }
        scope.launch { local.state.collect { state -> if (state is LocalState.Ready) levels.tags = state.info } }
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (bufferUpdatePending || player.isLoading || player.playbackState == Player.STATE_BUFFERING) {
                    bufferUpdatePending = false
                    buffer.sample(player)
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(2_500)
                if (player.isPlaying) {
                    checkpoint()
                    listened.tick()
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    /** 常驻通知: stay a foreground service while paused, so the notification can't be swiped away. */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        super.onUpdateNotification(session, startInForegroundRequired || (persistent && player.mediaItemCount > 0))
    }

    /** The current line for the notification and lock screen. At rest it changes only with the song or the place in it. */
    private fun followLyric() {
        lyricClock?.cancel()
        if (!notificationLyrics) {
            sessionPlayer.setLyric(null)
            return
        }
        lyricClock = scope.launch {
            do {
                delay(300)
                showLyric()
            } while (player.isPlaying)
        }
    }

    private fun showLyric() {
        val track = player.currentMediaItem?.track()
        if (track == null) {
            lyricJob?.cancel()
            lyricTrack = null
            lyricLines = emptyList()
            sessionPlayer.setLyric(null)
            return
        }
        val choice = lyricsRepository.tunings.value[track.id]?.choice
        if (track.id != lyricTrack || choice != lyricChoice) {
            // (other lyrics for the same song: the ones before stay until they are here)
            if (track.id != lyricTrack) {
                lyricLines = emptyList()
                sessionPlayer.setLyric(null)
            }
            lyricTrack = track.id
            lyricChoice = choice
            lyricJob?.cancel()
            lyricJob = scope.launch {
                lyricsRepository.cachedLyrics(track.id)?.let { lyricLines = it.value.lines }
                if (notificationLyrics) showLyric()
                (lyricsRepository.lyrics(track) as? Outcome.Success)?.let { lyricLines = it.value.lines }
                if (notificationLyrics) showLyric()
            }
        }
        val position = player.currentPosition - lyricsRepository.offsetOf(track.id)
        val line = lyricLines.lastOrNull { it.startMs <= position }?.text?.takeIf(String::isNotBlank)
        sessionPlayer.setLyric(line)
    }

    /**
     * 定时关闭 reaching its end (countdown or 睡眠): with 播完整首再停 on and music playing, stop when this song
     * ends; otherwise pause now.
     */
    private fun autoClose() {
        if (settings.settings.value.sleepWaitSong && player.isPlaying && player.mediaItemCount > 0 && player.playbackState != Player.STATE_ENDED) {
            closingAtEnd = true
            holdAtEnd()
        } else player.pause()
    }

    private fun holdAtEnd() = player.setPauseAtEndOfMediaItems(closingAtEnd)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySettings(settings.settings.value)
    }

    /** The song that plays, or the one after it. */
    private fun near(id: String): Boolean = id == player.currentMediaItem?.mediaId ||
        player.nextMediaItemIndex.let { it != C.INDEX_UNSET && player.getMediaItemAt(it).mediaId == id }

    private fun applySettings(config: AppSettings) {
        levels.mode = config.gainMode
        player.setHandleAudioBecomingNoisy(config.pauseOnUnplug)
        if (withOthers != config.playWithOthers) {
            withOthers = config.playWithOthers
            // without the focus nothing pauses this music for another app, nor another app for this music
            player.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, !withOthers)
        }
        val lyricsChanged = notificationLyrics != config.lockscreenLyrics || lyricOrder != config.enabledLyricSources
        notificationLyrics = config.lockscreenLyrics
        if (lyricOrder != config.enabledLyricSources) {
            lyricOrder = config.enabledLyricSources
            lyricJob?.cancel()
            lyricTrack = null
            lyricLines = emptyList()
            sessionPlayer.setLyric(null)
        }
        if (lyricsChanged) followLyric()
        heard.on = config.listeningRecord
        if (persistent != config.persistentNotification) {
            persistent = config.persistentNotification
            triggerNotificationUpdate()
        }
        val refreshNotification = notification.applySettings(config)
        updateMediaButtons()
        sessionPlayer.applySettings(config)
        if (refreshNotification) triggerNotificationUpdate()
    }

    private fun listeningWay(): ListenedWay {
        val id = player.currentMediaItem?.mediaId
        val playing = qualityByItem[id]
        val song = resolvedVersions[id]?.song ?: player.currentMediaItem?.track()
        val origin = if (playing == null) null else if (!playing.file) AudioOrigin.ONLINE
            else if (song?.platform == Platform.LOCAL) AudioOrigin.LOCAL else AudioOrigin.DOWNLOAD
        return ListenedWay(playing?.quality, origin, if (usb.held) OutputKind.USB else outputs.kind(), player.repeat(), player.playbackParameters.speed)
    }

    private fun updateMediaButtons() {
        val trackId = player.currentMediaItem?.track()?.id
        val buttons = notification.buttons(trackId != null && trackId in user.likedIds.value, player.repeat())
        if (session.mediaButtonPreferences != buttons) session.setMediaButtonPreferences(buttons)
    }

    private val moved = Handler(Looper.getMainLooper())
    private val callback = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val own = controller.uid == applicationInfo.uid
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            if (own) {
                builder.setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(startQueue).add(requestFmNext).add(setQueueContext).add(setSleepTimer).add(toggleTrackLike).add(cycleRepeat).build())
            } else {
                builder.setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).remove(Player.COMMAND_SET_MEDIA_ITEM).build())
            }
            return builder.build()
        }

        override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>) =
            Futures.immediateFuture(if (controller.uid != applicationInfo.uid) emptyList() else
                // the controller's items lose their address on the way here: put it back (the song's details came
                // with them; encoding them again for every song of a long playlist was the bulk of a tap's freeze)
                mediaItems.mapNotNull { item -> item.track()?.let { t -> item.buildUpon().setUri("ink://track/${t.id}").build() } })

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int {
            if (playerCommand == Player.COMMAND_PLAY_PAUSE && !player.playWhenReady &&
                player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            // The notification, the lock screen, headsets: another song or place there plays on, as in the app (whose
            // own controller says so itself). After the command, which runs right behind this.
            if (playerCommand in MOVES && !player.playWhenReady && player.mediaItemCount > 0 &&
                (controller.uid != applicationInfo.uid || session.isMediaNotificationController(controller))) moved.post { player.goOn() }
            return SessionResult.RESULT_SUCCESS
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (controller.uid != applicationInfo.uid) {
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
            }
            if (customCommand.customAction == toggleTrackLike.customAction) {
                val trackId = player.currentMediaItem?.track()?.id
                    ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                return likeTrack(trackId)
            }
            val result = when (customCommand.customAction) {
                startQueue.customAction -> {
                    val request = requests.take(args.getLong(QUEUE_REQUEST))
                        ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE))
                    beginQueue(request.context) { request.items.mapNotNull { it.track()?.id } }
                    if (request.items.isEmpty()) player.clearMediaItems() else {
                        player.setMediaItems(request.items, request.index.coerceIn(request.items.indices), request.positionMs)
                        player.prepare()
                        player.play()
                    }
                    SessionResult.RESULT_SUCCESS
                }
                setQueueContext.customAction -> {
                    beginQueue(decode<SavedContext>(args.getString(CONTEXT)))
                    SessionResult.RESULT_SUCCESS
                }
                setSleepTimer.customAction -> {
                    // a countdown and 睡眠 rule each other out: either one replaces the other
                    val mode = args.getBoolean(SLEEP_MODE, false)
                    if (mode) sleepDetector.start() else sleepDetector.stop()
                    updateSleep(args.getLong(SLEEP_END, -1).takeIf { !mode && it > 0 })
                    SessionResult.RESULT_SUCCESS
                }
                requestFmNext.customAction -> if (isFm() && fmOwnerId != null && fmOwnerId == authUid()) {
                    maybeRefillFm(explicitNext = true)
                    SessionResult.RESULT_SUCCESS
                } else SessionResult.RESULT_ERROR_INVALID_STATE
                cycleRepeat.customAction -> {
                    if (!isFm()) player.setLoop(when (player.repeat()) {
                        RepeatMode.ALL -> RepeatMode.ONE
                        RepeatMode.ONE -> RepeatMode.SHUFFLE
                        RepeatMode.SHUFFLE -> RepeatMode.ALL
                    })
                    SessionResult.RESULT_SUCCESS
                }
                else -> SessionResult.RESULT_ERROR_NOT_SUPPORTED
            }
            return Futures.immediateFuture(SessionResult(result))
        }
    }

    /**
     * The queue about to be replaced goes to the history with its song and position, unless it is the same list started
     * again. [ids]: the next one's songs, where they are known (a queue swapped round the song playing sends them after).
     */
    private fun keepOutgoing(next: SavedContext?, ids: (() -> List<Long>)?) {
        val owner = queueOwner ?: return
        val was = context ?: return
        if (!hasQueueSnapshot || player.mediaItemCount == 0 || ids == null && next == was) return
        val items = queueItems()
        val key = queueKey(was.model()) { items.map(StoredTrack::id) } ?: return
        if (next != null && ids != null && queueKey(next.model(), ids) == key) return
        val (index, at) = standing()
        past.keep(owner, key, SavedQueue(items, index, at, was, player.repeat()))
    }

    private fun beginQueue(next: SavedContext?, ids: (() -> List<Long>)? = null) {
        keepOutgoing(next, ids)
        val wasFm = isFm()
        cancelFm()
        context = next
        fmOwnerId = if (isFm()) authUid() else null
        if (isFm()) {
            if (!wasFm) repeatBeforeFm = player.repeat()
            setSequentialFm()
        } else if (wasFm) {
            repeatBeforeFm?.let { player.setLoop(it) }
            repeatBeforeFm = null
        }
        error = null
        failedItems.clear()
        queueChanged = true
        publish()
    }

    private fun isFm() = context?.type == QueueContext.Type.FM

    private fun authUid() = (auth.session.value as? Session.LoggedIn)?.profile?.id

    private fun setSequentialFm() {
        // Infinite FM is in server order. Wrapping/repeating a finite batch masks queue exhaustion.
        if (player.repeatMode != Player.REPEAT_MODE_OFF) player.repeatMode = Player.REPEAT_MODE_OFF
        if (player.shuffleModeEnabled) player.shuffleModeEnabled = false
    }

    private fun cancelFm() {
        ++fmQueueGeneration
        fmJob?.cancel()
        fmJob = null
        fmRequestedAt = null
        fmAdvanceFrom = null
    }

    private fun maybeRefillFm(explicitNext: Boolean = false) {
        if (!isFm()) return
        val owner = fmOwnerId ?: return
        if (owner != authUid() || player.mediaItemCount == 0) return
        val from = player.currentMediaItem ?: return
        val remaining = player.mediaItemCount - 1 - player.currentMediaItemIndex
        if (explicitNext && remaining > 0) {
            player.seekToNextMediaItem()
            player.goOn()
            return
        }
        if (explicitNext) fmAdvanceFrom = from.mediaId
        else if (!player.playWhenReady || remaining > 1 || fmRequestedAt == from.mediaId) return
        if (fmJob?.isActive == true) return
        fmRequestedAt = from.mediaId
        val generation = fmQueueGeneration
        fun sameQueue() = generation == fmQueueGeneration && isFm() && fmOwnerId == owner &&
            authUid() == owner && player.mediaItemCount > 0
        fmJob = scope.launch {
            // Wait for ExoPlayer's pending timeline callbacks and publish the job before taking work.
            yield()
            for (attempt in 0 until 2) {
                if (!sameQueue()) return@launch
                val result = withTimeoutOrNull(8_000) { discover.fmNext() }
                if (!sameQueue()) return@launch
                val next = if (result is Outcome.Success) result.value else emptyList()
                val seen = (0 until player.mediaItemCount).mapNotNullTo(HashSet()) { player.getMediaItemAt(it).track()?.id }
                val fresh = freshFmTracks(next, seen)
                if (fresh.isNotEmpty()) {
                    val items = withContext(Dispatchers.Default) { fresh.map { it.mediaItem() } }
                    if (!sameQueue()) return@launch
                    val queued = (0 until player.mediaItemCount).mapNotNullTo(HashSet()) { player.getMediaItemAt(it).track()?.id }
                    val additions = items.filterIndexed { i, _ -> fresh[i].id !in queued }
                    if (additions.isNotEmpty()) {
                        val start = player.mediaItemCount
                        val stillAtTail = player.currentMediaItemIndex == start - 1
                        val advance = stillAtTail && (fmAdvanceFrom == player.currentMediaItem?.mediaId ||
                            (player.playbackState == Player.STATE_ENDED && player.playWhenReady))
                        fmAdvanceFrom = null
                        player.addMediaItems(additions)
                        if (advance && player.currentMediaItemIndex < start) {
                            player.seekToDefaultPosition(start)
                            player.goOn()
                        }
                        return@launch
                    }
                }
                if (attempt == 0) delay(1_200)
            }
            fmAdvanceFrom = null
        }
    }

    private fun likeTrack(trackId: Long): ListenableFuture<SessionResult> {
        val future = SettableFuture.create<SessionResult>()
        scope.launch {
            notificationLikeLock.withLock {
                val result = user.setLiked(trackId, trackId !in user.likedIds.value)
                val code = when (result) {
                    is Outcome.Success -> SessionResult.RESULT_SUCCESS
                    is Outcome.Failure -> when (result.error) {
                        AppError.Offline -> SessionResult.RESULT_ERROR_IO
                        else -> SessionResult.RESULT_ERROR_UNKNOWN
                    }
                }
                future.set(SessionResult(code))
            }
        }.invokeOnCompletion { error ->
            if (error != null) future.set(SessionResult(SessionResult.RESULT_ERROR_UNKNOWN))
        }
        return future
    }

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                if (timeline.isEmpty && isFm()) cancelFm()
                queueChanged = true
                queueNeedsSave = true
                if (qualityByItem.isNotEmpty() || failedItems.isNotEmpty()) {
                    val window = Timeline.Window()
                    val ids = (0 until timeline.windowCount).mapTo(HashSet()) { timeline.getWindow(it, window).mediaItem.mediaId }
                    resolvedVersions.keys.retainAll(ids)
                    qualityByItem.keys.retainAll(ids)
                    failedItems.retainAll(ids)
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) mediaItem?.track()?.let { resolver.versions.playing(it.id) }
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) noted = null
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) noted = null
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY)) {
                buffer.sample(player)
            }
            if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_LOADING_CHANGED)) {
                bufferUpdatePending = true
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) {
                val item = player.currentMediaItem
                if (player.isPlaying) outputs.settle()
                if (item != null && player.isPlaying && item.mediaId != noted) {
                    noted = item.mediaId
                    item.track()?.let { scope.launch { history.record(authUid(), it) } }
                }
            }
            if (notificationLyrics && events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY)) followLyric()
            // (trying again: should that fail as well, it is news)
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState != Player.STATE_IDLE && error == AppError.Offline) error = null
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_READY) {
                player.currentMediaItem?.mediaId?.let(failedItems::remove)
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                if (isFm()) setSequentialFm()
                updateMediaButtons()
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                checkpoint()
                publish()
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                maybeRefillFm()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM ||
                    player.playbackState == Player.STATE_ENDED) && (closingAtEnd || sleepEnd?.let { it <= SystemClock.elapsedRealtime() } == true)) {
                updateSleep(null)
            }
        }

        override fun onPlayerError(failure: PlaybackException) {
            val item = player.currentMediaItem
            if (item != null && generateSequence(failure.cause) { it.cause }.any { it is CacheGone }) {
                again(item)
                return
            }
            val version = resolvedVersions.remove(item?.mediaId)
            val song = item?.track()
            val passing = failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            if (version != null && song != null && resolver.versions.reject(song.id,version.source,version.song.id,passing)) {
                again(item)
                return
            }
            if (failure.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED && item != null) {
                damaged.after(item.mediaId, player.currentPosition, player.duration.coerceAtLeast(0))?.let { at ->
                    player.seekTo(player.currentMediaItemIndex, at)
                    player.prepare()
                    return
                }
            }
            val sourceError = generateSequence(failure.cause) { it.cause }.filterIsInstance<SourceFailure>().firstOrNull()?.error
            error = sourceError ?: when (failure.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> AppError.Offline
                else -> AppError.Unknown(null)
            }
            player.currentMediaItem?.mediaId?.let(failedItems::add)
            publish()
            if (error !is AppError.NotAvailable || player.currentTimeline.isEmpty) {
                player.pause()
                return
            }
            val start = player.currentMediaItemIndex
            val desired = if (player.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else player.repeatMode
            val timeline = player.currentTimeline
            var next = start
            for (attempt in 0 until player.mediaItemCount) {
                next = timeline.getNextWindowIndex(next, desired, player.shuffleModeEnabled)
                if (next == C.INDEX_UNSET || next == start) break
                if (player.getMediaItemAt(next).mediaId !in failedItems) {
                    player.seekTo(next, C.TIME_UNSET)
                    player.prepare()
                    return
                }
            }
            player.pause()
        }
    }

    /** Looks for the song's audio anew and goes on where it was. */
    private fun again(item: MediaItem) {
        val index = player.currentMediaItemIndex
        val pos = player.currentPosition
        player.replaceMediaItem(index,item)
        player.seekTo(index,pos)
        player.prepare()
    }

    private fun updateSleep(deadline: Long?) {
        sleepJob?.cancel()
        sleepEnd = deadline
        closingAtEnd = false
        holdAtEnd()
        sleepJob = deadline?.let {
            scope.launch {
                delay((it - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                autoClose()
                if (!closingAtEnd) { sleepEnd = null; publish() }
            }
        }
        publish()
    }

    private fun publish() {
        if (!::session.isInitialized) return
        val detector = if (::sleepDetector.isInitialized) sleepDetector else null
        val info = SessionInfo(context, detector?.stopAtElapsedMs ?: sleepEnd, qualityByItem[player.currentMediaItem?.mediaId],
            error, detector?.active == true, failedItems.toSet())
        if (lastExtras == info) return
        lastExtras = info
        session.setSessionExtras(Bundle().apply {
            info.context?.let { putString(CONTEXT, storageJson.encodeToString(it)) }
            info.sleep?.let { putLong(SLEEP_END, it) }
            if (info.sleepMode) putBoolean(SLEEP_MODE, true)
            info.playing?.let { putString(QUALITY, it.quality.name); putString(LX_SOURCE, it.source); if (it.file) putBoolean(FROM_FILE, true) }
            info.error?.let { putString(ERROR, it.encodeAppError()) }
            if (info.failed.isNotEmpty()) putStringArray(FAILED, info.failed.toTypedArray())
        })
    }

    // what was last written out: the queue is written again only when it changed, the position on its own otherwise
    private var queueNeedsSave = true
    private var savedItems: List<StoredTrack> = emptyList()
    private var savedMeta: List<Any?>? = null

    private fun queueItems() = if (!queueNeedsSave) savedItems else
        (0 until player.mediaItemCount).map(player::getMediaItemAt).mapNotNull { it.track()?.let(::StoredTrack) }

    private fun checkpoint() {
        val owner = queueOwner ?: return
        if (!hasQueueSnapshot) return
        val (index, at) = standing()
        val repeat = repeatBeforeFm ?: player.repeat()
        val meta = listOf(index, context, repeat, fmOwnerId)
        if (!queueNeedsSave && meta == savedMeta) {
            queues.savePosition(owner, index, savedItems.getOrNull(index)?.id ?: -1L, at); return
        }
        if (queueNeedsSave || savedMeta?.getOrNull(1) != context) {
            savedItems = queueItems()
            queueNeedsSave = false
            context?.let { now -> queueKey(now.model()) { savedItems.map(StoredTrack::id) }?.let { past.playing(owner, it) } }
        }
        savedMeta = meta
        queues.save(owner, SavedQueue(savedItems, index, at, context, repeat, fmOwnerId))
    }

    private fun standing() = player.currentMediaItemIndex to player.currentPosition.coerceAtLeast(0)

    override fun onDestroy() {
        sleepDetector.stop()
        listened.finish(ListenedEnd.STOPPED)
        stretches.close()
        checkpoint()
        scope.cancel()
        player.removeListener(heard)
        player.removeListener(listener)
        buffer.clear()
        outputs.stop()
        usb.close()
        session.release()
        player.release()
        super.onDestroy()
    }

    /** What a queue entry plays: its quality, the source it came from, and whether it is a file on the phone. */
    private data class Playing(val quality: Quality, val source: String?, val file: Boolean)

    private data class SessionInfo(val context: SavedContext?, val sleep: Long?, val playing: Playing?, val error: AppError?, val sleepMode: Boolean, val failed: Set<String>)
}
