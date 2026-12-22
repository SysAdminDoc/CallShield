package com.sysadmindoc.callshield.service.senior

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.PhoneFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the spoken missed-call reminder says (#70). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class ReminderSpeechTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    private val daughter = MissedCall("+15551234567", "Daughter", 1L)

    // A trusted number with no name: the reminder shows it written out.
    private val unnamed = MissedCall("+15551234589", PhoneFormatter.formatIsolated("+15551234589"), 2L)

    @Test
    fun `a named caller is said by name`() {
        assertEquals("You missed a call from Daughter", ReminderAlert.spokenText(context, listOf(daughter)))
    }

    @Test
    fun `an unnamed caller is said by how the number ends`() {
        assertEquals("You missed a call from a number ending in 45 89", ReminderAlert.spokenText(context, listOf(unnamed)))
    }

    @Test
    fun `several calls are said as a count and the latest caller`() {
        assertEquals(
            "You missed 2 calls. The latest was from a number ending in 45 89",
            ReminderAlert.spokenText(context, listOf(daughter, unnamed)),
        )
        assertEquals(
            "You missed 2 calls. The latest was from Daughter",
            ReminderAlert.spokenText(context, listOf(unnamed, daughter.copy(missedAt = 3L))),
        )
    }

    @Test
    fun `one caller's several calls are all counted`() {
        val calls = (1L..3L).fold(emptyList<MissedCall>()) { acc, at -> ReminderBook.add(acc, daughter.copy(missedAt = at)) }

        assertEquals("You missed 3 calls. The latest was from Daughter", ReminderAlert.spokenText(context, calls))
        assertEquals(
            "You missed 4 calls. The latest was from a number ending in 45 89",
            ReminderAlert.spokenText(context, ReminderBook.add(calls, unnamed.copy(missedAt = 4L))),
        )
    }

    /** One sentence per call ran past the alert's time limit from the third call on. */
    @Test
    fun `the most calls the reminder keeps still make one short sentence`() {
        val calls = (1..ReminderBook.MAX_CALLS).map { MissedCall("+1555123450$it", "Caller $it", it.toLong()) }

        val text = ReminderAlert.spokenText(context, calls)

        assertEquals("You missed ${ReminderBook.MAX_CALLS} calls. The latest was from Caller ${ReminderBook.MAX_CALLS}", text)
        assertTrue(text, text.length <= SINGLE_CALL_ENDING.length + 20)
    }

    @Test
    fun `no calls say nothing`() {
        assertEquals("", ReminderAlert.spokenText(context, emptyList()))
    }

    private companion object {
        const val SINGLE_CALL_ENDING = "You missed a call from a number ending in 45 89"
    }
}
