package com.metrolist.android.playback

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.metrolist.android.MainActivity
import com.metrolist.android.R
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.connected_devices
import com.metrolist.shared.generated.resources.next
import com.metrolist.shared.generated.resources.pause
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.previous
import com.metrolist.shared.settings.displayNames
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import timber.log.Timber

/** Media notification for what another device plays. It also keeps the connection to it alive in the background. */
class OtherDeviceService : Service() {
    private val scope = MainScope()
    private lateinit var session: MediaSession
    private lateinit var labels: Map<StringResource, String>
    private var artwork: Pair<String, Bitmap>? = null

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
                ).associateWith { getString(it) }
            }
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat
                .Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(label(Res.string.connected_devices))
                .build(),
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
                isActive = true
            }
        show(OtherDevices.playback.value)
        scope.launch {
            OtherDevices.playback.collectLatest { playback ->
                if (playback == null) {
                    stopSelf()
                } else {
                    show(playback)
                    if (loadArtwork(playback)) show(playback)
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
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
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

    private fun show(playback: OtherDevicePlayback?) {
        val cover = artwork?.takeIf { it.first == playback?.song?.thumbnail }?.second
        val isPlaying = playback?.isPlaying == true
        val title = playback?.song?.title.orEmpty()
        val artist =
            playback
                ?.song
                ?.artists
                .orEmpty()
                .displayNames()
        session.setMetadata(
            MediaMetadata
                .Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, listOfNotNull(artist, playback?.device?.name).joinToString(" • "))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, playback?.durationMs ?: 0)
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
                    playback?.positionMs ?: 0,
                    if (isPlaying) 1f else 0f,
                    SystemClock.elapsedRealtime(),
                ).build(),
        )
        val open =
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification =
            notificationBuilder()
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(artist)
                .setSubText(playback?.device?.name)
                .setLargeIcon(cover)
                .setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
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
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    @Suppress("DEPRECATION")
    private fun notificationBuilder(): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)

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
        private const val NOTIFICATION_ID = 7_301
        private const val ARTWORK_SIZE = 512
        private const val ACTION_TOGGLE = "com.metrolist.android.otherdevice.TOGGLE"
        private const val ACTION_NEXT = "com.metrolist.android.otherdevice.NEXT"
        private const val ACTION_PREVIOUS = "com.metrolist.android.otherdevice.PREVIOUS"

        fun start(context: Context) =
            try {
                ContextCompat.startForegroundService(context, Intent(context, OtherDeviceService::class.java))
            } catch (error: IllegalStateException) {
                // Android refuses when the app left the foreground in the meantime. The next return to it tries again.
                Timber.tag("OtherDevices").d(error, "Media notification not started")
            }
    }
}
