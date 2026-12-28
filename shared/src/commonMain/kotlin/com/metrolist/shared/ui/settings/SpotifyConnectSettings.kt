package com.metrolist.shared.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.import_provider_spotify
import com.metrolist.shared.generated.resources.integration_off
import com.metrolist.shared.generated.resources.settings_spotify_connect_overview
import com.metrolist.shared.generated.resources.spotify_connect_background
import com.metrolist.shared.generated.resources.spotify_connect_background_desc
import com.metrolist.shared.generated.resources.spotify_connect_elsewhere
import com.metrolist.shared.generated.resources.spotify_connect_elsewhere_none
import com.metrolist.shared.generated.resources.spotify_connect_enable
import com.metrolist.shared.generated.resources.spotify_connect_status
import com.metrolist.shared.generated.resources.spotify_connect_status_connected
import com.metrolist.shared.generated.resources.spotify_connect_status_connecting
import com.metrolist.shared.generated.resources.spotify_connect_status_refused
import com.metrolist.shared.generated.resources.spotify_connect_summary
import com.metrolist.shared.generated.resources.spotify_session_sign_in
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.spotifyconnect.SpotifyConnectCluster
import com.metrolist.shared.spotifyconnect.SpotifyConnectStatus
import com.metrolist.shared.ui.icons.MetrolistIconsBrand
import org.jetbrains.compose.resources.stringResource

data class SpotifyConnectSettingsHost(
    val status: SpotifyConnectStatus,
    val cluster: SpotifyConnectCluster?,
    val deviceName: String,
    val onEnabledChange: (Boolean) -> Unit,
    val onSignIn: () -> Unit,
)

@Composable
@NonRestartableComposable
internal fun SettingsUiRegistryBuilder.spotifyConnectPage(host: SpotifyConnectSettingsHost) {
    val enabled = Settings.shared.spotifyConnectEnabled
    page(
        id = SettingsPageId.SPOTIFY_CONNECT,
        title = stringResource(Res.string.import_provider_spotify),
        subtitle = settingsPageSubtitle(stringResource(Res.string.settings_spotify_connect_overview), integrationStatus(enabled)),
        icon = MetrolistIconsBrand.Spotify,
        tone = SettingsTone.GREEN,
    ) {
        group("spotifyConnectMaster", "") {
            mainSwitch(
                id = "spotifyConnectEnabled",
                title = stringResource(Res.string.spotify_connect_enable),
                checked = enabled,
                description = stringResource(Res.string.spotify_connect_summary, host.deviceName),
                onCheckedChange = host.onEnabledChange,
            )
        }
        if (enabled) {
            group("spotifyConnectStatus", stringResource(Res.string.spotify_connect_status)) {
                action(
                    id = "spotifyConnectState",
                    title =
                        stringResource(
                            when (host.status) {
                                SpotifyConnectStatus.OFF -> Res.string.integration_off
                                SpotifyConnectStatus.CONNECTING -> Res.string.spotify_connect_status_connecting
                                SpotifyConnectStatus.CONNECTED -> Res.string.spotify_connect_status_connected
                                SpotifyConnectStatus.SIGNED_OUT -> Res.string.spotify_session_sign_in
                                SpotifyConnectStatus.REFUSED -> Res.string.spotify_connect_status_refused
                            },
                        ),
                    enabled = host.status == SpotifyConnectStatus.SIGNED_OUT,
                    onClick = host.onSignIn,
                )
                action(
                    id = "spotifyConnectElsewhere",
                    title =
                        host.cluster?.activeDevice?.let { stringResource(Res.string.spotify_connect_elsewhere, it.name) }
                            ?: stringResource(Res.string.spotify_connect_elsewhere_none),
                    description =
                        host.cluster
                            ?.track
                            ?.let {
                                listOf(it.title, it.artist)
                            }.orEmpty()
                            .filter(String::isNotEmpty)
                            .joinToString(" • ")
                            .ifEmpty { null },
                    enabled = false,
                ) {}
                switch(
                    id = "spotifyConnectBackground",
                    title = stringResource(Res.string.spotify_connect_background),
                    checked = Settings.shared.spotifyConnectBackground,
                    description = stringResource(Res.string.spotify_connect_background_desc),
                    onCheckedChange = { Settings.shared.spotifyConnectBackground = it },
                )
            }
        }
    }
}
