package com.metrolist.android.wear

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.android.update.AppUpdateManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.action_not_now
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.device_connect_pair
import com.metrolist.shared.generated.resources.updates_action
import com.metrolist.shared.generated.resources.watch_app_code
import com.metrolist.shared.generated.resources.watch_app_pair_steps
import com.metrolist.shared.generated.resources.watch_app_pair_title
import com.metrolist.shared.generated.resources.watch_update_text
import com.metrolist.shared.generated.resources.watch_update_text_old
import com.metrolist.shared.generated.resources.watch_update_title
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.LinkedWatch
import com.metrolist.shared.ui.settings.WatchAppSettingsHost
import com.metrolist.shared.ui.settings.WatchDebugDevice
import com.metrolist.shared.ui.settings.WatchInstallState
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** Looks for watches while [isVisible]. */
@Composable
internal fun rememberWatchAppSettingsHost(
    isVisible: Boolean,
    requestLocalNetwork: ((onResult: (Boolean) -> Unit) -> Unit)?,
): WatchAppSettingsHost? {
    val context = LocalContext.current
    val state by WatchInstaller.state.collectAsState()
    val devices by WatchInstaller.devices.collectAsState(emptyList())
    val nearby by WatchPlayer.nearby.collectAsState()
    var hasLocalNetwork by remember { mutableStateOf(AndroidDeviceConnect.canUseLocalNetwork(context)) }
    var linkedWatch by remember { mutableStateOf<LinkedWatch?>(null) }
    var pairing by remember { mutableStateOf<WatchDebugDevice?>(null) }
    var foundNothing by remember { mutableStateOf(false) }

    if (isVisible) {
        LaunchedEffect(nearby, state is WatchInstallState.Done) {
            val watch = nearby
            linkedWatch = watch?.let { LinkedWatch(it.name, null) }
            watch?.askVersion()?.let { linkedWatch = LinkedWatch(watch.name, it) }
        }
        if (hasLocalNetwork) {
            LaunchedEffect(Unit) { WatchInstaller.search(context) }
            LaunchedEffect(devices.isEmpty()) {
                foundNothing = false
                delay(SEARCH_HINT_DELAY_MS)
                foundNothing = devices.isEmpty()
            }
        }
    }

    pairing?.let { device ->
        PairingDialog(
            onPair = { code ->
                pairing = null
                WatchInstaller.pair(context, device, code)
            },
            onDismiss = { pairing = null },
        )
    }

    return WatchAppSettingsHost(
        state = state,
        phoneVersion = AppUpdateManager.currentVersion,
        linkedWatch = linkedWatch,
        devices = devices,
        foundNothing = foundNothing,
        onAllowLocalNetwork =
            if (hasLocalNetwork) {
                null
            } else {
                { requestLocalNetwork?.invoke { hasLocalNetwork = it } }
            },
        onDeviceClick = { device ->
            if (device.showsCode) pairing = device else WatchInstaller.connect(context, device) { pairing = device }
        },
        onInstall = { WatchInstaller.install(context) },
    )
}

@Composable
private fun PairingDialog(
    onPair: (code: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.watch_app_pair_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(Res.string.watch_app_pair_steps))
                OutlinedTextField(
                    value = code,
                    onValueChange = { value -> code = value.filter(Char::isDigit).take(PAIRING_CODE_LENGTH) },
                    label = { Text(stringResource(Res.string.watch_app_code)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onPair(code) }, enabled = code.length == PAIRING_CODE_LENGTH, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.device_connect_pair))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.cancel)) }
        },
    )
}

/** Offers to update the watch app when it is older than this phone app and a matching one is published. */
@Composable
internal fun WatchUpdatePrompt(onUpdate: () -> Unit) {
    val nearby by WatchPlayer.nearby.collectAsState()
    var outdated by remember { mutableStateOf<LinkedWatch?>(null) }
    val phoneVersion = AppUpdateManager.currentVersion

    LaunchedEffect(nearby) {
        outdated = null
        val watch = nearby ?: return@LaunchedEffect
        val version = watch.askVersion() ?: return@LaunchedEffect
        if (Settings.shared.dismissedWatchUpdate == dismissal(version, phoneVersion)) return@LaunchedEffect
        val isOlder = version.isEmpty() || AppUpdateManager.compareVersions(version, phoneVersion) < 0
        if (!isOlder || AppUpdateManager.watchAppVersion().let { it == null || it == version }) return@LaunchedEffect
        outdated = LinkedWatch(watch.name, version)
    }

    outdated?.let { watch ->
        val version = watch.version.orEmpty()
        AlertDialog(
            onDismissRequest = { outdated = null },
            title = { Text(stringResource(Res.string.watch_update_title)) },
            text = {
                Text(
                    if (version.isEmpty()) {
                        stringResource(Res.string.watch_update_text_old, watch.name, phoneVersion)
                    } else {
                        stringResource(Res.string.watch_update_text, watch.name, version, phoneVersion)
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        outdated = null
                        onUpdate()
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.updates_action)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        Settings.shared.dismissedWatchUpdate = dismissal(version, phoneVersion)
                        outdated = null
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.action_not_now)) }
            },
        )
    }
}

private fun dismissal(
    watchVersion: String,
    phoneVersion: String,
) = "$watchVersion/$phoneVersion"

private const val PAIRING_CODE_LENGTH = 6
private const val SEARCH_HINT_DELAY_MS = 8_000L
