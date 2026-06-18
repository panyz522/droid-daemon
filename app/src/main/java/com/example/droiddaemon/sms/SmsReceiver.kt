package com.example.droiddaemon.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.example.droiddaemon.data.MessageRepository
import com.example.droiddaemon.service.Heartbeat
import com.example.droiddaemon.service.MonitorService
import com.example.droiddaemon.work.ForwardWorker
import com.example.droiddaemon.work.WatchdogWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Receives [Telephony.Sms.Intents.SMS_RECEIVED_ACTION] broadcasts from both SIMs,
 * concatenates multipart messages, resolves the originating SIM, persists the
 * message to the outbox, and schedules delivery.
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        val sender = messages.first().displayOriginatingAddress ?: "(unknown)"
        // Concatenate all parts of a (possibly multipart) message.
        val body = messages.joinToString(separator = "") { it.displayMessageBody ?: "" }
        val receivedAt = messages.first().timestampMillis.takeIf { it > 0 } ?: System.currentTimeMillis()

        val sim = resolveSim(context, intent)

        val appContext = context.applicationContext
        // A delivered SMS proves the process is alive right now: take the chance to
        // heal any background machinery the OEM may have torn down.
        MonitorService.start(appContext)
        WatchdogWorker.schedule(appContext)
        Heartbeat.schedule(appContext)
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = MessageRepository.from(appContext)
                val id = repo.enqueue(
                    sender = sender,
                    body = body,
                    simSlot = sim.slotIndex,
                    // Prefer the user-set SIM alias (displayName); fall back to carrier.
                    carrier = sim.displayName?.takeIf { it.isNotBlank() } ?: sim.carrier,
                    receivedAt = receivedAt
                )
                if (id != -1L) {
                    ForwardWorker.enqueue(appContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun resolveSim(context: Context, intent: Intent): SimInfo {
        val resolver = SimResolver(context)
        val subId = intent.getIntExtra(
            "subscription",
            intent.getIntExtra(
                SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
                SubscriptionManager.INVALID_SUBSCRIPTION_ID
            )
        )
        val bySub = resolver.resolve(subId)
        if (bySub.slotIndex >= 0) return bySub

        // OEM fallbacks: some devices only provide a slot/phone extra.
        val slot = intent.getIntExtra("slot", intent.getIntExtra("simSlot", -1))
        if (slot >= 0) return resolver.resolveBySlot(slot)

        return SimInfo.UNKNOWN
    }
}
