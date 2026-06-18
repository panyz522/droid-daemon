package com.example.droiddaemon.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.core.app.NotificationCompat
import com.example.droiddaemon.R
import com.example.droiddaemon.data.MessageRepository
import com.example.droiddaemon.data.PendingMessage
import com.example.droiddaemon.discord.DiscordClient
import com.example.droiddaemon.discord.DiscordResult
import com.example.droiddaemon.settings.SettingsStore
import com.example.droiddaemon.util.Notifications
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Drains the outbox and posts each pending message to Discord. Network-constrained
 * and retried with exponential backoff, so messages survive offline periods and
 * process death.
 */
class ForwardWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val repo = MessageRepository.from(context)
    private val settingsStore = SettingsStore(context)
    private val discord = DiscordClient()

    /**
     * Used only when an expedited job has to fall back to a short-lived foreground
     * service (API < 31). Reuses the monitor notification channel.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_SERVICE)
            .setContentTitle(applicationContext.getString(R.string.service_title))
            .setContentText(applicationContext.getString(R.string.service_text))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return ForegroundInfo(Notifications.FORWARD_NOTIFICATION_ID, notification)
    }

    override suspend fun doWork(): Result {
        val settings = settingsStore.current()
        if (!settings.isConfigured) {
            // Nothing we can do until the user configures the bot; don't spin.
            return Result.success()
        }

        val pending = repo.pending()
        if (pending.isEmpty()) return Result.success()

        var anyRetryable = false
        for (message in pending) {
            if (!shouldForward(settings, message)) {
                // SIM disabled by user: mark as sent so it doesn't linger.
                repo.markSent(message.id, message.attempts)
                continue
            }
            val attempts = message.attempts + 1
            when (val result = send(settings, message)) {
                is DiscordResult.Success -> repo.markSent(message.id, attempts)
                is DiscordResult.RateLimited -> {
                    delay(result.retryAfterMillis)
                    anyRetryable = true
                }
                is DiscordResult.Retryable -> {
                    repo.markFailed(message.id, attempts)
                    if (attempts < MAX_ATTEMPTS) anyRetryable = true
                }
                is DiscordResult.Fatal -> repo.markFailed(message.id, attempts)
            }
        }

        // Housekeeping: drop SENT rows older than a week.
        repo.purgeOldSent(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7))

        return if (anyRetryable) Result.retry() else Result.success()
    }

    private fun shouldForward(settings: SettingsStore.Settings, m: PendingMessage): Boolean =
        when (m.simSlot) {
            0 -> settings.forwardSim1
            1 -> settings.forwardSim2
            else -> true // unknown slot: forward anyway so nothing is lost
        }

    private fun send(settings: SettingsStore.Settings, m: PendingMessage): DiscordResult {
        val simLabel = if (m.simSlot >= 0) "SIM ${m.simSlot + 1}" else "SIM ?"
        // Manual alias from settings wins; fall back to the detected SIM name.
        val manualAlias = when (m.simSlot) {
            0 -> settings.sim1Alias
            1 -> settings.sim2Alias
            else -> ""
        }.takeIf { it.isNotBlank() }
        val name = manualAlias ?: m.carrier
        val nameSuffix = name?.let { " ($it)" } ?: ""
        val title = "SMS \u2014 $simLabel$nameSuffix"
        val sender = if (settings.includeSender) m.sender else null
        val timestamp = if (settings.includeTimestamp) TIME_FORMAT.format(Date(m.receivedAt)) else null
        val color = if (m.simSlot == 1) COLOR_SIM2 else COLOR_SIM1
        return discord.sendSms(
            botToken = settings.botToken,
            channelId = settings.channelId,
            title = title,
            body = m.body.ifBlank { "(empty message)" },
            sender = sender,
            timestamp = timestamp,
            color = color
        )
    }

    companion object {
        private const val UNIQUE_WORK = "forward_sms"
        private const val MAX_ATTEMPTS = 10
        private const val COLOR_SIM1 = 0x3498DB // blue
        private const val COLOR_SIM2 = 0x2ECC71 // green
        private val TIME_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<ForwardWorker>()
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
