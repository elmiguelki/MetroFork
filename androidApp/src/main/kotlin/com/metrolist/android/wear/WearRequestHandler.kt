package com.metrolist.android.wear

import android.content.Context
import android.media.AudioManager
import com.metrolist.android.playback.AudioCacheManager
import com.metrolist.android.playback.OtherDevices
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.playback.THIS_DEVICE_ID
import com.metrolist.android.playback.forAudioDownload
import com.metrolist.android.spotifyconnect.AndroidSpotifyConnect
import com.metrolist.android.spotifyconnect.deviceName
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastDeviceKind
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.playback.djBlock
import com.metrolist.shared.playback.isSmartShuffleQueueSource
import com.metrolist.shared.playback.playbackAudioQuality
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.wear.WearConnection
import com.metrolist.shared.wear.WearDevice
import com.metrolist.shared.wear.WearDjState
import com.metrolist.shared.wear.WearDjStatus
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearQueueEntry
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.shared.wear.WearRemoteState
import com.metrolist.shared.wear.WearSong
import com.metrolist.shared.wear.WearSongRequest
import com.metrolist.shared.wear.WearSongResponse
import com.metrolist.shared.wear.WearSyncRequest
import com.metrolist.shared.wear.WearSyncResponse
import com.metrolist.shared.wear.toSongItem
import com.metrolist.shared.wear.toWearSong
import com.metrolist.shared.youtube.extraction.models.toContentHints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

internal data class WearNowPlaying(
    val song: WearSong,
    val isPlaying: Boolean,
)

