package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FalsePositiveReportTest {
    private val flagged =
        SpamCheckResult(
            isSpam = true,
            matchSource = "keyword",
            type = "sms_spam",
            description = "Keyword: 'package held' in \"Hi it's Mom, your package is held, call 2125550143\"",
            confidence = 87,
        )

    @Test
    fun `the report carries what it takes to find the rule`() {
        val text = FalsePositiveReport.text("+12125550101", flagged, "1.7.39 (67)", 41, "2026-09-20")

        assertTrue(text, "Number pattern: +1 212-xxx-xxxx" in text)
        assertTrue(text, "Decided by: ${flagged.reasonCode.wireValue}" in text)
        assertTrue(text, "Confidence: 87%" in text)
        assertTrue(text, "App: 1.7.39 (67)" in text)
        assertTrue(text, "Database: version 41, updated 2026-09-20" in text)
        assertTrue(text, FalsePositiveReport.DISCUSSION_URL in text)
    }

    @Test
    fun `nothing from the message, a contact or the call log goes in`() {
        val text = FalsePositiveReport.text("+12125550101", flagged, "1.7.39 (67)", 41, "2026-09-20")

        assertFalse(text, "Mom" in text)
        assertFalse(text, "package" in text)
        assertFalse(text, "2125550143" in text)
        assertEquals(7, text.lines().size)
    }

    @Test
    fun `the number goes in as a pattern, never in full`() {
        // The discussion the report goes to asks for patterns only, and the
        // first report shared through the button posted a full number.
        val text = FalsePositiveReport.text("+18337214963", flagged, "1.13.0 (73)", 67, "2026-11-16")
        assertFalse(text, "7214963" in text)
        assertFalse(text, "4963" in text)
        assertTrue(text, "Number pattern: +1 833-xxx-xxxx, North American toll-free" in text)

        listOf("+12125550101", "+447911123456", "+5530312345678", "+33612345678", "+79161234567", "2125550101").forEach { number ->
            val shown = FalsePositiveReport.numberPattern(number)
            assertFalse("$number -> $shown", number.takeLast(4) in shown)
            assertTrue("$number -> $shown", shown.count { it == 'x' } >= 4)
        }
        assertEquals("+44 791xxxxxxx", FalsePositiveReport.numberPattern("+447911123456"))
        assertEquals("+55 303xxxxxxxx", FalsePositiveReport.numberPattern("+5530312345678"))
        assertEquals("a 5-digit short code", FalsePositiveReport.numberPattern("32665"))
        assertEquals("an email address", FalsePositiveReport.numberPattern("someone@example.com"))
        assertEquals("AMAZON", FalsePositiveReport.numberPattern("AMAZON"))
    }

    @Test
    fun `a phone that has never synced says so`() {
        assertTrue(FalsePositiveReport.text("+12125550101", flagged, "1.7.39 (67)", null, null).contains("Database: not synced yet"))
    }
}
