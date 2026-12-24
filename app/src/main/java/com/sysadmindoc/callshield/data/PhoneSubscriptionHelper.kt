package com.sysadmindoc.callshield.data

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.sysadmindoc.callshield.util.filterAsciiDigitsLast

/** Compact display summary for one active SIM on multi-SIM devices. */
data class SimSubscriptionSummary(
    val subscriptionId: Int,
    val slotIndex: Int,
    val carrierLabel: String?,
    val last4Digits: String?,
    val iccId: String? = null,
) {
    /**
     * Human-readable SIM label: carrier/display name plus last-4 digits when
     * available (`"T-Mobile · 4821"`), carrier alone when the line number is
     * redacted (`"T-Mobile"`), or `"SIM 1"` / `"SIM 1 · 4821"` when no carrier
     * name is exposed.
     */
    val badgeLabel: String
        get() {
            val base =
                carrierLabel?.trim()?.takeIf { it.isNotEmpty() }
                    ?: if (slotIndex >= 0) "SIM ${slotIndex + 1}" else "SIM"
            val digits = last4Digits?.takeIf { it.length == LAST_FOUR_DIGITS }
            return if (digits != null) "$base · $digits" else base
        }

    companion object {
        internal const val LAST_FOUR_DIGITS = 4
    }
}

/**
 * Reads active SIM metadata for multi-SIM UI badges without requesting any new
 * permission. Falls back cleanly to an empty list when `READ_PHONE_STATE` is
 * absent, and omits line digits whenever Android or the carrier redacts them.
 */
object PhoneSubscriptionHelper {
    private const val MIN_ICCID_PREFIX_MATCH = 8

    @SuppressLint("MissingPermission")
    fun activeSubscriptions(context: Context): List<SimSubscriptionSummary> {
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        val infos =
            try {
                manager.activeSubscriptionInfoList.orEmpty()
            } catch (_: SecurityException) {
                return emptyList()
            }
        return infos
            .map { info ->
                SimSubscriptionSummary(
                    subscriptionId = info.subscriptionId,
                    slotIndex = info.simSlotIndex,
                    carrierLabel =
                        info.displayName
                            ?.toString()
                            ?.trim()
                            ?.ifBlank { null }
                            ?: info.carrierName
                                ?.toString()
                                ?.trim()
                                ?.ifBlank { null },
                    last4Digits = extractLast4(readPhoneNumber(manager, info)),
                    iccId = info.iccId?.trim()?.ifBlank { null },
                )
            }.sortedBy { if (it.slotIndex >= 0) it.slotIndex else Int.MAX_VALUE }
    }

    /** Active SIM summaries only when 2+ SIMs are inserted; empty on single-SIM devices. */
    fun multiSimBadges(context: Context): List<SimSubscriptionSummary> = activeSubscriptions(context).takeIf { it.size >= 2 }.orEmpty()

    /**
     * Resolves a [android.provider.CallLog.Calls.PHONE_ACCOUNT_ID] to a SIM
     * badge when 2+ active SIMs exist. Returns null on single-SIM devices or
     * when the account ID does not match an active subscription.
     */
    fun badgeForPhoneAccountId(
        phoneAccountId: String?,
        activeSims: List<SimSubscriptionSummary>,
    ): String? {
        if (activeSims.size < 2) return null
        val accountId = phoneAccountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val exact =
            activeSims.firstOrNull { sim ->
                sim.subscriptionId.toString() == accountId ||
                    sim.iccId?.equals(accountId, ignoreCase = true) == true
            }
        if (exact != null) return exact.badgeLabel
        if (accountId.length < MIN_ICCID_PREFIX_MATCH) return null
        return activeSims
            .firstOrNull { sim ->
                val icc = sim.iccId ?: return@firstOrNull false
                icc.length >= MIN_ICCID_PREFIX_MATCH &&
                    (
                        icc.startsWith(accountId, ignoreCase = true) ||
                            accountId.startsWith(icc, ignoreCase = true)
                    )
            }?.badgeLabel
    }

    /**
     * [badgeForPhoneAccountId] that works on Android 10 and 11 as well. There
     * [accountId] is the SIM's serial number, which apps can't read, so the phone
     * is asked which SIM the account is for. Android 10 only tells its name.
     */
    @SuppressLint("MissingPermission")
    fun badgeForPhoneAccount(
        context: Context,
        component: ComponentName?,
        accountId: String?,
        activeSims: List<SimSubscriptionSummary>,
    ): String? {
        badgeForPhoneAccountId(accountId, activeSims)?.let { return it }
        if (activeSims.size < 2 || component == null || accountId.isNullOrBlank()) return null
        val account = PhoneAccountHandle(component, accountId)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val subscriptionId = context.getSystemService(TelephonyManager::class.java)?.getSubscriptionId(account)
                activeSims.firstOrNull { it.subscriptionId == subscriptionId }?.badgeLabel
            } else {
                val name =
                    context
                        .getSystemService(TelecomManager::class.java)
                        ?.getPhoneAccount(account)
                        ?.label
                        ?.toString()
                        ?.trim()
                // Two SIMs can share a name, and then it doesn't tell which one.
                activeSims.singleOrNull { it.carrierLabel == name }?.badgeLabel
            }
        } catch (_: SecurityException) {
            null
        }
    }

    internal fun extractLast4(rawNumber: String?): String? {
        if (rawNumber.isNullOrBlank()) return null
        return filterAsciiDigitsLast(rawNumber, SimSubscriptionSummary.LAST_FOUR_DIGITS)
            .takeIf { it.length == SimSubscriptionSummary.LAST_FOUR_DIGITS }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun readPhoneNumber(
        manager: SubscriptionManager,
        info: SubscriptionInfo,
    ): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val modern =
                try {
                    manager.getPhoneNumber(info.subscriptionId).trim().ifBlank { null }
                } catch (_: SecurityException) {
                    null
                }
            if (modern != null) return modern
        }
        return try {
            info.number?.trim()?.ifBlank { null }
        } catch (_: SecurityException) {
            null
        }
    }
}
