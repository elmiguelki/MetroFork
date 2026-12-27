package com.metrolist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.wear.compose.foundation.lazy.items
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.device_connect_offline
import com.metrolist.shared.generated.resources.error_unknown
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.more_options
import com.metrolist.shared.generated.resources.retry
import com.metrolist.shared.generated.resources.search
import com.metrolist.shared.generated.resources.search_no_results
import com.metrolist.shared.generated.resources.voice_search_prompt
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.wear.WearSong
import com.metrolist.shared.wear.toWearSong
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.wear.data.OfflineStore
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.PhonePlayback
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import timber.log.Timber

private sealed interface SearchState {
    data object Idle : SearchState

    data object Loading : SearchState

    data object Failed : SearchState

    data class Found(
        val songs: List<WearSong>,
    ) : SearchState
}

@Composable
fun SearchScreen(navigator: Navigator) {
    val player = koinInject<PlaybackClient>()
    val offline by koinInject<OfflineStore>().state.collectAsState()
    val playback by player.state.collectAsState()
    val playingOnPhone by koinInject<PhonePlayback>().playing.collectAsState()
    val network by PlaybackNetworkStateStore.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<SearchState>(SearchState.Idle) }
    val input = rememberTextInput(stringResource(Res.string.voice_search_prompt)) { query = it }
    var asked by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!asked) {
            asked = true
            input()
        }
    }
    LaunchedEffect(query, attempt) {
        if (query.isEmpty()) return@LaunchedEffect
        state = SearchState.Loading
        state =
            try {
                val page =
                    GlobalYouTube.repository.searchFiltered(query, SearchFilter.SONG, allowOfflineFallback = false)
                SearchState.Found(
                    page.items
                        .filterIsInstance<SongItem>()
                        .map { it.toWearSong() }
                        .distinctBy { it.id },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Search failed")
                SearchState.Failed
            }
    }

    ListScreen { spec ->
        item(key = "query") {
            ListButton(query.ifEmpty { stringResource(Res.string.search) }, spec, input, MetrolistIcons.Filled.Search)
        }
        when (val current = state) {
            SearchState.Idle -> {
                Unit
            }

            SearchState.Loading -> {
                item(key = "loading") { Note(stringResource(Res.string.loading), spec) }
            }

            SearchState.Failed -> {
                item(key = "failed") {
                    Note(stringResource(if (network.connected) Res.string.error_unknown else Res.string.device_connect_offline), spec)
                }
                item(key = "retry") { ListButton(stringResource(Res.string.retry), spec, { attempt++ }, MetrolistIcons.Filled.Refresh) }
            }

            is SearchState.Found -> {
                if (current.songs.isEmpty()) item(key = "none") { Note(stringResource(Res.string.search_no_results), spec) }
                items(current.songs, key = { it.id }) { song ->
                    MediaButton(
                        song.title,
                        song.subtitle(),
                        song.thumbnail,
                        spec,
                        onClick = {
                            // A queue that already plays is not replaced without asking.
                            if (playback.isPlaying || playingOnPhone != null) {
                                navigator.songOptions(song)
                            } else {
                                player.startRadio(song)
                                navigator.player()
                            }
                        },
                        onLongClick = { navigator.songOptions(song) },
                        longClickLabel = stringResource(Res.string.more_options),
                        isDownloaded = song.id in offline.songs,
                    )
                }
            }
        }
    }
}
