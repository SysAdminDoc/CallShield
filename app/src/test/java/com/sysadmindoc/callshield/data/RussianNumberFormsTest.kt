package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every way a number gets typed or pasted reaches one key before it's matched
 * or stored (GitHub issue #55). Runs the platform's own libphonenumber, the
 * formatter the app uses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RussianNumberFormsTest {
    private val russia = PhoneIdentityCanonicalizer("RU")

    @Test
    fun `every spelling of a Krasnodar number reaches one key on a Russian phone`() {
        FORMS.forEach { assertEquals(it, KRASNODAR, russia.canonicalizePhone(it)) }
    }

    @Test
    fun `a Kazakh phone reads trunk 8 and a bare 7 the same way`() {
        val kazakhstan = PhoneIdentityCanonicalizer("KZ")

        FORMS.forEach { assertEquals(it, KRASNODAR, kazakhstan.canonicalizePhone(it)) }
    }

    @Test
    fun `no-break and narrow no-break spaces read as spaces`() {
        listOf(NO_BREAK_SPACE, NARROW_NO_BREAK_SPACE).forEach { space ->
            FORMS.map { it.replace(" ", space) }.forEach { assertEquals(it, KRASNODAR, russia.canonicalizePhone(it)) }
            // Copied with a leading space of its own.
            assertEquals(KRASNODAR, russia.canonicalizePhone(space + "+7" + space + "861" + space + "991-33-78"))
        }
    }

    @Test
    fun `zero-width characters anywhere are ignored`() {
        ZERO_WIDTH.forEach { mark ->
            FORMS.forEach { form ->
                assertEquals(form, KRASNODAR, russia.canonicalizePhone(mark + form))
                assertEquals(form, KRASNODAR, russia.canonicalizePhone(form.toList().joinToString(mark)))
            }
        }
    }

    @Test
    fun `direction marks and isolates around a number are ignored`() {
        DIRECTION_MARKS.forEach { mark ->
            FORMS.forEach { form ->
                assertEquals(form, KRASNODAR, russia.canonicalizePhone(mark + form + POP_DIRECTIONAL_ISOLATE))
            }
        }
    }

    @Test
    fun `fullwidth digits and plus read as plain ones`() {
        FORMS.map(::fullwidth).forEach { assertEquals(it, KRASNODAR, russia.canonicalizePhone(it)) }
    }

    @Test
    fun `a tel link reads as the number inside it`() {
        listOf("tel:", "tel://", "TEL:", " tel:").forEach { scheme ->
            FORMS.forEach { assertEquals(scheme + it, KRASNODAR, russia.canonicalizePhone(scheme + it)) }
        }
    }

    @Test
    fun `a foreign number keeps its plus behind a tel link or invisible marks`() {
        val london = "+442079460018"

        assertEquals(london, russia.canonicalizePhone("tel:+44 20 7946 0018"))
        assertEquals(london, russia.canonicalizePhone("tel://+44-20-7946-0018"))
        assertEquals(london, russia.canonicalizePhone(LEFT_TO_RIGHT_ISOLATE + "+44 20 7946 0018" + POP_DIRECTIONAL_ISOLATE))
        assertEquals(london, russia.canonicalizePhone(WORD_JOINER + "+44 20 7946 0018"))
        assertEquals(london, russia.canonicalizePhone(fullwidth("+44 20 7946 0018")))
        assertEquals(london, russia.canonicalizePhone(LEFT_TO_RIGHT_EMBEDDING + "+44" + NO_BREAK_SPACE + "20 7946 0018" + POP_DIRECTIONAL_FORMATTING))
    }

    @Test
    fun `dialing out of Russia with 810 reaches the foreign number`() {
        assertEquals("+442079460018", russia.canonicalizePhone("810 44 20 7946 0018"))
        assertEquals("+442079460018", russia.canonicalizePhone("8 10 44 20 7946 0018"))
        assertEquals("+442079460018", PhoneIdentityCanonicalizer("DE").canonicalizePhone("00 44 20 7946 0018"))
    }

    @Test
    fun `a Russian range libphonenumber doesn't list still gets +7 at home`() {
        // 200 isn't an assigned area code, so the formatter gives up, but a
        // spoofed call from it still arrives as +7 200.
        assertEquals("+72001234567", russia.canonicalizePhone("8 (200) 123-45-67"))
        assertEquals("+72001234567", russia.canonicalizePhone("7 200 123 45 67"))
        assertEquals("+72001234567", PhoneIdentityCanonicalizer("KZ").canonicalizePhone("8 200 123-45-67"))
        // Too short, too long, or 8 10 (dialing abroad): not a +7 number.
        assertEquals("820012345", russia.canonicalizePhone("8 200 123 45"))
        assertEquals("820012345678", russia.canonicalizePhone("8 200 123 45 678"))
        assertEquals("81020012345", russia.canonicalizePhone("8 10 200 123 45"))
        // Outside Russia and Kazakhstan the digits stay as typed.
        assertEquals("82001234567", PhoneIdentityCanonicalizer("GB").canonicalizePhone("8 (200) 123-45-67"))
        assertEquals("82001234567", PhoneIdentityCanonicalizer("UA").canonicalizePhone("8 (200) 123-45-67"))
    }

    @Test
    fun `trunk 8 and a bare 7 never mean Russia on other phones`() {
        val national = FORMS.filterNot { it.startsWith("+") }
        listOf("GB", "DE", "US", "UA", "BY").forEach { region ->
            val canonicalizer = PhoneIdentityCanonicalizer(region)
            national.forEach { assertNotEquals("$region $it", KRASNODAR, canonicalizer.canonicalizePhone(it)) }
        }
    }

    @Test
    fun `no country is guessed when the home region is unknown`() {
        val unknown = PhoneIdentityCanonicalizer(null)

        assertEquals("88619913378", unknown.canonicalizePhone("8 (861) 991-33-78"))
        assertEquals("78619913378", unknown.canonicalizePhone("7 861 991 33 78"))
        assertEquals("8619913378", unknown.canonicalizePhone("(861) 991-33-78"))
        assertEquals("82001234567", unknown.canonicalizePhone("8 (200) 123-45-67"))
        assertEquals(KRASNODAR, unknown.canonicalizePhone("tel:" + NO_BREAK_SPACE + "+7 861 991-33-78"))
    }

    private fun fullwidth(text: String): String =
        text
            .map { character ->
                when (character) {
                    in '0'..'9' -> Char(FULLWIDTH_DIGIT_ZERO + (character - '0'))
                    '+' -> Char(FULLWIDTH_PLUS)
                    else -> character
                }
            }.joinToString("")

    companion object {
        private const val KRASNODAR = "+78619913378"

        // As written in the issue.
        private val FORMS =
            listOf(
                "+7 861 991-33-78",
                "+7 (861) 991-33-78",
                "+7(861)991-33-78",
                "+78619913378",
                "8 861 991-33-78",
                "8 (861) 991-33-78",
                "8(861)991-33-78",
                "88619913378",
                "7 861 991-33-78",
                "7 (861) 991-33-78",
                "7(861)991-33-78",
                "78619913378",
                "7 861 991 33 78",
                "7 (861)991 33 78",
                "861 991 33 78",
                "7 861.991.33.78",
                "8-861-991-33-78",
                "8/861/991-33-78",
                "861 991-33-78",
                "(861) 991-33-78",
                "8619913378",
            )

        private const val FULLWIDTH_DIGIT_ZERO = 0xFF10
        private const val FULLWIDTH_PLUS = 0xFF0B
        private val NO_BREAK_SPACE = Char(0x00A0).toString()
        private val NARROW_NO_BREAK_SPACE = Char(0x202F).toString()
        private val WORD_JOINER = Char(0x2060).toString()
        private val LEFT_TO_RIGHT_EMBEDDING = Char(0x202A).toString()
        private val POP_DIRECTIONAL_FORMATTING = Char(0x202C).toString()
        private val LEFT_TO_RIGHT_ISOLATE = Char(0x2066).toString()
        private val POP_DIRECTIONAL_ISOLATE = Char(0x2069).toString()

        // Zero-width space, non-joiner, joiner, word joiner, byte order mark.
        private val ZERO_WIDTH = listOf(0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF).map { Char(it).toString() }

        // Left-to-right and right-to-left marks, embeddings, overrides and isolates.
        private val DIRECTION_MARKS =
            listOf(0x200E, 0x200F, 0x202A, 0x202B, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068).map { Char(it).toString() }
    }
}
