package ink.music.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import com.google.common.collect.ImmutableList
import ink.music.core.model.AppLanguage
import ink.music.core.model.AppSettings
import ink.music.core.model.RepeatMode
import ink.music.core.model.ThemeId
import java.util.Locale

@OptIn(UnstableApi::class)
internal val toggleTrackLike = SessionCommand("ink.music.TOGGLE_TRACK_LIKE", Bundle.EMPTY)

@OptIn(UnstableApi::class)
internal val cycleRepeat = SessionCommand("ink.music.CYCLE_REPEAT", Bundle.EMPTY)

@OptIn(UnstableApi::class)
internal class PlaybackNotification(private val context: Context) : MediaNotification.Provider {
    private val channelId = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var theme: ThemeId? = null
    private var language: Locale? = null
    private var strings = context.resources
    private var eink = false

    private val provider = object : DefaultMediaNotificationProvider(
        context, { DEFAULT_NOTIFICATION_ID }, channelId, R.string.playback_now_playing,
    ) {
        override fun getMediaButtons(
            session: MediaSession,
            commands: Player.Commands,
            mediaButtonPreferences: ImmutableList<CommandButton>,
            showPauseButton: Boolean,
        ): ImmutableList<CommandButton> = ImmutableList.copyOf(
            super.getMediaButtons(session, commands, mediaButtonPreferences, showPauseButton).map { button ->
                val label = when (button.icon) {
                    CommandButton.ICON_PREVIOUS -> R.string.playback_previous
                    CommandButton.ICON_NEXT -> R.string.playback_next
                    CommandButton.ICON_PLAY -> R.string.playback_play
                    CommandButton.ICON_PAUSE -> R.string.playback_pause
                    else -> return@map button
                }
                CommandButton.Builder(button.icon).setPlayerCommand(button.playerCommand)
                    .setDisplayName(strings.getString(label)).setExtras(button.extras).build()
            },
        )
    }

    fun applySettings(settings: AppSettings): Boolean {
        val locale = when (settings.language) {
            AppLanguage.ZH -> Locale.CHINESE
            AppLanguage.EN -> Locale.ENGLISH
            AppLanguage.SYSTEM -> if (Resources.getSystem().configuration.locales[0].language == "zh") {
                Locale.CHINESE
            } else {
                Locale.ENGLISH
            }
        }
        val nextEink = EinkDevice.enabled(settings.eink)
        if (language == locale && theme == settings.theme && eink == nextEink) return false
        if (language != locale) {
            language = locale
            strings = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocale(locale)
            }).resources
            manager.getNotificationChannel(channelId)?.let { channel ->
                channel.name = strings.getString(R.string.playback_now_playing)
                manager.createNotificationChannel(channel)
            }
        }
        theme = settings.theme
        eink = nextEink
        provider.setSmallIcon(when (settings.theme) {
            ThemeId.A -> R.drawable.ic_playback_a
            ThemeId.C -> R.drawable.ic_playback_c
            ThemeId.D -> R.drawable.ic_playback_d
        })
        return true
    }

    fun buttons(liked: Boolean, repeat: RepeatMode): List<CommandButton> {
        val like = if (liked) R.string.playback_unlike else R.string.playback_like
        val heart = if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED
        val (loopIcon, loopLabel) = when (repeat) {
            RepeatMode.ALL -> CommandButton.ICON_REPEAT_ALL to R.string.playback_repeat_all
            RepeatMode.ONE -> CommandButton.ICON_REPEAT_ONE to R.string.playback_repeat_one
            RepeatMode.SHUFFLE -> CommandButton.ICON_SHUFFLE_ON to R.string.playback_shuffle
        }
        return listOf(
            CommandButton.Builder(heart).setSessionCommand(toggleTrackLike)
                .setDisplayName(strings.getString(like)).setSlots(CommandButton.SLOT_BACK_SECONDARY).build(),
            CommandButton.Builder(loopIcon).setSessionCommand(cycleRepeat)
                .setDisplayName(strings.getString(loopLabel)).setSlots(CommandButton.SLOT_FORWARD_SECONDARY).build(),
        )
    }

    override fun getNotificationChannelInfo() = MediaNotification.Provider.NotificationChannelInfo(
        channelId, strings.getString(R.string.playback_now_playing),
    )

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        if (manager.getNotificationChannel(channelId) == null) {
            manager.createNotificationChannel(NotificationChannel(
                channelId, strings.getString(R.string.playback_now_playing), NotificationManager.IMPORTANCE_LOW,
            ))
        }
        return withoutChronometer(provider.createNotification(mediaSession, mediaButtonPreferences, actionFactory) {
            onNotificationChangedCallback.onNotificationChanged(withoutChronometer(it))
        })
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) =
        provider.handleCustomCommand(session, action, extras)

    private fun withoutChronometer(media: MediaNotification): MediaNotification {
        if (!eink || Build.VERSION.SDK_INT >= 33) return media
        // The legacy template animates its elapsed-time text every second, independently of Media3.
        val silentProgress = Notification.Builder.recoverBuilder(context, media.notification)
            .setUsesChronometer(false).setShowWhen(false).build()
        return MediaNotification(media.notificationId, silentProgress)
    }
}
