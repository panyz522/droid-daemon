package com.example.droiddaemon.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Doze-proof watchdog built on [AlarmManager]. Periodic WorkManager jobs are
 * deferred (and can be dropped when an OEM force-stops the app), so we also drive
 * recovery from an exact-ish alarm that fires even in Doze via
 * `setAndAllowWhileIdle`. Each firing re-arms the next one, restarts the monitor
 * service, drains the outbox, and re-schedules the WorkManager watchdog.
 */
object Heartbeat {

    private const val ACTION = "com.example.droiddaemon.action.HEARTBEAT"
    private const val REQUEST_CODE = 2001

    /** ~15 min cadence; `allowWhileIdle` alarms are throttled to roughly this in Doze. */
    private const val INTERVAL_MILLIS = 15 * 60 * 1000L

    /** Schedule the next heartbeat one interval from now (idempotent). */
    fun schedule(context: Context) {
        armAt(context, SystemClock.elapsedRealtime() + INTERVAL_MILLIS)
    }

    /** Schedule a heartbeat as soon as the system allows (used after a timeout/kill). */
    fun scheduleImmediate(context: Context) {
        armAt(context, SystemClock.elapsedRealtime() + 5_000L)
    }

    private fun armAt(context: Context, triggerAtElapsed: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtElapsed,
            pendingIntent(context)
        )
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, HeartbeatReceiver::class.java).setAction(ACTION)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}
