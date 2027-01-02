package com.sysadmindoc.callshield.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A trusted number's trust goes to that number, not to a sender name with its digits inside. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TextSenderTrustTest {
    private val fixture = IsolatedRepositoryFixture(ApplicationProvider.getApplicationContext())
    private val repo = fixture.repository

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `an email address or a name holding a trusted number is checked like a stranger`() =
        runBlocking {
            repo.addToWhitelist("+12125551234")

            listOf("+13125550188", "x2125551234@example.com", "212@555.1234", "BANK2125551234").forEach {
                assertTrue(it, flagged(it))
            }
            listOf("+1 (212) 555-1234", "tel:+12125551234", "+12125551234/TYPE=PLMN", "+12125551234").forEach {
                assertFalse(it, flagged(it))
            }
        }

    private suspend fun flagged(sender: String): Boolean =
        repo.isSpamSms(sender, "You have WON a FREE gift card! Claim now at bit.ly/scam", realtimeCall = false).isSpam
}
