package com.sysadmindoc.callshield.i18n

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LanguageFileWriterTest {
    @Test
    fun `a template with nothing translated marks every entry missing and keeps the English exact`() {
        val english = "Say \"hi\"\n\tthen\u2028go \\ back"
        val catalog =
            BaseCatalog(
                mapOf("greeting" to BaseCatalog.BaseString(1, english)),
                mapOf("calls" to BaseCatalog.BasePlural(2, mapOf("one" to "%d call", "other" to "%d calls"))),
            )

        val template =
            JSONObject(
                LanguageFileWriter.template(
                    catalog = catalog,
                    checked = null,
                    target = null,
                    languageName = "",
                    shipped = null,
                    madeWith = "CallShield test",
                    instructions = "Translate the text",
                ),
            )

        val translations = template.getJSONObject("translations")
        val greeting = translations.getJSONObject("greeting")
        assertEquals(english, greeting.getString("original"))
        assertEquals("", greeting.getString("translation"))
        assertEquals(LanguageFileWriter.STATUS_MISSING, greeting.getString("status"))
        val calls = translations.getJSONObject("calls")
        assertEquals("%d calls", calls.getJSONObject("original").getString("other"))
        assertEquals("", calls.getJSONObject("translation").getString("other"))
        assertEquals(LanguageFileWriter.STATUS_MISSING, calls.getString("status"))
        assertEquals("CallShield test", template.getString("made_with"))
    }
}
