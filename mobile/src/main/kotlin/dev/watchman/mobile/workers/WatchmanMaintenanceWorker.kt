package dev.watchman.mobile.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.watchman.mobile.AppContainer
import java.util.concurrent.TimeUnit

class WatchmanMaintenanceWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = AppContainer.get(applicationContext)
        container.checkWatchdogs()
        container.checkEscalations()
        return Result.success()
    }
}

object WatchmanMaintenanceScheduler {
    private const val WORK_NAME = "watchman_maintenance"

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<WatchmanMaintenanceWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
