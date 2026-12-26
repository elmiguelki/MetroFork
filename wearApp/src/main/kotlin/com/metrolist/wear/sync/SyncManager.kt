package com.metrolist.wear.sync

import com.metrolist.shared.wear.WearConnection
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSyncRequest
import com.metrolist.shared.wear.WearSyncResponse
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.data.OfflineStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber

enum class SyncStatus { IDLE, SYNCING, PHONE_UNAVAILABLE, FAILED }

class SyncManager(
    private val link: PhoneLink,
    private val library: LibraryStore,
    private val offline: OfflineStore,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    val status = MutableStateFlow(SyncStatus.IDLE)

    /** Sends every edit as soon as it is made, if the phone is in reach. */
    fun observeEdits() {
        scope.launch {
            library.state
                .map { it.edits.lastOrNull()?.editId }
                .distinctUntilChanged()
                .collect { if (it != null) sync() }
        }
    }

    fun request() {
        scope.launch { sync() }
    }

    suspend fun sync(): SyncStatus =
        mutex.withLock {
            status.value = SyncStatus.SYNCING
            val result =
                try {
                    val current = library.state.value
                    val response =
                        withTimeout(SYNC_TIMEOUT_MS) {
                            link.open(WearProtocol.OP_SYNC).useCancellable { connection ->
                                connection.send(WearSyncRequest(knownRevision = current.revision, edits = current.edits))
                                connection.receive<WearSyncResponse>()
                            }
                        }
                    withContext(Dispatchers.IO) { offline.renamePlaylistIds(library.apply(response)) }
                    SyncStatus.IDLE
                } catch (_: PhoneUnavailableException) {
                    SyncStatus.PHONE_UNAVAILABLE
                } catch (error: Exception) {
                    // A timeout is a cancellation of the exchange, not of this coroutine.
                    if (error is CancellationException && error !is TimeoutCancellationException) throw error
                    Timber.w(error, "Sync failed")
                    SyncStatus.FAILED
                }
            status.value = result
            result
        }

    private companion object {
        const val SYNC_TIMEOUT_MS = 90_000L
    }
}

/** Runs blocking channel I/O and closes the channel when finished or cancelled, which also unblocks a pending read. */
suspend fun <T> WearConnection.useCancellable(block: suspend (WearConnection) -> T): T =
    coroutineScope {
        val closer =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    close()
                }
            }
        try {
            async(Dispatchers.IO) { block(this@useCancellable) }.await()
        } finally {
            closer.cancel()
        }
    }
