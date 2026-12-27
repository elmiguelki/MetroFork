package com.metrolist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.wear_phone_unavailable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

enum class PhoneAction { PLAY, PLAY_NEXT, ADD_TO_QUEUE, PLAY_ON }

/** The action that a screen asked the phone for. */
class PhoneRequest(
    private val scope: CoroutineScope,
) {
    private var action by mutableStateOf<PhoneAction?>(null)
    private var hasFailed by mutableStateOf(false)
    val isRunning: Boolean get() = action != null && !hasFailed

    /** [send] reports whether the phone accepted the action. */
    fun run(
        requested: PhoneAction,
        send: suspend () -> Boolean,
        onAccepted: () -> Unit,
    ) {
        if (isRunning) return
        action = requested
        hasFailed = false
        scope.launch {
            if (send()) {
                action = null
                onAccepted()
            } else {
                hasFailed = true
            }
        }
    }

    @Composable
    fun status(requested: PhoneAction): String? =
        when {
            action != requested -> null
            hasFailed -> stringResource(Res.string.wear_phone_unavailable)
            else -> stringResource(Res.string.loading)
        }
}

@Composable
fun rememberPhoneRequest(): PhoneRequest {
    val scope = rememberCoroutineScope()
    return remember { PhoneRequest(scope) }
}
