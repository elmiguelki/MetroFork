package com.metrolist.wear.sync

import android.content.Context
import androidx.core.net.toUri
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.tasks.await
import timber.log.Timber

/** What the phone plays, known without connecting to it. */
class PhonePlayback(
    private val context: Context,
    private val link: PhoneLink,
) {
    private val mutableSong = MutableStateFlow<WearSong?>(null)

    /** Null while the phone is out of reach, or when its last playback was not Metrolist's. */
    val song: StateFlow<WearSong?> = mutableSong

    /** Keeps [song] current until cancelled. */
    suspend fun observe() =
        callbackFlow {
            val client = Wearable.getDataClient(context)
            val listener = DataClient.OnDataChangedListener { trySend(Unit) }
            client.addListener(listener, "wear://*${WearProtocol.NOW_PLAYING_PATH}".toUri(), DataClient.FILTER_LITERAL)
            trySend(Unit)
            awaitClose { client.removeListener(listener) }
        }.conflate().collect {
            // The phone cannot report that it stopped while it is out of reach.
            mutableSong.value = if (link.isConnected()) read() else null
        }

    private suspend fun read(): WearSong? =
        try {
            val items = Wearable.getDataClient(context).dataItems.await()
            try {
                items
                    .firstOrNull { it.uri.path == WearProtocol.NOW_PLAYING_PATH }
                    ?.let { DataMapItem.fromDataItem(it).dataMap.getString(WearProtocol.SONG_KEY) }
                    ?.let { WearProtocol.json.decodeFromString<WearSong>(it) }
            } finally {
                items.release()
            }
        } catch (error: ApiException) {
            Timber.d(error, "Wear Data Layer unavailable")
            null
        }
}
