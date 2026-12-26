package com.metrolist.wear.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.playback.QUEUE_SOURCE_SMART_SHUFFLE
import com.metrolist.shared.playback.SmartShuffleRecommender
import com.metrolist.shared.playback.hasUpcomingSmartSuggestions
import com.metrolist.shared.playback.isLongEnoughForSmartShuffle
import com.metrolist.shared.playback.smartShuffleSlots
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.wear.WearSong
import com.metrolist.shared.wear.toSongItem
import com.metrolist.shared.wear.toWearSong
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.wear.download.StreamCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.random.Random

private const val SONGS_AHEAD = 30
private const val REFILL_SLOTS = 5

data class SmartShuffleState(
    val isEnabled: Boolean = false,
    /** Songs in the queue that the listener did not choose. */
    val suggestedIds: Set<String> = emptySet(),
)

/** The timeline indices in the order they play while shuffle is on. */
fun Player.shuffledOrder(): List<Int> {
    val timeline = currentTimeline
    if (timeline.isEmpty) return emptyList()
    return generateSequence(timeline.getFirstWindowIndex(true)) { index ->
        timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true).takeIf { it != C.INDEX_UNSET }
    }.toList()
}

@OptIn(UnstableApi::class)
fun ExoPlayer.setShuffledOrder(order: List<Int>) = setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), Random.nextLong()))

/** Mixes songs that fit into the queue the watch plays on its own. Call it on the main thread. */
class SmartShuffle(
    private val scope: CoroutineScope,
    private val streams: StreamCache,
) {
    private val mutableState = MutableStateFlow(SmartShuffleState())
    val state: StateFlow<SmartShuffleState> = mutableState
    private var recommender = newRecommender()
    private var loading: Job? = null
    private var triedAtId: String? = null
    private var isRadio = false

    /** A new queue starts without suggestions. */
    fun reset(isRadio: Boolean = false) {
        this.isRadio = isRadio
        loading?.cancel()
        recommender = newRecommender()
        triedAtId = null
        mutableState.value = SmartShuffleState()
    }

    fun restore(suggestedIds: Set<String>) {
        mutableState.value = SmartShuffleState(isEnabled = suggestedIds.isNotEmpty(), suggestedIds)
    }

    /** Moves on from plain shuffle. Returns false when shuffle should turn off instead. */
    fun enable(queue: List<WearSong>): Boolean {
        if (state.value.isEnabled || isRadio || !PlaybackNetworkStateStore.current.connected) return false
        if (!queue.map { it.toSongItem() }.isLongEnoughForSmartShuffle()) return false
        triedAtId = null
        mutableState.update { it.copy(isEnabled = true) }
        return true
    }

    /** Adds suggestions when few are left ahead of the current song. */
    fun extend(player: ExoPlayer) {
        if (!state.value.isEnabled || !player.shuffleModeEnabled || loading?.isActive == true) return
        if (!PlaybackNetworkStateStore.current.connected) return
        val currentId = player.currentMediaItem?.mediaId ?: return
        if (triedAtId == currentId) return
        val (songs, index) = player.queueInPlayOrder()
        val slots = smartShuffleSlots(songs, index, SONGS_AHEAD).size
        if (slots == 0 || (slots < REFILL_SLOTS && songs.hasUpcomingSmartSuggestions(index))) return
        loading =
            scope.launch(Dispatchers.Main) {
                val suggestions = withContext(Dispatchers.IO) { recommender.suggest(songs, index, slots) { true } }
                // Retry with the next song instead of on every queue change.
                triedAtId = currentId
                if (suggestions.isNotEmpty() && player.shuffleModeEnabled) insert(player, suggestions.map { it.toWearSong() })
            }
    }

    // The songs go to the end of the timeline, so only the shuffled order decides when they play.
    private fun insert(
        player: ExoPlayer,
        suggestions: List<WearSong>,
    ) {
        val order = player.shuffledOrder()
        val (songs, index) = player.queueInPlayOrder()
        val firstNew = player.mediaItemCount
        val placed = smartShuffleSlots(songs, index).zip(suggestions)
        if (placed.isEmpty()) return
        val added = placed.map { it.second }
        mutableState.update { it.copy(suggestedIds = it.suggestedIds + added.map(WearSong::id)) }
        added.forEach(streams::register)
        player.addMediaItems(added.map { it.toMediaItem() })
        player.setShuffledOrder(
            order.toMutableList().apply {
                placed.indices.reversed().forEach { add(placed[it].first, firstNew + it) }
            },
        )
    }

    /** Takes the suggestions out once shuffle is off. One that plays stays and hands over to the song that followed the listener's last. */
    fun removeFrom(player: ExoPlayer) {
        val suggested = state.value.suggestedIds
        reset(isRadio)
        if (suggested.isEmpty()) return
        val order = player.shuffledOrder()
        val current = player.currentMediaItemIndex
        val previousOwn =
            order
                .takeWhile { it != current }
                .lastOrNull { player.getMediaItemAt(it).mediaId !in suggested }
        if (previousOwn != null && player.currentMediaItem?.mediaId in suggested) {
            player.moveMediaItem(current, if (current < previousOwn) previousOwn else previousOwn + 1)
        }
        for (index in player.mediaItemCount - 1 downTo 0) {
            if (index != player.currentMediaItemIndex && player.getMediaItemAt(index).mediaId in suggested) player.removeMediaItem(index)
        }
    }

    private fun Player.queueInPlayOrder(): Pair<List<SongItem>, Int> {
        val suggested = state.value.suggestedIds
        val order = shuffledOrder()
        val songs =
            order.map { index ->
                val item = getMediaItemAt(index)
                val song = (item.toWearSong() ?: WearSong(item.mediaId, title = "", artist = "")).toSongItem()
                if (song.id in suggested) song.copy(queueSourceTitle = QUEUE_SOURCE_SMART_SHUFFLE) else song
            }
        return songs to order.indexOf(currentMediaItemIndex)
    }

    private fun newRecommender() =
        SmartShuffleRecommender { songId ->
            try {
                // Watch songs hold all artists in one name. Suggestions need the same form to be recognized as a queued song's other version.
                GlobalYouTube.repository
                    .startRadioQueue(songId)
                    .songs
                    .filterNot { it.isPodcast || it.isUnavailable }
                    .map { it.toWearSong().toSongItem() }
            } catch (error: Exception) {
                if (error !is CancellationException) Timber.w(error, "Smart shuffle found no radio")
                throw error
            }
        }
}
