package com.metrolist.android.playback

import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.Player
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.android.listentogether.AndroidListenTogetherManager
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.DjBlock
import com.metrolist.shared.playback.DjLibrary
import com.metrolist.shared.playback.DjPlanner
import com.metrolist.shared.playback.DjRequestFinder
import com.metrolist.shared.playback.DjTheme
import com.metrolist.shared.playback.djBlock
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The songs left in the queue when the next block is added. */
private const val REFILL_AT_SONGS = 2
private const val SKIP_BEFORE_MS = 30_000L

/** Keeps a DJ queue going. Runs on the main thread, like the queue. */
internal class AndroidDjSession(
    private val scope: CoroutineScope,
    private val player: AndroidPlaybackPlayer,
    private val queue: AndroidQueueCoordinator,
    private val library: DjLibrary,
    private val host: AndroidDjHost,
    private val requests: DjRequestFinder,
    private val analyze: (List<SongItem>) -> Unit,
) {
    private var planner = newPlanner()
    private var plannedSessionId: Long? = null

    /** The next block is planned ahead, so changing the theme does not wait for the network. */
    private var planned: Deferred<DjBlock?>? = null
    private var extension: Job? = null
    private var switching: Job? = null
    private var failedEntryKey: Long? = null
    private var switchedFrom: SongItem? = null

    private fun newPlanner() = DjPlanner(library) { !BlockedContent.isHiddenFromFeeds(it) && !SoundProof.matches(it) }

    /** Returns false when there is no listening history or connection to start from. */
    suspend fun start(isCurrent: () -> Boolean): Boolean {
        val opener = newPlanner()
        val songs =
            queue.withQueueLoading {
                opener.next(emptyList())?.let { opener.arrange(it, previous = null, queue = emptyList()) }
            }
        if (songs.isNullOrEmpty()) return false
        if (isCurrent()) begin(opener, songs)
        return true
    }

    /** Plays what the listener asks for, in this session or a new one. Returns false when nothing fits [text]. */
    suspend fun ask(
        text: String,
        isCurrent: () -> Boolean,
    ): Boolean =
        queue.withQueueLoading {
            val request = requests.find(text) ?: return@withQueueLoading false
            if (!isCurrent()) return@withQueueLoading true
            if (!canPlan()) {
                val opener = newPlanner()
                val songs = opener.request(request)?.let { opener.arrange(it, previous = null, queue = emptyList()) }
                if (songs.isNullOrEmpty()) return@withQueueLoading false
                if (isCurrent()) begin(opener, songs)
                return@withQueueLoading true
            }
            useCurrentSession()
            val block = planner.request(request) ?: return@withQueueLoading false
            extension?.cancel()
            switching?.cancel()
            dropPlanned()
            val sessionId = queue.queueSessionId
            val previous = player.currentSong.value
            val songs = planner.arrange(block, previous, listOfNotNull(previous))
            if (isCurrent() && sessionId == queue.queueSessionId && songs.isNotEmpty()) switchTo(songs)
            songs.isNotEmpty()
        }

    private fun begin(
        opener: DjPlanner,
        songs: List<SongItem>,
    ) {
        if (!queue.playDj(songs)) return
        reset(opener)
        host.prepare(songs, previous = null, opensSession = true)
        analyze(songs)
        planNext()
    }

    private fun switchTo(songs: List<SongItem>) {
        val previous = player.currentSong.value
        switchedFrom = previous
        host.clear()
        host.prepare(songs, previous)
        queue.switchDjSongs(songs)
        analyze(songs)
        planNext()
    }

    private fun dropPlanned() {
        planned?.cancel()
        planned = null
    }

    fun changeTheme() {
        if (!canPlan() || switching?.isActive == true) return
        useCurrentSession()
        extension?.cancel()
        val sessionId = queue.queueSessionId
        switching =
            scope.launch {
                player.currentSong.value
                    ?.djBlock
                    ?.let {
                        planner.onThemeRejected(it.theme)
                        // The block planned next belongs to the same request.
                        if (it.theme == DjTheme.REQUEST) dropPlanned()
                    }
                val songs = queue.withQueueLoading { nextSongs(player.currentSong.value, playedSongs()) }
                if (songs.isEmpty() || sessionId != queue.queueSessionId || !canPlan()) return@launch
                switchTo(songs)
            }
    }

    /** Ends the session. The current song and the ones already queued stay. */
    fun stop() {
        if (!queue.isDjSession) return
        extension?.cancel()
        switching?.cancel()
        dropPlanned()
        plannedSessionId = null
        host.stop()
        queue.leaveDj()
    }

    fun observe() {
        scope.launch {
            combine(
                player.queueState,
                queue.repeatMode,
                snapshotFlow { queue.isDjSession },
                PlaybackNetworkStateStore.state,
            ) { _, _, _, _ -> }.collect { extend() }
        }
        scope.launch {
            var song: SongItem? = null
            var positionMs = 0L
            combine(player.currentSong, player.currentPosition) { current, position -> current to position }
                .distinctUntilChanged()
                .collect { (current, position) ->
                    val previous = song
                    if (previous?.id == current?.id) {
                        // The position can reset before the song changes.
                        if (position > 0L) positionMs = position
                    } else {
                        val skipped = previous?.djBlock != null && positionMs in 1 until SKIP_BEFORE_MS && queue.isDjSession
                        // Changing the theme says nothing about the artist.
                        if (skipped && previous.id != switchedFrom?.id) planner.onSkipped(previous)
                        switchedFrom = null
                        song = current
                        positionMs = 0L
                    }
                }
        }
    }

    private fun canPlan(): Boolean =
        queue.isDjSession && PlaybackNetworkStateStore.current.connected && !AndroidDeviceConnect.manager.remote.isFollowing &&
            !AndroidListenTogetherManager.isGuestPlaybackLocked

    private fun extend() {
        if (!canPlan() || queue.repeatMode.value != Player.REPEAT_MODE_OFF) return
        if (extension?.isActive == true || switching?.isActive == true) return
        val state = player.queueState.value
        val current = state.entries.getOrNull(state.currentIndex) ?: return
        if (state.entries.lastIndex - state.currentIndex > REFILL_AT_SONGS || failedEntryKey == current.key) return
        useCurrentSession()
        val sessionId = queue.queueSessionId
        extension =
            scope.launch {
                val previous = player.songQueue.value.lastOrNull()
                val songs = nextSongs(previous, player.songQueue.value)
                if (sessionId != queue.queueSessionId || !canPlan()) return@launch
                // Retry with the next song instead of on every queue change.
                failedEntryKey = current.key.takeIf { songs.isEmpty() }
                if (songs.isEmpty()) return@launch
                queue.appendDjSongs(songs)
                host.prepare(songs, previous)
                analyze(songs)
                planNext()
            }
    }

    /** A queue restored after a restart, or started again, gets its own planner. */
    private fun useCurrentSession() {
        if (plannedSessionId != queue.queueSessionId) reset(newPlanner())
    }

    private fun reset(newPlanner: DjPlanner) {
        host.clear()
        dropPlanned()
        extension?.cancel()
        planner = newPlanner
        plannedSessionId = queue.queueSessionId
        failedEntryKey = null
    }

    private fun planNext() {
        planned = scope.async { planner.next(player.songQueue.value) }
    }

    private suspend fun nextSongs(
        previous: SongItem?,
        queued: List<SongItem>,
    ): List<SongItem> {
        val ready = planned
        planned = null
        val block = ready?.await() ?: planner.next(queued) ?: return emptyList()
        return planner.arrange(block, previous, queued)
    }

    private fun playedSongs(): List<SongItem> = player.songQueue.value.take(player.currentMediaItemIndex.value + 1)
}
