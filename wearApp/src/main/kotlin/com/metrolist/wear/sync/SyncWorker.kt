package com.metrolist.wear.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.metrolist.wear.WearApp
import com.metrolist.wear.download.DownloadWorker
import org.koin.android.ext.android.get

class SyncWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as WearApp
        val status = app.get<SyncManager>().sync()
        // Songs that could not be fetched before may work now that the phone is back.
        if (status == SyncStatus.IDLE) DownloadWorker.enqueue(app)
        return if (status == SyncStatus.FAILED && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
    }

    companion object {
        private const val NAME = "sync"
        private const val MAX_ATTEMPTS = 3

        fun enqueue(context: Context) {
            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SyncWorker>().build())
        }
    }
}
