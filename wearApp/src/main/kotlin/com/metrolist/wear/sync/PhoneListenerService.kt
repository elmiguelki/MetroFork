package com.metrolist.wear.sync

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.wear.BuildConfig
import com.metrolist.wear.playback.PlaybackClient
import kotlinx.serialization.SerializationException
import org.koin.android.ext.android.inject
import timber.log.Timber

/** Runs while the app is closed too: syncs when the phone's library changes or it comes back into reach, plays what it sends and tells it this app's version. */
class PhoneListenerService : WearableListenerService() {
    private val playback by inject<PlaybackClient>()

    override fun onDataChanged(events: DataEventBuffer) = SyncWorker.enqueue(this)

    override fun onCapabilityChanged(capability: CapabilityInfo) {
        if (capability.nodes.isNotEmpty()) SyncWorker.enqueue(this)
    }

    override fun onRequest(
        nodeId: String,
        path: String,
        request: ByteArray,
    ): Task<ByteArray>? =
        if (path == WearProtocol.APP_VERSION_PATH) {
            Tasks.forResult(BuildConfig.VERSION_NAME.encodeToByteArray())
        } else {
            super.onRequest(nodeId, path, request)
        }

    override fun onMessageReceived(message: MessageEvent) {
        if (message.path != WearProtocol.PLAY_PATH) return
        try {
            val queue = WearProtocol.json.decodeFromString<WearRemoteCommand.PlayQueue>(message.data.decodeToString())
            playback.play(queue.songs, queue.startIndex, queue.positionMs)
        } catch (error: SerializationException) {
            Timber.w(error, "The phone sent a queue that cannot be read")
        }
    }
}
