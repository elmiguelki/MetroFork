package com.metrolist.android.playback

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.metrolist.android.App
import com.metrolist.android.MainActivity
import com.metrolist.android.R
import com.metrolist.android.spotifyconnect.AndroidSpotifyConnect
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.connected_devices
import com.metrolist.shared.generated.resources.next
import com.metrolist.shared.generated.resources.pause
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.previous
import com.metrolist.shared.generated.resources.spotify_connect_background
import com.metrolist.shared.generated.resources.spotify_connect_background_hide
import com.metrolist.shared.generated.resources.spotify_connect_background_waiting
import com.metrolist.shared.settings.displayNames
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import timber.log.Timber
import kotlin.math.roundToInt

/**
 * Media notification for what another device plays. It also keeps the connection to it alive in the background. If the user
 * wants Spotify detected while the app is closed, it stays when nothing plays and shows a silent notification instead.
 */
class OtherDeviceService : Service() {
    private val scope = MainScope()
    private lateinit var session: MediaSession
    private lateinit var labels: Map<StringResource, String>
    private var artwork: Pair<String, Bitmap>? = null
    private var volume: OtherDeviceVolume? = null

    /** The settings may not be ready yet. Until then, a start without playback can only mean that this listens. */
    private var isListening = OtherDevices.playback.value == null
    private lateinit var notification: Notification

