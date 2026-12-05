package com.sysadmindoc.callshield.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneDigitsTest {
    @Test
    fun `lookup input rejects unicode-only phone digits`() {
        val unicodeDigits = "\u0661\u0662\u0663\u0664\u0665\u0666\u0667\u0668\u0669\u0660"

        assertEquals("", sanitizePhoneNumberInput(unicodeDigits))
        assertEquals("", normalizePhoneNumberInput(unicodeDigits))
        assertFalse(hasMinAsciiDigits(normalizePhoneNumberInput(unicodeDigits)))
    }

    @Test
    fun `manual block input drops Arabic-Indic digits and reads fullwidth ones as plain`() {
        val mixed = "+1 (\u0662\u0661\u0662) 555-\uFF10\uFF11\uFF10\uFF11"

        assertEquals("+1 () 555-0101", sanitizePhoneNumberInput(mixed))
        assertEquals("+15550101", normalizePhoneNumberInput(mixed))

        val arabicIndicOnly = "+1 (\u0662\u0661\u0662) 555-\u0660\u0661"
        assertEquals("+1 () 555-", sanitizePhoneNumberInput(arabicIndicOnly))
        assertEquals("+1555", normalizePhoneNumberInput(arabicIndicOnly))
        assertFalse(hasMinAsciiDigits(normalizePhoneNumberInput(arabicIndicOnly)))
    }

    @Test
    fun `a pasted tel link keeps its plus`() {
        assertEquals("+78619913378", normalizePhoneNumberInput("tel:+7 861 991-33-78"))
        assertEquals("+442079460018", normalizePhoneNumberInput("TEL://+44 20 7946 0018"))
        assertEquals("+442079460018", normalizePhoneNumberInput(" tel:+44 20 7946 0018"))
        assertEquals("+7 861 991-33-78", sanitizePhoneNumberInput("tel:+7 861 991-33-78"))
    }

    @Test
    fun `a paste with fullwidth digits or invisible marks reads as the plain number`() {
        val fullwidth = WORD_JOINER + fullwidth("+7 (861) 991-33-78")
        assertEquals("+78619913378", normalizePhoneNumberInput(fullwidth))
        assertEquals("+7 (861) 991-33-78", sanitizePhoneNumberInput(fullwidth))

        val noBreak = "+7" + NO_BREAK_SPACE + "861" + NARROW_NO_BREAK_SPACE + "991-33-78"
        assertEquals("+7 861 991-33-78", sanitizePhoneNumberInput(noBreak))
        assertEquals("+78619913378", normalizePhoneNumberInput(noBreak))

        val isolated = LEFT_TO_RIGHT_ISOLATE + "+44 20 7946 0018" + POP_DIRECTIONAL_ISOLATE
        assertEquals("+442079460018", normalizePhoneNumberInput(isolated))
        assertEquals("+44 20 7946 0018", sanitizePhoneNumberInput(isolated))
    }

    @Test
    fun `whitelist input accepts normal formatted ascii numbers`() {
        val formatted = "+1 (212) 555-0101"

        assertEquals(formatted, sanitizePhoneNumberInput(formatted))
        assertEquals("+12125550101", normalizePhoneNumberInput(formatted))
        assertTrue(hasMinAsciiDigits(normalizePhoneNumberInput(formatted)))
    }

    @Test
    fun `log and recent-call search digits are ascii only`() {
        val spoofed = "+\u0661\u0662 1 (212) \uFF15555-0101"

        assertEquals("12125550101", filterAsciiDigits(spoofed))
    }

    @Test
    fun `normalization bounds untrusted source length`() {
        val oversized = "+" + "1".repeat(10_000)

        assertEquals("+" + "1".repeat(24), normalizePhoneNumberInput(oversized))
        assertEquals("1".repeat(24), sanitizePhoneNumberInput("1".repeat(10_000)))
    }

    @Test
    fun `normalization keeps a plus after leading whitespace and format controls`() {
        val formatted = " \u200E+1 (212) 555-0101"

        assertEquals("+12125550101", normalizePhoneNumberInput(formatted))
    }

    private fun fullwidth(text: String): String = text.map { Char(it.code + FULLWIDTH_OFFSET) }.joinToString("").replace(Char(' '.code + FULLWIDTH_OFFSET), ' ')

    private companion object {
        // U+FF01..U+FF5E are fullwidth forms of '!'..'~'.
        const val FULLWIDTH_OFFSET = 0xFEE0
        val WORD_JOINER = Char(0x2060).toString()
        val NO_BREAK_SPACE = Char(0x00A0).toString()
        val NARROW_NO_BREAK_SPACE = Char(0x202F).toString()
        val LEFT_TO_RIGHT_ISOLATE = Char(0x2066).toString()
        val POP_DIRECTIONAL_ISOLATE = Char(0x2069).toString()
    }
}
