package com.metrolist.wear.sync

import android.content.Context
import android.os.Build
import com.metrolist.shared.wear.WearConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** On an emulator the debug build reaches the phone emulator through the host; see WearDebugBridge in androidApp. */
fun platformPhoneLink(context: Context): PhoneLink = if (Build.HARDWARE == "ranchu") EmulatorPhoneLink() else DataLayerPhoneLink(context)

private class EmulatorPhoneLink : PhoneLink {
    override suspend fun isConnected(): Boolean =
        withContext(Dispatchers.IO) {
            try {
                connect().close()
                true
            } catch (_: IOException) {
                false
            }
        }

    override suspend fun open(operation: String): WearConnection =
        withContext(Dispatchers.IO) {
            val socket =
                try {
                    connect()
                } catch (error: IOException) {
                    throw PhoneUnavailableException().initCause(error)
                }
            WearConnection(socket.getInputStream(), socket.getOutputStream(), socket::close).also { it.output.writeUTF(operation) }
        }

    private fun connect() = Socket().apply { connect(InetSocketAddress("10.0.2.2", 38910), 1_500) }
}
