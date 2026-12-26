package com.metrolist.wear.ui

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.foundation.lazy.items
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.downloading
import com.metrolist.shared.generated.resources.downloads
import com.metrolist.shared.generated.resources.storage_in_total
import com.metrolist.shared.generated.resources.wear_download_progress
import com.metrolist.shared.generated.resources.wear_downloads_hint
import com.metrolist.shared.generated.resources.wear_retry_failed
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.data.OfflineStore
import com.metrolist.wear.download.DownloadWorker
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.math.roundToInt

@Composable
fun DownloadsScreen(navigator: Navigator) {
    val context = LocalContext.current
    val store = koinInject<OfflineStore>()
    val view by koinInject<LibraryStore>().view.collectAsState()
    val offline by store.state.collectAsState()
    val progress by store.progress.collectAsState()
    val failed by store.failedSongIds.collectAsState()
    val playlists = view.playlists.filter { it.id in offline.playlistIds }

    ListScreen { spec ->
        item(key = "header") { Header(stringResource(Res.string.downloads), spec) }
        if (playlists.isEmpty()) item(key = "hint") { Note(stringResource(Res.string.wear_downloads_hint), spec) }
        progress?.let { current ->
            item(key = "progress") {
                val title = view.song(current.songId)?.title.orEmpty()
                val percent = current.fraction?.let { " ${(it * 100).roundToInt()} %" }.orEmpty()
                Note("${stringResource(Res.string.downloading)}$percent\n$title", spec)
            }
        }
        if (failed.isNotEmpty()) {
            item(key = "failed") {
                ListButton(
                    pluralStringResource(Res.plurals.wear_retry_failed, failed.size, failed.size),
                    spec,
                    {
                        store.retryFailed()
                        DownloadWorker.enqueue(context)
                    },
                    MetrolistIcons.Filled.Refresh,
                )
            }
        }
        items(playlists, key = { it.id }) { playlist ->
            val stored = playlist.songIds.count { it in offline.songs }
            MediaButton(
                playlist.displayName(),
                stringResource(Res.string.wear_download_progress, stored, playlist.songIds.size),
                playlist.thumbnail,
                spec,
                onClick = { navigator.playlist(playlist.id) },
                isDownloaded = stored == playlist.songIds.size,
            )
        }
        if (offline.songs.isNotEmpty()) {
            item(key = "storage") {
                val bytes = Formatter.formatShortFileSize(context, offline.songs.values.sumOf { it.bytes })
                Note(stringResource(Res.string.storage_in_total, bytes), spec)
            }
        }
    }
}
