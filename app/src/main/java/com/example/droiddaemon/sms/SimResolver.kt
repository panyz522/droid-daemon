package com.example.droiddaemon.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

/** Resolved SIM identity for an incoming message. */
data class SimInfo(
    val slotIndex: Int,
    val carrier: String?,
    val displayName: String?
) {
    /** Human label like "SIM 1" / "SIM 2" / "SIM ?". */
    val label: String
        get() = if (slotIndex >= 0) "SIM ${slotIndex + 1}" else "SIM ?"

    companion object {
        val UNKNOWN = SimInfo(-1, null, null)
    }
}

/**
 * Maps an incoming SMS's subscription id to its physical SIM slot and carrier,
 * using [SubscriptionManager]. Requires READ_PHONE_STATE.
 */
class SimResolver(private val context: Context) {

    fun resolve(subscriptionId: Int): SimInfo {
        if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            return SimInfo.UNKNOWN
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return SimInfo.UNKNOWN
        }
        return try {
            val sm = context.getSystemService(SubscriptionManager::class.java)
            val info = sm?.getActiveSubscriptionInfo(subscriptionId) ?: return SimInfo.UNKNOWN
            SimInfo(
                slotIndex = info.simSlotIndex,
                carrier = info.carrierName?.toString(),
                displayName = info.displayName?.toString()
            )
        } catch (_: SecurityException) {
            SimInfo.UNKNOWN
        }
    }

    /** Best-effort slot lookup when only a slot index is provided by the intent. */
    fun resolveBySlot(slotIndex: Int): SimInfo {
        if (slotIndex < 0) return SimInfo.UNKNOWN
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return SimInfo(slotIndex, null, null)
        }
        return try {
            val sm = context.getSystemService(SubscriptionManager::class.java)
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                sm?.getActiveSubscriptionInfoForSimSlotIndex(slotIndex)
            } else {
                @Suppress("DEPRECATION")
                sm?.getActiveSubscriptionInfoForSimSlotIndex(slotIndex)
            }
            if (info != null) {
                SimInfo(slotIndex, info.carrierName?.toString(), info.displayName?.toString())
            } else {
                SimInfo(slotIndex, null, null)
            }
        } catch (_: SecurityException) {
            SimInfo(slotIndex, null, null)
        }
    }
}
