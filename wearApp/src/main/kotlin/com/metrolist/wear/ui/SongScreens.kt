package com.metrolist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.wear.compose.foundation.lazy.items
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.action_like
import com.metrolist.shared.generated.resources.add_to_playlist
import com.metrolist.shared.generated.resources.add_to_queue
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.new_playlist
import com.metrolist.shared.generated.resources.play_next
import com.metrolist.shared.generated.resources.playlist_name
import com.metrolist.shared.generated.resources.remove_from_playlist
import com.metrolist.shared.generated.resources.song_count
import com.metrolist.shared.generated.resources.start_radio
import com.metrolist.shared.generated.resources.unlike
import com.metrolist.shared.generated.resources.wear_phone_unavailable
import com.metrolist.shared.generated.resources.wear_play_on_phone
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.PhoneRemote
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

private enum class Handover { NONE, RUNNING, FAILED }

@Composable
fun SongOptionsScreen(
    song: WearSong,
    playlistId: String?,
    navigator: Navigator,
) {
    val library = koinInject<LibraryStore>()
    val player = koinInject<PlaybackClient>()
    val remote = koinInject<PhoneRemote>()
    val view by library.view.collectAsState()
    val playback by player.state.collectAsState()
    val scope = rememberCoroutineScope()
    var handover by remember { mutableStateOf(Handover.NONE) }
    val isLiked = view.isLiked(song.id)
    val playlist = playlistId?.let { view.playlist(library.currentPlaylistId(it)) }

    ListScreen { spec ->
        item { Header(song.title, spec) }
        if (view.isSynced) {
            item {
                ListButton(
                    stringResource(if (isLiked) Res.string.unlike else Res.string.action_like),
                    spec,
                    { library.setLiked(song, !isLiked) },
                    if (isLiked) MetrolistIcons.Filled.Favorite else MetrolistIcons.Filled.FavoriteBorder,
                )
            }
            item {
                ListButton(
                    stringResource(Res.string.add_to_playlist),
                    spec,
                    { navigator.addToPlaylist(song) },
                    MetrolistIcons.AutoMirrored.Filled.PlaylistAdd,
                )
            }
        }
        if (playlist != null && playlist.isEditable && playlist.id != WearProtocol.LIKED_PLAYLIST_ID) {
            item {
                ListButton(
                    stringResource(Res.string.remove_from_playlist),
                    spec,
                    {
                        library.removeSong(playlist.id, song)
                        navigator.back()
                    },
                    MetrolistIcons.Filled.Remove,
                )
            }
        }
        if (song.id != playback.song?.id) {
            item {
                ListButton(
                    stringResource(Res.string.play_next),
                    spec,
                    {
                        player.playNext(song)
                        navigator.back()
                    },
                    MetrolistIcons.AutoMirrored.Filled.PlaylistPlay,
                )
            }
            item {
                ListButton(
                    stringResource(Res.string.add_to_queue),
                    spec,
                    {
                        player.addToQueue(song)
                        navigator.back()
                    },
                    MetrolistIcons.AutoMirrored.Filled.QueueMusic,
                )
            }
        }
        item {
            ListButton(
                stringResource(Res.string.start_radio),
                spec,
                {
                    player.startRadio(song)
                    navigator.player()
                },
                MetrolistIcons.Filled.Radio,
            )
        }
        item {
            ListButton(
                stringResource(Res.string.wear_play_on_phone),
                spec,
                {
                    handover = Handover.RUNNING
                    scope.launch {
                        val continues = song.id == playback.song?.id
                        val accepted =
                            remote.play(
                                songs = if (continues) playback.queue else listOf(song),
                                startIndex = if (continues) playback.index else 0,
                                positionMs = if (continues) player.positionMs else 0L,
                            )
                        handover = if (accepted) Handover.NONE else Handover.FAILED
                        if (accepted) {
                            player.pause()
                            navigator.remote()
                        }
                    }
                },
                MetrolistIcons.Filled.Devices,
                secondary =
                    when (handover) {
                        Handover.NONE -> null
                        Handover.RUNNING -> stringResource(Res.string.loading)
                        Handover.FAILED -> stringResource(Res.string.wear_phone_unavailable)
                    },
                enabled = handover != Handover.RUNNING,
            )
        }
    }
}

@Composable
fun AddToPlaylistScreen(
    song: WearSong,
    navigator: Navigator,
) {
    val library = koinInject<LibraryStore>()
    val view by library.view.collectAsState()
    val playlists = view.playlists.filter { it.isEditable && it.id != WearProtocol.LIKED_PLAYLIST_ID }
    val create =
        rememberTextInput(stringResource(Res.string.playlist_name)) {
            library.addSong(library.createPlaylist(it), song)
            navigator.back()
        }

    ListScreen { spec ->
        item(key = "header") { Header(stringResource(Res.string.add_to_playlist), spec) }
        item(key = "new") { ListButton(stringResource(Res.string.new_playlist), spec, create, MetrolistIcons.Filled.Add) }
        items(playlists, key = { it.id }) { playlist ->
            MediaButton(
                playlist.name,
                pluralStringResource(Res.plurals.song_count, playlist.songIds.size, playlist.songIds.size),
                playlist.thumbnail,
                spec,
                onClick = {
                    library.addSong(playlist.id, song)
                    navigator.back()
                },
            )
        }
    }
}
