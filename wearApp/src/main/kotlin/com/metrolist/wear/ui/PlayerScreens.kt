package com.metrolist.wear.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.onehandedgesture.OneHandedGestureAction
import androidx.wear.compose.material3.onehandedgesture.OneHandedGestureClickIndicator
import androidx.wear.compose.material3.onehandedgesture.OneHandedGestureClickIndicatorState
import androidx.wear.compose.material3.onehandedgesture.OneHandedGesturePriority
import androidx.wear.compose.material3.onehandedgesture.oneHandedGesture
import androidx.wear.compose.material3.onehandedgesture.rememberOneHandedGestureConfiguration
import coil3.compose.AsyncImage
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.action_like
import com.metrolist.shared.generated.resources.dj_ask
import com.metrolist.shared.generated.resources.dj_change_theme
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.more_options
import com.metrolist.shared.generated.resources.next
import com.metrolist.shared.generated.resources.not_playing
import com.metrolist.shared.generated.resources.pause
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.playing_on_device
import com.metrolist.shared.generated.resources.previous
import com.metrolist.shared.generated.resources.queue
import com.metrolist.shared.generated.resources.repeat_mode_all
import com.metrolist.shared.generated.resources.repeat_mode_off
import com.metrolist.shared.generated.resources.repeat_mode_one
import com.metrolist.shared.generated.resources.shuffle
import com.metrolist.shared.generated.resources.smart_shuffle
import com.metrolist.shared.generated.resources.unlike
import com.metrolist.shared.generated.resources.voice_search_prompt
import com.metrolist.shared.generated.resources.volume
import com.metrolist.shared.generated.resources.wear_connect_headphones
import com.metrolist.shared.generated.resources.wear_on_phone
import com.metrolist.shared.generated.resources.wear_on_watch
import com.metrolist.shared.generated.resources.wear_phone_unavailable
import com.metrolist.shared.generated.resources.wear_song_unavailable
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.utils.sizedArtworkUrl
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.shared.wear.WearSong
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.playback.ActivePlayer
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.PhoneRemote
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.math.abs

private const val ROTARY_STEP_PX = 48f

/** What plays: on this watch, or on another device. */
@Composable
fun PlayerScreen(navigator: Navigator) {
    val isElsewhere by koinInject<ActivePlayer>().isElsewhere.collectAsState()
    if (isElsewhere) RemoteScreen(navigator) else LocalPlayer(navigator)
}

@Composable
private fun LocalPlayer(navigator: Navigator) {
    val context = LocalContext.current
    val library = koinInject<LibraryStore>()
    val player = koinInject<PlaybackClient>()
    val state by player.state.collectAsState()
    val view by library.view.collectAsState()
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val song = state.song
    if (song == null) {
        Message(stringResource(Res.string.not_playing))
        return
    }
    val isLiked = view.isLiked(song.id)
    PlayerLayout(
        song = song,
        message =
            when {
                state.hasError -> stringResource(Res.string.wear_song_unavailable)
                state.needsOutput -> stringResource(Res.string.wear_connect_headphones)
                else -> null
            },
        isPlaying = state.isPlaying,
        isBuffering = state.isBuffering,
        progress = { if (player.durationMs > 0L) player.positionMs.toFloat() / player.durationMs else 0f },
        onToggle = player::togglePlay,
        onPrevious = player::previous,
        onNext = player::next,
        onVolume = { direction ->
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        },
        device = stringResource(Res.string.wear_on_watch),
        onDevice = navigator::devices,
    ) {
        if (view.isSynced) LikeButton(isLiked) { library.setLiked(song, !isLiked) }
        SmallButton(MetrolistIcons.AutoMirrored.Filled.QueueMusic, stringResource(Res.string.queue), navigator::queue)
        SmallButton(MetrolistIcons.Filled.MoreVert, stringResource(Res.string.more_options), { navigator.songOptions(song) })
    }
}

