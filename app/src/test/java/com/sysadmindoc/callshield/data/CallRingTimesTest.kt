package com.sysadmindoc.callshield.data

import android.provider.CallLog
import com.sysadmindoc.callshield.data.CallRingTimes.LoggedCall
import com.sysadmindoc.callshield.data.CallRingTimes.State.IDLE
import com.sysadmindoc.callshield.data.CallRingTimes.State.OFFHOOK
import com.sysadmindoc.callshield.data.CallRingTimes.State.RINGING
import com.sysadmindoc.callshield.data.CallRingTimes.Transition
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A call log row says when the call started (DATE) and how long it was connected
 * (DURATION, whole seconds). The ring comes from the phone-state changes the app
 * noted, matched to the row by time and, when both have one, by number.
 */
class CallRingTimesTest {
    @Test
    fun `an answered incoming call rang from ringing until off hook`() {
        val call = LoggedCall(CALLER, CallLog.Calls.INCOMING_TYPE, date = T, durationSeconds = 60)
        val changes =
            listOf(
                Transition(RINGING, T + 700, "5550111"),
                Transition(OFFHOOK, T + 4_900, "5550111"),
                Transition(IDLE, T + 65_000, "5550111"),
            )

        assertEquals(listOf(4), CallRingTimes.ringSeconds(listOf(call), changes))
    }

    @Test
    fun `a missed call rang until the phone went idle`() {
        val call = LoggedCall(CALLER, CallLog.Calls.MISSED_TYPE, date = T, durationSeconds = 0)
        val changes = listOf(Transition(RINGING, T + 500, "5550111"), Transition(IDLE, T + 21_400, "5550111"))

        assertEquals(listOf(21), CallRingTimes.ringSeconds(listOf(call), changes))
    }

    @Test
    fun `a declined call rang until the user turned it down`() {
        val call = LoggedCall(CALLER, CallLog.Calls.REJECTED_TYPE, date = T, durationSeconds = 0)
        val changes = listOf(Transition(RINGING, T + 400, ""), Transition(IDLE, T + 2_100, ""))

        assertEquals(listOf(2), CallRingTimes.ringSeconds(listOf(call), changes))
    }

    @Test
    fun `a ring under a second still shows as a second`() {
        val call = LoggedCall(CALLER, CallLog.Calls.MISSED_TYPE, date = T, durationSeconds = 0)
        val changes = listOf(Transition(RINGING, T + 300, ""), Transition(IDLE, T + 700, ""))

        assertEquals(listOf(1), CallRingTimes.ringSeconds(listOf(call), changes))
    }

    @Test
    fun `an answered outgoing call rang for the time to idle less the talk time`() {
        // Dialed at T, picked up 12 s later, talked 30.6 s (logged as 30), idle seen 100 ms after.
        val call = LoggedCall(FRIEND, CallLog.Calls.OUTGOING_TYPE, date = T, durationSeconds = 30)
        val changes =
            listOf(
                Transition(IDLE, T - 600_000, ""),
                Transition(OFFHOOK, T + 400, "5550222"),
                Transition(IDLE, T + 42_700, ""),
            )

        assertEquals(listOf(12), CallRingTimes.ringSeconds(listOf(call), changes))
    }

    @Test
    fun `an unanswered outgoing call shows how long it rang out`() {
        val call = LoggedCall(FRIEND, CallLog.Calls.OUTGOING_TYPE, date = T, durationSeconds = 0)
        val changes = listOf(Transition(OFFHOOK, T + 300, ""), Transition(IDLE, T + 25_400, ""))

        assertEquals(listOf(25), CallRingTimes.ringSeconds(listOf(call), changes))
    }

