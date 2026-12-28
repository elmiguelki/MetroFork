package com.metrolist.android.wear

import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.metrolist.android.App
import com.metrolist.shared.wear.WearConnection
import com.metrolist.shared.wear.WearProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.android.ext.android.get
import timber.log.Timber

/** Answers the remote control and follows the watch's player. Both stay open for as long as the watch shows or plays something. */
class WearDataLayerService : WearChannelService() {
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        App.instance.get<CoroutineScope>().launch { serve(channel) }
    }
}

/** Sends songs and syncs the library. A service has one thread for its events, so these would hold back those of the other one. */
class WearTransferService : WearChannelService() {
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        // Play services keeps this process running only until the callback returns.
        runBlocking { serve(channel) }
    }
}

/**
 * Keeps this process running while the watch shows the phone's player. Android would otherwise suspend a closed app after a
 * few seconds, and the watch's commands would wait until something else wakes it.
 */
class WearRemoteHoldService : WearableListenerService() {
    override fun onMessageReceived(message: MessageEvent) {
        if (message.path != WearProtocol.REMOTE_OPEN_PATH) return
        runBlocking {
            withTimeoutOrNull(MAX_HOLD_MS) {
                App.instance.startup.await()
                App.instance.get<WearRequestHandler>().awaitRemoteClosed()
            }
        }
    }

    private companion object {
        const val MAX_HOLD_MS = 600_000L
    }
}

/** Wakes Metrolist when the watch opens a channel, including while the app is closed. */
abstract class WearChannelService : WearableListenerService() {
    protected suspend fun serve(channel: ChannelClient.Channel) {
        val operation = channel.path.removePrefix(WearProtocol.CHANNEL_PREFIX)
        try {
            val app = App.instance
            app.startup.await()
            if (!app.onboardingManager.isComplete) return
            val client = Wearable.getChannelClient(app)
            // The watch closes the channel after reading; closing it here could drop bytes that are still in transit.
            val connection = WearConnection(client.getInputStream(channel).await(), client.getOutputStream(channel).await())
            app.get<WearRequestHandler>().handle(operation, connection)
        } catch (error: Exception) {
            Timber.tag("WearChannelService").w(error, "Watch channel failed operation=%s", operation)
        }
    }
}
