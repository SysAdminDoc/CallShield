package com.sysadmindoc.callshield.ui.screens.recent

import android.annotation.SuppressLint
import android.os.Build
import android.provider.CallLog
import androidx.annotation.StringRes
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.MISSED_AS_UNWANTED
import com.sysadmindoc.callshield.service.CallerNameBlock

/** Telecom's USER_MISSED_NEVER_RANG bit: hidden in the SDK, but Android 12 and later write it. */
private const val USER_MISSED_NEVER_RANG = 1L shl 23

/** CallLog.Calls.MISSED_REASON. Only Android 12 and later have the column, and only there does [callLogProjection] ask for it. */
@SuppressLint("InlinedApi")
internal const val CALL_LOG_MISSED_REASON = CallLog.Calls.MISSED_REASON

/**
 * What Recent reads from each call log row. BLOCK_REASON came with Android 10,
 * the app's minimum, and MISSED_REASON with Android 12, so older phones don't
 * ask for a column they don't have. The SIM account comes with the service it
 * belongs to, which Android 10 and 11 need to tell which SIM the account is.
 */
internal fun callLogProjection(sdkInt: Int): Array<String> {
    val base =
        arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.NUMBER_PRESENTATION,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.BLOCK_REASON,
            CallLog.Calls.PHONE_ACCOUNT_ID,
            CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME,
        )
    return if (sdkInt >= Build.VERSION_CODES.S) base + CALL_LOG_MISSED_REASON else base
}

/**
 * Why a call ended without a conversation, as string ids for Recent, from what
 * the call log row says and nothing more: a call the phone answered, or an
 * outgoing call that connected, has none. A missed call names its main reason
 * first, then whatever kept the phone quiet. [missedReason] is null before
 * Android 12, where a missed call just says it was missed. The phone logs a
 * call CallShield hung up on for its caller name as one the user declined, so
 * [matchReason], what CallShield logged, tells those apart.
 */
internal fun callEndReasons(
    type: Int,
    duration: Int,
    blockReason: Int,
    missedReason: Long?,
    matchReason: String = "",
): List<Int> =
    when (type) {
        CallLog.Calls.OUTGOING_TYPE -> if (duration > 0) emptyList() else listOf(R.string.recent_reason_not_answered)
        CallLog.Calls.MISSED_TYPE -> missedReasons(missedReason ?: 0L)
        CallLog.Calls.REJECTED_TYPE -> listOf(if (matchReason == CallerNameBlock.MATCH_SOURCE) R.string.recent_reason_hung_up else R.string.recent_reason_declined)
        CallLog.Calls.BLOCKED_TYPE -> listOf(blockedReason(blockReason))
        CallLog.Calls.VOICEMAIL_TYPE -> listOf(R.string.recent_reason_voicemail)
        CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> listOf(R.string.recent_reason_answered_elsewhere)
        else -> emptyList()
    }

/**
 * The bit that says most about why nobody picked up comes first. These bits are
 * constants copied in at build time, and only Android 12 and later set them.
 */
@SuppressLint("InlinedApi")
private val MAIN_MISSED_REASONS =
    listOf(
        MISSED_AS_UNWANTED to R.string.recent_reason_unwanted,
        CallLog.Calls.AUTO_MISSED_EMERGENCY_CALL to R.string.recent_reason_emergency,
        CallLog.Calls.AUTO_MISSED_MAXIMUM_RINGING to R.string.recent_reason_max_ringing,
        CallLog.Calls.AUTO_MISSED_MAXIMUM_DIALING to R.string.recent_reason_max_dialing,
        CallLog.Calls.USER_MISSED_CALL_SCREENING_SERVICE_SILENCED to R.string.recent_reason_screening_silenced,
        CallLog.Calls.USER_MISSED_CALL_FILTERS_TIMEOUT to R.string.recent_reason_filters_timeout,
        USER_MISSED_NEVER_RANG to R.string.recent_reason_never_rang,
        CallLog.Calls.USER_MISSED_SHORT_RING to R.string.recent_reason_short_ring,
        CallLog.Calls.USER_MISSED_NO_ANSWER to R.string.recent_reason_not_answered,
    )

/** What was set on the phone while it rang. */
@SuppressLint("InlinedApi")
private val QUIET_PHONE_REASONS =
    listOf(
        CallLog.Calls.USER_MISSED_DND_MODE to R.string.recent_reason_dnd,
        CallLog.Calls.USER_MISSED_LOW_RING_VOLUME to R.string.recent_reason_low_volume,
        CallLog.Calls.USER_MISSED_NO_VIBRATE to R.string.recent_reason_no_vibrate,
    )

private fun missedReasons(bits: Long): List<Int> {
    val main = MAIN_MISSED_REASONS.firstOrNull { (bit, _) -> bits and bit != 0L }?.second ?: R.string.recent_reason_missed
    return listOf(main) + QUIET_PHONE_REASONS.filter { (bit, _) -> bits and bit != 0L }.map { it.second }
}

@StringRes
private fun blockedReason(reason: Int): Int =
    when (reason) {
        CallLog.Calls.BLOCK_REASON_CALL_SCREENING_SERVICE -> R.string.recent_reason_blocked_screening
        CallLog.Calls.BLOCK_REASON_DIRECT_TO_VOICEMAIL -> R.string.recent_reason_blocked_voicemail
        CallLog.Calls.BLOCK_REASON_BLOCKED_NUMBER -> R.string.recent_reason_blocked_number
        CallLog.Calls.BLOCK_REASON_UNKNOWN_NUMBER -> R.string.recent_reason_blocked_unknown
        CallLog.Calls.BLOCK_REASON_RESTRICTED_NUMBER -> R.string.recent_reason_blocked_private
        CallLog.Calls.BLOCK_REASON_PAY_PHONE -> R.string.recent_reason_blocked_pay_phone
        CallLog.Calls.BLOCK_REASON_NOT_IN_CONTACTS -> R.string.recent_reason_blocked_not_in_contacts
        else -> R.string.recent_reason_blocked
    }