/** Answers one channel opened by the watch. It knows nothing about the transport that carries the channel. */
internal class WearRequestHandler(
    private val context: Context,
    private val database: MusicDatabase,
    private val audioCacheManager: AudioCacheManager,
    private val playerConnection: PlayerConnection,
    private val applicationScope: CoroutineScope,
) {
    val library = WearLibrarySource(database)
    private val edits = WearEditApplier(context, database)

    /** The song that plays, or that was paused a short while ago. Null once another app plays instead. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val activeSong: Flow<WearNowPlaying?> =
        combine(playerConnection.currentSong, playerConnection.isPlaying, OtherDevices.playback) { song, isPlaying, other ->
            // The watch must not hear of its own playback as if it were the phone's.
            if (other?.device?.protocol == CastProtocol.METROLIST) null to false else song?.toWearSong() to isPlaying
        }.distinctUntilChanged()
            .scan(PlaybackActivity()) { previous, (song, isPlaying) ->
                PlaybackActivity(song, isPlaying, wasActive = isPlaying || previous.wasActive)
            }.transformLatest { activity ->
                // Hides the short stops between songs, and gives another app time to start.
                delay(PLAYBACK_CHANGE_DELAY_MS)
                val isInterrupted = !activity.isPlaying && context.getSystemService(AudioManager::class.java).isMusicActive
                emit(activity.song?.takeIf { activity.wasActive && !isInterrupted }?.let { WearNowPlaying(it, activity.isPlaying) })
                if (!activity.isPlaying) {
                    delay(PAUSED_ACTIVE_MS)
                    emit(null)
                }
            }.distinctUntilChanged()

    @Volatile
    private var djStatus = WearDjStatus.READY
    private val openRemotes = MutableStateFlow(0)

    /** Returns when the watch no longer shows the phone's player. */
    suspend fun awaitRemoteClosed() {
        withTimeoutOrNull(REMOTE_OPEN_TIMEOUT_MS) { openRemotes.first { it > 0 } } ?: return
        openRemotes.first { it == 0 }
    }

    suspend fun handle(
        operation: String,
        connection: WearConnection,
    ) = withContext(Dispatchers.IO) {
        connection.use {
            try {
                when (operation) {
                    WearProtocol.OP_SYNC -> {
                        sync(it)
                    }

                    WearProtocol.OP_SONG -> {
                        sendSong(it)
                    }

                    WearProtocol.OP_REMOTE -> {
                        openRemotes.update { count -> count + 1 }
                        try {
                            control(it)
                        } finally {
                            openRemotes.update { count -> count - 1 }
                        }
                    }

                    WearProtocol.OP_PLAYER -> {
                        WatchPlayer.follow(it)
                    }

                    else -> {
                        Timber.tag(TAG).w("Unknown watch operation")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                Timber.tag(TAG).d(error, "Watch channel closed operation=%s", operation)
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "Watch request failed operation=%s", operation)
            }
        }
    }

    private data class PlaybackActivity(
        val song: WearSong? = null,
        val isPlaying: Boolean = false,
        val wasActive: Boolean = false,
    )

    private suspend fun sync(connection: WearConnection) {
        val request = connection.receive<WearSyncRequest>()
        val outcomes = edits.apply(request.edits)
        val snapshot = library.snapshot()
        connection.send(
            WearSyncResponse(
                revision = snapshot.revision,
                library = snapshot.library.takeIf { snapshot.revision != request.knownRevision },
                outcomes = outcomes,
            ),
        )
        applicationScope.launch(Dispatchers.IO) { library.loadMissingPlaylists() }
    }

    private suspend fun sendSong(connection: WearConnection) {
        val requested = connection.receive<WearSongRequest>().song
        val song = database.dao().getSongById(requested.id)?.toSongItem() ?: requested.toSongItem()
        val directory = File(context.cacheDir, "wear-export").apply { mkdirs() }
        val file = File.createTempFile("song", null, directory)
        try {
            val mimeType =
                try {
                    audioCacheManager.exportAudio(song, file) {
                        GlobalYouTubeRepository.streamResolver?.resolveRemote(
                            song.id,
                            song.toContentHints().forAudioDownload(),
                            playbackAudioQuality(),
                            sourceSong = song,
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag(TAG).w(error, "Could not prepare a song for the watch")
                    null
                }
            if (mimeType == null) {
                connection.send(WearSongResponse(available = false))
                return
            }
            connection.send(WearSongResponse(available = true, mimeType = mimeType, length = file.length()))
            file.inputStream().use { it.copyTo(connection.output) }
            connection.output.flush()
        } finally {
            file.delete()
        }
    }

    private suspend fun control(connection: WearConnection) {
        if (djStatus != WearDjStatus.WORKING) djStatus = WearDjStatus.READY
        withContext(Dispatchers.Main) { playerConnection.awaitConnected() }
        // Until Spotify answers, the watch would show this phone's own player and control that one instead.
        if (!playerConnection.localPlayback.isPlaying.value) AndroidSpotifyConnect.awaitReady()
        val showsQueue = AtomicBoolean()
        val showsDevices = AtomicBoolean()
        val completedCommands = AtomicInteger()
        val refresh = Channel<Unit>(Channel.CONFLATED)
        coroutineScope {
            val updates =
                launch {
                    var previous: WearRemoteState? = null
                    var sentQueue: List<WearQueueEntry>? = null
                    var sentDevices: List<WearDevice>? = null
                    while (isActive) {
                        val state = withContext(Dispatchers.Main) { remoteState().copy(completedCommands = completedCommands.get()) }
                        val queue = if (showsQueue.get()) withContext(Dispatchers.Main) { upcomingQueue() } else null
                        val devices = if (showsDevices.get()) withContext(Dispatchers.Main) { devices() } else null
                        if (state != previous || queue != sentQueue || devices != sentDevices) {
                            connection.send(
                                state.copy(queue = queue.takeIf { it != sentQueue }, devices = devices.takeIf { it != sentDevices }),
                            )
                        }
                        previous = state
                        sentQueue = queue
                        sentDevices = devices
                        withTimeoutOrNull(REMOTE_UPDATE_INTERVAL_MS) { refresh.receive() }
                    }
                }
            try {
                while (isActive) {
                    val command = runInterruptible { connection.receive<WearRemoteCommand>() }
                    when (command) {
                        WearRemoteCommand.ShowQueue -> {
                            showsQueue.set(true)
                        }

                        WearRemoteCommand.ShowDevices -> {
                            showsDevices.set(true)
                            withContext(Dispatchers.Main) { playerConnection.startCastDiscovery() }
                        }

                        else -> {
                            withContext(Dispatchers.Main) { run(command) }
                        }
                    }
                    completedCommands.incrementAndGet()
                    refresh.trySend(Unit)
                }
            } finally {
                updates.cancel()
                if (showsDevices.get()) withContext(NonCancellable + Dispatchers.Main) { playerConnection.stopCastDiscovery() }
            }
        }
    }

    private fun remoteState(): WearRemoteState {
        val audio = context.getSystemService(AudioManager::class.java)
        val song = playerConnection.currentSong.value
        val device = playbackDevice()
        val djBlock = playerConnection.queueState.value.djBlock
        return WearRemoteState(
            song = song?.toWearSong(),
            isPlaying = playerConnection.isPlaying.value,
            positionMs = playerConnection.currentPositionMs(),
            durationMs = playerConnection.duration.value.coerceAtLeast(0L),
            isShuffled = playerConnection.shuffleModeEnabled.value,
            isSmartShuffled = playerConnection.smartShuffleEnabled.value,
            repeatMode = playerConnection.repeatMode.value,
            isLiked = song != null && SongLikeState.isLiked(song.id),
            volume =
                if (device == null) {
                    audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                } else {
                    playerConnection.volume.value
                },
            deviceName = device?.name,
            dj = WearDjState(djBlock?.theme?.name, djBlock?.label, djStatus),
        )
    }

    private fun playbackDevice(): CastDevice? =
        playerConnection.castState.value
            .takeIf { it.isConnected }
            ?.device

    private fun devices(): List<WearDevice> {
        val active = playbackDevice()
        val phone = WearDevice(THIS_DEVICE_ID, deviceName(context), CastProtocol.METROLIST, CastDeviceKind.PHONE, isActive = active == null)
        val others =
            (listOfNotNull(active) + playerConnection.castDevices.value)
                .distinctBy { it.id }
                .filterNot { it.id == THIS_DEVICE_ID || it.id == WearProtocol.WATCH_DEVICE_ID }
        return listOf(phone) + others.map { WearDevice(it.id, it.name, it.protocol, it.kind, isActive = it.id == active?.id) }
    }

    private fun playOn(deviceId: String) {
        val device =
            if (deviceId == THIS_DEVICE_ID || deviceId == WearProtocol.WATCH_DEVICE_ID) {
                CastDevice(deviceId, name = "", protocol = CastProtocol.METROLIST, host = "", port = 0)
            } else {
                playerConnection.castDevices.value.firstOrNull { it.id == deviceId }
            }
        device?.let(playerConnection::castTo)
    }

    private fun upcomingQueue(): List<WearQueueEntry> {
        val queue = playerConnection.queueState.value
        return queue.entries.drop(queue.currentIndex.coerceAtLeast(0)).take(MAX_QUEUE_ENTRIES).map {
            WearQueueEntry(it.key, it.song.toWearSong(), isSuggestion = it.song.queueSourceTitle.isSmartShuffleQueueSource())
        }
    }

    /** Runs outside the channel, so the DJ starts even when the watch turns its screen off. */
    private fun runDj(
        failure: WearDjStatus,
        action: suspend () -> Boolean,
    ) {
        if (djStatus == WearDjStatus.WORKING) return
        djStatus = WearDjStatus.WORKING
        applicationScope.launch(Dispatchers.Main) {
            var result = failure
            try {
                if (action()) result = WearDjStatus.READY
            } catch (error: TimeoutCancellationException) {
                Timber.tag(TAG).w(error, "The player did not start for the watch")
            } finally {
                djStatus = result
            }
        }
    }

    private fun run(command: WearRemoteCommand) {
        when (command) {
            WearRemoteCommand.TogglePlay -> {
                playerConnection.togglePlayPause()
            }

            WearRemoteCommand.Next -> {
                playerConnection.skipToNext()
            }

            WearRemoteCommand.Previous -> {
                playerConnection.skipToPrevious()
            }

            is WearRemoteCommand.SetPlaying -> {
                if (command.isPlaying) playerConnection.resumePlayback() else playerConnection.pausePlayback()
            }

            is WearRemoteCommand.SeekTo -> {
                playerConnection.seekTo(command.positionMs)
            }

            WearRemoteCommand.MoveToPhone -> {
                Unit
            }

            WearRemoteCommand.ToggleShuffle -> {
                playerConnection.toggleShuffle()
            }

            WearRemoteCommand.CycleRepeat -> {
                playerConnection.cycleRepeatMode()
            }

            WearRemoteCommand.ToggleLike -> {
                playerConnection.currentSong.value?.let(SongLikeState::toggleLike)
            }

            is WearRemoteCommand.SetVolume -> {
                if (playbackDevice() != null) {
                    playerConnection.setVolume(command.volume.coerceIn(0f, 1f))
                    return
                }
                val audio = context.getSystemService(AudioManager::class.java)
                val level = (command.volume.coerceIn(0f, 1f) * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
            }

            WearRemoteCommand.StartDj -> {
                runDj(WearDjStatus.NOT_READY) { playerConnection.startDj() }
            }

            WearRemoteCommand.ChangeDjTheme -> {
                playerConnection.changeDjTheme()
            }

            WearRemoteCommand.StopDj -> {
                playerConnection.stopDj()
            }

            is WearRemoteCommand.AskDj -> {
                runDj(WearDjStatus.NOTHING_FOUND) { playerConnection.askDj(command.request) }
            }

            is WearRemoteCommand.PlayQueue -> {
                if (command.songs.isNotEmpty()) {
                    playerConnection.playQueue(
                        songs = command.songs.map { it.toSongItem() },
                        startIndex = command.startIndex.coerceIn(command.songs.indices),
                        queueTitle = command.title,
                    )
                    if (command.positionMs > 0L) playerConnection.seekTo(command.positionMs)
                }
            }

            is WearRemoteCommand.AddToQueue -> {
                playerConnection.addToQueue(listOf(command.song.toSongItem()), playNext = command.playNext)
            }

            is WearRemoteCommand.SkipTo -> {
                playerConnection.skipToQueueEntry(command.key, backward = false)
            }

            is WearRemoteCommand.PlayOn -> {
                playOn(command.deviceId)
            }

            WearRemoteCommand.ShowQueue, WearRemoteCommand.ShowDevices -> {}
        }
    }

    private companion object {
        const val TAG = "WearRequestHandler"
        const val PLAYBACK_CHANGE_DELAY_MS = 2_000L
        const val PAUSED_ACTIVE_MS = 10 * 60_000L
        const val REMOTE_UPDATE_INTERVAL_MS = 1_000L
        const val REMOTE_OPEN_TIMEOUT_MS = 20_000L

        /** Keeps each change of song small enough for Bluetooth. */
        const val MAX_QUEUE_ENTRIES = 100
    }
}
