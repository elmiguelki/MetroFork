package com.metrolist.wear.sync

import com.metrolist.shared.wear.WearProtocol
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

    fun send(command: WearRemoteCommand) {
        commands.trySend(command)
    }

    /** Stays connected until cancelled. */
    suspend fun observe() =
        observing.withLock {
            try {
                while (true) {
                    try {
                        connect()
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
                isUnavailable.value = false
                // Not at the start: the watch's text input delivers its answer before the screen connects again.
                while (commands.tryReceive().isSuccess) Unit
            }
        }

    private suspend fun connect() =
        link.open(WearProtocol.OP_REMOTE).useCancellable { connection ->
            coroutineScope {
                val sender = launch { for (command in commands) connection.send(command) }
                try {
                    while (isActive) {
                        mutableState.value = connection.receive<WearRemoteState>()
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
    ): Boolean =
        try {
            withTimeout(PLAY_TIMEOUT_MS) {
                link.open(WearProtocol.OP_REMOTE).useCancellable { connection ->
                    connection.receive<WearRemoteState>()
                    connection.send<WearRemoteCommand>(WearRemoteCommand.PlayQueue(songs, startIndex, positionMs = positionMs))
                    val songId = songs[startIndex].id
                    while (connection.receive<WearRemoteState>().song?.id != songId) Unit
                }
            }
            true
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            Timber.d(error, "Phone did not take over playback")
            false
        }

    private companion object {
        const val RECONNECT_MS = 3_000L
        const val PLAY_TIMEOUT_MS = 20_000L
    }
}
