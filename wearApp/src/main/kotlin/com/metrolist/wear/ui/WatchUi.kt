package com.metrolist.wear.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong
import kotlinx.coroutines.flow.MutableStateFlow

/** The purple of Metrolist's icon, in the tones Material uses on black. */
private val colors =
    ColorScheme(
        primary = Color(0xFFD0BCFF),
        primaryDim = Color(0xFFB69DF8),
        primaryContainer = Color(0xFF4F378B),
        onPrimary = Color(0xFF381E72),
        onPrimaryContainer = Color(0xFFEADDFF),
    )

/** Screens and the arguments they need. */
class Navigator(
    private val controller: NavController,
) {
    fun back() {
        controller.popBackStack()
    }

    fun player() = open(PLAYER)

    fun queue() = open(QUEUE)

    fun search() = open(SEARCH)

    fun downloads() = open(DOWNLOADS)

    fun remote() = open(REMOTE)

    fun remoteQueue() = open(REMOTE_QUEUE)

    fun devices() = open(DEVICES)

    fun dj() = open(DJ)

    fun playlist(id: String) = open("$PLAYLIST/${Uri.encode(id)}")

    fun songOptions(
        song: WearSong,
        playlistId: String? = null,
    ) = open("$SONG/${encode(song)}?$ARG_PLAYLIST=${Uri.encode(playlistId.orEmpty())}")

    fun addToPlaylist(song: WearSong) = open("$ADD/${encode(song)}")

    private fun open(route: String) = controller.navigate(route) { launchSingleTop = true }

    private fun encode(song: WearSong) = Uri.encode(WearProtocol.json.encodeToString(WearSong.serializer(), song))

    companion object {
        const val HOME = "home"
        const val PLAYER = "player"
        const val QUEUE = "queue"
        const val SEARCH = "search"
        const val DOWNLOADS = "downloads"
        const val REMOTE = "remote"
        const val REMOTE_QUEUE = "remote-queue"
        const val DEVICES = "devices"
        const val DJ = "dj"
        const val PLAYLIST = "playlist"
        const val SONG = "song"
        const val ADD = "add"
        const val ARG_ID = "id"
        const val ARG_SONG = "song"
        const val ARG_PLAYLIST = "playlist"
    }
}

private fun NavBackStackEntry.song(): WearSong =
    WearProtocol.json.decodeFromString(WearSong.serializer(), checkNotNull(arguments?.getString(Navigator.ARG_SONG)))

@Composable
fun WatchUi(requestedScreen: MutableStateFlow<String?>) {
    val controller = rememberSwipeDismissableNavController()
    val navigator = Navigator(controller)
    val requested by requestedScreen.collectAsState()
    LaunchedEffect(requested) {
        when (requested) {
            Navigator.PLAYER -> navigator.player()
            Navigator.REMOTE -> navigator.remote()
        }
        requestedScreen.value = null
    }
    MaterialTheme(colorScheme = colors) {
        AppScaffold {
            SwipeDismissableNavHost(controller, startDestination = Navigator.HOME) {
                composable(Navigator.HOME) { HomeScreen(navigator) }
                composable(Navigator.PLAYER) { PlayerScreen(navigator) }
                composable(Navigator.QUEUE) { QueueScreen(navigator) }
                composable(Navigator.SEARCH) { SearchScreen(navigator) }
                composable(Navigator.DOWNLOADS) { DownloadsScreen(navigator) }
                composable(Navigator.REMOTE) { RemoteScreen(navigator) }
                composable(Navigator.REMOTE_QUEUE) { RemoteQueueScreen(navigator) }
                composable(Navigator.DEVICES) { DevicesScreen(navigator) }
                composable(Navigator.DJ) { DjScreen(navigator) }
                composable("${Navigator.PLAYLIST}/{${Navigator.ARG_ID}}") {
                    PlaylistScreen(checkNotNull(it.arguments?.getString(Navigator.ARG_ID)), navigator)
                }
                composable("${Navigator.SONG}/{${Navigator.ARG_SONG}}?${Navigator.ARG_PLAYLIST}={${Navigator.ARG_PLAYLIST}}") {
                    SongOptionsScreen(it.song(), it.arguments?.getString(Navigator.ARG_PLAYLIST)?.ifEmpty { null }, navigator)
                }
                composable("${Navigator.ADD}/{${Navigator.ARG_SONG}}") { AddToPlaylistScreen(it.song(), navigator) }
            }
        }
    }
}
