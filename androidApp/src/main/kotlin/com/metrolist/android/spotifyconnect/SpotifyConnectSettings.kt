package com.metrolist.android.spotifyconnect

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.metrolist.android.spotifyimport.SpotifyLoginScreen
import com.metrolist.android.spotifyimport.androidSpotifyImportManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.spotify_connect_enable
import com.metrolist.shared.generated.resources.spotify_connect_warning
import com.metrolist.shared.generated.resources.spotify_connect_warning_accept
import com.metrolist.shared.playlistimport.importErrorMessage
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.SpotifyConnectSettingsHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
fun rememberSpotifyConnectSettingsHost(): SpotifyConnectSettingsHost {
    val scope = rememberCoroutineScope()
    val status by AndroidSpotifyConnect.client.status.collectAsState()
    val cluster by AndroidSpotifyConnect.client.cluster.collectAsState()
    var showWarning by remember { mutableStateOf(false) }
    var showLogin by remember { mutableStateOf(false) }
    var isAuthenticating by remember { mutableStateOf(false) }
    var authenticationError by remember { mutableStateOf<String?>(null) }

    if (showWarning) {
        AlertDialog(
            onDismissRequest = { showWarning = false },
            title = { Text(stringResource(Res.string.spotify_connect_enable)) },
            text = { Text(stringResource(Res.string.spotify_connect_warning)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showWarning = false
                        if (Settings.shared.spotifySession.isBlank()) showLogin = true else Settings.shared.spotifyConnectEnabled = true
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.spotify_connect_warning_accept)) }
            },
            dismissButton = {
                TextButton(onClick = { showWarning = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }

    if (showLogin) {
        SpotifyLoginScreen(
            isAuthenticating = isAuthenticating,
            authenticationError = authenticationError,
            onClearAuthenticationError = { authenticationError = null },
            onSessionCookie = { cookie ->
                if (!isAuthenticating) {
                    isAuthenticating = true
                    authenticationError = null
                    scope.launch {
                        try {
                            androidSpotifyImportManager.authenticate(cookie)
                            Settings.shared.spotifyConnectSignIns++
                            Settings.shared.spotifyConnectEnabled = true
                            showLogin = false
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            authenticationError = importErrorMessage(error)
                        } finally {
                            isAuthenticating = false
                        }
                    }
                }
            },
            onNavigateBack = {
                showLogin = false
                authenticationError = null
            },
        )
    }

    return SpotifyConnectSettingsHost(
        status = status,
        cluster = cluster,
        deviceName = AndroidSpotifyConnect.deviceName,
        onEnabledChange = { if (it) showWarning = true else Settings.shared.spotifyConnectEnabled = false },
        onSignIn = { showLogin = true },
    )
}
