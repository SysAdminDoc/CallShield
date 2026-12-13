package com.sysadmindoc.callshield.service.senior

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.PhoneFormatter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the spoken missed-call reminder says (#70). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class ReminderSpeechTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `a named caller is said by name, an unnamed one by how the number ends`() {
        val calls =
            listOf(
                MissedCall("+15551234567", "Daughter", 1L),
                // A trusted number with no name: the reminder shows it written out.
                MissedCall("+15551234589", PhoneFormatter.formatIsolated("+15551234589"), 2L),
            )

        assertEquals(
            "You missed a call from Daughter You missed a call from a number ending in 45 89",
            ReminderAlert.spokenText(context, calls),
        )
    }
}
