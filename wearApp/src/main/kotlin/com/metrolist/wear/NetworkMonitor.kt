package com.metrolist.wear

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.metrolist.shared.youtube.playback.PlaybackNetworkState
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore

/** Tells the shared resolver and search which network is in use. */
fun publishNetworkState(context: Context) {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    if (connectivity.activeNetwork == null) publishOffline()
    connectivity.registerDefaultNetworkCallback(
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) = PlaybackNetworkStateStore.publish(
                PlaybackNetworkState(
                    scope = "network-${network.networkHandle}",
                    connected = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    isCellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                ),
            )

            override fun onLost(network: Network) = publishOffline()
        },
    )
}

private fun publishOffline() = PlaybackNetworkStateStore.publish(PlaybackNetworkState(scope = "offline", connected = false))
