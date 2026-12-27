package com.metrolist.wear.playback

import com.metrolist.wear.sync.PhonePlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn

/** Decides whether the watch shows its own player or the music that plays elsewhere, which the phone reports. */
class ActivePlayer(
    playback: PlaybackClient,
    phone: PhonePlayback,
    scope: CoroutineScope,
) {
    /** Where the music played or was sent to last. It counts while nothing plays. */
    private val prefersElsewhere = MutableStateFlow(false)

    val isElsewhere: StateFlow<Boolean> =
        combine(playback.state, phone.playing, prefersElsewhere) { local, elsewhere, prefersElsewhere ->
            when {
                local.isPlaying || local.needsOutput || elsewhere == null -> false
                elsewhere.isPlaying || local.song == null -> true
                else -> prefersElsewhere
            }
        }.onEach { prefersElsewhere.value = it }
            .stateIn(scope, SharingStarted.Eagerly, false)

    fun showElsewhere() {
        prefersElsewhere.value = true
    }
}
