package com.example.droiddaemon.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.droiddaemon.discord.StatusReporter
import com.example.droiddaemon.service.Heartbeat
import com.example.droiddaemon.service.MonitorService
import java.util.concurrent.TimeUnit

/**
 * Periodic safety net: ensures the monitor service is running and the outbox is
 * being drained, covering the case where the OEM killed our process.
 */
class WatchdogWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        MonitorService.start(applicationContext)
        Heartbeat.schedule(applicationContext)
        ForwardWorker.enqueue(applicationContext)
        StatusReporter.reportHeartbeat(applicationContext)
        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK = "watchdog"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
