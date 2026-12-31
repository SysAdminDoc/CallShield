package com.sysadmindoc.callshield.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * Which sources an online check asks (#77). Strict offline refuses every
 * request, so each source that was asked answers with its fallback and
 * nothing leaves the machine.
 */
class ExternalLookupTest {
    @Before
    fun refuseRequests() = StrictOffline.set(true)

    @After
    fun reset() = StrictOffline.resetForTest()

    @Test
    fun `lookupAll asks PhoneBlock only when its switch is on and the number has its country code`() =
        runBlocking {
            assertEquals(listOf(SKIP_CALLS), asked("+4930123456", phoneBlock = false))
            assertEquals(listOf(SKIP_CALLS, ExternalLookup.PHONEBLOCK), asked("+4930123456", phoneBlock = true))
            // A national number with no region to give it a country code: PhoneBlock would read it as German.
            assertEquals(listOf(SKIP_CALLS), asked("030123456", phoneBlock = true))
            assertEquals(listOf(SKIP_CALLS, ExternalLookup.PHONEBLOCK), asked("030123456", phoneBlock = true, international = "+4930123456"))
            assertEquals(
                listOf(ExternalLookup.SpamLookupSource.SKIP_CALLS, ExternalLookup.SpamLookupSource.PHONE_BLOCK),
                ExternalLookup.spamLookupSources(true),
            )
            // Nothing was fetched, so nothing reads as spam.
            assertFalse(ExternalLookup.lookupAll("+4930123456", phoneBlock = true).isSpam)
        }

    @Test
    fun `reports are counted across the sources that have some, not every source asked`() {
        val clean = ExternalLookup.SourceResult(SKIP_CALLS, isSpam = false)
        val flagged = ExternalLookup.SourceResult(ExternalLookup.PHONEBLOCK, isSpam = true, reports = 68)

        assertEquals(1, ExternalLookup.MultiLookupResult(true, 68, listOf(clean, flagged)).reportingSources)
        assertEquals(2, ExternalLookup.MultiLookupResult(true, 71, listOf(clean.copy(reports = 3), flagged)).reportingSources)
    }

    private suspend fun asked(
        number: String,
        phoneBlock: Boolean,
        international: String? = null,
    ) = ExternalLookup.lookupAll(number, phoneBlock, international).sources.map { it.source }

    private companion object {
        const val SKIP_CALLS = "SkipCalls"
    }
}
