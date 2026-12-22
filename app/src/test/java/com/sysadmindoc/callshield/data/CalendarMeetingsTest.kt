package com.sysadmindoc.callshield.data

import android.Manifest
import android.app.Application
import android.provider.CalendarContract
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/** Which calendar events count as a meeting, and how little of the calendar is read to know. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CalendarMeetingsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val calendar = Robolectric.setupContentProvider(FakeCalendar::class.java, CalendarContract.AUTHORITY)
    private var now = NOON
    private val meetings = CalendarMeetings(clock = { now })

    @Before
    fun allowCalendar() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR)
    }

    private fun busy(from: CalendarMeetings = meetings) = runBlocking { from.busyNow(context) }

    @Test
    fun `a busy event counts from its start until its end`() {
        calendar.events += FakeCalendar.Event(NOON, NOON + HOUR)
        assertTrue(busy())
        now = NOON + HOUR - 1
        assertTrue(busy())
        now = NOON + HOUR
        assertFalse(busy())
        now = NOON - 1
        assertFalse(busy(CalendarMeetings(clock = { now })))
    }

    @Test
    fun `free, tentative, all-day, declined and hidden events don't count`() {
        calendar.events +=
            listOf(
                FakeCalendar.Event(NOON - HOUR, NOON + HOUR, availability = Events.AVAILABILITY_FREE),
                FakeCalendar.Event(NOON - HOUR, NOON + HOUR, availability = Events.AVAILABILITY_TENTATIVE),
                FakeCalendar.Event(NOON - 12 * HOUR, NOON + 12 * HOUR, allDay = true),
                FakeCalendar.Event(NOON - HOUR, NOON + HOUR, myAnswer = Attendees.ATTENDEE_STATUS_DECLINED),
                FakeCalendar.Event(NOON - HOUR, NOON + HOUR, calendarShown = false),
            )
        assertFalse(busy())
        assertEquals(1, calendar.reads.size)

        // An event with no answer from the user, such as one they made themselves, does.
        calendar.events += FakeCalendar.Event(NOON - HOUR, NOON + HOUR, myAnswer = Attendees.ATTENDEE_STATUS_NONE)
        assertTrue(busy(CalendarMeetings(clock = { now })))
    }

    @Test
    fun `without permission nothing counts and the calendar isn't read`() {
        calendar.events += FakeCalendar.Event(NOON - HOUR, NOON + HOUR)
        assertTrue(busy())
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALENDAR)
        assertFalse(busy())
        assertEquals(1, calendar.reads.size)
    }

    @Test
    fun `a burst of calls reads the calendar once, until an event starts or ends`() {
        calendar.events += FakeCalendar.Event(NOON + 20_000, NOON + 45_000)
        assertFalse(busy())
        now = NOON + 19_999
        assertFalse(busy())
        assertEquals(1, calendar.reads.size)

        now = NOON + 20_000
        assertTrue(busy())
        now = NOON + 44_999
        assertTrue(busy())
        assertEquals(2, calendar.reads.size)

        now = NOON + 45_000
        assertFalse(busy())
        assertEquals(3, calendar.reads.size)
    }

    @Test
    fun `an event added since the last read counts within a minute`() {
        assertFalse(busy())
        calendar.events += FakeCalendar.Event(NOON, NOON + HOUR)
        now = NOON + CalendarMeetings.ANSWER_LIFETIME_MS - 1
        assertFalse(busy())
        now = NOON + CalendarMeetings.ANSWER_LIFETIME_MS
        assertTrue(busy())
    }

    @Test
    fun `only times and busy marks are read, never what the event is about`() {
        busy()
        assertEquals(
            listOf(
                Instances.BEGIN,
                Instances.END,
                Instances.ALL_DAY,
                Instances.AVAILABILITY,
                Instances.SELF_ATTENDEE_STATUS,
            ),
            calendar.reads.single(),
        )
    }

    @Test
    fun `a calendar that refuses or hangs lets the call ring`() {
        calendar.events += FakeCalendar.Event(NOON - HOUR, NOON + HOUR)
        calendar.onRead = { throw SecurityException("access taken away") }
        assertFalse(busy())

        val stuck = CountDownLatch(1)
        calendar.onRead = { stuck.await() }
        try {
            assertFalse(busy(CalendarMeetings(clock = { now }, readLimitMs = 50L)))
        } finally {
            stuck.countDown()
        }

        // Neither answer is kept.
        calendar.onRead = {}
        assertTrue(busy())
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val NOON = 1_800_000_000_000L
    }
}
