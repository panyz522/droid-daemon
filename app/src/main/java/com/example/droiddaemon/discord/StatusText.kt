package com.example.droiddaemon.discord

import android.content.Context
import android.os.PowerManager
import com.example.droiddaemon.data.MessageRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the human-readable status summary returned by the `/status` slash
 * command. Reads the outbox and power state on demand.
 */
object StatusText {

    private val TIME_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    suspend fun build(context: Context): String {
        val repo = MessageRepository.from(context)
        val pending = repo.pendingCount()
        val lastSent = repo.lastSentAt()?.let { TIME_FORMAT.format(Date(it)) } ?: "\u2014"
        val pm = context.getSystemService(PowerManager::class.java)
        val exempt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true

        return buildString {
            appendLine("\uD83D\uDFE2 **Droid Daemon online**")
            appendLine("Pending: $pending")
            appendLine("Last forwarded: $lastSent")
            append("Battery-exempt: ${if (exempt) "yes" else "no"}")
        }
    }
}
