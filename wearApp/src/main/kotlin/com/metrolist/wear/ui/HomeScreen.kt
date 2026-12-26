package com.metrolist.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.transformedHeight
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.dj
import com.metrolist.shared.generated.resources.downloads
import com.metrolist.shared.generated.resources.library
import com.metrolist.shared.generated.resources.library_empty
import com.metrolist.shared.generated.resources.liked_songs
import com.metrolist.shared.generated.resources.new_playlist
import com.metrolist.shared.generated.resources.now_playing
import com.metrolist.shared.generated.resources.playlist_name
import com.metrolist.shared.generated.resources.search
import com.metrolist.shared.generated.resources.song_count
import com.metrolist.shared.generated.resources.wear_control_phone
import com.metrolist.shared.generated.resources.wear_library_hint
import com.metrolist.shared.generated.resources.wear_on_phone
import com.metrolist.shared.generated.resources.wear_phone_unavailable
import com.metrolist.shared.generated.resources.wear_sync_failed
import com.metrolist.shared.generated.resources.wear_sync_now
import com.metrolist.shared.generated.resources.wear_syncing
import com.metrolist.shared.generated.resources.wear_use_speaker
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.wear.WearPlaylist
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.data.OfflineStore
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.playback.WatchSettings
import com.metrolist.wear.sync.SyncManager
import com.metrolist.wear.sync.SyncStatus
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
fun WearPlaylist.displayName(): String = if (id == WearProtocol.LIKED_PLAYLIST_ID) stringResource(Res.string.liked_songs) else name

@Composable
fun HomeScreen(navigator: Navigator) {
    val library = koinInject<LibraryStore>()
    val sync = koinInject<SyncManager>()
    val settings = koinInject<WatchSettings>()
    val view by library.view.collectAsState()
    val offline by koinInject<OfflineStore>().state.collectAsState()
    val playback by koinInject<PlaybackClient>().state.collectAsState()
    val syncStatus by sync.status.collectAsState()
    val useSpeaker by settings.useSpeaker.collectAsState()
    val createPlaylist = rememberTextInput(stringResource(Res.string.playlist_name)) { navigator.playlist(library.createPlaylist(it)) }

    ListScreen { spec ->
        playback.song?.let { song ->
            item(key = "now-playing-header") { Header(stringResource(Res.string.now_playing), spec) }
            item(key = "now-playing") {
                MediaButton(song.title, song.subtitle(), song.thumbnail, spec, onClick = navigator::player, isCurrent = playback.isPlaying)
            }
        }
        item(key = "actions") {
            Row(
                // Any wider or higher and the outer buttons leave the round display.
                Modifier.fillMaxWidth().transformedHeight(this, spec).padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            ) {
                Shortcut(MetrolistIcons.Filled.Search, stringResource(Res.string.search), navigator::search)
                Shortcut(MetrolistIcons.Filled.Download, stringResource(Res.string.downloads), navigator::downloads)
                Shortcut(MetrolistIcons.Filled.Devices, stringResource(Res.string.wear_control_phone), navigator::remote)
            }
        }
        item(key = "dj") {
            ListButton(
                stringResource(Res.string.dj),
                spec,
                navigator::dj,
                MetrolistIcons.Filled.Album,
                secondary = stringResource(Res.string.wear_on_phone),
            )
        }
        item(key = "library-header") { Header(stringResource(Res.string.library), spec) }
        if (view.playlists.isEmpty()) {
            item(key = "library-hint") {
                Note(stringResource(if (view.isSynced) Res.string.library_empty else Res.string.wear_library_hint), spec)
            }
        }
        items(view.playlists, key = { it.id }) { playlist ->
            MediaButton(
                playlist.displayName(),
                pluralStringResource(Res.plurals.song_count, playlist.songIds.size, playlist.songIds.size),
                playlist.thumbnail,
                spec,
                onClick = { navigator.playlist(playlist.id) },
                isDownloaded = playlist.id in offline.playlistIds && playlist.songIds.all { it in offline.songs },
                placeholder =
                    if (playlist.id == WearProtocol.LIKED_PLAYLIST_ID) MetrolistIcons.Filled.Favorite else MetrolistIcons.Filled.MusicNote,
            )
        }
        item(key = "new-playlist") {
            ListButton(stringResource(Res.string.new_playlist), spec, createPlaylist, MetrolistIcons.Filled.Add, enabled = view.isSynced)
        }
        item(key = "sync") {
            ListButton(
                stringResource(Res.string.wear_sync_now),
                spec,
                sync::request,
                MetrolistIcons.Filled.Sync,
                secondary =
                    when (syncStatus) {
                        SyncStatus.IDLE -> null
                        SyncStatus.SYNCING -> stringResource(Res.string.wear_syncing)
                        SyncStatus.PHONE_UNAVAILABLE -> stringResource(Res.string.wear_phone_unavailable)
                        SyncStatus.FAILED -> stringResource(Res.string.wear_sync_failed)
                    },
                enabled = syncStatus != SyncStatus.SYNCING,
            )
        }
        item(key = "speaker") {
            SwitchButton(
                checked = useSpeaker,
                onCheckedChange = settings::setUseSpeaker,
                modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                transformation = SurfaceTransformation(spec),
                label = { Text(stringResource(Res.string.wear_use_speaker)) },
            )
        }
    }
}

@Composable
private fun Shortcut(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(onClick, Modifier.size(IconButtonDefaults.SmallButtonSize)) { Icon(icon, label) }
}
