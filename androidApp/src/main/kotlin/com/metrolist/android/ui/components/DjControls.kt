package com.metrolist.android.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.metrolist.android.listentogether.AndroidListenTogetherManager
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.dj_not_ready
import com.metrolist.shared.generated.resources.dj_request_failed
import com.metrolist.shared.generated.resources.player_not_ready
import com.metrolist.shared.generated.resources.voice_search_prompt
import com.metrolist.shared.playback.DjBlockInfo
import com.metrolist.shared.playback.djBlock
import com.metrolist.shared.ui.components.DjControls
import com.metrolist.shared.ui.components.DjMenu
import com.metrolist.shared.ui.components.DjRequestDialog
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Stable
internal class AndroidDjControls(
    private val context: Context,
    private val scope: CoroutineScope,
    private val playerConnection: PlayerConnection?,
) : DjControls {
    override var isAvailable by mutableStateOf(false)
        private set
    override var playing by mutableStateOf<DjBlockInfo?>(null)
        private set
    override var isLoading by mutableStateOf(false)
        private set
    var isMenuShown by mutableStateOf(false)
    var isAsking by mutableStateOf(false)

    suspend fun observe() {
        val connection = playerConnection ?: return
        combine(
            connection.queueState,
            PlaybackNetworkStateStore.state,
            AndroidListenTogetherManager.isGuestPlaybackLockedFlow,
        ) { queue, network, isGuest ->
            queue.djBlock to (network.connected && !isGuest)
        }.collect { (block, available) ->
            playing = block
            isAvailable = available
        }
    }

    override fun start() = run(Res.string.dj_not_ready) { it.startDj() }

    override fun showMenu() {
        isMenuShown = true
    }

    fun ask(request: String) {
        isAsking = false
        run(Res.string.dj_request_failed) { it.askDj(request) }
    }

    fun changeTheme() {
        playerConnection?.changeDjTheme()
    }

    fun stop() {
        playerConnection?.stopDj()
    }

    private fun run(
        failure: StringResource,
        action: suspend (PlayerConnection) -> Boolean,
    ) {
        if (isLoading) return
        isLoading = true
        scope.launch {
            try {
                val connection = playerConnection
                when {
                    connection == null -> Toast.makeText(context, getString(Res.string.player_not_ready), Toast.LENGTH_SHORT).show()
                    !action(connection) -> Toast.makeText(context, getString(failure), Toast.LENGTH_LONG).show()
                }
            } catch (_: TimeoutCancellationException) {
                Toast.makeText(context, getString(Res.string.player_not_ready), Toast.LENGTH_SHORT).show()
            } finally {
                isLoading = false
            }
        }
    }
}

@Composable
internal fun rememberDjControls(playerConnection: PlayerConnection?): AndroidDjControls {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controls = remember(context, scope, playerConnection) { AndroidDjControls(context, scope, playerConnection) }
    LaunchedEffect(controls) { controls.observe() }
    return controls
}

/** Shows the menu and the request dialog that [controls] opened. */
@Composable
internal fun DjControlsHost(controls: AndroidDjControls) {
    val context = LocalContext.current
    val promptText = stringResource(Res.string.voice_search_prompt)
    val speechLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            result.data
                ?.takeIf { result.resultCode == Activity.RESULT_OK }
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.let(controls::ask)
        }

    if (controls.isMenuShown) {
        val isPlaying = controls.playing != null

        fun closingMenu(action: () -> Unit): () -> Unit =
            {
                controls.isMenuShown = false
                action()
            }
        DjMenu(
            playing = controls.playing,
            isBusy = controls.isLoading || !controls.isAvailable,
            onDismiss = { controls.isMenuShown = false },
            onStart = closingMenu(controls::start).takeIf { !isPlaying },
            onChangeTheme = closingMenu(controls::changeTheme).takeIf { isPlaying },
            onAsk = closingMenu { controls.isAsking = true },
            onStop = closingMenu(controls::stop).takeIf { isPlaying },
        )
    }
    if (controls.isAsking) {
        val speechIntent =
            remember(promptText) {
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, promptText)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    .takeIf { it.resolveActivity(context.packageManager) != null }
            }
        DjRequestDialog(
            onDismiss = { controls.isAsking = false },
            onSubmit = controls::ask,
            onSpeak = speechIntent?.let { { speechLauncher.launch(it) } },
        )
    }
}
