package dev.watchman.wear

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class BatteryReportWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val sample = BatterySignalCollector(applicationContext).readCurrentSample()
            ?: return Result.success()
        val result = WearableDataLayerPublisher(applicationContext).publish(sample)
        return if (result.isSuccess) Result.success() else Result.retry()
    }
}

object BatteryReportScheduler {
    private const val WORK_NAME = "watchman_battery_report"

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<BatteryReportWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
