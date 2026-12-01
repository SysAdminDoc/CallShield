package com.sysadmindoc.callshield.i18n

import com.sysadmindoc.callshield.i18n.LanguageFileException.Problem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** org.json is the android.jar stub on a plain JVM, so this runs under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanguageFileReaderTest {
    @Test
    fun `reads a file in AppManagerNG's shape`() {
        // Written the way AppManagerNG exports one, status fields and debloat block included.
        val json =
            """
            {
              "schema_version": 1,
              "language_code": "pt_br",
              "language_name": "Português (Brasil)",
              "translation_version": 3,
              "translators": ["Ana", "", "Bruno"],
              "made_with": "App Manager v4.0.0",
              "instructions": "Translate each translation.",
              "translations": {
                "settings_language": {
                  "original": "Language",
                  "translation": "Idioma",
                  "status": "outdated",
                  "previous_original": "Lang"
                },
                "dashboard_scan_more": {
                  "original": {"one": "More match", "other": "More matches"},
                  "translation": {"one": "Mais um", "other": "Mais"}
                },
                "settings_theme": {"original": "Theme", "translation": "", "status": "missing"}
              },
              "debloat": {"com.example": {"description": {"original": "x", "translation": "y"}}}
            }
            """.trimIndent()

        val file = LanguageFileReader.read(json.toByteArray())

        assertEquals("pt-BR", file.languageTag)
        assertEquals("Português (Brasil)", file.languageName)
        assertEquals(3, file.translationVersion)
        assertEquals(listOf("Ana", "Bruno"), file.translators)
        assertEquals(listOf("settings_language", "dashboard_scan_more"), file.entries.keys.toList())
        assertEquals(FileText.Single("Idioma"), file.entries.getValue("settings_language").translation)
        assertEquals(FileText.Single("Language"), file.entries.getValue("settings_language").original)
        assertEquals(
            FileText.Forms(mapOf("one" to "Mais um", "other" to "Mais")),
            file.entries.getValue("dashboard_scan_more").translation,
        )
        assertTrue(file.malformed.isEmpty())
    }

    @Test
    fun `a byte order mark and an underscore code are fine`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + languageFile(mapOf("settings_language" to "Язык"), code = "RU_ru")

        val file = LanguageFileReader.read(bytes)

        assertEquals("ru-RU", file.languageTag)
        assertEquals(setOf("settings_language"), file.entries.keys)
    }

    @Test
    fun `refuses what isn't a usable language file, with the reason`() {
        val valid = JSONObject(String(languageFile(mapOf("settings_language" to "Язык"))))

        fun with(
            key: String,
            value: Any?,
        ) = JSONObject(valid.toString()).put(key, value ?: JSONObject.NULL).toString().toByteArray()
        val deep = "{\"schema_version\":1,\"x\":" + "[".repeat(9) + "]".repeat(9) + "}"
        val cases =
            listOf(
                "not json".toByteArray() to Problem.FORMAT,
                "[1]".toByteArray() to Problem.FORMAT,
                JSONObject(valid.toString()).apply { remove("schema_version") }.toString().toByteArray() to Problem.FORMAT,
                with("schema_version", 2) to Problem.FORMAT,
                with("schema_version", "1") to Problem.FORMAT,
                with("translations", "none") to Problem.FORMAT,
                deep.toByteArray() to Problem.FORMAT,
                byteArrayOf('{'.code.toByte(), 0xC3.toByte(), '}'.code.toByte()) to Problem.FORMAT,
                ByteArray(LanguageFileReader.MAX_FILE_BYTES + 1) { ' '.code.toByte() } to Problem.READ,
                with("language_code", "en") to Problem.LANGUAGE,
                with("language_code", "en_US") to Problem.LANGUAGE,
                with("language_code", "und") to Problem.LANGUAGE,
                with("language_code", "russian") to Problem.LANGUAGE,
                with("language_code", null) to Problem.LANGUAGE,
                with("language_name", " ") to Problem.LANGUAGE,
                with("language_name", "Рус" + Char(0x202E) + "ский") to Problem.LANGUAGE,
                with("language_name", "x".repeat(65)) to Problem.LANGUAGE,
            )

        cases.forEachIndexed { index, (bytes, problem) ->
            try {
                LanguageFileReader.read(bytes)
                fail("case $index was read")
            } catch (e: LanguageFileException) {
                assertEquals("case $index", problem, e.problem)
            }
        }
    }

    @Test
    fun `entries in the wrong shape are counted and blank ones are left untranslated`() {
        val bytes =
            languageFile(
                linkedMapOf(
                    "settings_language" to "Язык",
                    "bad-key" to "x",
                    "dashboard_scan_more" to mapOf("one" to "a", "several" to "b"),
                    "dashboard_scan_spam_found" to mapOf("one" to "a", "other" to 2),
                    "settings_theme" to "  ",
                    "settings_appearance" to null,
                    "settings_language_english" to 5,
                ),
            )
        val json = JSONObject(String(bytes))
        json.getJSONObject("translations").put("not_an_object", "Язык")

        val file = LanguageFileReader.read(json.toString().toByteArray())

        assertEquals(setOf("settings_language"), file.entries.keys)
        assertEquals(
            listOf("bad-key", "dashboard_scan_more", "dashboard_scan_spam_found", "settings_language_english", "not_an_object"),
            file.malformed,
        )
        assertFalse(file.entries.containsKey("settings_theme"))
    }
}
