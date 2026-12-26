package com.metrolist.android.wear

import android.content.Context
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.CapabilityClient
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

/** Tells a paired watch that the library changed; Play services delivers it once the watch is in reach. */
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
                try {
                    val watches =
                        Wearable
                            .getCapabilityClient(context)
                            .getCapability(WearProtocol.WATCH_CAPABILITY, CapabilityClient.FILTER_ALL)
                            .await()
                            .nodes
                    if (watches.isEmpty()) return@collect
                    val revision = handler.library.snapshot().revision
                    if (revision == published) return@collect
                    val request =
                        PutDataMapRequest
                            .create(WearProtocol.LIBRARY_CHANGED_PATH)
                            .apply { dataMap.putString(WearProtocol.REVISION_KEY, revision) }
                            .asPutDataRequest()
                            .setUrgent()
                    Wearable.getDataClient(context).putDataItem(request).await()
                    published = revision
                } catch (error: ApiException) {
                    // Phones without Play services or a Wear OS companion report the API as unavailable.
                    Timber.tag("WearSync").d(error, "Wear Data Layer unavailable")
                }
            }
        }
    }
}
