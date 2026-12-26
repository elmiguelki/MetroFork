package com.metrolist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Text
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.action_download
import com.metrolist.shared.generated.resources.delete
import com.metrolist.shared.generated.resources.delete_playlist_question
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.more_options
import com.metrolist.shared.generated.resources.nothing_to_show
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.playlist_name
import com.metrolist.shared.generated.resources.remove_download
import com.metrolist.shared.generated.resources.rename
import com.metrolist.shared.generated.resources.shuffle
import com.metrolist.shared.generated.resources.song_count
import com.metrolist.shared.generated.resources.wear_download_progress
import com.metrolist.shared.generated.resources.wear_play_on_phone
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.data.OfflineStore
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.PhoneRemote
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
fun PlaylistScreen(
    requestedId: String,
    navigator: Navigator,
) {
    val library = koinInject<LibraryStore>()
    val offlineStore = koinInject<OfflineStore>()
    val player = koinInject<PlaybackClient>()
    val remote = koinInject<PhoneRemote>()
    val phoneRequest = rememberPhoneRequest()
    val view by library.view.collectAsState()
    val offline by offlineStore.state.collectAsState()
    val playback by player.state.collectAsState()
    var confirmsDeletion by remember { mutableStateOf(false) }
    // A playlist created on the watch gets its final ID while this screen may be open.
    val playlist = view.playlist(library.currentPlaylistId(requestedId))
    if (playlist == null) {
        LaunchedEffect(Unit) { navigator.back() }
        return
    }
    val songs = remember(view, playlist) { view.songs(playlist) }
    val rename = rememberTextInput(stringResource(Res.string.playlist_name)) { library.renamePlaylist(playlist.id, it) }

    val name = playlist.displayName()

    ListScreen { spec ->
        item(key = "header") { Header(name, spec) }
        if (songs.isEmpty()) {
            item(key = "empty") { Note(stringResource(if (playlist.isComplete) Res.string.nothing_to_show else Res.string.loading), spec) }
        } else {
            item(key = "play") {
                ListButton(
                    stringResource(Res.string.play),
                    spec,
                    onClick = {
                        player.play(songs)
                        navigator.player()
                    },
                    icon = MetrolistIcons.Filled.PlayArrow,
                    secondary = pluralStringResource(Res.plurals.song_count, songs.size, songs.size),
                    colors = ButtonDefaults.buttonColors(),
                )
            }
            item(key = "shuffle") {
                ListButton(
                    stringResource(Res.string.shuffle),
                    spec,
                    onClick = {
                        player.play(songs, shuffled = true)
                        navigator.player()
                    },
                    icon = MetrolistIcons.Filled.Shuffle,
                )
            }
            item(key = "phone") {
                ListButton(
                    stringResource(Res.string.wear_play_on_phone),
                    spec,
                    onClick = {
                        phoneRequest.run(
                            PhoneAction.PLAY,
                            send = { remote.play(songs, startIndex = 0, positionMs = 0L, title = name) },
                            onAccepted = {
                                player.pause()
                                navigator.remote()
                            },
                        )
                    },
                    icon = MetrolistIcons.Filled.Devices,
                    secondary = phoneRequest.status(PhoneAction.PLAY),
                    enabled = !phoneRequest.isRunning,
                )
            }
            item(key = "download") {
                if (playlist.id in offline.playlistIds) {
                    val stored = songs.count { it.id in offline.songs }
                    ListButton(
                        stringResource(Res.string.remove_download),
                        spec,
                        onClick = { offlineStore.removePlaylist(playlist.id) },
                        icon = MetrolistIcons.Filled.Delete,
                        secondary = stringResource(Res.string.wear_download_progress, stored, songs.size),
                    )
                } else {
                    ListButton(
                        stringResource(Res.string.action_download),
                        spec,
                        onClick = { offlineStore.keepPlaylist(playlist.id) },
                        icon = MetrolistIcons.Filled.Download,
                    )
                }
            }
        }
        items(songs, key = { it.id }) { song ->
            MediaButton(
                song.title,
                song.subtitle(),
                song.thumbnail,
                spec,
                onClick = {
                    player.play(songs, songs.indexOf(song))
                    navigator.player()
                },
                onLongClick = { navigator.songOptions(song, playlist.id) },
                longClickLabel = stringResource(Res.string.more_options),
                isDownloaded = song.id in offline.songs,
                isCurrent = song.id == playback.song?.id,
            )
        }
        if (playlist.isEditable && playlist.id != WearProtocol.LIKED_PLAYLIST_ID) {
            item(key = "rename") { ListButton(stringResource(Res.string.rename), spec, rename, MetrolistIcons.Filled.Edit) }
            item(key = "delete") {
                ListButton(stringResource(Res.string.delete), spec, { confirmsDeletion = true }, MetrolistIcons.Filled.Delete)
            }
        }
    }

    AlertDialog(
        visible = confirmsDeletion,
        onDismissRequest = { confirmsDeletion = false },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = {
                    confirmsDeletion = false
                    library.deletePlaylist(playlist.id)
                },
            )
        },
        title = { Text(stringResource(Res.string.delete_playlist_question)) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { confirmsDeletion = false }) },
        text = { Text(playlist.name) },
    )
}
