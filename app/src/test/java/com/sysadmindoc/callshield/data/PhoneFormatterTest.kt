package com.sysadmindoc.callshield.data

import org.junit.Assert.*
import org.junit.Test

/**
 * Unit tests for PhoneFormatter — phone number display formatting.
 */
class PhoneFormatterTest {
    // ── format(): US 10-digit numbers ────────────────────────────────────

    @Test
    fun `format 10-digit US number`() {
        assertEquals("(212) 555-1234", PhoneFormatter.format("2125551234"))
    }

    @Test
    fun `format 10-digit US number with different area code`() {
        assertEquals("(310) 555-9876", PhoneFormatter.format("3105559876"))
    }

    // ── format(): US 11-digit with country code ──────────────────────────

    @Test
    fun `format 11-digit US number with leading 1`() {
        assertEquals("(212) 555-1234", PhoneFormatter.format("12125551234"))
    }

    @Test
    fun `format 11-digit strips country code and formats`() {
        assertEquals("(800) 555-0199", PhoneFormatter.format("18005550199"))
    }

    // ── format(): international numbers ──────────────────────────────────

    @Test
    fun `format international number with plus prefix`() {
        assertEquals("+44 20 1234 5678", PhoneFormatter.format("+442012345678"))
    }

    @Test
    fun `format international number preserves plus and strips formatting`() {
        assertEquals("+49 1512 3456789", PhoneFormatter.format("+49-151-2345-6789"))
    }

    // #55. Expected text is libphonenumber's INTERNATIONAL format (Python phonenumbers 9.0.42).
    @Test
    fun `numbers outside North America group the way their country writes them`() {
        mapOf(
            "+78619913378" to "+7 861 991-33-78",
            "+79031234567" to "+7 903 123-45-67",
            "+77012345678" to "+7 701 234 5678",
            "+4930123456" to "+49 30 123456",
            "+4915123456789" to "+49 1512 3456789",
            "+5511987654321" to "+55 11 98765-4321",
            "+551133334444" to "+55 11 3333-4444",
            "+390612345678" to "+39 06 1234 5678",
            "+393123456789" to "+39 312 345 6789",
            "+40721234567" to "+40 721 234 567",
            "+40212345678" to "+40 21 234 5678",
            "+33123456789" to "+33 1 23 45 67 89",
            "+33612345678" to "+33 6 12 34 56 78",
            "+442079460018" to "+44 20 7946 0018",
            "+447911123456" to "+44 7911 123456",
            "+905321234567" to "+90 532 123 45 67",
            "+902121234567" to "+90 212 123 45 67",
            "+525512345678" to "+52 55 1234 5678",
            "+573131918305" to "+57 313 1918305",
            "+576012345678" to "+57 601 2345678",
            "+919876543210" to "+91 98765 43210",
            "+911123456789" to "+91 11 2345 6789",
            "+8613812345678" to "+86 138 1234 5678",
            "+861012345678" to "+86 10 1234 5678",
            "+34612345678" to "+34 612 34 56 78",
            "+80012345678" to "+800 1234 5678",
        ).forEach { (number, written) -> assertEquals(number, written, PhoneFormatter.format(number)) }
        // Already grouped another way, or with a national 8 dropped by the canonicalizer: same output.
        assertEquals("+7 861 991-33-78", PhoneFormatter.format("+7 (861) 991 33 78"))
    }

    @Test
    fun `a number no format of its country fits keeps plus and digits`() {
        // Danish numbers don't start with 1, and Moroccan ones have nine digits.
        assertEquals("+4512345678", PhoneFormatter.format("+4512345678"))
        assertEquals("+2125551234", PhoneFormatter.format("+2125551234"))
        // A calling code nobody has.
        assertEquals("+999123456789", PhoneFormatter.format("+999123456789"))
    }

    @Test
    fun `a grouped international number still masks its last digits`() {
        assertEquals("$fsi+7 861 991-3X-XX$pdi", PhoneFormatter.formatBlockIsolated("+78619913378", 3))
        assertEquals("$fsi+44 20 7946 XXXX$pdi", PhoneFormatter.formatBlockIsolated("+442079460018", 4))
    }

    @Test
    fun `every format compiles and none applies to North America`() {
        assertTrue("1" !in INTERNATIONAL_NUMBER_FORMATS)
        INTERNATIONAL_NUMBER_FORMATS.forEach { (code, rules) ->
            rules.split(';').forEach { rule ->
                val fields = rule.split(' ', limit = 3)
                assertEquals("+$code $rule", 3, fields.size)
                if (fields[0].isNotEmpty()) {
                    java.util.regex.Pattern
                        .compile(fields[0])
                }
                java.util.regex.Pattern
                    .compile(fields[1])
            }
        }
    }

    @Test
    fun `format international number without plus passes through`() {
        // No + prefix and >11 digits, not US-parseable
        assertEquals("442012345678", PhoneFormatter.format("442012345678"))
    }

    // ── format(): short codes ────────────────────────────────────────────

