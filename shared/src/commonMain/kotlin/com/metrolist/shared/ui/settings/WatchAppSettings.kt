package com.metrolist.shared.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.watch_app_connecting
import com.metrolist.shared.generated.resources.watch_app_done
import com.metrolist.shared.generated.resources.watch_app_downloading
import com.metrolist.shared.generated.resources.watch_app_error_download
import com.metrolist.shared.generated.resources.watch_app_error_install
import com.metrolist.shared.generated.resources.watch_app_error_not_found
import com.metrolist.shared.generated.resources.watch_app_error_not_paired
import com.metrolist.shared.generated.resources.watch_app_error_pairing
import com.metrolist.shared.generated.resources.watch_app_error_signature
import com.metrolist.shared.generated.resources.watch_app_install
import com.metrolist.shared.generated.resources.watch_app_install_desc
import com.metrolist.shared.generated.resources.watch_app_installing
import com.metrolist.shared.generated.resources.watch_app_overview
import com.metrolist.shared.generated.resources.watch_app_pairing
import com.metrolist.shared.generated.resources.watch_app_title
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

enum class WatchInstallFailure { NOT_FOUND, NOT_PAIRED, PAIRING, DOWNLOAD, SIGNATURE, INSTALL }

data class WatchAppSettingsHost(
    val state: WatchInstallState,
    val onInstall: () -> Unit,
)

@Composable
@NonRestartableComposable
internal fun SettingsUiRegistryBuilder.watchAppPage(host: WatchAppSettingsHost) {
    page(
        id = SettingsPageId.WATCH_APP,
        title = stringResource(Res.string.watch_app_title),
        subtitle = stringResource(Res.string.watch_app_overview),
        icon = MetrolistIcons.Outlined.Devices,
        tone = SettingsTone.BLUE,
    ) {
        group("watchApp", "") {
            action(
                id = "watchAppInstall",
                title = stringResource(Res.string.watch_app_install),
                description = watchInstallText(host.state),
                enabled = !host.state.isRunning,
                onClick = host.onInstall,
            )
        }
    }
}

@Composable
private fun watchInstallText(state: WatchInstallState): String =
    when (state) {
        WatchInstallState.Idle -> {
            stringResource(Res.string.watch_app_install_desc)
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
                    WatchInstallFailure.NOT_PAIRED -> Res.string.watch_app_error_not_paired
                    WatchInstallFailure.PAIRING -> Res.string.watch_app_error_pairing
                    WatchInstallFailure.DOWNLOAD -> Res.string.watch_app_error_download
                    WatchInstallFailure.SIGNATURE -> Res.string.watch_app_error_signature
                    WatchInstallFailure.INSTALL -> Res.string.watch_app_error_install
                },
            )
        }
    }
