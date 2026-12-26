package com.metrolist.android.wear

import android.content.Context
import android.media.AudioManager
import com.metrolist.android.playback.AudioCacheManager
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.playback.forAudioDownload
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.playback.djBlock
import com.metrolist.shared.playback.isSmartShuffleQueueSource
import com.metrolist.shared.playback.playbackAudioQuality
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.wear.WearConnection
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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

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
    val activeSong: Flow<WearSong?> =
        combine(playerConnection.currentSong, playerConnection.isPlaying) { song, isPlaying -> song?.toWearSong() to isPlaying }
            .distinctUntilChanged()
            .scan(PlaybackActivity()) { previous, (song, isPlaying) ->
                PlaybackActivity(song, isPlaying, wasActive = isPlaying || previous.wasActive)
            }.transformLatest { activity ->
                // Hides the short stops between songs, and gives another app time to start.
                delay(PLAYBACK_CHANGE_DELAY_MS)
                val isInterrupted = !activity.isPlaying && context.getSystemService(AudioManager::class.java).isMusicActive
                emit(activity.song.takeIf { activity.wasActive && !isInterrupted })
                if (!activity.isPlaying) {
                    delay(PAUSED_ACTIVE_MS)
                    emit(null)
                }
            }.distinctUntilChanged()

    @Volatile
    private var djStatus = WearDjStatus.READY

    suspend fun handle(
        operation: String,
        connection: WearConnection,
    ) = withContext(Dispatchers.IO) {
        connection.use {
            try {
                when (operation) {
                    WearProtocol.OP_SYNC -> sync(it)
                    WearProtocol.OP_SONG -> sendSong(it)
                    WearProtocol.OP_REMOTE -> control(it)
                    else -> Timber.tag(TAG).w("Unknown watch operation")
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
        val showsQueue = AtomicBoolean()
        val completedCommands = AtomicInteger()
        coroutineScope {
            val updates =
                launch {
                    var previous: WearRemoteState? = null
                    var sentQueue: List<WearQueueEntry>? = null
                    while (isActive) {
                        val state = withContext(Dispatchers.Main) { remoteState().copy(completedCommands = completedCommands.get()) }
                        val queue = if (showsQueue.get()) withContext(Dispatchers.Main) { upcomingQueue() } else null
                        if (state != previous || queue != sentQueue) connection.send(state.copy(queue = queue.takeIf { it != sentQueue }))
                        previous = state
                        sentQueue = queue
                        delay(REMOTE_UPDATE_INTERVAL_MS)
                    }
                }
            try {
                while (isActive) {
                    val command = runInterruptible { connection.receive<WearRemoteCommand>() }
                    if (command == WearRemoteCommand.ShowQueue) {
                        showsQueue.set(true)
                    } else {
                        withContext(Dispatchers.Main) { run(command) }
                    }
                    completedCommands.incrementAndGet()
                }
            } finally {
                updates.cancel()
            }
        }
    }

    private fun remoteState(): WearRemoteState {
        val audio = context.getSystemService(AudioManager::class.java)
        val song = playerConnection.currentSong.value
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
            volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            dj = WearDjState(djBlock?.theme?.name, djBlock?.label, djStatus),
        )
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

            WearRemoteCommand.ShowQueue -> {}
        }
    }

    private companion object {
        const val TAG = "WearRequestHandler"
        const val PLAYBACK_CHANGE_DELAY_MS = 2_000L
        const val PAUSED_ACTIVE_MS = 10 * 60_000L
        const val REMOTE_UPDATE_INTERVAL_MS = 1_000L

        /** Keeps each change of song small enough for Bluetooth. */
        const val MAX_QUEUE_ENTRIES = 100
    }
}
