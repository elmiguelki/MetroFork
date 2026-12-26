package com.metrolist.wear.download

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.downloading
import com.metrolist.shared.generated.resources.downloads
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.wear.R
import com.metrolist.wear.WearApp
import com.metrolist.wear.data.DownloadProgress
import com.metrolist.wear.data.OfflineStore
import com.metrolist.wear.sync.PhoneLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.koin.android.ext.android.get
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Fetches every missing song of the playlists kept on the watch. */
class DownloadWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    private val app = applicationContext as WearApp
    private val offline = app.get<OfflineStore>()
    private val fetcher = app.get<SongFetcher>()
    private val streams = app.get<StreamCache>()
    private val phone = app.get<PhoneLink>()

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            if (offline.nextMissing() == null) return@withContext Result.success()
            try {
                setForeground(getForegroundInfo())
            } catch (error: IllegalStateException) {
                if (Build.VERSION.SDK_INT >= 31 && error !is ForegroundServiceStartNotAllowedException) throw error
                Timber.d("Downloading without a foreground service")
            }
            isRunning = true
            try {
                withOwnNetwork { downloadAll() }
            } finally {
                isRunning = false
                offline.progress.value = null
            }
        }

    private suspend fun downloadAll(): Result {
        while (true) {
            val song = offline.nextMissing() ?: return Result.success()
            offline.progress.value = DownloadProgress(song.id, null)
            val partial = File.createTempFile("download", null, applicationContext.cacheDir)
            try {
                if (applicationContext.filesDir.usableSpace < MIN_FREE_BYTES) throw IOException("The watch is out of storage")
                val cached = streams.completeFile(song.id)
                if (cached != null) {
                    cached.copyTo(partial, overwrite = true)
                } else {
                    fetcher.fetch(song, partial, mayRestart = true) { bytes, total ->
                        offline.progress.value = DownloadProgress(song.id, total?.let { bytes.toFloat() / it })
                    }
                }
                offline.store(song, partial)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                Timber.w(error, "Song download failed")
                if (!PlaybackNetworkStateStore.current.connected && !phone.isConnected()) return Result.retry()
                offline.markFailed(song.id)
            } finally {
                partial.delete()
            }
        }
    }

    /** Asks for Wi-Fi while downloading, because the watch otherwise stays on the phone's slow Bluetooth connection. */
    private suspend fun <T> withOwnNetwork(block: suspend () -> T): T {
        val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java)
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    connectivity.bindProcessToNetwork(network)
                }

                override fun onLost(network: Network) {
                    connectivity.bindProcessToNetwork(null)
                }
            }
        val request =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
        connectivity.requestNetwork(request, callback)
        try {
            return block()
        } finally {
            connectivity.unregisterNetworkCallback(callback)
            connectivity.bindProcessToNetwork(null)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(Res.string.downloads), NotificationManager.IMPORTANCE_LOW))
        val notification =
            NotificationCompat
                .Builder(applicationContext, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(Res.string.downloading))
                .setOngoing(true)
                .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        private const val NAME = "downloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 2
        private const val MIN_FREE_BYTES = 200L * 1024 * 1024

        @Volatile
        private var isRunning = false

        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME,
                // A new request has a reason to expect success, so it does not wait for the backoff of an earlier failure.
                if (isRunning) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<DownloadWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
                    .build(),
            )
        }
    }
}