    /** The connection can die unnoticed while the phone sleeps. */
    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (isListening && (application as App).startup.isReady) AndroidSpotifyConnect.client.checkConnection()
            }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        labels =
            runBlocking {
                listOf(
                    Res.string.connected_devices,
                    Res.string.next,
                    Res.string.pause,
                    Res.string.play,
                    Res.string.previous,
                    Res.string.spotify_connect_background,
                    Res.string.spotify_connect_background_hide,
                    Res.string.spotify_connect_background_waiting,
                ).associateWith { getString(it) }
            }
        NotificationManagerCompat.from(this).createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat
                    .Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(label(Res.string.connected_devices))
                    .build(),
                NotificationChannelCompat
                    .Builder(LISTENING_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_MIN)
                    .setName(label(Res.string.spotify_connect_background))
                    .build(),
            ),
        )
        session =
            MediaSession(this, "OtherDevice").apply {
                setCallback(
                    // Android Auto searches in the session of MusicService. This one only controls what another device plays.
                    @SuppressLint("MissingOnPlayFromSearch")
                    object : MediaSession.Callback() {
                        override fun onPlay() = control { setPlaying(true) }

                        override fun onPause() = control { setPlaying(false) }

                        override fun onSkipToNext() = control { next() }

                        override fun onSkipToPrevious() = control { previous() }

                        override fun onSeekTo(positionMs: Long) = control { seekTo(positionMs) }
                    },
                )
            }
        OtherDevices.playback.value?.let(::show) ?: showListening()
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope.launch {
            (application as App).startup.await()
            combine(OtherDevices.playback, OtherDevices.listensInBackground(), ::Pair).collectLatest { (playback, listens) ->
                isListening = listens
                val hidden = listens && playback != null && OtherDevices.playsOnThisPhone(this@OtherDeviceService, playback.device)
                if (playback != null && !hidden) {
                    show(playback)
                    if (loadArtwork(playback)) show(playback)
                } else if (listens) {
                    showListening()
                } else {
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                val isPlaying = OtherDevices.playback.value?.isPlaying == true
                control { setPlaying(!isPlaying) }
            }

            ACTION_NEXT -> {
                control { next() }
            }

            ACTION_PREVIOUS -> {
                control { previous() }
            }

            // Every start of a foreground service has to show its notification.
            else -> {
                startForeground()
            }
        }
        val listens = if ((application as App).startup.isReady) OtherDevices.listensInBackground else isListening
        return if (listens) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        isWaiting = false
        unregisterReceiver(screenReceiver)
        scope.cancel()
        session.release()
        super.onDestroy()
    }

    private fun control(command: OtherDevicePlayer.() -> Unit) {
        OtherDevices.playback.value
            ?.player
            ?.command()
    }

    private fun label(resource: StringResource): String = labels.getValue(resource)

    private suspend fun loadArtwork(playback: OtherDevicePlayback): Boolean {
        val url = playback.song.thumbnail ?: return false
        if (artwork?.first == url) return false
        val request =
            ImageRequest
                .Builder(this)
                .data(url)
                .size(ARTWORK_SIZE)
                .allowHardware(false)
                .build()
        val image = (SingletonImageLoader.get(this).execute(request) as? SuccessResult)?.image ?: return false
        artwork = url to image.toBitmap()
        return true
    }

    /** Sends the volume of the system's media controls, on the phone and on a watch, to the other device. */
    private inner class OtherDeviceVolume(
        val deviceId: String,
        val isFixed: Boolean,
        initial: Int,
    ) : VolumeProvider(if (isFixed) VOLUME_CONTROL_FIXED else VOLUME_CONTROL_ABSOLUTE, VOLUME_STEPS, initial) {
        private var changedAtMs = 0L

        override fun onSetVolumeTo(volume: Int) {
            if (isFixed) return
            val level = volume.coerceIn(0, VOLUME_STEPS)
            changedAtMs = SystemClock.elapsedRealtime()
            currentVolume = level
            control { setVolume(level.toFloat() / VOLUME_STEPS) }
        }

        override fun onAdjustVolume(direction: Int) {
            if (direction != 0) onSetVolumeTo(currentVolume + direction)
        }

        /** The device's own report can be older than what the user just set. */
        fun report(level: Int) {
            if (level != currentVolume && SystemClock.elapsedRealtime() - changedAtMs > VOLUME_HOLD_MS) currentVolume = level
        }
    }

    private fun showVolume(playback: OtherDevicePlayback) {
        val level = (playback.volume * VOLUME_STEPS).roundToInt()
        val current = volume
        if (current?.deviceId == playback.device.id && current.isFixed == playback.isVolumeFixed) {
            current.report(level)
        } else {
            volume = OtherDeviceVolume(playback.device.id, playback.isVolumeFixed, level).also(session::setPlaybackToRemote)
        }
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    /** Android insists on this notification, but lets the user turn its channel off without stopping the service. */
    private fun hideWaiting(): PendingIntent {
        if (Build.VERSION.SDK_INT < 26) return openApp()
        val intent =
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, LISTENING_CHANNEL_ID)
        return PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun showListening() {
        // Showing it again would bring it back after the user swiped it away.
        if (isWaiting) return
        isWaiting = true
        session.isActive = false
        notification =
            notificationBuilder(LISTENING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(label(Res.string.spotify_connect_background_waiting))
                .setContentText(label(Res.string.spotify_connect_background_hide))
                .setContentIntent(hideWaiting())
                .setShowWhen(false)
                .setLocalOnly(true)
                .build()
        startForeground()
    }

    private fun startForeground() {
        // Android limits when media playback may start on its own, and nothing plays on this phone.
        val type =
            when {
                isListening && Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                else -> 0
            }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (error: IllegalStateException) {
            // Android can refuse when it restarts the service itself. The next return to the app starts it again.
            Timber.tag("OtherDevices").w(error, "Service not kept in the foreground")
            isWaiting = false
            stopSelf()
        }
    }

    private fun show(playback: OtherDevicePlayback) {
        isWaiting = false
        showVolume(playback)
        // Wear OS mirrors the phone's active sessions, and the watch already has controls for what it plays itself.
        val isWatch = playback.device.protocol == CastProtocol.METROLIST
        session.isActive = !isWatch
        val cover = artwork?.takeIf { it.first == playback.song.thumbnail }?.second
        val isPlaying = playback.isPlaying
        val title = playback.song.title
        val artist = playback.song.artists.displayNames()
        session.setMetadata(
            MediaMetadata
                .Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, listOf(artist, playback.device.name).joinToString(" • "))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, playback.durationMs)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover)
                .build(),
        )
        session.setPlaybackState(
            PlaybackState
                .Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO,
                ).setState(
                    if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    playback.positionMs,
                    if (isPlaying) 1f else 0f,
                    SystemClock.elapsedRealtime(),
                ).build(),
        )
        notification =
            notificationBuilder(CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(artist)
                .setSubText(playback.device.name)
                .setLargeIcon(cover)
                .setContentIntent(openApp())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setLocalOnly(isWatch)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .addAction(action(R.drawable.ic_notification_skip_previous, Res.string.previous, ACTION_PREVIOUS))
                .addAction(
                    if (isPlaying) {
                        action(R.drawable.ic_notification_pause, Res.string.pause, ACTION_TOGGLE)
                    } else {
                        action(R.drawable.ic_notification_play, Res.string.play, ACTION_TOGGLE)
                    },
                ).addAction(action(R.drawable.ic_notification_skip_next, Res.string.next, ACTION_NEXT))
                .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
                .build()
        startForeground()
    }

    @Suppress("DEPRECATION")
    private fun notificationBuilder(channelId: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channelId) else Notification.Builder(this)

    private fun action(
        icon: Int,
        title: StringResource,
        action: String,
    ): Notification.Action {
        val intent = Intent(this, OtherDeviceService::class.java).setAction(action)
        val pending = PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(Icon.createWithResource(this, icon), label(title), pending).build()
    }

    companion object {
        private const val CHANNEL_ID = "other_device"
        private const val LISTENING_CHANNEL_ID = "spotify_background"
        private const val NOTIFICATION_ID = 7_301
        private const val ARTWORK_SIZE = 512
        private const val VOLUME_STEPS = 20
        private const val VOLUME_HOLD_MS = 2_000L
        private const val ACTION_TOGGLE = "com.metrolist.android.otherdevice.TOGGLE"
        private const val ACTION_NEXT = "com.metrolist.android.otherdevice.NEXT"
        private const val ACTION_PREVIOUS = "com.metrolist.android.otherdevice.PREVIOUS"

        /** Whether the service runs and shows the notification for the time when nothing plays. */
        @Volatile
        private var isWaiting = false

        fun start(context: Context) {
            if (isWaiting) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, OtherDeviceService::class.java))
            } catch (error: IllegalStateException) {
                // Android refuses when the app left the foreground in the meantime. The next return to it tries again.
                Timber.tag("OtherDevices").d(error, "Media notification not started")
            }
        }
    }
}
