package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.FakeFieldCipher
import com.sysadmindoc.callshield.data.PrivateFieldCipher
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.SeniorCareSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.GeneralSecurityException

/**
 * #55: a missed-call reminder can name a trusted caller by the private name
 * the trusted list keeps sealed, so the stored reminder keeps it sealed too.
 *
 * A plain Application keeps CallShieldApp's startup seniorCare collector from
 * calling SeniorCare.onSettings() -> MissedCallReminders.clear() concurrently
 * while the test inspects senior_missed_calls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MissedCallReminderPrivacyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SeniorCareSettings(enabled = true, missedCallReminders = true)

    @Before
    fun setUp() {
        PrivateText.useCipherForTest(FakeFieldCipher())
    }

    @After
    fun tearDown() {
        MissedCallReminders.clear(context)
        PrivateText.useCipherForTest(null)
    }

    @Test
    fun `the stored reminder holds the name sealed, and the reminder says it`() {
        MissedCallReminders.add(context, MissedCall(NUMBER, NAME, System.currentTimeMillis()), settings)

        val stored = storedReminders()
        assertTrue(stored, NUMBER in stored)
        assertFalse(stored, NAME in stored)
        assertTrue(stored, PrivateText.PREFIX in stored)

        val reminder = ReminderBook.decode(stored).single()
        val spoken = runBlocking { MissedCallReminders.withNames(context, listOf(reminder)) }
        assertEquals(NAME, spoken.single().name)
    }

    @Test
    fun `a name that can't be sealed right now is left out rather than stored plain`() {
        PrivateText.useCipherForTest(
            object : PrivateFieldCipher {
                override fun encrypt(plain: ByteArray): ByteArray = throw GeneralSecurityException("no key")

                override fun decrypt(sealed: ByteArray): ByteArray = throw GeneralSecurityException("no key")
            },
        )

        MissedCallReminders.add(context, MissedCall(NUMBER, NAME, System.currentTimeMillis()), settings)

        val stored = storedReminders()
        assertTrue(stored, NUMBER in stored)
        assertFalse(stored, NAME in stored)
        assertEquals("", ReminderBook.decode(stored).single().name)
    }

    private fun storedReminders(): String = context.getSharedPreferences("senior_missed_calls", Context.MODE_PRIVATE).getString("calls", null).orEmpty()

    private companion object {
        const val NUMBER = "+15551234567"
        const val NAME = "Rosa"
    }
}
