package com.sysadmindoc.callshield.data

import android.content.ComponentName
import android.content.Context
import android.database.Cursor
import android.provider.CallLog
import com.sysadmindoc.callshield.data.model.BlockedCall
import kotlin.math.abs

/** One call in the phone's own call log, and the SIM it used when that's known. */
internal data class SimCall(
    val number: String,
    val date: Long,
    val sim: String?,
)

/** Which SIM a call came in on. Only the phone's own call log knows, since screening apps aren't told. */
internal object CallLogSims {
    /** The phone dates a call when it arrives, CallShield when its check ends. */
    private const val MATCH_MS = 10_000L

    private val columns =
        arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.DATE,
            CallLog.Calls.PHONE_ACCOUNT_ID,
            CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME,
        )

    /** The calls that came in around [from] to [to], or null when the phone doesn't let the app read them. */
    fun read(
        context: Context,
        sims: List<SimSubscriptionSummary>,
        from: Long,
        to: Long,
        normalize: (String) -> String,
    ): List<SimCall>? =
        try {
            context.contentResolver
                .query(
                    CallLog.Calls.CONTENT_URI,
                    columns,
                    "${CallLog.Calls.DATE} BETWEEN ? AND ? AND ${CallLog.Calls.TYPE} != ?",
                    arrayOf("${from - MATCH_MS}", "${to + MATCH_MS}", "${CallLog.Calls.OUTGOING_TYPE}"),
                    null,
                )?.use { cursor -> readCalls(context, sims, cursor, normalize) }
        } catch (_: RuntimeException) {
            // No call log permission, or the phone's call log failed.
            null
        }

    /** The SIM of the call in [phoneLog] that is [call], or null when none is or its SIM isn't known. */
    fun simOf(
        call: BlockedCall,
        phoneLog: List<SimCall>,
    ): String? =
        phoneLog
            .filter { it.number == call.number && abs(it.date - call.timestamp) <= MATCH_MS }
            .minByOrNull { abs(it.date - call.timestamp) }
            ?.sim

    private fun readCalls(
        context: Context,
        sims: List<SimSubscriptionSummary>,
        cursor: Cursor,
        normalize: (String) -> String,
    ): List<SimCall> {
        val badges = CallLogSimBadges(context, sims)
        val numberColumn = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
        val dateColumn = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
        val accountColumn = cursor.getColumnIndexOrThrow(CallLog.Calls.PHONE_ACCOUNT_ID)
        val componentColumn = cursor.getColumnIndexOrThrow(CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME)
        return buildList {
            while (cursor.moveToNext()) {
                val number = cursor.getString(numberColumn).orEmpty()
                val badge = badges.badgeOf(cursor.getString(componentColumn), cursor.getString(accountColumn))
                add(SimCall(if (isHidden(number)) "" else normalize(number), cursor.getLong(dateColumn), badge))
            }
        }
    }

    /** A hidden caller has no number here, or a negative code such as -2. */
    private fun isHidden(number: String): Boolean = number.startsWith("-") || number.none(Char::isDigit)
}

/**
 * The SIM badge of call log rows on a phone with [sims]. A phone has a couple of
 * accounts and maybe thousands of calls, so it's asked about each account once.
 */
internal class CallLogSimBadges(
    private val context: Context,
    private val sims: List<SimSubscriptionSummary>,
) {
    /** No badge is kept as "". */
    private val badges = mutableMapOf<Pair<String?, String?>, String>()

    /** [component] is the row's PHONE_ACCOUNT_COMPONENT_NAME and [account] its PHONE_ACCOUNT_ID. */
    fun badgeOf(
        component: String?,
        account: String?,
    ): String? =
        badges
            .getOrPut(component to account) {
                val owner = component?.let(ComponentName::unflattenFromString)
                try {
                    PhoneSubscriptionHelper.badgeForPhoneAccount(context, owner, account, sims).orEmpty()
                } catch (_: RuntimeException) {
                    // The phone failed to answer. That costs the badge, never the list.
                    ""
                }
            }.ifEmpty { null }
}
