package com.metrolist.wear.playback

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class WatchSettings(
    context: Context,
) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mutableUseSpeaker = MutableStateFlow(preferences.getBoolean(KEY_SPEAKER, false))

    /** Without this, playback waits for headphones, as Wear OS recommends. */
    val useSpeaker: StateFlow<Boolean> = mutableUseSpeaker

    fun setUseSpeaker(value: Boolean) {
        preferences.edit { putBoolean(KEY_SPEAKER, value) }
        mutableUseSpeaker.value = value
    }

    private companion object {
        const val KEY_SPEAKER = "use_speaker"
    }
}
