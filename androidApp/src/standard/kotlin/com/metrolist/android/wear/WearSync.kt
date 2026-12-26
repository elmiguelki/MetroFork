package com.metrolist.android.wear

import android.content.Context
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.metrolist.shared.wear.WearProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import timber.log.Timber

/** Tells a paired watch what changed; Play services delivers it once the watch is in reach. */
internal object WearSync {
    private const val CHANGE_DELAY_MS = 2_000L

    @OptIn(FlowPreview::class)
    fun start(
        context: Context,
        handler: WearRequestHandler,
        scope: CoroutineScope,
    ) {
        scope.launch(Dispatchers.IO) {
            var published: String? = null
            handler.library.changes.debounce(CHANGE_DELAY_MS).collect {
                publish(context, WearProtocol.LIBRARY_CHANGED_PATH) {
                    val revision = handler.library.snapshot().revision
                    if (revision == published) return@publish null
                    published = revision
                    DataMap().apply { putString(WearProtocol.REVISION_KEY, revision) }
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            handler.activeSong.collect { song ->
                publish(context, WearProtocol.NOW_PLAYING_PATH) {
                    DataMap().apply { song?.let { putString(WearProtocol.SONG_KEY, WearProtocol.json.encodeToString(it)) } }
                }
            }
        }
    }

    /** Writes nothing without a paired watch, or when [content] returns null. */
    private suspend fun publish(
        context: Context,
        path: String,
        content: suspend () -> DataMap?,
    ) {
        try {
            val watches =
                Wearable
                    .getCapabilityClient(context)
                    .getCapability(WearProtocol.WATCH_CAPABILITY, CapabilityClient.FILTER_ALL)
                    .await()
                    .nodes
            if (watches.isEmpty()) return
            val data = content() ?: return
            val request =
                PutDataMapRequest
                    .create(path)
                    .apply { dataMap.putAll(data) }
                    .asPutDataRequest()
                    .setUrgent()
            Wearable.getDataClient(context).putDataItem(request).await()
        } catch (error: ApiException) {
            // Phones without Play services or a Wear OS companion report the API as unavailable.
            Timber.tag("WearSync").d(error, "Wear Data Layer unavailable")
        }
    }
}
