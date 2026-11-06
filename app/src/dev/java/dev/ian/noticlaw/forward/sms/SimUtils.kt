package dev.ian.noticlaw.forward.sms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager

object SimUtils {
    private val SLOT_EXTRAS = listOf("slot", "slot_id", "android.telephony.extra.SLOT_INDEX")
    private val SUBSCRIPTION_EXTRAS = listOf("subscription", "android.telephony.extra.SUBSCRIPTION_INDEX")

    /** Zero-based SIM slot of a received SMS, or null when the device does not say. */
    @SuppressLint("MissingPermission")
    fun slotIndex(context: Context, intent: Intent): Int? {
        SLOT_EXTRAS.firstNotNullOfOrNull { extra ->
            intent.getIntExtra(extra, -1).takeIf { it >= 0 }
        }?.let { return it }

        val subscriptionId = SUBSCRIPTION_EXTRAS.firstNotNullOfOrNull { extra ->
            intent.getIntExtra(extra, SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        } ?: return null
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return null
        return runCatching {
            manager.getActiveSubscriptionInfo(subscriptionId)?.simSlotIndex
        }.getOrNull()?.takeIf { it >= 0 }
    }
}
