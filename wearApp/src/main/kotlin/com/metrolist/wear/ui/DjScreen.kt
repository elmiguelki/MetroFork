package com.metrolist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.dj
import com.metrolist.shared.generated.resources.dj_ask
import com.metrolist.shared.generated.resources.dj_change_theme
import com.metrolist.shared.generated.resources.dj_not_ready
import com.metrolist.shared.generated.resources.dj_request_failed
import com.metrolist.shared.generated.resources.dj_stop
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.voice_search_prompt
import com.metrolist.shared.generated.resources.wear_phone_unavailable
import com.metrolist.shared.ui.components.djThemeTitle
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.wear.WearDjStatus
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.wear.sync.PhoneRemote
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Starts and steers the DJ on the phone. */
@Composable
fun DjScreen(navigator: Navigator) {
    val remote = koinInject<PhoneRemote>()
    val state by remote.state.collectAsState()
    val isUnavailable by remote.isUnavailable.collectAsState()
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { remote.observe() } }
    val ask = rememberTextInput(stringResource(Res.string.voice_search_prompt)) { remote.send(WearRemoteCommand.AskDj(it)) }
    val current = state.takeUnless { isUnavailable }
    val block = current?.dj?.block
    val song = current?.song
    val isReady = current != null && current.dj.status != WearDjStatus.WORKING
    val message =
        when {
            isUnavailable -> stringResource(Res.string.wear_phone_unavailable)
            current == null -> stringResource(Res.string.loading)
            else -> djMessage(current.dj.status)
        }

    ListScreen { spec ->
        item(key = "header") { Header(if (block == null) stringResource(Res.string.dj) else djThemeTitle(block), spec) }
        if (block != null && song != null) {
            item(key = "song") {
                MediaButton(
                    song.title,
                    song.subtitle(),
                    song.thumbnail,
                    spec,
                    onClick = navigator::remote,
                    isCurrent = current.isPlaying,
                )
            }
        }
        item(key = "play") {
            if (block == null) {
                ListButton(
                    stringResource(Res.string.play),
                    spec,
                    { remote.send(WearRemoteCommand.StartDj) },
                    MetrolistIcons.Rounded.PlayArrow,
                    enabled = isReady,
                )
            } else {
                ListButton(
                    stringResource(Res.string.dj_change_theme),
                    spec,
                    { remote.send(WearRemoteCommand.ChangeDjTheme) },
                    MetrolistIcons.Filled.Refresh,
                    enabled = isReady,
                )
            }
        }
        if (message != null) item(key = "message") { Note(message, spec) }
        item(key = "ask") {
            ListButton(stringResource(Res.string.dj_ask), spec, ask, MetrolistIcons.Rounded.Mic, enabled = isReady)
        }
        if (block != null) {
            item(key = "stop") {
                ListButton(
                    stringResource(Res.string.dj_stop),
                    spec,
                    { remote.send(WearRemoteCommand.StopDj) },
                    MetrolistIcons.Outlined.Close,
                )
            }
        }
    }
}

/** What the DJ is busy with or why it could not play, or null when there is nothing to say. */
@Composable
internal fun djMessage(status: WearDjStatus): String? =
    when (status) {
        WearDjStatus.READY -> null
        WearDjStatus.WORKING -> stringResource(Res.string.loading)
        WearDjStatus.NOT_READY -> stringResource(Res.string.dj_not_ready)
        WearDjStatus.NOTHING_FOUND -> stringResource(Res.string.dj_request_failed)
    }
