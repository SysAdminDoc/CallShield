package com.sysadmindoc.callshield.data.model

import com.sysadmindoc.callshield.data.SmsTextNormalizer
import com.sysadmindoc.callshield.data.TimeSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale

/** #79: a keyword rule can match with accents ignored, and only when it's asked to. */
class SmsKeywordAccentTest {
    @Test
    fun `a rule that ignores accents matches both ways`() {
        assertTrue(ignoring("alfândega").matches("A sua encomenda esta retida na alfandega"))
        assertTrue(ignoring("alfandega").matches("A sua encomenda está retida na Alfândega"))
        assertTrue(ignoring("operação").matches("OPERACAO suspeita na sua conta"))
        assertTrue(ignoring("operacao").matches("OPERAÇÃO suspeita na sua conta"))
        assertTrue(ignoring("operação").matches("operac" + ch(0x0327) + "a" + ch(0x0303) + "o suspeita"))
    }

    @Test
    fun `a rule with it off still takes accents as written`() {
        val rule = SmsKeywordRule(keyword = "ano")
        assertFalse(rule.ignoreAccents)
        assertFalse(rule.matches("Feliz año nuevo"))
        assertTrue(rule.copy(ignoreAccents = true).matches("Feliz año nuevo"))
        assertFalse(SmsKeywordRule(keyword = "alfândega").matches("retida na alfandega"))
    }

    @Test
    fun `case still counts when the rule is case-sensitive`() {
        val rule = ignoring("Alfândega").copy(caseSensitive = true)
        assertTrue(rule.matches("retida na Alfandega"))
        assertTrue(rule.matches("retida na Alfândega"))
        assertFalse(rule.matches("retida na alfandega"))
        assertFalse(rule.matches("retida na ALFÂNDEGA"))
    }

    @Test
    fun `the Turkish dotted and dotless i match in either case and any phone language`() {
        val before = Locale.getDefault()
        try {
            listOf("tr", "en").forEach { language ->
                Locale.setDefault(Locale.forLanguageTag(language))
                assertTrue(language, ignoring("istanbul").matches("İSTANBUL Gümrük"))
                assertTrue(language, ignoring("İSTANBUL").matches("istanbul gumruk"))
                assertTrue(language, ignoring("ışık faturası").matches("ISIK FATURASI"))
                assertTrue(language, ignoring("isik").matches("IŞIK"))
            }
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `it works together with the look-alike and invisible character folding`() {
        val hidden = "alf" + ch(0x200B) + "âneg" + ch(0x0430)
        assertTrue(ignoring("alfanega").matches("Retida na $hidden"))
        val fullwidth = ch(0xFF21, 0xFF2C, 0xFF26) + "Â" + ch(0xFF2E)
        assertTrue(ignoring("alfan").matches("Retida: $fullwidth"))
    }

    @Test
    fun `a Korean or Hindi keyword isn't loosened`() {
        assertTrue(ignoring("세관").matches("세관에서 소포가 보류되었습니다"))
        assertFalse(ignoring("세관").matches("새관에서 소포가 보류되었습니다"))
        assertTrue(ignoring("शुल्क").matches("सीमा शुल्क विभाग"))
        assertFalse(ignoring("शुल्क").matches("सीमा शलक विभाग"))
    }

    @Test
    fun `the message without accents is asked for only when a rule needs it`() {
        var asked = 0
        val text = "retida na alfandega"
        val folded = SmsTextNormalizer.fold(text)
        val unaccented = {
            asked++
            SmsTextNormalizer.foldAccents(folded)
        }
        val evening = GregorianCalendar(2026, Calendar.APRIL, 22, 20, 0)
        val office = TimeSchedule(TimeSchedule.DAYS_WEEKDAYS, 9, 17)

        SmsKeywordRule(keyword = "alfândega").matchesNow(text, evening, folded, unaccented)
        ignoring("alfândega").copy(enabled = false).matchesNow(text, evening, folded, unaccented)
        ignoring("alfândega")
            .copy(scheduleDays = office.daysMask, scheduleStartHour = office.startHour, scheduleEndHour = office.endHour)
            .matchesNow(text, evening, folded, unaccented)
        assertTrue(ignoring("alfandega").matchesNow(text, evening, folded, unaccented))
        assertEquals(0, asked)

        assertTrue(ignoring("alfândega").matchesNow(text, evening, folded, unaccented))
        assertEquals(1, asked)
    }

    @Test
    fun `a keyword of invisible characters or a lone accent matches nothing`() {
        listOf(ch(0x200B), ch(0x2060, 0x00AD), ch(0x0301)).forEach { keyword ->
            assertFalse(SmsKeywordRule(keyword = keyword).matches("See you at six"))
            assertFalse(ignoring(keyword).matches("See you at six"))
        }
    }

    private fun ignoring(keyword: String) = SmsKeywordRule(keyword = keyword, ignoreAccents = true)

    private fun ch(vararg codePoints: Int) = codePoints.joinToString("") { String(Character.toChars(it)) }
}
