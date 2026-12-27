package com.metrolist.android.wear

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.wear.remote.interactions.RemoteActivityHelper
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearRemoteCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** Tells a paired watch what changed; Play services delivers it once the watch is in reach. */
internal object WearSync {
    private const val CHANGE_DELAY_MS = 2_000L

    private const val VERSION_TIMEOUT_MS = 10_000L

    @OptIn(FlowPreview::class)
    fun start(
        context: Context,
        handler: WearRequestHandler,
        scope: CoroutineScope,
    ) {
        followWatch(context, scope)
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
            handler.activeSong.collect { playing ->
                publish(context, WearProtocol.NOW_PLAYING_PATH) {
                    DataMap().apply {
                        playing?.let {
                            putString(WearProtocol.SONG_KEY, WearProtocol.json.encodeToString(it.song))
                            putBoolean(WearProtocol.PLAYING_KEY, it.isPlaying)
                        }
                    }
                }
            }
        }
    }

    /** Follows which watch with this app is in reach. */
    private fun followWatch(
        context: Context,
        scope: CoroutineScope,
    ) {
        val client = Wearable.getCapabilityClient(context)

        fun show(capability: CapabilityInfo) {
            val node = capability.nodes.firstOrNull { it.isNearby } ?: capability.nodes.firstOrNull()
            WatchPlayer.nearby.value =
                node?.let {
                    NearbyWatch(
                        name = it.displayName.withoutPairingCode(),
                        play = { queue, opensApp -> play(context, it.id, queue, opensApp) },
                        askVersion = { askVersion(context, it.id) },
                    )
                }
        }
        scope.launch(Dispatchers.IO) {
            try {
                client.addListener(::show, WearProtocol.WATCH_CAPABILITY).await()
                show(client.getCapability(WearProtocol.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await())
            } catch (error: ApiException) {
                Timber.tag("WearSync").d(error, "Wear Data Layer unavailable")
            }
        }
    }

    private suspend fun askVersion(
        context: Context,
        nodeId: String,
    ): String? {
        val client = Wearable.getMessageClient(context)
        return try {
            withTimeoutOrNull(VERSION_TIMEOUT_MS) {
                val answering =
                    Wearable
                        .getCapabilityClient(context)
                        .getCapability(WearProtocol.WATCH_VERSION_CAPABILITY, CapabilityClient.FILTER_ALL)
                        .await()
                if (answering.nodes.none { it.id == nodeId }) return@withTimeoutOrNull ""
                client.sendRequest(nodeId, WearProtocol.APP_VERSION_PATH, byteArrayOf()).await().decodeToString()
            }
        } catch (error: ApiException) {
            Timber.tag("WearSync").d(error, "The watch did not tell its version")
            null
        }
    }

    private suspend fun play(
        context: Context,
        nodeId: String,
        queue: WearRemoteCommand.PlayQueue,
        opensApp: Boolean,
    ): Boolean =
        try {
            if (opensApp) openPlayer(context, nodeId)
            val message = WearProtocol.json.encodeToString(queue).encodeToByteArray()
            Wearable
                .getMessageClient(context)
                .sendMessage(nodeId, WearProtocol.PLAY_PATH, message)
                .await()
            true
        } catch (error: ApiException) {
            Timber.tag("WearSync").w(error, "The watch did not receive the queue")
            false
        }

    /** The watch app must be open to ask for headphones and to keep playing in the background. */
    private suspend fun openPlayer(
        context: Context,
        nodeId: String,
    ) {
        val link = "${context.packageName}://${WearProtocol.PLAYER_LINK_HOST}".toUri()
        val intent = Intent(Intent.ACTION_VIEW, link).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            RemoteActivityHelper(context).startRemoteActivity(intent, nodeId).await()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag("WearSync").w(error, "Could not open the watch app")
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

/** Wear OS adds the last digits of the address, as in "Galaxy Watch8 (AB12)". */
private val PAIRING_CODE = Regex(""" \([0-9A-Z]{4}\)$""")

internal fun String.withoutPairingCode(): String = replace(PAIRING_CODE, "")
