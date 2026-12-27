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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.watch_app_code
import com.metrolist.shared.generated.resources.watch_app_code_desc
import com.metrolist.shared.generated.resources.watch_app_install
import com.metrolist.shared.generated.resources.watch_app_start
import com.metrolist.shared.generated.resources.watch_app_steps
import com.metrolist.shared.ui.settings.WatchAppSettingsHost
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun rememberWatchAppSettingsHost(requestLocalNetwork: ((onResult: (Boolean) -> Unit) -> Unit)?): WatchAppSettingsHost? {
    val context = LocalContext.current
    val state by WatchInstaller.state.collectAsState()
    var showDialog by remember { mutableStateOf(false) }

    if (showDialog) {
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(Res.string.watch_app_install)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(Res.string.watch_app_steps))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { value -> code = value.filter(Char::isDigit).take(PAIRING_CODE_LENGTH) },
                        label = { Text(stringResource(Res.string.watch_app_code)) },
                        supportingText = { Text(stringResource(Res.string.watch_app_code_desc)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDialog = false
                        WatchInstaller.install(context, code.ifEmpty { null })
                    },
                    enabled = code.isEmpty() || code.length == PAIRING_CODE_LENGTH,
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.watch_app_start)) }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }

    return WatchAppSettingsHost(
        state = state,
        onInstall = {
            if (requestLocalNetwork == null) showDialog = true else requestLocalNetwork { granted -> showDialog = granted }
        },
    )
}

private const val PAIRING_CODE_LENGTH = 6
