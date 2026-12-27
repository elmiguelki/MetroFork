package com.metrolist.android.wear

import androidx.compose.runtime.Composable
import com.metrolist.shared.ui.settings.WatchAppSettingsHost

/** The FOSS flavor has no watch app. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun rememberWatchAppSettingsHost(
    isVisible: Boolean,
    requestLocalNetwork: ((onResult: (Boolean) -> Unit) -> Unit)?,
): WatchAppSettingsHost? = null

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun WatchUpdatePrompt(onUpdate: () -> Unit) = Unit
