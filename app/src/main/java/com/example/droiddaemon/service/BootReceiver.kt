package com.example.droiddaemon.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.droiddaemon.work.ForwardWorker
import com.example.droiddaemon.work.WatchdogWorker

/**
 * Restarts the monitor service after boot, app update, or power connection, and
 * re-schedules the watchdog. Ensures the forwarder comes back automatically.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_POWER_CONNECTED -> {
                val appContext = context.applicationContext
                MonitorService.start(appContext)
                WatchdogWorker.schedule(appContext)
                Heartbeat.schedule(appContext)
                ForwardWorker.enqueue(appContext)
            }
        }
    }
}
