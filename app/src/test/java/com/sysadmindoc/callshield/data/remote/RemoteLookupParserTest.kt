package com.sysadmindoc.callshield.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteLookupParserTest {
    @Test
    fun `skipcalls parser reads the real spam response`() {
        // Shape returned by spam.skipcalls.app/check/<digits> on 2026-09-21.
        val result =
            parseSkipCallsBody(
                """{"number":"8333041447","is_spam":true,"response_time_ms":0,"status_code":110,"status_description":"scam"}""",
            )

        assertTrue(result.isSpam)
        assertEquals(SpamLookupCategory.SCAM, result.category)
        assertEquals(RemoteLookupStatus.FOUND, result.status)
        // A verdict, not a count: the answer carries no number of reports.
        assertEquals(0, result.reports)
    }

    @Test
    fun `skipcalls unknown category is a neutral report for Apple Support`() {
        val result =
            parseSkipCallsBody(
                """{"number":"8002752273","is_spam":true,"response_time_ms":0,"status_code":181,"status_description":"unknown"}""",
            )

        assertFalse(result.isSpam)
        assertEquals(RemoteLookupStatus.UNCATEGORIZED, result.status)
        assertFalse(result.status.isFallback)
        assertEquals(0, result.reports)
        assertNull(result.category)
    }

    @Test
    fun `skipcalls unknown category is neutral for IRS and other labels`() {
        val irs =
            parseSkipCallsBody(
                """{"number":"8008291040","is_spam":true,"response_time_ms":0,"status_code":181,"status_description":"unknown"}""",
            )
        assertFalse(irs.isSpam)
        assertEquals(RemoteLookupStatus.UNCATEGORIZED, irs.status)

        for (category in listOf("other", "company", "")) {
            val result = parseSkipCallsBody("""{"is_spam":true,"status_description":"$category"}""")
            assertFalse("$category should not be flagged", result.isSpam)
            assertEquals(RemoteLookupStatus.UNCATEGORIZED, result.status)
        }
        assertEquals(
            RemoteLookupStatus.UNCATEGORIZED,
            parseSkipCallsBody("""{"is_spam":true}""").status,
        )
    }

    @Test
    fun `skipcalls explicitly categorized spam remains flagged`() {
        for (category in listOf("scam", "robocall", "telemarketer", "fraud")) {
            val result = parseSkipCallsBody("""{"is_spam":true,"status_description":"$category"}""")
            assertTrue("$category should be flagged", result.isSpam)
            assertEquals(RemoteLookupStatus.FOUND, result.status)
            assertEquals(SpamLookupCategory.valueOf(category.uppercase()), result.category)
        }
    }

    @Test
    fun `skipcalls parser reads the real clean response`() {
        val result = parseSkipCallsBody("""{"number":"8443218090","is_spam":false,"response_time_ms":0.01}""")

        assertFalse(result.isSpam)
        assertEquals(RemoteLookupStatus.CLEAN, result.status)
    }

    @Test
    fun `a page without the lookup marker is unavailable, never clean`() {
        // What a parked domain served with HTTP 200 looked like (www.whocalledme.com, 2026-09-21).
        val parked =
            """<!DOCTYPE html><html><head><script>window.onload=function(){window.location.href="/lander"}</script></head></html>"""

        val result = parseSkipCallsBody(parked)

        assertFalse(result.isSpam)
        assertEquals(RemoteLookupStatus.UNAVAILABLE, result.status)
        assertTrue(result.status.isFallback)
    }

    @Test
    fun `a JSON body with some other shape is unavailable too`() {
        val result = parseSkipCallsBody("""{"spam":true,"reports":4}""")

        assertFalse(result.isSpam)
        assertEquals(RemoteLookupStatus.UNAVAILABLE, result.status)
    }

    @Test
    fun `skipcalls parser handles malformed response as parse error fallback`() {
        val result = parseSkipCallsBody("""{"spam":""")

        assertFalse(result.isSpam)
        assertEquals(0, result.reports)
        assertEquals(RemoteLookupStatus.PARSE_ERROR, result.status)
    }

    @Test
    fun `remote lookup status distinguishes rate limits from generic http errors`() {
        assertEquals(RemoteLookupStatus.RATE_LIMITED, RemoteLookupStatus.fromHttpCode(429))
        assertEquals(RemoteLookupStatus.HTTP_ERROR, RemoteLookupStatus.fromHttpCode(500))
        assertTrue(RemoteLookupStatus.RATE_LIMITED.isFallback)
    }

    /** #77: the answers PhoneBlock's /num gave on 2026-12-27, a reported ping-call number and Telekom's hotline. */
    @Test
    fun `phoneblock flags a reported number and leaves one on its allow list alone`() {
        val spam =
            parsePhoneBlockBody(
                """{"phone":"+49123456789","votes":70,"rating":"C_PING","votesWildcard":0,"whiteListed":false,"blackListed":false,""" +
                    """"archived":false,"dateAdded":1696434260367,"lastUpdate":1795021919878,"label":"(DE) 0123456789","heat":0.07,"spamConfidence":94,"calls":0}""",
            )
        assertTrue(spam.isSpam)
        assertEquals(70, spam.reports)
        assertEquals(SpamLookupCategory.SCAM, spam.category)
        assertEquals(RemoteLookupStatus.FOUND, spam.status)

        val allowed =
            parsePhoneBlockBody(
                """{"phone":"+498003301000","votes":12,"rating":"E_ADVERTISING","votesWildcard":0,"whiteListed":true,"blackListed":false,""" +
                    """"archived":false,"dateAdded":0,"lastUpdate":0,"label":"(DE) 08003301000","heat":0.0,"spamConfidence":80,"calls":0}""",
            )
        assertFalse(allowed.isSpam)
        assertEquals(0, allowed.reports)
        assertEquals(RemoteLookupStatus.CLEAN, allowed.status)

        // Two votes nobody disputed read low on PhoneBlock's confidence: not enough to flag, nor to count.
        val disputed = parsePhoneBlockBody("""{"phone":"+4930123","votes":3,"rating":"B_MISSED","whiteListed":false,"spamConfidence":21}""")
        assertFalse(disputed.isSpam)
        assertEquals(0, disputed.reports)
        assertEquals(RemoteLookupStatus.CLEAN, disputed.status)
        // A login wall or an error page served with 200 is no answer at all.
        assertEquals(RemoteLookupStatus.UNAVAILABLE, parsePhoneBlockBody("""{"error":"Unauthorized"}""").status)
    }

    @Test
    fun `phoneblock is asked only for a number with its country code`() {
        assertEquals("+4930123456", ExternalLookup.phoneBlockNumber("+49 30 123456"))
        assertNull(ExternalLookup.phoneBlockNumber("030123456"))
        assertNull(ExternalLookup.phoneBlockNumber("+4912"))
        assertEquals(listOf(ExternalLookup.SpamLookupSource.SKIP_CALLS), ExternalLookup.spamLookupSources())
    }

    @Test
    fun `the status names PhoneBlock only when PhoneBlock is asked`() {
        // A national number, and no SIM region to supply its country code.
        assertFalse(ExternalLookup.asksPhoneBlock(true, "030123456", null))
        assertTrue(ExternalLookup.asksPhoneBlock(true, "030123456", "+4930123456"))
        assertTrue(ExternalLookup.asksPhoneBlock(true, "+49 30 123456", null))
        assertFalse(ExternalLookup.asksPhoneBlock(false, "+49 30 123456", null))
    }
}
