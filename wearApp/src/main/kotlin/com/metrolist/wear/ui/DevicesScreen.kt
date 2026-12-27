package com.metrolist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.items
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.app_name
import com.metrolist.shared.generated.resources.connected_devices
import com.metrolist.shared.generated.resources.google_cast
import com.metrolist.shared.generated.resources.import_provider_spotify
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.now_playing
import com.metrolist.shared.generated.resources.wear_on_watch
import com.metrolist.shared.generated.resources.wear_phone_unavailable
import com.metrolist.shared.ui.components.icon
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.wear.WearDevice
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.wear.playback.ActivePlayer
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.PhoneRemote
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Moves the music between this watch, the phone and the devices that the phone can reach. */
@Composable
fun DevicesScreen(navigator: Navigator) {
    val remote = koinInject<PhoneRemote>()
    val player = koinInject<PlaybackClient>()
    val activePlayer = koinInject<ActivePlayer>()
    val isElsewhere by activePlayer.isElsewhere.collectAsState()
    val phoneState by remote.state.collectAsState()
    val playback by player.state.collectAsState()
    val devices by remote.devices.collectAsState()
    val isUnavailable by remote.isUnavailable.collectAsState()
    val request = rememberPhoneRequest()
    var requestedId by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { remote.observe(WearRemoteCommand.ShowDevices) } }

    fun moveTo(device: WearDevice) {
        requestedId = device.id
        val movesQueue = !isElsewhere && device.protocol == CastProtocol.METROLIST && playback.queue.isNotEmpty()
        request.run(
            PhoneAction.PLAY_ON,
            send = { if (movesQueue) remote.play(playback.queue, playback.index, player.positionMs) else remote.playOn(device.id) },
            onAccepted = {
                if (movesQueue) player.pause()
                activePlayer.showElsewhere()
                navigator.back()
            },
        )
    }

    ListScreen { spec ->
        item(key = "header") { Header(stringResource(Res.string.connected_devices), spec) }
        item(key = "watch") {
            ListButton(
                stringResource(Res.string.wear_on_watch),
                spec,
                {
                    if (isElsewhere) {
                        requestedId = WearProtocol.WATCH_DEVICE_ID
                        request.run(
                            PhoneAction.PLAY_ON,
                            send = { remote.playOn(WearProtocol.WATCH_DEVICE_ID) },
                            onAccepted = navigator::back,
                        )
                    }
                },
                MetrolistIcons.Outlined.Watch,
                secondary =
                    when {
                        playback.isPlaying -> stringResource(Res.string.now_playing)
                        requestedId == WearProtocol.WATCH_DEVICE_ID -> request.status(PhoneAction.PLAY_ON)
                        else -> null
                    },
                enabled = !request.isRunning,
            )
        }
        when {
            isUnavailable -> item(key = "message") { Note(stringResource(Res.string.wear_phone_unavailable), spec) }
            devices == null -> item(key = "message") { Note(stringResource(Res.string.loading), spec) }
        }
        items(devices.orEmpty(), key = { it.id }) { device ->
            val isActive = isElsewhere && device.isActive
            ListButton(
                device.name,
                spec,
                { if (!isActive) moveTo(device) },
                device.kind.icon ?: MetrolistIcons.Filled.Devices,
                secondary =
                    when {
                        isActive && phoneState?.isPlaying == true -> stringResource(Res.string.now_playing)
                        requestedId == device.id -> request.status(PhoneAction.PLAY_ON) ?: device.appName()
                        else -> device.appName()
                    },
                enabled = !request.isRunning,
            )
        }
    }
}

@Composable
private fun WearDevice.appName(): String? =
    when (protocol) {
        CastProtocol.SPOTIFY -> stringResource(Res.string.import_provider_spotify)
        CastProtocol.METROLIST -> stringResource(Res.string.app_name)
        CastProtocol.GOOGLE_CAST -> stringResource(Res.string.google_cast)
        else -> null
    }
