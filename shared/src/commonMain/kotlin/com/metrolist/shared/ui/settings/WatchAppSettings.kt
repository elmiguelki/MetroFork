package com.metrolist.shared.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.watch_app_allow_network
import com.metrolist.shared.generated.resources.watch_app_allow_network_desc
import com.metrolist.shared.generated.resources.watch_app_available
import com.metrolist.shared.generated.resources.watch_app_connected
import com.metrolist.shared.generated.resources.watch_app_connecting
import com.metrolist.shared.generated.resources.watch_app_device
import com.metrolist.shared.generated.resources.watch_app_device_connect
import com.metrolist.shared.generated.resources.watch_app_device_shows_code
import com.metrolist.shared.generated.resources.watch_app_done
import com.metrolist.shared.generated.resources.watch_app_downloading
import com.metrolist.shared.generated.resources.watch_app_error_download
import com.metrolist.shared.generated.resources.watch_app_error_install
import com.metrolist.shared.generated.resources.watch_app_error_not_a_watch
import com.metrolist.shared.generated.resources.watch_app_error_not_found
import com.metrolist.shared.generated.resources.watch_app_error_pairing
import com.metrolist.shared.generated.resources.watch_app_error_signature
import com.metrolist.shared.generated.resources.watch_app_install
import com.metrolist.shared.generated.resources.watch_app_install_desc
import com.metrolist.shared.generated.resources.watch_app_installed_version
import com.metrolist.shared.generated.resources.watch_app_installing
import com.metrolist.shared.generated.resources.watch_app_linked
import com.metrolist.shared.generated.resources.watch_app_linked_old
import com.metrolist.shared.generated.resources.watch_app_linked_other
import com.metrolist.shared.generated.resources.watch_app_linked_same
import com.metrolist.shared.generated.resources.watch_app_linked_unknown
import com.metrolist.shared.generated.resources.watch_app_missing
import com.metrolist.shared.generated.resources.watch_app_none_found
import com.metrolist.shared.generated.resources.watch_app_not_installed
import com.metrolist.shared.generated.resources.watch_app_overview
import com.metrolist.shared.generated.resources.watch_app_pairing
import com.metrolist.shared.generated.resources.watch_app_reinstall
import com.metrolist.shared.generated.resources.watch_app_searching
import com.metrolist.shared.generated.resources.watch_app_steps
import com.metrolist.shared.generated.resources.watch_app_title
import com.metrolist.shared.generated.resources.watch_app_update
import com.metrolist.shared.ui.icons.MetrolistIcons
import org.jetbrains.compose.resources.stringResource

sealed interface WatchInstallState {
    data object Idle : WatchInstallState

    data object Pairing : WatchInstallState

    data object Connecting : WatchInstallState

    data class Downloading(
        val percent: Int,
    ) : WatchInstallState

    data class Installing(
        val percent: Int,
    ) : WatchInstallState

    data class Done(
        val version: String,
    ) : WatchInstallState

    data class Failed(
        val failure: WatchInstallFailure,
    ) : WatchInstallState

    val isRunning: Boolean get() = this is Pairing || this is Connecting || this is Downloading || this is Installing
}

enum class WatchInstallFailure { NOT_FOUND, NOT_A_WATCH, PAIRING, DOWNLOAD, SIGNATURE, INSTALL }

/** A watch that shares its data with this phone. */
data class LinkedWatch(
    val name: String,
    /** Empty when the app on the watch is too old to tell, and null while unknown. */
    val version: String?,
)

/** A device in the same network with wireless debugging turned on. */
data class WatchDebugDevice(
    val id: String,
    /** Null until this phone has connected to it once. */
    val name: String?,
    val serial: String,
    val isConnected: Boolean = false,
    val showsCode: Boolean = false,
    /** The app's version on a connected watch, or null when it is not installed. */
    val installedVersion: String? = null,
)

data class WatchAppSettingsHost(
    val state: WatchInstallState,
    val phoneVersion: String,
    val linkedWatch: LinkedWatch?,
    /** The connected one comes first. */
    val devices: List<WatchDebugDevice>,
    /** The search has run for a while without a result. */
    val foundNothing: Boolean,
    /** Asks for the permission to find devices. Null when it is not needed or was granted. */
    val onAllowLocalNetwork: (() -> Unit)?,
    val onDeviceClick: (WatchDebugDevice) -> Unit,
    val onInstall: () -> Unit,
)

