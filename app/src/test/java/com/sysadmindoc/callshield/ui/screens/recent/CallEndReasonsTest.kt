package com.sysadmindoc.callshield.ui.screens.recent

import android.os.Build
import android.provider.CallLog
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.service.CallerNameBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recent says why a call ended unanswered from what the call log knows: the
 * call type everywhere, BLOCK_REASON (Android 10, the app's minimum) and the
 * MISSED_REASON bits, which only Android 12 and later have.
 */
class CallEndReasonsTest {
    @Test
    fun `the block reason is read everywhere and the missed reason from Android 12`() {
        val android11 = callLogProjection(Build.VERSION_CODES.R).toList()
        val android12 = callLogProjection(Build.VERSION_CODES.S).toList()

        assertTrue(CallLog.Calls.BLOCK_REASON in callLogProjection(Build.VERSION_CODES.Q).toList())
        assertTrue(CallLog.Calls.BLOCK_REASON in android11)
        assertFalse(MISSED_REASON_COLUMN in android11)
        assertTrue(MISSED_REASON_COLUMN in android12)
        for (column in listOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION)) {
            assertTrue(column in android11 && column in android12)
        }
    }

    @Test
    fun `the SIM account and the service it belongs to are read everywhere`() {
        // Android 10 and 11 need both to ask the phone which SIM the account is for.
        for (sdk in listOf(Build.VERSION_CODES.Q, Build.VERSION_CODES.R, Build.VERSION_CODES.S)) {
            val columns = callLogProjection(sdk).toList()
            assertTrue("API $sdk", CallLog.Calls.PHONE_ACCOUNT_ID in columns)
            assertTrue("API $sdk", CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME in columns)
        }
    }

    @Test
    fun `a missed call before Android 12 just says it was missed`() {
        assertEquals(listOf(R.string.recent_reason_missed), reasons(CallLog.Calls.MISSED_TYPE, missedReason = null))
        // Android 12 with nothing set says the same.
        assertEquals(listOf(R.string.recent_reason_missed), reasons(CallLog.Calls.MISSED_TYPE, missedReason = 0L))
    }

    @Test
    fun `a missed call from Android 12 names its main reason first, then what kept it quiet`() {
        assertEquals(
            listOf(R.string.recent_reason_short_ring),
            reasons(CallLog.Calls.MISSED_TYPE, missedReason = CallLog.Calls.USER_MISSED_SHORT_RING),
        )
        assertEquals(
            listOf(R.string.recent_reason_not_answered, R.string.recent_reason_dnd, R.string.recent_reason_low_volume, R.string.recent_reason_no_vibrate),
            reasons(
                CallLog.Calls.MISSED_TYPE,
                missedReason =
                    CallLog.Calls.USER_MISSED_NO_VIBRATE or CallLog.Calls.USER_MISSED_NO_ANSWER or
                        CallLog.Calls.USER_MISSED_LOW_RING_VOLUME or CallLog.Calls.USER_MISSED_DND_MODE,
            ),
        )
        assertEquals(
            listOf(R.string.recent_reason_missed, R.string.recent_reason_dnd),
            reasons(CallLog.Calls.MISSED_TYPE, missedReason = CallLog.Calls.USER_MISSED_DND_MODE),
        )
        val single =
            mapOf(
                CallLog.Calls.AUTO_MISSED_UNWANTED to R.string.recent_reason_unwanted,
                CallLog.Calls.AUTO_MISSED_EMERGENCY_CALL to R.string.recent_reason_emergency,
                CallLog.Calls.AUTO_MISSED_MAXIMUM_RINGING to R.string.recent_reason_max_ringing,
                CallLog.Calls.AUTO_MISSED_MAXIMUM_DIALING to R.string.recent_reason_max_dialing,
                CallLog.Calls.USER_MISSED_CALL_SCREENING_SERVICE_SILENCED to R.string.recent_reason_screening_silenced,
                CallLog.Calls.USER_MISSED_CALL_FILTERS_TIMEOUT to R.string.recent_reason_filters_timeout,
                USER_MISSED_NEVER_RANG to R.string.recent_reason_never_rang,
                CallLog.Calls.USER_MISSED_NO_ANSWER to R.string.recent_reason_not_answered,
            )
        for ((bit, label) in single) {
            assertEquals("bit $bit", listOf(label), reasons(CallLog.Calls.MISSED_TYPE, missedReason = bit))
        }
        // A screening app silencing the call says more than the ring that followed.
        assertEquals(
            listOf(R.string.recent_reason_screening_silenced),
            reasons(
                CallLog.Calls.MISSED_TYPE,
                missedReason = CallLog.Calls.USER_MISSED_CALL_SCREENING_SERVICE_SILENCED or CallLog.Calls.USER_MISSED_NO_ANSWER,
            ),
        )
    }

    @Test
    fun `each block reason has its own label`() {
        val labels =
            mapOf(
                CallLog.Calls.BLOCK_REASON_NOT_BLOCKED to R.string.recent_reason_blocked,
                CallLog.Calls.BLOCK_REASON_CALL_SCREENING_SERVICE to R.string.recent_reason_blocked_screening,
                CallLog.Calls.BLOCK_REASON_DIRECT_TO_VOICEMAIL to R.string.recent_reason_blocked_voicemail,
                CallLog.Calls.BLOCK_REASON_BLOCKED_NUMBER to R.string.recent_reason_blocked_number,
                CallLog.Calls.BLOCK_REASON_UNKNOWN_NUMBER to R.string.recent_reason_blocked_unknown,
                CallLog.Calls.BLOCK_REASON_RESTRICTED_NUMBER to R.string.recent_reason_blocked_private,
                CallLog.Calls.BLOCK_REASON_PAY_PHONE to R.string.recent_reason_blocked_pay_phone,
                CallLog.Calls.BLOCK_REASON_NOT_IN_CONTACTS to R.string.recent_reason_blocked_not_in_contacts,
                // A reason a newer Android adds falls back to plain "Blocked".
                99 to R.string.recent_reason_blocked,
            )
        for ((reason, label) in labels) {
            assertEquals("block reason $reason", listOf(label), reasons(CallLog.Calls.BLOCKED_TYPE, blockReason = reason))
        }
    }

    @Test
    fun `declined, voicemail, answered elsewhere and unanswered outgoing calls say so`() {
        assertEquals(listOf(R.string.recent_reason_declined), reasons(CallLog.Calls.REJECTED_TYPE))
        assertEquals(listOf(R.string.recent_reason_voicemail), reasons(CallLog.Calls.VOICEMAIL_TYPE))
        assertEquals(listOf(R.string.recent_reason_answered_elsewhere), reasons(CallLog.Calls.ANSWERED_EXTERNALLY_TYPE))
        assertEquals(listOf(R.string.recent_reason_not_answered), reasons(CallLog.Calls.OUTGOING_TYPE, duration = 0))
    }

    @Test
    fun `a call CallShield hung up on for its name isn't called declined by the user`() {
        assertEquals(
            listOf(R.string.recent_reason_hung_up),
            callEndReasons(CallLog.Calls.REJECTED_TYPE, 0, CallLog.Calls.BLOCK_REASON_NOT_BLOCKED, null, CallerNameBlock.MATCH_SOURCE),
        )
        // The user's own Block button while it rang is their decision.
        assertEquals(
            listOf(R.string.recent_reason_declined),
            callEndReasons(CallLog.Calls.REJECTED_TYPE, 0, CallLog.Calls.BLOCK_REASON_NOT_BLOCKED, null, "user_blocklist"),
        )
    }

    @Test
    fun `answered calls have no reason`() {
        assertEquals(emptyList<Int>(), reasons(CallLog.Calls.INCOMING_TYPE, duration = 42))
        assertEquals(emptyList<Int>(), reasons(CallLog.Calls.OUTGOING_TYPE, duration = 42))
    }

    private fun reasons(
        type: Int,
        duration: Int = 0,
        blockReason: Int = CallLog.Calls.BLOCK_REASON_NOT_BLOCKED,
        missedReason: Long? = null,
    ) = callEndReasons(type, duration, blockReason, missedReason)

    private companion object {
        /** CallLog.Calls.MISSED_REASON, spelled out so this check doesn't lean on the code it checks. */
        const val MISSED_REASON_COLUMN = "missed_reason"

        /** Telecom's hidden USER_MISSED_NEVER_RANG bit (1 shl 23). */
        const val USER_MISSED_NEVER_RANG = 1L shl 23
    }
}
