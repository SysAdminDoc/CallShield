package com.sysadmindoc.callshield.data

import android.app.Application
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A text flood counts only full phone numbers, read off the real inbox as a text arrives. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SmsBurstShortCodeTest {
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var provider: ReplyBaitFirstContactTest.FakeSms
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(ReplyBaitFirstContactTest.FakeSms::class.java, Telephony.Sms.CONTENT_URI.authority)
        fixture = IsolatedRepositoryFixture(ApplicationProvider.getApplicationContext())
        runBlocking {
            fixture.repository.setHeuristics(false)
            fixture.repository.setMlScorer(false)
        }
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a third login code from a short code in a few minutes is not flagged`() =
        runBlocking {
            provider.inbox = listOf("22395" to now - 4 * MINUTE, "22395" to now - 2 * MINUTE)

            val result = fixture.repository.isSpamSms("22395", "Your code is 739104")

            assertNotEquals("sms_burst", result.matchSource)
            assertFalse(result.matchSource, result.isSpam)
        }

    @Test
    fun `a third text from an unknown ten digit number in a few minutes is still flagged`() =
        runBlocking {
            provider.inbox = listOf("2125550199" to now - 4 * MINUTE, "2125550199" to now - 2 * MINUTE)

            val result = fixture.repository.isSpamSms("+12125550199", "Your code is 739104")

            assertEquals("sms_burst", result.matchSource)
        }

    private companion object {
        const val MINUTE = 60_000L
    }
}