/** Controls for the phone's player. */
@Composable
fun RemoteScreen(navigator: Navigator) {
    val remote = koinInject<PhoneRemote>()
    val state by remote.state.collectAsState()
    val isUnavailable by remote.isUnavailable.collectAsState()
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { remote.observe() } }
    val askDj = rememberTextInput(stringResource(Res.string.voice_search_prompt)) { remote.send(WearRemoteCommand.AskDj(it)) }
    val current = state
    val song = current?.song
    if (isUnavailable || current == null || song == null) {
        Message(
            stringResource(
                when {
                    isUnavailable -> Res.string.wear_phone_unavailable
                    current == null -> Res.string.loading
                    else -> Res.string.not_playing
                },
            ),
        )
        return
    }
    PlayerLayout(
        song = song,
        message = djMessage(current.dj.status),
        device = current.deviceName?.let { stringResource(Res.string.playing_on_device, it) } ?: stringResource(Res.string.wear_on_phone),
        onDevice = navigator::devices,
        isPlaying = current.isPlaying,
        isBuffering = false,
        progress = { if (current.durationMs > 0L) current.positionMs.toFloat() / current.durationMs else 0f },
        onToggle = { remote.send(WearRemoteCommand.SetPlaying(!current.isPlaying)) },
        onPrevious = { remote.send(WearRemoteCommand.Previous) },
        onNext = { remote.send(WearRemoteCommand.Next) },
        onVolume = { direction -> remote.send(WearRemoteCommand.SetVolume((current.volume + direction * 0.07f).coerceIn(0f, 1f))) },
    ) {
        // Four buttons only fit when the outer ones follow the edge of the round display.
        val outer = Modifier.offset(y = (-14).dp).size(40.dp)
        val inner = Modifier.size(40.dp)
        LikeButton(current.isLiked, outer) { remote.send(WearRemoteCommand.ToggleLike) }
        if (current.dj.block == null) {
            ShuffleButton(current.isShuffled, current.isSmartShuffled, inner) { remote.send(WearRemoteCommand.ToggleShuffle) }
            RepeatButton(current.repeatMode, inner) { remote.send(WearRemoteCommand.CycleRepeat) }
        } else {
            SmallButton(
                MetrolistIcons.Filled.Album,
                stringResource(Res.string.dj_change_theme),
                { remote.send(WearRemoteCommand.ChangeDjTheme) },
                inner,
            )
            SmallButton(MetrolistIcons.Rounded.Mic, stringResource(Res.string.dj_ask), askDj, inner)
        }
        SmallButton(MetrolistIcons.AutoMirrored.Filled.QueueMusic, stringResource(Res.string.queue), navigator::remoteQueue, outer)
    }
}

/** What the phone plays now and next. */
@Composable
fun RemoteQueueScreen(navigator: Navigator) {
    val remote = koinInject<PhoneRemote>()
    val queue by remote.queue.collectAsState()
    val isUnavailable by remote.isUnavailable.collectAsState()
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { remote.observe(WearRemoteCommand.ShowQueue) } }
    val entries = queue
    if (isUnavailable || entries == null) {
        Message(stringResource(if (isUnavailable) Res.string.wear_phone_unavailable else Res.string.loading))
        return
    }
    ListScreen { spec ->
        item(key = "header") { Header(stringResource(Res.string.queue), spec) }
        if (entries.isEmpty()) item(key = "empty") { Note(stringResource(Res.string.not_playing), spec) }
        items(entries, key = { it.key }) { entry ->
            val suggestion = if (entry.isSuggestion) stringResource(Res.string.smart_shuffle) else null
            MediaButton(
                entry.song.title,
                listOfNotNull(suggestion, entry.song.subtitle()).joinToString(" • "),
                entry.song.thumbnail,
                spec,
                // Leaving the screen here would close the channel before it carries the command.
                onClick = { remote.send(WearRemoteCommand.SkipTo(entry.key)) },
                onLongClick = { navigator.songOptions(entry.song) },
                longClickLabel = stringResource(Res.string.more_options),
                isCurrent = entry == entries.first(),
            )
        }
    }
}

@Composable
fun QueueScreen(navigator: Navigator) {
    val context = LocalContext.current
    val player = koinInject<PlaybackClient>()
    val state by player.state.collectAsState()
    ListScreen { spec ->
        item(key = "header") { Header(stringResource(Res.string.queue), spec) }
        item(key = "modes") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                ShuffleButton(state.isShuffled, state.isSmartShuffled, onClick = player::toggleShuffle)
                RepeatButton(state.repeatMode, onClick = player::cycleRepeat)
                SmallButton(MetrolistIcons.AutoMirrored.Filled.VolumeUp, stringResource(Res.string.volume), { showVolume(context) })
            }
        }
        items(state.playOrder) { index ->
            val song = state.queue.getOrNull(index) ?: return@items
            val suggestion = if (song.id in state.suggestedIds) stringResource(Res.string.smart_shuffle) else null
            MediaButton(
                song.title,
                listOfNotNull(suggestion, song.subtitle()).joinToString(" • "),
                song.thumbnail,
                spec,
                onClick = {
                    player.skipTo(index)
                    navigator.back()
                },
                onLongClick = { navigator.songOptions(song) },
                longClickLabel = stringResource(Res.string.more_options),
                isCurrent = index == state.index,
            )
        }
    }
}

private fun showVolume(context: Context) =
    context
        .getSystemService(AudioManager::class.java)
        .adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)

