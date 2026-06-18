package com.example.droiddaemon.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.droiddaemon.discord.StatusReporter
import com.example.droiddaemon.work.ForwardWorker
import com.example.droiddaemon.work.WatchdogWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Fired by the [Heartbeat] alarm. Heals the background machinery (service +
 * watchdog + outbox drain), re-arms the next alarm, and emits a periodic
 * "online" status to Discord so the user can confirm the app is alive remotely.
 */
class HeartbeatReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext

        // Re-arm immediately so the chain survives even if the work below fails.
        Heartbeat.schedule(appContext)

        MonitorService.start(appContext)
        WatchdogWorker.schedule(appContext)
        ForwardWorker.enqueue(appContext)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                StatusReporter.reportHeartbeat(appContext)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
