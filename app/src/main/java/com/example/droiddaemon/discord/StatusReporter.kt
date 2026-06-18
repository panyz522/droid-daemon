package com.example.droiddaemon.discord

import android.content.Context
import android.os.PowerManager
import com.example.droiddaemon.data.MessageRepository
import com.example.droiddaemon.settings.SettingsStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Emits an "online" heartbeat to the Discord channel so the user can verify the
 * daemon is alive remotely. If these stop arriving, the app is no longer running
 * on the phone. Heartbeats are throttled to [INTERVAL_MILLIS] to avoid spam.
 */
object StatusReporter {

    private val INTERVAL_MILLIS = TimeUnit.HOURS.toMillis(6)
    private const val COLOR_ONLINE = 0x2ECC71 // green
    private val TIME_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** Throttled heartbeat, called from the periodic watchdog/alarm. */
    suspend fun reportHeartbeat(context: Context) {
        val store = SettingsStore(context)
        val settings = store.current()
        if (!settings.isConfigured || !settings.statusHeartbeat) return

        val now = System.currentTimeMillis()
        if (now - store.lastHeartbeatAt() < INTERVAL_MILLIS) return

        if (send(context, settings, "\uD83D\uDFE2 Droid Daemon online")) {
            store.setLastHeartbeatAt(now)
        }
    }

    private suspend fun send(
        context: Context,
        settings: SettingsStore.Settings,
        title: String
    ): Boolean {
        val repo = MessageRepository.from(context)
        val pending = repo.pendingCount()
        val lastSent = repo.lastSentAt()?.let { TIME_FORMAT.format(Date(it)) } ?: "\u2014"
        val pm = context.getSystemService(PowerManager::class.java)
        val exempt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true

        val lines = listOf(
            "Pending" to pending.toString(),
            "Last forwarded" to lastSent,
            "Battery-exempt" to if (exempt) "yes" else "no"
        )
        val result = DiscordClient().sendStatus(
            botToken = settings.botToken,
            channelId = settings.channelId,
            title = title,
            lines = lines,
            color = COLOR_ONLINE
        )
        return result is DiscordResult.Success
    }
}
