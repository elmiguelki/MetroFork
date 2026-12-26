package com.metrolist.wear.sync

import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService

/** Syncs when the phone reports a library change or comes back into reach, including while the app is closed. */
class PhoneListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) = SyncWorker.enqueue(this)

    override fun onCapabilityChanged(capability: CapabilityInfo) {
        if (capability.nodes.isNotEmpty()) SyncWorker.enqueue(this)
    }
}
