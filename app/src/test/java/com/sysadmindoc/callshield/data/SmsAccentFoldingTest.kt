package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.Character.UnicodeScript
import java.text.Normalizer
import java.util.Locale

/** #79: accents go so "alfândega" and "alfandega" read the same, and no other script loses a mark it needs. */
class SmsAccentFoldingTest {
    @Test
    fun `Portuguese and Spanish words lose their accents and keep their case`() {
        assertEquals("alfandega", fold("alfândega"))
        assertEquals("Operacao de Remocao", fold("Operação de Remoção"))
        assertEquals("NAO E A AVO", fold("NÃO É A AVÓ"))
        assertEquals("El senor pago su pinata, ¿cuanto?", fold("El señor pagó su piñata, ¿cuánto?"))
    }

    @Test
    fun `an accent sent as its own character goes too`() {
        assertEquals("operacao", fold("operac" + ch(0x0327) + "a" + ch(0x0303) + "o"))
    }

    @Test
    fun `Turkish letters fold the same whatever the phone's language is`() {
        val before = Locale.getDefault()
        try {
            listOf("tr", "en", "pt").forEach { language ->
                Locale.setDefault(Locale.forLanguageTag(language))
                assertEquals(language, "Istanbul'da isik, sifreniz", fold("İstanbul'da ışık, şifreniz"))
                assertEquals(language, "guvenlik", fold("GÜVENLİK").lowercase())
            }
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `Vietnamese loses its stacked marks and its barred d`() {
        assertEquals("So tai khoan cua quy khach da bi khoa. Duong", fold("Số tài khoản của quý khách đã bị khóa. Đường"))
    }

    @Test
    fun `Latin letters Unicode doesn't split are mapped by hand`() {
        assertEquals("lodz LODZ", fold("łódź ŁÓDŹ"))
        assertEquals("Orsted, sore, aero", fold("Ørsted, søre, ærø"))
        assertEquals("Strasse, STRASSE", fold("Straße, STRAẞE"))
        assertEquals("coeur OEUVRE", fold("cœur ŒUVRE"))
        assertEquals("thu dthh", fold("þú ÐÞH").lowercase())
    }

    @Test
    fun `Hangul, Hindi, Japanese, Arabic, Hebrew and Thai stay as they were`() {
        listOf(
            "세관에서 소포가 보류되었습니다",
            "सीमा शुल्क विभाग की सूचना, कृपया भुगतान करें",
            "ガス料金のお支払いが確認できません。ぱぴぷぺぽ",
            "شَحْنَتُكَ مُعَلَّقَة، آخر إشعار",
            "חֲבִילָה מְעֻכֶּבֶת",
            "พัสดุของคุณถูกระงับ",
        ).forEach { text -> assertEquals(text, Normalizer.normalize(text, Normalizer.Form.NFC), fold(text)) }
    }

    @Test
    fun `no letter of those scripts changes`() {
        val changed =
            (0..Character.MAX_CODE_POINT).filter { cp ->
                Character.isDefined(cp) &&
                    Character.getType(cp) != Character.SURROGATE.toInt() &&
                    UnicodeScript.of(cp) in UNTOUCHED_SCRIPTS &&
                    fold(ch(cp)) != Normalizer.normalize(ch(cp), Normalizer.Form.NFC)
            }

        assertTrue(changed.take(20).joinToString { "U+%04X".format(it) }, changed.isEmpty())
    }

    @Test
    fun `plain text comes back as it is`() {
        val text = "Your code is 482913 :) 100% free"
        assertEquals(text, fold(text))
        assertEquals("", fold(""))
    }

    private fun fold(text: String) = SmsTextNormalizer.foldAccents(text)

    private fun ch(codePoint: Int) = String(Character.toChars(codePoint))

    private companion object {
        val UNTOUCHED_SCRIPTS =
            setOf(
                UnicodeScript.HANGUL,
                UnicodeScript.HAN,
                UnicodeScript.HIRAGANA,
                UnicodeScript.KATAKANA,
                UnicodeScript.DEVANAGARI,
                UnicodeScript.BENGALI,
                UnicodeScript.TAMIL,
                UnicodeScript.TELUGU,
                UnicodeScript.MALAYALAM,
                UnicodeScript.ARABIC,
                UnicodeScript.HEBREW,
                UnicodeScript.THAI,
            )
    }
}