    @Test
    fun `a call the app never saw gets no ring time`() {
        val unseen = LoggedCall(CALLER, CallLog.Calls.MISSED_TYPE, date = T, durationSeconds = 0)
        val outgoingUnseen = LoggedCall(FRIEND, CallLog.Calls.OUTGOING_TYPE, date = T + 3_600_000, durationSeconds = 5)
        // Changes from an hour earlier, and none near the outgoing call.
        val changes = listOf(Transition(RINGING, T - 3_600_000, ""), Transition(IDLE, T - 3_590_000, ""))

        assertEquals(listOf(null, null), CallRingTimes.ringSeconds(listOf(unseen, outgoingUnseen), changes))
        assertEquals(listOf(null), CallRingTimes.ringSeconds(listOf(unseen), emptyList()))
    }

    @Test
    fun `a blocked call never rang, even with a ring of another call nearby`() {
        val blocked = LoggedCall(CALLER, CallLog.Calls.BLOCKED_TYPE, date = T, durationSeconds = 0)
        val changes = listOf(Transition(RINGING, T + 500, ""), Transition(IDLE, T + 9_000, ""))

        assertEquals(listOf(null), CallRingTimes.ringSeconds(listOf(blocked), changes))
    }

    @Test
    fun `a ring with no end in sight is left out`() {
        val call = LoggedCall(CALLER, CallLog.Calls.MISSED_TYPE, date = T, durationSeconds = 0)

        // Still ringing, or the phone restarted before it went idle.
        assertEquals(listOf(null), CallRingTimes.ringSeconds(listOf(call), listOf(Transition(RINGING, T + 500, ""))))
        val muchLater = listOf(Transition(RINGING, T + 500, ""), Transition(IDLE, T + 3_600_000, ""))
        assertEquals(listOf(null), CallRingTimes.ringSeconds(listOf(call), muchLater))
    }

    @Test
    fun `two calls close together each get their own ring`() {
        // A missed call, then a second caller 4 s later who's answered. Rows come newest first.
        val second = LoggedCall(FRIEND, CallLog.Calls.INCOMING_TYPE, date = T + 4_000, durationSeconds = 60)
        val first = LoggedCall(CALLER, CallLog.Calls.MISSED_TYPE, date = T, durationSeconds = 0)
        val changes =
            listOf(
                Transition(RINGING, T + 400, "5550111"),
                Transition(IDLE, T + 3_400, "5550111"),
                Transition(RINGING, T + 4_300, "5550222"),
                Transition(OFFHOOK, T + 9_300, "5550222"),
                Transition(IDLE, T + 70_000, "5550222"),
            )

        assertEquals(listOf(5, 3), CallRingTimes.ringSeconds(listOf(second, first), changes))
    }

    @Test
    fun `the number keeps a nearby ring of another caller from being taken`() {
        // Only the second caller's ring was seen; the first call's row must not borrow it.
        val first = LoggedCall(CALLER, CallLog.Calls.MISSED_TYPE, date = T, durationSeconds = 0)
        val second = LoggedCall(FRIEND, CallLog.Calls.MISSED_TYPE, date = T + 3_000, durationSeconds = 0)
        val changes = listOf(Transition(RINGING, T + 3_200, "5550222"), Transition(IDLE, T + 9_200, "5550222"))

        assertEquals(listOf(null, 6), CallRingTimes.ringSeconds(listOf(first, second), changes))
    }

    @Test
    fun `a call waiting during another call rang until it was taken or turned down`() {
        val talking = LoggedCall(FRIEND, CallLog.Calls.OUTGOING_TYPE, date = T, durationSeconds = 120)
        val waiting = LoggedCall(CALLER, CallLog.Calls.REJECTED_TYPE, date = T + 30_000, durationSeconds = 0)
        val changes =
            listOf(
                Transition(OFFHOOK, T + 300, "5550222"),
                Transition(RINGING, T + 30_500, "5550111"),
                Transition(OFFHOOK, T + 37_500, "5550111"),
                Transition(IDLE, T + 140_000, ""),
            )

        // The outgoing call's end can't be told apart from the waiting call's, so it gets none.
        assertEquals(listOf(null, 7), CallRingTimes.ringSeconds(listOf(talking, waiting), changes))
    }

    private companion object {
        const val T = 1_765_000_000_000L
        const val CALLER = "+12125550111"
        const val FRIEND = "2125550222"
    }
}
