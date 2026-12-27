package com.metrolist.android.wear

import android.content.Context
import com.metrolist.android.update.AppUpdateManager
import com.metrolist.shared.ui.settings.WatchInstallFailure
import com.metrolist.shared.ui.settings.WatchInstallState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File

/** Puts the latest watch app from GitHub on a watch in the same Wi-Fi network. */
internal object WatchInstaller {
    private const val TAG = "WatchInstaller"
    private const val WATCH_ACTIVITY = "com.metrolist.wear.MainActivity"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<WatchInstallState>(WatchInstallState.Idle)

    val state: StateFlow<WatchInstallState> = mutableState

    /** [pairingCode] is only needed the first time. */
    fun install(
        context: Context,
        pairingCode: String?,
    ) {
        if (mutableState.value.isRunning) return
        mutableState.value = if (pairingCode == null) WatchInstallState.Connecting else WatchInstallState.Pairing
        val appContext = context.applicationContext
        scope.launch {
            mutableState.value =
                try {
                    WatchDebugConnection(appContext).use { it.install(appContext, pairingCode) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag(TAG).w(error, "Watch installation failed")
                    WatchInstallState.Failed(WatchInstallFailure.INSTALL)
                }
        }
    }

    private suspend fun WatchDebugConnection.install(
        context: Context,
        pairingCode: String?,
    ): WatchInstallState {
        if (pairingCode != null) {
            if (!pairWatch(pairingCode)) return WatchInstallState.Failed(WatchInstallFailure.PAIRING)
            mutableState.value = WatchInstallState.Connecting
        }
        when (connectWatch()) {
            WatchConnectionResult.NOT_FOUND -> return WatchInstallState.Failed(WatchInstallFailure.NOT_FOUND)
            WatchConnectionResult.NOT_PAIRED -> return WatchInstallState.Failed(WatchInstallFailure.NOT_PAIRED)
            WatchConnectionResult.CONNECTED -> Unit
        }
        mutableState.value = WatchInstallState.Downloading(0)
        val file = File(context.cacheDir, "watch-app.apk")
        try {
            val watchApp =
                AppUpdateManager.downloadWatchApp(context, file) { mutableState.value = WatchInstallState.Downloading(it) }
                    ?: return WatchInstallState.Failed(WatchInstallFailure.DOWNLOAD)
            mutableState.value = WatchInstallState.Installing(0)
            val answer = installPackage(file) { mutableState.value = WatchInstallState.Installing(it) }
            Timber.tag(TAG).d("Package manager: %s", answer.trim())
            return when {
                "Success" in answer -> {
                    shell("am start -n ${watchApp.packageName}/$WATCH_ACTIVITY")
                    WatchInstallState.Done(watchApp.version)
                }

                "UPDATE_INCOMPATIBLE" in answer -> {
                    WatchInstallState.Failed(WatchInstallFailure.SIGNATURE)
                }

                else -> {
                    WatchInstallState.Failed(WatchInstallFailure.INSTALL)
                }
            }
        } finally {
            file.delete()
        }
    }
}
