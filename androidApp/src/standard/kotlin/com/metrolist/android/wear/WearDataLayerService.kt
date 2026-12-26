package com.metrolist.android.wear

import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.metrolist.android.App
import com.metrolist.shared.wear.WearConnection
import com.metrolist.shared.wear.WearProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.koin.android.ext.android.get
import timber.log.Timber

/** Wakes Metrolist when the watch opens a channel, including while the app is closed. */
class WearDataLayerService : WearableListenerService() {
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val operation = channel.path.removePrefix(WearProtocol.CHANNEL_PREFIX)
        if (operation == WearProtocol.OP_REMOTE) {
            // Remote control stays open for as long as the watch shows it and must not hold back other requests.
            App.instance.get<CoroutineScope>().launch { serve(channel, operation) }
        } else {
            // Play services keeps this process running only until the callback returns.
            runBlocking { serve(channel, operation) }
        }
    }

    private suspend fun serve(
        channel: ChannelClient.Channel,
        operation: String,
    ) {
        try {
            val app = App.instance
            app.startup.await()
            if (!app.onboardingManager.isComplete) return
            val client = Wearable.getChannelClient(app)
            // The watch closes the channel after reading; closing it here could drop bytes that are still in transit.
            val connection = WearConnection(client.getInputStream(channel).await(), client.getOutputStream(channel).await())
            app.get<WearRequestHandler>().handle(operation, connection)
        } catch (error: Exception) {
            Timber.tag("WearDataLayerService").w(error, "Watch channel failed operation=%s", operation)
        }
    }
}
