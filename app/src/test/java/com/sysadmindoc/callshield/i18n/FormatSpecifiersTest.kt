package com.sysadmindoc.callshield.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * A language file is held to scripts/check_translations.py's rule, so the
 * expected values here are what that script's specifiers() returns for the
 * same text.
 */
class FormatSpecifiersTest {
    @Test
    fun `reads specifiers the way check_translations does`() {
        val expected =
            mapOf(
                "%1\$s and %2\$d" to listOf("1:s", "2:d"),
                "%s then %d" to listOf("1:s", "2:d"),
                "100%%" to emptyList(),
                "%01\$s" to listOf("1:s"),
                "%1\$-5s" to listOf("1:s"),
                "%.2f" to listOf("1:f"),
                "%.f" to emptyList(),
                "50% off" to listOf("1:o"),
                "ends with %" to emptyList(),
                "%1\$s %1\$s" to listOf("1:s"),
                "%n" to listOf("1:n"),
                "%1\$S" to listOf("1:s"),
                "%2\$s %1\$s" to listOf("1:s", "2:s"),
                "%1\$,s" to listOf("1:s"),
                "%<s" to listOf("1:s"),
                "%x%X" to listOf("1:x", "2:x"),
                "%%%s" to listOf("1:s"),
                "%1\$s%%2\$d" to listOf("1:s"),
                "%10\$s %2\$d" to listOf("10:s", "2:d"),
                // An Arabic-Indic digit isn't an argument index, so this isn't a specifier.
                "%" + Char(0x0661) + "\$s" to emptyList(),
            )

        expected.forEach { (text, specs) -> assertEquals(text, specs, FormatSpecifiers.of(text)) }
    }

    @Test
    fun `a flag or precision Java can't format with fails even when the specifiers match`() {
        val english = "%1\$d customized"

        assertTrue(FormatSpecifiers.formatsLike("Настроено: %1\$d", english, Locale.ROOT))
        assertTrue(FormatSpecifiers.formatsLike("Настроено: %1\$5d", english, Locale.ROOT))
        // Same "1:d" to the script, but String.format throws on both.
        assertFalse(FormatSpecifiers.formatsLike("Настроено: %1\$.2d", english, Locale.ROOT))
        assertFalse(FormatSpecifiers.formatsLike("%1\$d %", english, Locale.ROOT))
        assertFalse(FormatSpecifiers.formatsLike("%1\$,s", "%1\$s", Locale.ROOT))
    }

    @Test
    fun `text without specifiers is never format checked`() {
        assertTrue(FormatSpecifiers.formatsLike("50 %", "Language", Locale.ROOT))
    }
}
