package com.example.droiddaemon.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object Notifications {
    const val CHANNEL_SERVICE = "monitor_service"
    const val SERVICE_NOTIFICATION_ID = 1001
    const val FORWARD_NOTIFICATION_ID = 1002

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_SERVICE) == null) {
            val channel = NotificationChannel(
                CHANNEL_SERVICE,
                "SMS monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the SMS-to-Discord forwarder running"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }
}
