package com.metrolist.android.wear

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Build
import com.metrolist.android.App
import com.metrolist.shared.wear.WearConnection
import kotlinx.coroutines.runBlocking
import org.koin.android.ext.android.get
import timber.log.Timber
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Lets two emulators talk without a paired Wear OS companion: `adb forward tcp:38910 tcp:38910` on the phone, while the
 * watch's debug build connects to the host. It listens on loopback and exists only in standard debug builds.
 */
class WearDebugBridge : ContentProvider() {
    override fun onCreate(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || Application.getProcessName() != context?.packageName) return true
        thread(name = "wear-debug-bridge", isDaemon = true) {
            try {
                ServerSocket(PORT, 8, InetAddress.getLoopbackAddress()).use { server ->
                    while (true) {
                        val socket = server.accept()
                        thread(isDaemon = true) { serve(socket) }
                    }
                }
            } catch (error: Exception) {
                Timber.w(error, "Wear debug bridge stopped")
            }
        }
        return true
    }

    private fun serve(socket: Socket) {
        try {
            socket.use {
                runBlocking {
                    App.instance.startup.await()
                    val connection = WearConnection(it.getInputStream(), it.getOutputStream())
                    val operation = connection.input.readUTF()
                    App.instance.get<WearRequestHandler>().handle(operation, connection)
                }
            }
        } catch (error: Exception) {
            Timber.w(error, "Wear debug bridge request failed")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        const val PORT = 38910
    }
}
