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
        assertEquals("You missed a call from Daughter", spoken(listOf(daughter)))
    }

    @Test
    fun `an unnamed caller is said by how the number ends`() {
        assertEquals("You missed a call from a number ending in 45 89", spoken(listOf(unnamed)))
    }

    @Test
    fun `several calls are said as a count and the latest caller`() {
        assertEquals(
            "You missed 2 calls. The latest was from a number ending in 45 89",
            spoken(listOf(daughter, unnamed)),
        )
        assertEquals(
            "You missed 2 calls. The latest was from Daughter",
            spoken(listOf(unnamed, daughter.copy(missedAt = 3L))),
        )
    }

    @Test
    fun `one caller's several calls are all counted`() {
        val calls = (1L..3L).fold(emptyList<MissedCall>()) { acc, at -> ReminderBook.add(acc, daughter.copy(missedAt = at)) }

        assertEquals("You missed 3 calls. The latest was from Daughter", spoken(calls))
        assertEquals(
            "You missed 4 calls. The latest was from a number ending in 45 89",
            spoken(ReminderBook.add(calls, unnamed.copy(missedAt = 4L))),
        )
    }

    /** One sentence per call ran past the alert's time limit from the third call on. */
    @Test
    fun `the most calls the reminder keeps still make one short sentence`() {
        val calls = (1..ReminderBook.MAX_CALLS).map { MissedCall("+1555123450$it", "Caller $it", it.toLong()) }

        val text = spoken(calls)

        assertEquals("You missed ${ReminderBook.MAX_CALLS} calls. The latest was from Caller ${ReminderBook.MAX_CALLS}", text)
        assertTrue(text, text.length <= SINGLE_CALL_ENDING.length + 20)
    }

    /** #78: without it, the same call said again two minutes later sounds like a new one. */
    @Test
    fun `from a minute on it says how long ago`() {
        assertEquals("You missed a call from Daughter", spoken(listOf(daughter), now = 1L + 59_000L))
        assertEquals("You missed a call from Daughter. That was 1 minute ago.", spoken(listOf(daughter), now = 1L + 60_000L))
        assertEquals("You missed a call from Daughter. That was 5 minutes ago.", spoken(listOf(daughter), now = 1L + 5 * 60_000L))
        // Several calls: how long since the latest one, the caller it names.
        assertEquals(
            "You missed 2 calls. The latest was from Daughter. That was 3 minutes ago.",
            spoken(listOf(unnamed, daughter.copy(missedAt = 2L + 4 * 60_000L)), now = 2L + 7 * 60_000L),
        )
    }

    @Test
    fun `no calls say nothing`() {
        assertEquals("", spoken(emptyList()))
    }

    /** Said the moment the last call was missed, so how long ago is left out unless [now] says otherwise. */
    private fun spoken(
        calls: List<MissedCall>,
        now: Long = 10L,
    ): String = ReminderAlert.spokenText(context, calls, now)

    private companion object {
        const val SINGLE_CALL_ENDING = "You missed a call from a number ending in 45 89"
    }
}
