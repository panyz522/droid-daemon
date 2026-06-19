package com.example.droiddaemon.service

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.droiddaemon.R
import com.example.droiddaemon.discord.DiscordClient
import com.example.droiddaemon.discord.GatewayClient
import com.example.droiddaemon.discord.StatusText
import com.example.droiddaemon.settings.SettingsActivity
import com.example.droiddaemon.settings.SettingsStore
import com.example.droiddaemon.util.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Foreground service that keeps the app process resident so SMS broadcasts are
 * delivered promptly even under Doze / Samsung app-sleep. While the phone is
 * plugged in this can stay running indefinitely.
 */
class MonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gateway = GatewayClient()
    private val discord = DiscordClient()

    @Volatile private var commandsRegistered = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        // Arm the Doze-proof heartbeat so the service is revived even if the OS
        // kills it while the screen is off for hours/days.
        Heartbeat.schedule(applicationContext)
        // Hold a Discord gateway connection so the bot shows online (green dot)
        // while we're alive; it drops to offline if the service is killed.
        updatePresence()
        return START_STICKY
    }

    override fun onDestroy() {
        gateway.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updatePresence() {
        serviceScope.launch {
            val settings = SettingsStore(applicationContext).current()
            if (settings.isConfigured && settings.showPresence) {
                gateway.start(settings.botToken) { name, id, token ->
                    handleSlashCommand(name, id, token)
                }
                registerCommandsOnce(settings.botToken, settings.channelId)
            } else {
                gateway.stop()
            }
        }
    }

    /** Register the guild-scoped `/status` command once per service lifetime. */
    private fun registerCommandsOnce(botToken: String, channelId: String) {
        if (commandsRegistered) return
        serviceScope.launch {
            val guildId = discord.resolveGuildId(botToken, channelId) ?: return@launch
            val commands = JSONArray().put(
                JSONObject()
                    .put("name", "status")
                    .put("description", "Show Droid Daemon status")
                    .put("type", 1)
            )
            if (discord.registerGuildCommands(botToken, guildId, commands)) {
                commandsRegistered = true
            }
        }
    }

    private fun handleSlashCommand(name: String, interactionId: String, interactionToken: String) {
        if (name != "status") return
        serviceScope.launch {
            val text = StatusText.build(applicationContext)
            discord.respondToInteraction(interactionId, interactionToken, text)
        }
    }

    /**
     * Called if the platform ever applies a foreground-service time limit (e.g. the
     * Android 15 cap on time-limited FGS types). `specialUse` is not time-limited,
     * but handle it defensively: schedule a near-future restart and stop cleanly to
     * avoid an ANR.
     */
    override fun onTimeout(startId: Int) {
        Heartbeat.scheduleImmediate(applicationContext)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        onTimeout(startId)
    }

    private fun startForegroundCompat() {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, SettingsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, Notifications.CHANNEL_SERVICE)
            .setContentTitle(getString(R.string.service_title))
            .setContentText(getString(R.string.service_text))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                Notifications.SERVICE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(Notifications.SERVICE_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, MonitorService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
