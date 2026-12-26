package com.metrolist.shared.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.dj
import com.metrolist.shared.generated.resources.dj_ask
import com.metrolist.shared.generated.resources.dj_ask_hint
import com.metrolist.shared.generated.resources.dj_change_theme
import com.metrolist.shared.generated.resources.dj_desc
import com.metrolist.shared.generated.resources.dj_queue_title
import com.metrolist.shared.generated.resources.dj_stop
import com.metrolist.shared.generated.resources.dj_theme_artist
import com.metrolist.shared.generated.resources.dj_theme_decade
import com.metrolist.shared.generated.resources.dj_theme_discovery
import com.metrolist.shared.generated.resources.dj_theme_favorites
import com.metrolist.shared.generated.resources.dj_theme_forgotten
import com.metrolist.shared.generated.resources.dj_theme_request
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.voice_search
import com.metrolist.shared.playback.DJ_REQUEST_MAX_CHARS
import com.metrolist.shared.playback.DjBlockInfo
import com.metrolist.shared.playback.DjTheme
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.menu.onSecondaryClick
import com.metrolist.shared.ui.navigation.navigationPopupSource
import com.metrolist.shared.ui.player.LocalPlayerPlatform
import org.jetbrains.compose.resources.StringResource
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

/** Starts and steers the DJ from anywhere in the app. */
@Stable
interface DjControls {
    /** Whether a session can start now. */
    val isAvailable: Boolean

    /** What the DJ plays, or null while no session is running. */
    val playing: DjBlockInfo?
    val isLoading: Boolean

    fun start()

    fun showMenu()
}

/** Null on platforms without a DJ. */
val LocalDjControls = staticCompositionLocalOf<DjControls?> { null }

/** Starts the DJ from Speed Dial. Shows the menu instead while a session plays, or after a long press. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DjTile(
    controls: DjControls,
    modifier: Modifier = Modifier,
) {
    val playing = controls.playing
    val shape = RoundedCornerShape(12.dp)
    val stateLabel =
        when {
            controls.isLoading -> stringResource(Res.string.loading)
            playing != null -> djThemeTitle(playing)
            else -> null
        }
    val contentColor = if (playing == null) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onPrimary
    Column(
        modifier =
            modifier
                .navigationPopupSource(shape)
                .clip(shape)
                .background(if (playing == null) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primary)
                .focusedItemBorder(shape)
                .semantics { if (stateLabel != null) stateDescription = stateLabel }
                .combinedClickable(
                    enabled = !controls.isLoading,
                    role = Role.Button,
                    onLongClick = controls::showMenu,
                    onClick = { if (playing == null) controls.start() else controls.showMenu() },
                ).onSecondaryClick(controls::showMenu),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (controls.isLoading) {
                CircularProgressIndicator(Modifier.size(32.dp), color = contentColor, strokeWidth = 3.dp)
            } else {
                Icon(MetrolistIcons.Filled.Album, contentDescription = null, modifier = Modifier.size(40.dp), tint = contentColor)
            }
        }
        Text(stringResource(Res.string.dj), color = contentColor, style = MaterialTheme.typography.titleSmall, maxLines = 1)
    }
}

/** What the listener can do with the DJ. [onStart] is null while a session plays, and [onStop] while none does. */
@Composable
fun DjMenu(
    playing: DjBlockInfo?,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onStart: (() -> Unit)?,
    onChangeTheme: (() -> Unit)?,
    onAsk: () -> Unit,
    onStop: (() -> Unit)?,
) {
    @Composable
    fun entry(
        icon: ImageVector,
        title: StringResource,
        isEnabled: Boolean = !isBusy,
        action: () -> Unit,
    ): Material3MenuItemData {
        val contentAlpha = Modifier.alpha(if (isEnabled) 1f else 0.38f)
        return Material3MenuItemData(
            icon = { Icon(icon, contentDescription = null, modifier = contentAlpha) },
            title = { Text(stringResource(title), contentAlpha) },
            onClick = action.takeIf { isEnabled },
        )
    }

    LocalPlayerPlatform.current.ModalSheet(onDismissRequest = onDismiss) {
        MenuSheetColumn(Modifier.padding(horizontal = 16.dp)) {
            SheetHeader(
                title = stringResource(Res.string.dj),
                supportingText = if (playing == null) stringResource(Res.string.dj_desc) else djThemeTitle(playing),
                modifier = Modifier.padding(bottom = 16.dp),
            )
            Material3MenuGroup(
                listOfNotNull(
                    onStart?.let { entry(MetrolistIcons.Filled.PlayArrow, Res.string.play, action = it) },
                    onChangeTheme?.let { entry(MetrolistIcons.Outlined.Refresh, Res.string.dj_change_theme, action = it) },
                    entry(MetrolistIcons.Rounded.Mic, Res.string.dj_ask, action = onAsk),
                    onStop?.let { entry(MetrolistIcons.Outlined.Close, Res.string.dj_stop, isEnabled = true, action = it) },
                ),
            )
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
