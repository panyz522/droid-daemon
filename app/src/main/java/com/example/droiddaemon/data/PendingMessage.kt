package com.example.droiddaemon.data

/**
 * An incoming SMS queued for delivery to Discord. Persisted first so that a
 * message is never lost if the network is unavailable or the process is killed.
 */
data class PendingMessage(
    val id: Long = 0,
    val sender: String,
    val body: String,
    /** SIM slot index: 0 = SIM1, 1 = SIM2, -1 = unknown. */
    val simSlot: Int,
    val carrier: String?,
    val receivedAt: Long,
    val status: String = STATUS_PENDING,
    val attempts: Int = 0,
    /** Dedupe key derived from sender + body + coarse timestamp. */
    val dedupeKey: String
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_SENT = "SENT"
        const val STATUS_FAILED = "FAILED"
    }
}