@Composable
@NonRestartableComposable
internal fun SettingsUiRegistryBuilder.watchAppPage(host: WatchAppSettingsHost) {
    val connected = host.devices.firstOrNull { it.isConnected }
    val statusText = watchInstallText(host.state)
    page(
        id = SettingsPageId.WATCH_APP,
        title = stringResource(Res.string.watch_app_title),
        subtitle = stringResource(Res.string.watch_app_overview),
        icon = MetrolistIcons.Outlined.Watch,
        tone = SettingsTone.BLUE,
    ) {
        host.linkedWatch?.let { watch ->
            group("watchAppLinked", stringResource(Res.string.watch_app_linked)) {
                info(id = "watchAppLinkedWatch", title = watch.name, description = linkedWatchText(watch, host.phoneVersion))
            }
        }
        if (connected != null) {
            group("watchAppConnected", stringResource(Res.string.watch_app_connected)) {
                info(
                    id = "watchAppConnectedDevice",
                    title = connected.name ?: connected.serial,
                    description =
                        connected.installedVersion?.let { stringResource(Res.string.watch_app_installed_version, it) }
                            ?: stringResource(Res.string.watch_app_not_installed),
                )
                action(
                    id = "watchAppInstall",
                    title =
                        stringResource(
                            when (connected.installedVersion) {
                                null -> Res.string.watch_app_install
                                host.phoneVersion -> Res.string.watch_app_reinstall
                                else -> Res.string.watch_app_update
                            },
                        ),
                    description = statusText ?: stringResource(Res.string.watch_app_install_desc),
                    enabled = !host.state.isRunning,
                    onClick = host.onInstall,
                )
            }
        }
        group(
            id = "watchAppAvailable",
            title = stringResource(Res.string.watch_app_available),
            footer = statusText.takeIf { connected == null },
        ) {
            host.devices.filterNot { it.isConnected }.forEach { device ->
                action(
                    id = "watchAppDevice:${device.id}",
                    title = device.name ?: stringResource(Res.string.watch_app_device, device.serial),
                    description =
                        stringResource(
                            if (device.showsCode) Res.string.watch_app_device_shows_code else Res.string.watch_app_device_connect,
                        ),
                    enabled = !host.state.isRunning,
                ) { host.onDeviceClick(device) }
            }
            if (host.onAllowLocalNetwork != null) {
                action(
                    id = "watchAppNetwork",
                    title = stringResource(Res.string.watch_app_allow_network),
                    description = stringResource(Res.string.watch_app_allow_network_desc),
                    onClick = host.onAllowLocalNetwork,
                )
            } else {
                info(
                    id = "watchAppSteps",
                    title =
                        stringResource(
                            when {
                                host.devices.isNotEmpty() -> Res.string.watch_app_missing
                                host.foundNothing -> Res.string.watch_app_none_found
                                else -> Res.string.watch_app_searching
                            },
                        ),
                    description = stringResource(Res.string.watch_app_steps),
                )
            }
        }
    }
}

@Composable
private fun linkedWatchText(
    watch: LinkedWatch,
    phoneVersion: String,
): String =
    when (val version = watch.version) {
        null -> stringResource(Res.string.watch_app_linked_unknown)
        "" -> stringResource(Res.string.watch_app_linked_old, phoneVersion)
        phoneVersion -> stringResource(Res.string.watch_app_linked_same, phoneVersion)
        else -> stringResource(Res.string.watch_app_linked_other, version, phoneVersion)
    }

/** Null when there is nothing to report. */
@Composable
private fun watchInstallText(state: WatchInstallState): String? =
    when (state) {
        WatchInstallState.Idle -> {
            null
        }

        WatchInstallState.Pairing -> {
            stringResource(Res.string.watch_app_pairing)
        }

        WatchInstallState.Connecting -> {
            stringResource(Res.string.watch_app_connecting)
        }

        is WatchInstallState.Downloading -> {
            stringResource(Res.string.watch_app_downloading, state.percent)
        }

        is WatchInstallState.Installing -> {
            stringResource(Res.string.watch_app_installing, state.percent)
        }

        is WatchInstallState.Done -> {
            stringResource(Res.string.watch_app_done, state.version)
        }

        is WatchInstallState.Failed -> {
            stringResource(
                when (state.failure) {
                    WatchInstallFailure.NOT_FOUND -> Res.string.watch_app_error_not_found
                    WatchInstallFailure.NOT_A_WATCH -> Res.string.watch_app_error_not_a_watch
                    WatchInstallFailure.PAIRING -> Res.string.watch_app_error_pairing
                    WatchInstallFailure.DOWNLOAD -> Res.string.watch_app_error_download
                    WatchInstallFailure.SIGNATURE -> Res.string.watch_app_error_signature
                    WatchInstallFailure.INSTALL -> Res.string.watch_app_error_install
                },
            )
        }
    }
