package com.sysadmindoc.callshield.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #69: campaign texts end in Stop2End style tokens, and a keyword rule for one has to catch them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OptOutKeywordRuleTest {
    private val fixture = IsolatedRepositoryFixture(ApplicationProvider.getApplicationContext())
    private val repository = fixture.repository

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `an opt-out token rule matches the way campaign texts write it`() {
        val texts =
            listOf(
                "Vote Tuesday! Polls open 7am. Stop2End",
                "Polls close at 8pm, find yours at the link. Reply Stop2End.",
                "LAST CHANCE TO GIVE STOP2END",
                "Your ballot is on its way!\nStop2End",
                "Your ballot is on its way! Stop" + ZERO_WIDTH_SPACE + "2End",
                "Your ballot is on its way! Stop" + FULLWIDTH_TWO + "End",
                "Make your plan to vote: Stop2End!!",
            )
        for (keyword in listOf("Stop2End", "stop2end", "STOP2END")) {
            val rule = SmsKeywordRule(keyword = keyword)
            texts.forEach { text -> assertTrue("$keyword in [$text]", rule.matches(text)) }
        }
        assertTrue(SmsKeywordRule(keyword = "End2End").matches("Early voting starts Monday. End2End"))
        assertTrue(SmsKeywordRule(keyword = "Stop2Stop").matches("Early voting starts Monday. Stop2Stop."))
    }

    @Test
    fun `a rule takes effect on the next text, with no restart`() =
        runBlocking {
            assertNotEquals(BlockReasonCode.KEYWORD, repository.isSpamSms(SENDER, ELECTION_TEXT).reasonCode)

            repository.addKeywordRule("Stop2Stop")

            val flagged = repository.isSpamSms(SENDER, ELECTION_TEXT)
            assertTrue(flagged.isSpam)
            assertEquals(BlockReasonCode.KEYWORD, flagged.reasonCode)
        }

    @Test
    fun `a donation ask with one-time in it still reaches the keyword rules`() =
        runBlocking {
            repository.addKeywordRule("End2End")

            val flagged = repository.isSpamSms(SENDER, "Chip in a one-time \$10 gift before midnight! End2End")

            assertEquals(BlockReasonCode.KEYWORD, flagged.reasonCode)
            assertTrue(flagged.isSpam)
        }

    private companion object {
        const val SENDER = "+13125550147"
        const val ELECTION_TEXT = "Early voting starts Monday at the library. Stop2Stop"
        val ZERO_WIDTH_SPACE = Char(0x200B).toString()
        val FULLWIDTH_TWO = Char(0xFF12).toString()
    }
}
