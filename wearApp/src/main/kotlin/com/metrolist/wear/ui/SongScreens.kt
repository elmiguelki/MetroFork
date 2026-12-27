package com.metrolist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.wear.compose.foundation.lazy.items
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.action_like
import com.metrolist.shared.generated.resources.add_to_playlist
import com.metrolist.shared.generated.resources.add_to_queue
import com.metrolist.shared.generated.resources.new_playlist
import com.metrolist.shared.generated.resources.play_next
import com.metrolist.shared.generated.resources.playlist_name
import com.metrolist.shared.generated.resources.remove_from_playlist
import com.metrolist.shared.generated.resources.song_count
import com.metrolist.shared.generated.resources.start_radio
import com.metrolist.shared.generated.resources.unlike
import com.metrolist.shared.generated.resources.wear_on_phone
import com.metrolist.shared.generated.resources.wear_on_watch
import com.metrolist.shared.generated.resources.wear_play_on_phone
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.PhonePlayback
import com.metrolist.wear.sync.PhoneRemote
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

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
    val phoneRequest = rememberPhoneRequest()
    val isPhonePlaying = koinInject<PhonePlayback>().playing.collectAsState().value != null
    // Without a choice of device, the buttons need no explanation.
    val onWatch = if (isPhonePlaying) stringResource(Res.string.wear_on_watch) else null
    val onPhone = stringResource(Res.string.wear_on_phone)
    val isLiked = view.isLiked(song.id)
    val playlist = playlistId?.let { view.playlist(library.currentPlaylistId(it)) }

    ListScreen { spec ->
        item { Header(song.title, spec) }
        item {
            ListButton(
                stringResource(Res.string.start_radio),
                spec,
                {
                    player.startRadio(song)
                    navigator.player()
                },
                MetrolistIcons.Filled.Radio,
                secondary = onWatch,
            )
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
                    secondary = onWatch,
                )
            }
        }
        if (isPhonePlaying) {
            item {
                ListButton(
                    stringResource(Res.string.play_next),
                    spec,
                    {
                        phoneRequest.run(
                            PhoneAction.PLAY_NEXT,
                            send = { remote.add(song, playNext = true) },
                            onAccepted = navigator::back,
                        )
                    },
                    MetrolistIcons.AutoMirrored.Filled.PlaylistPlay,
                    secondary = phoneRequest.status(PhoneAction.PLAY_NEXT) ?: onPhone,
                    enabled = !phoneRequest.isRunning,
                )
            }
        }
        if (song.id != playback.song?.id) {
            item {
                ListButton(
                    stringResource(Res.string.add_to_queue),
                    spec,
                    {
                        player.addToQueue(song)
                        navigator.back()
                    },
                    MetrolistIcons.AutoMirrored.Filled.QueueMusic,
                    secondary = onWatch,
                )
            }
        }
        if (isPhonePlaying) {
            item {
                ListButton(
                    stringResource(Res.string.add_to_queue),
                    spec,
                    {
                        phoneRequest.run(
                            PhoneAction.ADD_TO_QUEUE,
                            send = { remote.add(song, playNext = false) },
                            onAccepted = navigator::back,
                        )
                    },
                    MetrolistIcons.AutoMirrored.Filled.QueueMusic,
                    secondary = phoneRequest.status(PhoneAction.ADD_TO_QUEUE) ?: onPhone,
                    enabled = !phoneRequest.isRunning,
                )
            }
        }
        item {
            ListButton(
                stringResource(Res.string.wear_play_on_phone),
                spec,
                {
                    val continues = song.id == playback.song?.id
                    phoneRequest.run(
                        PhoneAction.PLAY,
                        send = {
                            remote.play(
                                songs = if (continues) playback.queue else listOf(song),
                                startIndex = if (continues) playback.index else 0,
                                positionMs = if (continues) player.positionMs else 0L,
                            )
                        },
                        onAccepted = {
                            player.pause()
                            navigator.remote()
                        },
                    )
                },
                MetrolistIcons.Filled.Devices,
                secondary = phoneRequest.status(PhoneAction.PLAY),
                enabled = !phoneRequest.isRunning,
            )
        }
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
