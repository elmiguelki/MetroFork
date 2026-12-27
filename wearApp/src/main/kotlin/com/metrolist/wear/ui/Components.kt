package com.metrolist.wear.ui

import android.app.RemoteInput
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonColors
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.input.RemoteInputIntentHelper
import coil3.compose.AsyncImage
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.downloaded
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.utils.sizedArtworkUrl
import com.metrolist.shared.wear.WearSong
import org.jetbrains.compose.resources.stringResource

/** A scrolling screen whose items shrink towards the edges of the round display. */
@Composable
fun ListScreen(
    state: TransformingLazyColumnState = rememberTransformingLazyColumnState(),
    content: TransformingLazyColumnScope.(TransformationSpec) -> Unit,
) {
    val transformation = rememberTransformationSpec()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) { content(transformation) }
    }
}

@Composable
fun TransformingLazyColumnItemScope.Header(
    text: String,
    spec: TransformationSpec,
) {
    ListHeader(
        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
        transformation = SurfaceTransformation(spec),
    ) {
        Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
fun TransformingLazyColumnItemScope.Note(
    text: String,
    spec: TransformationSpec,
) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
fun TransformingLazyColumnItemScope.ListButton(
    label: String,
    spec: TransformationSpec,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    secondary: String? = null,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
        transformation = SurfaceTransformation(spec),
        enabled = enabled,
        colors = colors,
        icon = icon?.let { { Icon(it, null, Modifier.size(ButtonDefaults.IconSize)) } },
        secondaryLabel = secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    )
}

/** A playlist or song with its artwork. */
@Composable
fun TransformingLazyColumnItemScope.MediaButton(
    title: String,
    subtitle: String,
    artwork: String?,
    spec: TransformationSpec,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    isDownloaded: Boolean = false,
    isCurrent: Boolean = false,
    placeholder: ImageVector = MetrolistIcons.Filled.MusicNote,
) {
    val downloadedLabel = stringResource(Res.string.downloaded)
    Button(
        onClick = onClick,
        onLongClick = onLongClick,
        onLongClickLabel = longClickLabel,
        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
        transformation = SurfaceTransformation(spec),
        colors = ButtonDefaults.filledTonalButtonColors(),
        icon = { Artwork(artwork, 36.dp, placeholder) },
        secondaryLabel = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isDownloaded) {
                    Icon(
                        MetrolistIcons.Outlined.CheckCircle,
                        downloadedLabel,
                        Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    subtitle,
                    if (isDownloaded) Modifier.padding(start = 4.dp) else Modifier,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        label = {
            Text(
                title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        },
    )
}

@Composable
fun Artwork(
    url: String?,
    size: Dp,
    placeholder: ImageVector = MetrolistIcons.Filled.MusicNote,
) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(placeholder, null, Modifier.size(size / 2), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (url != null) AsyncImage(sizedArtworkUrl(url, 120), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

fun WearSong.subtitle(): String = artist.ifBlank { album.orEmpty() }

private const val INPUT_KEY = "text"

/** Opens the watch's own text input, which offers voice, keyboard and handwriting. */
@Composable
fun rememberTextInput(
    label: String,
    onText: (String) -> Unit,
): () -> Unit {
    val currentOnText by rememberUpdatedState(onText)
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val text =
                result.data
                    ?.let(RemoteInput::getResultsFromIntent)
                    ?.getCharSequence(INPUT_KEY)
                    ?.toString()
                    ?.trim()
            if (!text.isNullOrEmpty()) currentOnText(text)
        }
    return {
        val intent: Intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(RemoteInput.Builder(INPUT_KEY).setLabel(label).build()))
        launcher.launch(intent)
    }
}