    @Test
    fun `format 5-digit short code`() {
        assertEquals("55555", PhoneFormatter.format("55555"))
    }

    @Test
    fun `format 6-digit short code`() {
        assertEquals("123456", PhoneFormatter.format("123456"))
    }

    // ── format(): empty and edge cases ───────────────────────────────────

    @Test
    fun `format empty string returns empty`() {
        assertEquals("", PhoneFormatter.format(""))
    }

    @Test
    fun `format non-digit characters only`() {
        // No digits -> digits.length == 0, not 10 or 11, not 5-6, not international
        assertEquals("abc-def", PhoneFormatter.format("abc-def"))
    }

    @Test
    fun `format number with existing formatting parens and dashes`() {
        assertEquals("(212) 555-1234", PhoneFormatter.format("(212) 555-1234"))
    }

    @Test
    fun `format number with spaces`() {
        assertEquals("(212) 555-1234", PhoneFormatter.format("212 555 1234"))
    }

    @Test
    fun `format explicit international number with 10 digits is not treated as US`() {
        // "+2125551234" carries a non-NANP country code (+212 Morocco) — it must
        // NOT be formatted as US "(212) 555-1234". A bare "2125551234" (no +)
        // stays US, but an explicit +CC does not.
        assertEquals("+2125551234", PhoneFormatter.format("+2125551234"))
    }

    @Test
    fun `format 10-digit Danish number preserves plus and does not NANP-format`() {
        assertEquals("+4512345678", PhoneFormatter.format("+4512345678"))
    }

    @Test
    fun `formatWithCountryCode does not fabricate plus-1 on a 10-digit international number`() {
        assertEquals("+4512345678", PhoneFormatter.formatWithCountryCode("+4512345678"))
        assertEquals("+4712345678", PhoneFormatter.formatWithCountryCode("+4712345678"))
    }

    @Test
    fun `format 4-digit number passes through`() {
        // Not 5-6 (short code), not 10/11 (US), not international
        assertEquals("1234", PhoneFormatter.format("1234"))
    }

    @Test
    fun `format 7-digit number passes through`() {
        assertEquals("5551234", PhoneFormatter.format("5551234"))
    }

    @Test
    fun `format 12-digit number without plus passes through`() {
        // 12 digits, no +, falls through to return original
        assertEquals("123456789012", PhoneFormatter.format("123456789012"))
    }

    // ── formatWithCountryCode(): US numbers ──────────────────────────────

    @Test
    fun `formatWithCountryCode for 10-digit US number`() {
        assertEquals("+1 (212) 555-1234", PhoneFormatter.formatWithCountryCode("2125551234"))
    }

    @Test
    fun `formatWithCountryCode for 11-digit US number`() {
        assertEquals("+1 (212) 555-1234", PhoneFormatter.formatWithCountryCode("12125551234"))
    }

    // ── formatWithCountryCode(): international ───────────────────────────

    @Test
    fun `formatWithCountryCode preserves plus for international`() {
        assertEquals("+44 20 1234 5678", PhoneFormatter.formatWithCountryCode("+442012345678"))
        assertEquals("+7 861 991-33-78", PhoneFormatter.formatWithCountryCode("+78619913378"))
    }

    @Test
    fun `formatWithCountryCode adds plus for non-US without plus`() {
        assertEquals("+442012345678", PhoneFormatter.formatWithCountryCode("442012345678"))
    }

    @Test
    fun `formatWithCountryCode with formatted US number`() {
        assertEquals("+1 (212) 555-1234", PhoneFormatter.formatWithCountryCode("(212) 555-1234"))
    }

    // ── isolate() / formatIsolated(): RTL bidi safety ───────────────────

    private val fsi = '⁦'
    private val pdi = '⁩'

    @Test
    fun `isolate wraps text in first-strong-isolate and pop-directional-isolate`() {
        assertEquals("$fsi(212) 555-1234$pdi", PhoneFormatter.isolate("(212) 555-1234"))
    }

    @Test
    fun `isolate leaves empty string untouched`() {
        assertEquals("", PhoneFormatter.isolate(""))
    }

    @Test
    fun `formatIsolated formats then wraps the number`() {
        assertEquals("$fsi(212) 555-1234$pdi", PhoneFormatter.formatIsolated("2125551234"))
    }

    @Test
    fun `formatIsolated inner content matches plain format`() {
        val n = "+442012345678"
        val isolated = PhoneFormatter.formatIsolated(n)
        assertEquals(PhoneFormatter.format(n), isolated.trim(fsi, pdi))
    }

    @Test
    fun `formatWithCountryCodeIsolated formats then wraps the number`() {
        assertEquals(
            "$fsi+1 (212) 555-1234$pdi",
            PhoneFormatter.formatWithCountryCodeIsolated("2125551234"),
        )
    }

    @Test
    fun `formatWithCountryCodeIsolated preserves international number order`() {
        assertEquals(
            "$fsi+44 20 1234 5678$pdi",
            PhoneFormatter.formatWithCountryCodeIsolated("+442012345678"),
        )
    }
}
