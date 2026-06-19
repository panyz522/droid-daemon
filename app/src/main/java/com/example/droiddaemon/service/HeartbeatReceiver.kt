package com.example.droiddaemon.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.droiddaemon.work.ForwardWorker
import com.example.droiddaemon.work.WatchdogWorker

/**
 * Fired by the [Heartbeat] alarm. Heals the background machinery (service +
 * watchdog + outbox drain) and re-arms the next alarm, so the forwarder revives
 * even if the OEM force-stopped our process.
 */
class HeartbeatReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext

        // Re-arm immediately so the chain survives even if the work below fails.
        Heartbeat.schedule(appContext)

        MonitorService.start(appContext)
        WatchdogWorker.schedule(appContext)
        ForwardWorker.enqueue(appContext)
    }
}
