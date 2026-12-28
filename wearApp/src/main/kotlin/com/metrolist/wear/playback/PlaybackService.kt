package com.metrolist.wear.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.ui.WearUnsuitableOutputPlaybackSuppressionResolverListener
import androidx.wear.ongoing.OngoingActivity
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.metrolist.wear.MainActivity
import com.metrolist.wear.R
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.download.StreamCache
import com.metrolist.wear.sync.PhonePlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val streams by inject<StreamCache>()
    private val library by inject<LibraryStore>()
    private val settings by inject<WatchSettings>()
    private val queueStore by inject<QueueStore>()
    private val smartShuffle by inject<SmartShuffle>()
    private val phoneReporter by inject<PhoneReporter>()
    private val phonePlayback by inject<PhonePlayback>()
    private val playbackClient by inject<PlaybackClient>()
    private val applicationScope by inject<CoroutineScope>()
    private val scope = MainScope()
    private lateinit var session: MediaSession
    private val exoPlayer get() = session.player as ExoPlayer
    private var retiring: Job? = null

    /** In the time of [SystemClock.elapsedRealtime]. */
    private var outputWantedUntilMs = 0L

    override fun onCreate() {
        super.onCreate()
        val player = createPlayer()
        restoreQueue(player)
        session =
            MediaSession
                .Builder(this, player)
                .setCallback(SessionCallback())
                .setSessionActivity(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_PLAYER),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                ).build()
        setMediaNotificationProvider(NotificationProvider())
        scope.launch {
            settings.useSpeaker.drop(1).collect { replacePlayer() }
        }
        scope.launch {
            smartShuffle.state.collect {
                if (it.isEnabled) smartShuffle.extend(exoPlayer)
                phoneReporter.update(exoPlayer)
            }
        }
        scope.launch { phoneReporter.run { exoPlayer } }
        scope.launch { phonePlayback.observe() }
        scope.launch { phonePlayback.playing.collect { retireWhenPaused() } }
    }

    /**
     * Takes the paused player out of the system's media controls once the app is closed, or at once while the phone plays,
     * whose controls the system shows already. The system would keep it there for good.
     */
    private fun retireWhenPaused() {
        retiring?.cancel()
        if (exoPlayer.wantsPlayback || exoPlayer.playbackState == Player.STATE_IDLE) return
        // The player is paused while the user chooses headphones in the system's panel, and starts once they are connected.
        val outputWaitMs = outputWantedUntilMs - SystemClock.elapsedRealtime()
        if (outputWaitMs <= 0 && phonePlayback.playing.value?.isPlaying == true) {
            retire()
            return
        }
        retiring =
            scope.launch {
                delay(maxOf(PAUSED_VISIBLE_MS, outputWaitMs))
                while (playbackClient.isAppOpen) delay(APP_CHECK_MS)
                retire()
            }
    }

    /** The queue stays, and playing it brings the controls back. */
    private fun retire() {
        val player = exoPlayer
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        player.stop()
        stopSelf()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onDestroy() {
        saveQueue()
        scope.cancel()
        session.player.release()
        session.release()
        super.onDestroy()
    }

    private fun createPlayer(): ExoPlayer {
        val player =
            ExoPlayer
                .Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(SongDataSource.Factory(streams)))
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    true,
                ).setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setSuppressPlaybackOnUnsuitableOutput(!settings.useSpeaker.value)
                .build()
        player.addListener(WearUnsuitableOutputPlaybackSuppressionResolverListener(this))
        player.addListener(PlayerListener(player))
        return player
    }

    // The output rule is fixed when a player is built.
    private fun replacePlayer() {
        val previous = session.player
        val next = createPlayer()
        val items = List(previous.mediaItemCount, previous::getMediaItemAt)
        next.setMediaItems(items, previous.currentMediaItemIndex, previous.currentPosition)
        next.repeatMode = previous.repeatMode
        next.setShuffledOrder(previous.shuffledOrder())
        next.shuffleModeEnabled = previous.shuffleModeEnabled
        if (previous.playbackState != Player.STATE_IDLE) next.prepare()
        next.playWhenReady = previous.playWhenReady
        session.player = next
        previous.release()
    }

    private fun restoreQueue(player: ExoPlayer) {
        val saved = queueStore.read()
        if (saved.songs.isEmpty()) return
        saved.songs.forEach(streams::register)
        player.setMediaItems(saved.songs.map { it.toMediaItem() }, saved.index.coerceIn(saved.songs.indices), saved.positionMs)
        player.repeatMode = saved.repeatMode
        if (saved.shuffledOrder.sorted() == saved.songs.indices.toList()) player.setShuffledOrder(saved.shuffledOrder)
        if (saved.isShuffled) smartShuffle.restore(saved.suggestedIds)
        player.shuffleModeEnabled = saved.isShuffled
    }

    private fun saveQueue() {
        val player = session.player
        val queue =
            SavedQueue(
                songs = player.songs(),
                index = player.currentMediaItemIndex,
                positionMs = player.currentPosition,
                repeatMode = player.repeatMode,
                isShuffled = player.shuffleModeEnabled,
                shuffledOrder = if (player.shuffleModeEnabled) player.shuffledOrder() else emptyList(),
                suggestedIds = smartShuffle.state.value.suggestedIds,
            )
        applicationScope.launch(Dispatchers.IO) { queueStore.write(queue) }
    }

    private inner class PlayerListener(
        private val player: ExoPlayer,
    ) : Player.Listener {
        private var failedSongId: String? = null

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT) {
                outputWantedUntilMs = SystemClock.elapsedRealtime() + OUTPUT_WAIT_MS
            }
        }

        override fun onEvents(
            changed: Player,
            events: Player.Events,
        ) {
            if (changed.isPlaying) {
                failedSongId = null
                outputWantedUntilMs = 0L
            }
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                )
            ) {
                phoneReporter.update(player)
            }
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                ) && ::session.isInitialized && session.player === changed
            ) {
                saveQueue()
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) smartShuffle.extend(player)
            }
            if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED) &&
                ::session.isInitialized && session.player === changed
            ) {
                if (player.wantsPlayback) setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_AFTER_STOP_OR_ERROR)
                retireWhenPaused()
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (!shuffleModeEnabled) smartShuffle.removeFrom(player)
        }

        override fun onPlayerError(error: PlaybackException) {
            val songId = player.currentMediaItem?.mediaId ?: return
            if (failedSongId != songId) {
                failedSongId = songId
                player.prepare()
                return
            }
            // Out of reach of the phone and the internet, only songs stored on the watch can go on.
            val next = nextStoredIndex() ?: return
            player.seekToDefaultPosition(next)
            player.prepare()
        }

        private fun nextStoredIndex(): Int? {
            val timeline = player.currentTimeline
            var index = player.currentMediaItemIndex
            repeat(timeline.windowCount) {
                index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
                if (index == C.INDEX_UNSET) return null
                if (streams.completeFile(player.getMediaItemAt(index).mediaId) != null) return index
            }
            return null
        }
    }

    private inner class SessionCallback : MediaSession.Callback {
        // Media items lose their URI on the way from a controller.
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            val songs = mediaItems.mapNotNull { it.toWearSong() ?: library.view.value.song(it.mediaId) }
            songs.forEach(streams::register)
            return Futures.immediateFuture(songs.map { it.toMediaItem() })
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val saved = queueStore.read()
            if (saved.songs.isEmpty()) return Futures.immediateFailedFuture(UnsupportedOperationException())
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    saved.songs.map { it.toMediaItem() },
                    saved.index.coerceIn(saved.songs.indices),
                    saved.positionMs,
                ),
            )
        }
    }

    /** Adds the ongoing activity, which keeps a shortcut to the player on the watch face. */
    private inner class NotificationProvider : DefaultMediaNotificationProvider(this) {
        init {
            setSmallIcon(R.drawable.ic_notification)
        }

        override fun addNotificationActions(
            mediaSession: MediaSession,
            mediaButtons: ImmutableList<CommandButton>,
            builder: NotificationCompat.Builder,
            actionFactory: MediaNotification.ActionFactory,
        ): IntArray {
            OngoingActivity
                .Builder(this@PlaybackService, DEFAULT_NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_notification)
                .setTouchIntent(checkNotNull(mediaSession.sessionActivity))
                .build()
                .apply(this@PlaybackService)
            return super.addNotificationActions(mediaSession, mediaButtons, builder, actionFactory)
        }
    }

    private companion object {
        /** Long enough to go on from the watch face after a short pause. */
        const val PAUSED_VISIBLE_MS = 60_000L
        const val APP_CHECK_MS = 5_000L

        /** As long as [WearUnsuitableOutputPlaybackSuppressionResolverListener] waits for an output. */
        const val OUTPUT_WAIT_MS = 300_000L
    }
}
