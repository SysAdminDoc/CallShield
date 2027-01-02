package com.sysadmindoc.callshield.service.senior

import android.provider.CallLog
import com.sysadmindoc.callshield.data.CallRingTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ReminderBookTest {
    private val minute = 60_000L
    private val start = 1_700_000_000_000L
    private val daughter = MissedCall("+15551234567", "Daughter", start)

    @Test
    fun `a newer missed call from the same number replaces the older one and counts both`() {
        val calls = ReminderBook.add(listOf(daughter), MissedCall("5551234567", "Daughter", start + minute))

        assertEquals(listOf(start + minute), calls.map { it.missedAt })
        assertEquals(listOf(2), calls.map { it.count })
        assertEquals(3, ReminderBook.add(calls, MissedCall("+15551234567", "Daughter", start + 2 * minute)).single().count)
    }

    @Test
    fun `a French number logged with its 0 is the caller whose call was missed`() {
        val missed = MissedCall("+33612345678", "Daughter", start)
        val french = { a: String, b: String -> ReminderBook.sameNumber(a, b, listOf("FR")) }
        val calledBack = MissedCallFinder.Row("0612345678", start + minute, CallLog.Calls.OUTGOING_TYPE, null)

        assertEquals(emptyList<MissedCall>(), ReminderBook.unsettled(listOf(missed), listOf(calledBack), french))
        assertEquals(2, ReminderBook.add(listOf(missed), missed.copy(number = "0612345678", missedAt = start + minute), french).single().count)
        assertTrue(ReminderBook.sameNumber("sip-desk", "sip-desk"))
        assertFalse(ReminderBook.sameNumber("sip-desk", "sip-shop"))
    }

    /** #78 */
    @Test
    fun `a call that was seen makes no more sound, and a new one after it counts by itself`() {
        val seen = daughter.copy(count = 3, seen = true)

        assertEquals(emptyList<MissedCall>(), ReminderBook.stillDue(listOf(seen), start + minute) { true })
        assertNull(ReminderBook.nextAlarmAt(listOf(seen), start + minute, 2))

        val again = ReminderBook.add(listOf(seen), daughter.copy(missedAt = start + 5 * minute)).single()
        assertEquals(1, again.count)
        assertFalse(again.seen)
        assertEquals(start + 7 * minute, ReminderBook.nextAlarmAt(listOf(again), start + 5 * minute, 2))
    }

    /** #78 */
    @Test
    fun `calling back or picking up a later call settles the missed one`() {
        fun settled(
            type: Int,
            at: Long = start + minute,
            number: String = "555-123-4567",
        ) = ReminderBook.unsettled(listOf(daughter), listOf(MissedCallFinder.Row(number, at, type, null))).isEmpty()

        assertTrue(settled(CallLog.Calls.OUTGOING_TYPE))
        assertTrue(settled(CallLog.Calls.INCOMING_TYPE))
        assertTrue(settled(CallLog.Calls.ANSWERED_EXTERNALLY_TYPE))
        assertFalse(settled(CallLog.Calls.MISSED_TYPE))
        assertFalse(settled(CallLog.Calls.VOICEMAIL_TYPE))
        assertFalse(settled(CallLog.Calls.BLOCKED_TYPE))
        assertFalse("before the missed call", settled(CallLog.Calls.OUTGOING_TYPE, at = start - minute))
        assertFalse("the missed call's own row", settled(CallLog.Calls.INCOMING_TYPE, at = start))
        assertFalse(settled(CallLog.Calls.OUTGOING_TYPE, number = "5559876543"))
    }

    @Test
    fun `minutes ago are whole, and a clock set back never makes them negative`() {
        assertEquals(0, ReminderBook.minutesAgo(start, start + minute - 1))
        assertEquals(5, ReminderBook.minutesAgo(start, start + 5 * minute + 30_000))
        assertEquals(0, ReminderBook.minutesAgo(start, start - 60 * minute))
    }

    @Test
    fun `an hour of callers is kept, and only the latest twenty`() {
        val calls =
            (1..22).fold(emptyList<MissedCall>()) { acc, i ->
                ReminderBook.add(acc, MissedCall("55500000${10 + i}", "Caller $i", start + i * minute))
            }

        assertEquals((3..22).map { "Caller $it" }, calls.map { it.name })
    }

    @Test
    fun `reminders end once the call is an hour old or its notification is gone`() {
        val son = MissedCall("5559876543", "Son", start + 30 * minute)
        val calls = listOf(daughter, son)

        assertEquals(calls, ReminderBook.stillDue(calls, start + 59 * minute) { true })
        assertEquals(listOf(son), ReminderBook.stillDue(calls, start + 60 * minute) { true })
        assertEquals(listOf(daughter), ReminderBook.stillDue(calls, start + 10 * minute) { it.name == "Daughter" })
    }

    @Test
    fun `the next reminder is one interval out and none past the hour`() {
        assertEquals(start + 2 * minute, ReminderBook.nextAlarmAt(listOf(daughter), start, 2))
        assertEquals(start + 59 * minute, ReminderBook.nextAlarmAt(listOf(daughter), start + 58 * minute, 1))
        assertNull(ReminderBook.nextAlarmAt(listOf(daughter), start + 58 * minute, 2))
        assertNull(ReminderBook.nextAlarmAt(emptyList(), start, 2))
    }

    /** #53: a fixed beat is easy to stop hearing. */
    @Test
    fun `a varied gap stays between three quarters and one and a half times the interval`() {
        listOf(1, 2, 5).forEach { minutes ->
            val random = Random(53)
            val gaps = List(500) { checkNotNull(ReminderBook.nextAlarmAt(listOf(daughter), start, minutes, random)) - start }

            assertTrue("$minutes: ${gaps.min()}", gaps.min() >= minutes * minute * 3 / 4)
            assertTrue("$minutes: ${gaps.max()}", gaps.max() <= minutes * minute * 3 / 2)
            assertTrue("$minutes: under 45 seconds", gaps.min() >= 45_000L)
            assertTrue("$minutes: always the same", gaps.toSet().size > 100)
            assertTrue("$minutes: only ever longer or shorter", gaps.any { it < minutes * minute } && gaps.any { it > minutes * minute })
        }
    }

    @Test
    fun `the shortest and the longest varied gaps, with the hour still the end`() {
        assertEquals(start + 45_000L, ReminderBook.nextAlarmAt(listOf(daughter), start, 1, rolls(0.0)))
        assertEquals(start + 90_000L, ReminderBook.nextAlarmAt(listOf(daughter), start, 2, rolls(0.0)))
        assertEquals(start + 3 * minute, ReminderBook.nextAlarmAt(listOf(daughter), start, 2, rolls(1.0)))

        // A minute after 58 is inside the hour; a minute and a half after 59 isn't.
        assertEquals(start + 58 * minute + 45_000L, ReminderBook.nextAlarmAt(listOf(daughter), start + 58 * minute, 1, rolls(0.0)))
        assertNull(ReminderBook.nextAlarmAt(listOf(daughter), start + 59 * minute, 1, rolls(1.0)))
    }

    /** A random source that always lands [share] of the way from the shortest gap to the longest. */
    private fun rolls(share: Double) =
        object : Random() {
            override fun nextBits(bitCount: Int) = 0

            override fun nextDouble(
                from: Double,
                until: Double,
            ) = from + (until - from) * share
        }

    @Test
    fun `the store round-trips names with any characters`() {
        val calls = listOf(daughter, MissedCall("5559876543", "Dr. Smith's office, 2nd floor", start + minute, count = 3), daughter.copy(number = "5550001111", seen = true))

        assertEquals(calls, ReminderBook.decode(ReminderBook.encode(calls)))
        assertEquals(emptyList<MissedCall>(), ReminderBook.decode(null))
        assertEquals(emptyList<MissedCall>(), ReminderBook.decode("garbage"))
    }

    @Test
    fun `a reminder stored before calls were counted stands for one`() {
        val stored = listOf(daughter.number, daughter.name, daughter.missedAt.toString()).joinToString(Char(0x1F).toString())

        assertEquals(listOf(daughter.copy(count = 1)), ReminderBook.decode(stored))
    }

    @Test
    fun `one number keeps one notification id whatever its format`() {
        assertEquals(ReminderBook.notificationId("+1 (555) 123-4567"), ReminderBook.notificationId("5551234567"))
        assertNotEquals(ReminderBook.notificationId("5551234567"), ReminderBook.notificationId("5559876543"))
    }

    @Test
    fun `a caller with no name is spoken as the last four digits, never the whole number`() {
        // #70: "a number ending in 45 89".
        assertEquals("45 89", ReminderBook.spokenEnding("+1 (555) 123-4589", "+15551234589"))
        assertNull(ReminderBook.spokenEnding("Daughter", "+15551234589"))
        assertNull(ReminderBook.spokenEnding("Dr. Lee 2", "+15551234589"))
        // Too short to cut: a service code is read as it is.
        assertNull(ReminderBook.spokenEnding("611", "611"))
    }

    @Test
    fun `only new, recent missed calls from a known number count`() {
        val now = start + 10 * minute
        val rows =
            listOf(
                MissedCallFinder.Row("5551234567", now - 20_000, CallLog.Calls.MISSED_TYPE, "Daughter"),
                MissedCallFinder.Row("5552223333", now - 30_000, CallLog.Calls.REJECTED_TYPE, null),
                MissedCallFinder.Row("5554445555", now - 40_000, CallLog.Calls.INCOMING_TYPE, null),
                MissedCallFinder.Row("5556667777", now - 5 * minute, CallLog.Calls.MISSED_TYPE, null),
                MissedCallFinder.Row("", now - 10_000, CallLog.Calls.MISSED_TYPE, null),
                MissedCallFinder.Row("5558889999", now - 90_000, CallLog.Calls.MISSED_TYPE, null),
                MissedCallFinder.Row("5550001111", now - 15_000, CallLog.Calls.MISSED_TYPE, null, missedReason = CallLog.Calls.AUTO_MISSED_UNWANTED),
            )

        val missed = MissedCallFinder.newMissed(rows, since = now - 60_000)

        assertEquals(listOf("5551234567"), missed.map { it.number })
    }

    @Test
    fun `a call missed during a longer call is still found once that one ends`() {
        val now = start + 100 * minute

        fun busy(vararg changes: Pair<CallRingTimes.State, Long>) =
            CallRingTimes.lastBusy(changes.map { (state, minutesAgo) -> CallRingTimes.Transition(state, now - minutesAgo * minute) })

        // A 25-minute call with another ring 20 minutes ago, which just ended.
        val long =
            busy(
                CallRingTimes.State.OFFHOOK to 50,
                CallRingTimes.State.IDLE to 40,
                CallRingTimes.State.RINGING to 25,
                CallRingTimes.State.OFFHOOK to 24,
                CallRingTimes.State.RINGING to 20,
                CallRingTimes.State.OFFHOOK to 19,
                CallRingTimes.State.IDLE to 0,
            )
        assertEquals(now - 25 * minute, MissedCallFinder.lookBackTo(long, now))
        // No further back than reminders last.
        val all = busy(CallRingTimes.State.OFFHOOK to 90, CallRingTimes.State.IDLE to 1)
        assertEquals(now - ReminderBook.CAP_MS, MissedCallFinder.lookBackTo(all, now))

        // A short call, one that ended a while ago, as after a restart, and one still up.
        val usual = now - MissedCallFinder.LOOKBACK_MS
        assertEquals(usual, MissedCallFinder.lookBackTo(busy(CallRingTimes.State.RINGING to 1, CallRingTimes.State.IDLE to 0), now))
        assertEquals(usual, MissedCallFinder.lookBackTo(busy(CallRingTimes.State.OFFHOOK to 25, CallRingTimes.State.IDLE to 10), now))
        assertEquals(usual, MissedCallFinder.lookBackTo(busy(CallRingTimes.State.OFFHOOK to 25), now))
        assertEquals(usual, MissedCallFinder.lookBackTo(null, now))
    }
}