@Composable
private fun Message(text: String) {
    ScreenScaffold {
        Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
            Text(text, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun PlayerLayout(
    song: WearSong,
    message: String?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    progress: () -> Float,
    onToggle: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onVolume: (Int) -> Unit,
    device: String,
    onDevice: () -> Unit,
    actions: @Composable () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var rotation by remember { mutableFloatStateOf(0f) }
    val currentOnVolume by rememberUpdatedState(onVolume)
    ScreenScaffold {
        Box(
            Modifier
                .fillMaxSize()
                .onRotaryScrollEvent { event ->
                    rotation += event.verticalScrollPixels
                    if (abs(rotation) >= ROTARY_STEP_PX) {
                        currentOnVolume(if (rotation > 0f) 1 else -1)
                        rotation = 0f
                    }
                    true
                }.requestFocusOnHierarchyActive()
                .focusRequester(focus)
                .focusable(),
        ) {
            song.thumbnail?.let {
                AsyncImage(sizedArtworkUrl(it, 480), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                // Keeps white text readable on any artwork.
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)))
            }
            Column(
                Modifier.fillMaxSize().padding(top = 30.dp, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.padding(horizontal = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        song.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        message ?: song.subtitle(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (message == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Row(
                        Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onDevice)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(MetrolistIcons.Outlined.Devices, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(
                            device,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onPrevious,
                    ) { Icon(MetrolistIcons.Rounded.SkipPrevious, stringResource(Res.string.previous), Modifier.size(32.dp)) }
                    PlayButton(isPlaying, isBuffering, progress, onToggle)
                    IconButton(onNext) { Icon(MetrolistIcons.Rounded.SkipNext, stringResource(Res.string.next), Modifier.size(32.dp)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { actions() }
            }
        }
    }
}

@Composable
private fun PlayButton(
    isPlaying: Boolean,
    isBuffering: Boolean,
    progress: () -> Float,
    onClick: () -> Unit,
) {
    val currentProgress by rememberUpdatedState(progress)
    var shown by remember { mutableFloatStateOf(progress()) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                shown = currentProgress().coerceIn(0f, 1f)
                delay(500)
            }
        }
    }
    val label = stringResource(if (isPlaying) Res.string.pause else Res.string.play)
    val scope = rememberCoroutineScope()
    val interactions = remember { MutableInteractionSource() }
    val gesture =
        rememberOneHandedGestureConfiguration(
            action = OneHandedGestureAction.Primary,
            priority = OneHandedGesturePriority.Clickable,
        )
    val gestureHint = remember { OneHandedGestureClickIndicatorState() }
    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
        if (isBuffering) {
            CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 4.dp)
        } else {
            CircularProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxSize(), strokeWidth = 4.dp)
        }
        FilledIconButton(
            onClick,
            Modifier
                .size(58.dp)
                // A double pinch on watches that pass their gestures on to apps.
                .oneHandedGesture(
                    gestureConfiguration = gesture,
                    onGestureLabel = label,
                    interactionSource = interactions,
                    onGestureAvailable = { scope.launch { gestureHint.showIndicator() } },
                    onGesture = { onClick() },
                ),
            interactionSource = interactions,
        ) {
            OneHandedGestureClickIndicator(gesture, gestureHint) {
                Icon(
                    if (isPlaying) MetrolistIcons.Rounded.Pause else MetrolistIcons.Rounded.PlayArrow,
                    label,
                    Modifier.size(32.dp),
                )
            }
        }
    }
}

@Composable
private fun LikeButton(
    isLiked: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) = SmallButton(
    if (isLiked) MetrolistIcons.Rounded.Favorite else MetrolistIcons.Rounded.FavoriteBorder,
    stringResource(if (isLiked) Res.string.unlike else Res.string.action_like),
    onClick,
    modifier,
    isActive = isLiked,
)

@Composable
private fun ShuffleButton(
    isShuffled: Boolean,
    isSmart: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) = SmallButton(
    if (isSmart) MetrolistIcons.Rounded.AutoAwesome else MetrolistIcons.Rounded.Shuffle,
    stringResource(if (isSmart) Res.string.smart_shuffle else Res.string.shuffle),
    onClick,
    modifier,
    isActive = isShuffled,
)

@Composable
private fun RepeatButton(
    mode: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) = SmallButton(
    if (mode == Player.REPEAT_MODE_ONE) MetrolistIcons.Rounded.RepeatOne else MetrolistIcons.Rounded.Repeat,
    stringResource(
        when (mode) {
            Player.REPEAT_MODE_ONE -> Res.string.repeat_mode_one
            Player.REPEAT_MODE_ALL -> Res.string.repeat_mode_all
            else -> Res.string.repeat_mode_off
        },
    ),
    onClick,
    modifier,
    isActive = mode != Player.REPEAT_MODE_OFF,
)

@Composable
private fun SmallButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
) {
    IconButton(onClick, modifier) {
        Icon(
            icon,
            label,
            Modifier.size(IconButtonDefaults.SmallIconSize),
            tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}
