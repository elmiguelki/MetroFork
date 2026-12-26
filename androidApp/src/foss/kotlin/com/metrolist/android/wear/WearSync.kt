package com.metrolist.android.wear

import android.content.Context
import kotlinx.coroutines.CoroutineScope

/** The watch link needs Google Play services, which the FOSS flavor does not include. */
internal object WearSync {
    @Suppress("UNUSED_PARAMETER")
    fun start(
        context: Context,
        handler: WearRequestHandler,
        scope: CoroutineScope,
    ) = Unit
}
