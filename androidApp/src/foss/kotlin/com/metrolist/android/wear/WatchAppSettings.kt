package com.metrolist.android.wear

import androidx.compose.runtime.Composable
import com.metrolist.shared.ui.settings.WatchAppSettingsHost

/** The FOSS flavor has no watch app. */
@Composable
internal fun rememberWatchAppSettingsHost(
    @Suppress("UNUSED_PARAMETER") requestLocalNetwork: ((onResult: (Boolean) -> Unit) -> Unit)?,
): WatchAppSettingsHost? = null
