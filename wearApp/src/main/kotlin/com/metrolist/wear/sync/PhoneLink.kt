package com.metrolist.wear.sync

import android.content.Context
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.metrolist.shared.wear.WearConnection
import com.metrolist.shared.wear.WearProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import timber.log.Timber
import java.io.IOException

class PhoneUnavailableException : IOException("The phone is not in reach")

/** Opens a channel to Metrolist on the paired phone. */
interface PhoneLink {
    suspend fun isConnected(): Boolean

    /** Throws [PhoneUnavailableException] when the phone is out of reach or does not have this app. */
    suspend fun open(operation: String): WearConnection

    /** What the paired phone calls this watch, or null when it is not known. */
    suspend fun watchName(): String?
}

class DataLayerPhoneLink(
    private val context: Context,
) : PhoneLink {
    override suspend fun isConnected(): Boolean = phoneNodeId() != null

    override suspend fun open(operation: String): WearConnection {
        val nodeId = phoneNodeId() ?: throw PhoneUnavailableException()
        if (operation == WearProtocol.OP_REMOTE) {
            // Not awaited: the channel also works without it, only slower while the phone app is closed.
            Wearable.getMessageClient(context).sendMessage(nodeId, WearProtocol.REMOTE_OPEN_PATH, byteArrayOf())
        }
        val client = Wearable.getChannelClient(context)
        var channel: ChannelClient.Channel? = null
        try {
            val opened = client.openChannel(nodeId, WearProtocol.CHANNEL_PREFIX + operation).await()
            channel = opened
            return WearConnection(client.getInputStream(opened).await(), client.getOutputStream(opened).await()) { client.close(opened) }
        } catch (error: Exception) {
            channel?.let(client::close)
            if (error is CancellationException) throw error
            throw PhoneUnavailableException().initCause(error)
        }
    }

    override suspend fun watchName(): String? =
        try {
            Wearable
                .getNodeClient(context)
                .localNode
                .await()
                .displayName
                .replace(PAIRING_CODE, "")
                .ifBlank { null }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.d(error, "The watch name is not available")
            null
        }

    private suspend fun phoneNodeId(): String? =
        try {
            val nodes =
                Wearable
                    .getCapabilityClient(context)
                    .getCapability(WearProtocol.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                    .await()
                    .nodes
            (nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull())?.id
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.d(error, "Wear Data Layer unavailable")
            null
        }

    private companion object {
        /** Wear OS adds the last digits of the address, as in "Galaxy Watch8 (AB12)". */
        val PAIRING_CODE = Regex(""" \([0-9A-Z]{4}\)$""")
    }
}
