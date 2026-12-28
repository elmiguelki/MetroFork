package com.metrolist.wear.sync

import android.os.SystemClock
import com.metrolist.shared.wear.WearDevice
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearQueueEntry
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.shared.wear.WearRemoteState
import com.metrolist.shared.wear.WearSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.io.IOException

/** Shows and controls what plays on the phone. */
class PhoneRemote(
    private val link: PhoneLink,
) {
    private val commands = Channel<WearRemoteCommand>(Channel.BUFFERED)

    /** Two screens overlap while one replaces the other. */
    private val observing = Mutex()
    private val mutableState = MutableStateFlow<WearRemoteState?>(null)

    /** Null until the phone answers. */
    val state: StateFlow<WearRemoteState?> = mutableState
    val isUnavailable = MutableStateFlow(false)
    private val mutableQueue = MutableStateFlow<List<WearQueueEntry>?>(null)

    /** The current song and what follows it. Null until the phone answers an [observe] that asks for it. */
    val queue: StateFlow<List<WearQueueEntry>?> = mutableQueue

    private val mutableDevices = MutableStateFlow<List<WearDevice>?>(null)

    /** Where the music can play, without this watch. Null until the phone answers an [observe] that asks for it. */
    val devices: StateFlow<List<WearDevice>?> = mutableDevices

    /** What the user just set. The phone's states lag behind it, and the next change builds on it. */
    @Volatile
    private var expected = Expected()

    private class Expected(
        val volume: Float? = null,
        val isPlaying: Boolean? = null,
        val untilMs: Long = 0L,
    )

    fun send(command: WearRemoteCommand) {
        val previous = expected.takeIf { SystemClock.elapsedRealtime() < it.untilMs } ?: Expected()
        val untilMs = SystemClock.elapsedRealtime() + EXPECTED_MS
        when (command) {
            is WearRemoteCommand.SetVolume -> expected = Expected(command.volume, previous.isPlaying, untilMs)
            is WearRemoteCommand.SetPlaying -> expected = Expected(previous.volume, command.isPlaying, untilMs)
            else -> Unit
        }
        mutableState.update { it?.withExpected() }
        commands.trySend(command)
    }

    private fun WearRemoteState.withExpected(): WearRemoteState {
        val current = expected.takeIf { SystemClock.elapsedRealtime() < it.untilMs } ?: return this
        return copy(volume = current.volume ?: volume, isPlaying = current.isPlaying ?: isPlaying)
    }

    /** Stays connected until cancelled. [request] asks for more than the player's state. */
    suspend fun observe(request: WearRemoteCommand? = null) =
        observing.withLock {
            try {
                while (true) {
                    try {
                        connect(request)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: IOException) {
                        Timber.d(error, "Phone remote disconnected")
                        isUnavailable.value = true
                    }
                    delay(RECONNECT_MS)
                }
            } finally {
                mutableState.value = null
                mutableQueue.value = null
                mutableDevices.value = null
                isUnavailable.value = false
                expected = Expected()
                // Not at the start: the watch's text input delivers its answer before the screen connects again.
                while (commands.tryReceive().isSuccess) Unit
            }
        }

    private suspend fun connect(request: WearRemoteCommand?) =
        link.open(WearProtocol.OP_REMOTE).useCancellable { connection ->
            coroutineScope {
                request?.let { connection.send(it) }
                val sender = launch { for (command in commands) connection.send(command) }
                try {
                    while (isActive) {
                        val state = connection.receive<WearRemoteState>()
                        mutableState.value = state.withExpected()
                        state.queue?.let { mutableQueue.value = it }
                        state.devices?.let { mutableDevices.value = it }
                        isUnavailable.value = false
                    }
                } finally {
                    sender.cancel()
                }
            }
        }

    /** Moves a queue to the phone. Reports whether the phone accepted it. */
    suspend fun play(
        songs: List<WearSong>,
        startIndex: Int,
        positionMs: Long,
        title: String? = null,
    ): Boolean {
        val songId = songs[startIndex].id
        // The phone also shows the song while this watch plays it, so the song alone proves nothing.
        return request(WearRemoteCommand.PlayQueue(songs, startIndex, title, positionMs)) {
            it.completedCommands > 0 &&
                it.song?.id == songId
        }
    }

    /** Adds a song to the phone's queue. Reports whether the phone did it. */
    suspend fun add(
        song: WearSong,
        playNext: Boolean,
    ): Boolean = request(WearRemoteCommand.AddToQueue(song, playNext)) { it.completedCommands > 0 }

    /** Continues the music on another device. Reports whether the phone passed it on. */
    suspend fun playOn(deviceId: String): Boolean = request(WearRemoteCommand.PlayOn(deviceId)) { it.completedCommands > 0 }

    /** Sends one command on its own channel, so it does not depend on a screen that observes the phone. */
    private suspend fun request(
        command: WearRemoteCommand,
        isDone: (WearRemoteState) -> Boolean,
    ): Boolean =
        try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                link.open(WearProtocol.OP_REMOTE).useCancellable { connection ->
                    connection.receive<WearRemoteState>()
                    connection.send(command)
                    while (!isDone(connection.receive<WearRemoteState>())) Unit
                }
            }
            true
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            Timber.d(error, "Phone did not run a command")
            false
        }

    private companion object {
        const val RECONNECT_MS = 3_000L
        const val EXPECTED_MS = 3_000L
        const val REQUEST_TIMEOUT_MS = 20_000L
    }
}
