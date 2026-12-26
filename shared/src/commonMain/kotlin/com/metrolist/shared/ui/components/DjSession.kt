package com.metrolist.shared.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.dj
import com.metrolist.shared.generated.resources.dj_ask
import com.metrolist.shared.generated.resources.dj_ask_hint
import com.metrolist.shared.generated.resources.dj_change_theme
import com.metrolist.shared.generated.resources.dj_desc
import com.metrolist.shared.generated.resources.dj_queue_title
import com.metrolist.shared.generated.resources.dj_theme_artist
import com.metrolist.shared.generated.resources.dj_theme_decade
import com.metrolist.shared.generated.resources.dj_theme_discovery
import com.metrolist.shared.generated.resources.dj_theme_favorites
import com.metrolist.shared.generated.resources.dj_theme_forgotten
import com.metrolist.shared.generated.resources.dj_theme_request
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.voice_search
import com.metrolist.shared.playback.DJ_REQUEST_MAX_CHARS
import com.metrolist.shared.playback.DjBlockInfo
import com.metrolist.shared.playback.DjTheme
import com.metrolist.shared.ui.icons.MetrolistIcons
import org.jetbrains.compose.resources.stringResource

/** What the songs of [block] have in common, in words. */
@Composable
fun djThemeTitle(block: DjBlockInfo): String =
    when (block.theme) {
        DjTheme.FAVORITES -> stringResource(Res.string.dj_theme_favorites)
        DjTheme.FORGOTTEN -> stringResource(Res.string.dj_theme_forgotten)
        DjTheme.DISCOVERY -> stringResource(Res.string.dj_theme_discovery)
        DjTheme.MOOD -> block.label.orEmpty()
        DjTheme.ARTIST -> stringResource(Res.string.dj_theme_artist, block.label.orEmpty())
        DjTheme.DECADE -> stringResource(Res.string.dj_theme_decade, block.label.orEmpty())
        DjTheme.REQUEST -> stringResource(Res.string.dj_theme_request, block.label.orEmpty())
    }

/** The queue title while the DJ plays [block]. */
@Composable
internal fun djQueueTitle(block: DjBlockInfo): String =
    stringResource(Res.string.dj_queue_title, stringResource(Res.string.dj), djThemeTitle(block))

/** Starts the DJ, or changes what it plays while [playing] is on. [onAsk] lets the listener say what to play. */
@Composable
fun DjHomeCard(
    playing: DjBlockInfo?,
    isLoading: Boolean,
    onStart: () -> Unit,
    onChangeTheme: () -> Unit,
    onAsk: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = if (playing == null) onStart else onChangeTheme,
        enabled = !isLoading,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MetrolistIcons.Filled.Album, contentDescription = null, modifier = Modifier.size(40.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (playing == null) stringResource(Res.string.dj) else djQueueTitle(playing),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(if (playing == null) Res.string.dj_desc else Res.string.dj_change_theme),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            if (playing == null) MetrolistIcons.Filled.PlayArrow else MetrolistIcons.Outlined.Refresh,
                            contentDescription = null,
                        )
                    }
                }
            }
            Button(onClick = onAsk, enabled = !isLoading, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.dj_ask))
            }
        }
    }
}

/** Asks what the DJ should play. [onSpeak] takes the request by voice and is null where that is not available. */
@Composable
fun DjRequestDialog(
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
    onSpeak: (() -> Unit)?,
) {
    val entry = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    val request = entry.text.toString().trim()
    val submit = { if (request.isNotEmpty()) onSubmit(request) }
    LaunchedEffect(focus) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.dj_ask)) },
        text = {
            OutlinedTextField(
                state = entry,
                label = { Text(stringResource(Res.string.dj_ask_hint)) },
                trailingIcon =
                    onSpeak?.let {
                        {
                            IconButton(onClick = it, shapes = IconButtonDefaults.shapes()) {
                                Icon(MetrolistIcons.Rounded.Mic, contentDescription = stringResource(Res.string.voice_search))
                            }
                        }
                    },
                inputTransformation = InputTransformation.maxLengthTrim(DJ_REQUEST_MAX_CHARS),
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Go),
                onKeyboardAction = { submit() },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = request.isNotEmpty(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.play))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.cancel)) }
        },
    )
}
