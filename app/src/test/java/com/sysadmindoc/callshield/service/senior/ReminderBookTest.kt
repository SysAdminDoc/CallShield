package com.sysadmindoc.callshield.service.senior

import android.provider.CallLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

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

    @Test
    fun `the store round-trips names with any characters`() {
        val calls = listOf(daughter, MissedCall("5559876543", "Dr. Smith's office, 2nd floor", start + minute, count = 3))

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
            )

        val missed = MissedCallFinder.newMissed(rows, since = now - 60_000, now = now)

        assertEquals(listOf("5551234567"), missed.map { it.number })
    }
}
