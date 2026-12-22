package com.sysadmindoc.callshield.i18n

import android.app.Application
import android.app.LocaleManager
import android.content.res.Resources
import android.os.LocaleList
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.i18n.LanguageFileException.Problem
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** The app runs in Russian here, a language CallShield doesn't ship, so all Russian text comes from the file. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "ru")
class LanguageFilesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private val resources: Resources get() = LanguageFiles.wrap(app).resources

    @Before
    fun setUp() {
        LanguageFiles.install(app)
    }

    @After
    fun tearDown() {
        LanguageFiles.remove(app)
        LanguageFiles.resetForTest()
    }

    @Test
    fun `strings, formatted strings and plurals come from the file`() {
        val report = LanguageFiles.importBytes(app, languageFile(RUSSIAN))

        assertTrue(report.imported)
        assertEquals(4, report.applied)
        assertEquals("Язык", resources.getString(R.string.settings_language))
        assertEquals("Оформление", LanguageFiles.wrap(app).getString(R.string.settings_appearance))
        assertEquals("Оформление", resources.getText(R.string.settings_appearance))
        assertEquals("Настроено: 3", resources.getString(R.string.settings_category_actions_summary, 3))
        val plural = R.plurals.dashboard_scan_unique_numbers_scanned
        assertEquals("1 номер проверен", resources.getQuantityString(plural, 1, "1"))
        assertEquals("3 номера проверено", resources.getQuantityString(plural, 3, "3"))
        assertEquals("5 номеров проверено", resources.getQuantityString(plural, 5, "5"))
        assertEquals("21 номер проверен", resources.getQuantityString(plural, 21, "21"))
        assertEquals("%1\$s номеров проверено", resources.getQuantityText(plural, 11).toString())
        // Anything the file leaves out stays English.
        assertEquals("Theme", resources.getString(R.string.settings_theme))
    }

    @Test
    fun `a key whose placeholders don't match the English is skipped and never breaks formatting`() {
        val report =
            LanguageFiles.importBytes(
                app,
                languageFile(
                    linkedMapOf(
                        "settings_appearance" to "Оформление",
                        // %1$d in English: a changed type, an extra argument, and a precision
                        // Java's formatter throws on although the script sees the same 1:d.
                        "settings_category_actions_summary" to "Настроено: %1\$s",
                        "settings_language" to "Язык %1\$d",
                        "settings_category_action_option" to "%1\$,s: %2\$s",
                    ),
                ),
            )

        assertTrue(report.imported)
        assertEquals(1, report.applied)
        assertEquals(
            listOf("settings_category_actions_summary", "settings_language", "settings_category_action_option"),
            report.skipped[SkipReason.PLACEHOLDERS],
        )
        assertEquals("3 customized · others inherit global blocking", resources.getString(R.string.settings_category_actions_summary, 3))
        assertEquals("a: b", resources.getString(R.string.settings_category_action_option, "a", "b"))
        assertEquals("Language", resources.getString(R.string.settings_language))
    }

    @Test
    fun `a plural missing a form its language needs is skipped`() {
        val report =
            LanguageFiles.importBytes(
                app,
                languageFile(
                    linkedMapOf(
                        "settings_appearance" to "Оформление",
                        "dashboard_scan_unique_numbers_scanned" to mapOf("one" to "%1\$s номер", "other" to "%1\$s номера"),
                        "dashboard_scan_spam_found" to mapOf("one" to "%1\$d", "few" to "%1\$s", "many" to "%1\$s", "other" to "%1\$s"),
                    ),
                ),
            )

        assertEquals(listOf("dashboard_scan_unique_numbers_scanned"), report.skipped[SkipReason.PLURAL_FORMS])
        assertEquals(listOf("dashboard_scan_spam_found"), report.skipped[SkipReason.PLACEHOLDERS])
        assertEquals("5 unique numbers scanned", resources.getQuantityString(R.plurals.dashboard_scan_unique_numbers_scanned, 5, "5"))
    }

    @Test
    fun `unknown, English-only, wrong-kind, bad and malformed entries are counted`() {
        val report =
            LanguageFiles.importBytes(
                app,
                languageFile(
                    linkedMapOf(
                        "settings_appearance" to "Оформление",
                        "no_such_key" to "Нет",
                        "another_missing_key" to "Нет",
                        "detail_report_issue_type" to "Из CallShield",
                        "settings_language_spanish" to "Испанский",
                        "settings_language" to mapOf("one" to "Язык", "other" to "Языки"),
                        "dashboard_scan_more" to "Ещё",
                        "settings_theme" to "Тема" + Char(7),
                        "settings_theme_light" to "С".repeat(LanguageFileReader.MAX_TEXT_CHARS + 1),
                        "bad-key" to "x",
                    ),
                ),
            )

        assertEquals(1, report.applied)
        assertEquals(listOf("no_such_key", "another_missing_key"), report.skipped[SkipReason.UNKNOWN_KEY])
        assertEquals(listOf("detail_report_issue_type", "settings_language_spanish"), report.skipped[SkipReason.ENGLISH_ONLY])
        assertEquals(listOf("settings_language", "dashboard_scan_more"), report.skipped[SkipReason.WRONG_KIND])
        assertEquals(listOf("settings_theme", "settings_theme_light"), report.skipped[SkipReason.BAD_TEXT])
        assertEquals(listOf("bad-key"), report.skipped[SkipReason.MALFORMED])
        assertEquals("Español", resources.getString(R.string.settings_language_spanish))
    }

    @Test
    fun `a file with nothing usable is refused and the installed file stays`() {
        LanguageFiles.importBytes(app, languageFile(RUSSIAN))

        val report = LanguageFiles.importBytes(app, languageFile(mapOf("no_such_key" to "Нет")))

        assertFalse(report.imported)
        assertNull(report.problem)
        assertEquals(0, report.applied)
        assertEquals(listOf("no_such_key"), report.skipped[SkipReason.UNKNOWN_KEY])
        assertEquals("Язык", resources.getString(R.string.settings_language))
        assertEquals(4, LanguageFiles.info.value?.applied)
    }

    @Test
    fun `a file that isn't a language file is refused with the reason`() {
        assertEquals(Problem.FORMAT, LanguageFiles.importBytes(app, "nope".toByteArray()).problem)
        assertEquals(Problem.LANGUAGE, LanguageFiles.importBytes(app, languageFile(RUSSIAN, code = "en")).problem)
        assertFalse(LanguageFiles.importBytes(app, "nope".toByteArray()).imported)
        assertNull(LanguageFiles.info.value)
    }

    @Test
    fun `another language's file is kept but not shown`() {
        val report = LanguageFiles.importBytes(app, languageFile(mapOf("settings_language" to "Sprache"), code = "de", name = "Deutsch"))

        assertTrue(report.imported)
        assertEquals("Language", resources.getString(R.string.settings_language))
        assertEquals("de", LanguageFiles.info.value?.languageTag)
        assertFalse(LanguageFiles.activeTable()!!.appliesTo(app.resources.configuration))
    }

    @Test
    fun `a file for a language the app doesn't ship shows once it's the app language`() {
        // Android puts the closest shipped language first in the configuration (en-US for
        // Esperanto); the "ru" configuration here stands in for that reordered list.
        val localeManager = app.getSystemService(LocaleManager::class.java)
        try {
            localeManager.applicationLocales = LocaleList.forLanguageTags("eo")

            LanguageFiles.importBytes(app, languageFile(mapOf("settings_language" to "Lingvo"), code = "eo", name = "Esperanto"))

            assertEquals("Lingvo", resources.getString(R.string.settings_language))
            assertTrue(LanguageFiles.activeTable()!!.appliesTo(app.resources.configuration))
        } finally {
            localeManager.applicationLocales = LocaleList.getEmptyLocaleList()
        }
    }

    @Test
    fun `an unshipped RTL language file mirrors layout direction and removing it restores LTR`() {
        val localeManager = app.getSystemService(LocaleManager::class.java)
        try {
            localeManager.applicationLocales = LocaleList.forLanguageTags("fa")
            LanguageFiles.importBytes(app, languageFile(mapOf("settings_language" to "زبان"), code = "fa", name = "فارسی"))

            assertEquals(View.LAYOUT_DIRECTION_LTR, app.resources.configuration.layoutDirection)
            assertEquals("زبان", resources.getString(R.string.settings_language))
            assertEquals(View.LAYOUT_DIRECTION_RTL, resources.configuration.layoutDirection)
            val wrappedBase = LanguageFiles.wrapActivityBaseContext(app)
            assertEquals(View.LAYOUT_DIRECTION_RTL, wrappedBase.resources.configuration.layoutDirection)

            LanguageFiles.remove(app)
            localeManager.applicationLocales = LocaleList.getEmptyLocaleList()

            assertSame(app, LanguageFiles.wrapActivityBaseContext(app))
            assertEquals(View.LAYOUT_DIRECTION_LTR, resources.configuration.layoutDirection)
        } finally {
            localeManager.applicationLocales = LocaleList.getEmptyLocaleList()
        }
    }

    @Test
    @Config(qualifiers = "es")
    fun `shipped languages and matching LTR files leave the activity base context untouched`() {
        assertSame(app, LanguageFiles.wrapActivityBaseContext(app))

        LanguageFiles.importBytes(app, languageFile(mapOf("settings_language" to "Idioma"), code = "es", name = "Español"))

        assertSame(app, LanguageFiles.wrapActivityBaseContext(app))
        assertEquals(View.LAYOUT_DIRECTION_LTR, resources.configuration.layoutDirection)
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `a template with no language to aim at is named once`() {
        assertEquals("callshield-language-template.json", LanguageFiles.exportTemplate(app).name)
    }

    @Test
    fun `removing goes back to the app's own text and undo brings the file back`() {
        LanguageFiles.importBytes(app, languageFile(RUSSIAN))

        assertTrue(LanguageFiles.remove(app))

        assertEquals("Language", resources.getString(R.string.settings_language))
        assertNull(LanguageFiles.info.value)
        assertNotNull(LanguageFiles.undo.value)
        assertFalse(LanguageFiles.remove(app))

        assertTrue(LanguageFiles.undoRemove(app))

        assertEquals("Язык", resources.getString(R.string.settings_language))
        assertEquals("ru", LanguageFiles.info.value?.languageTag)
        assertNull(LanguageFiles.undo.value)
        assertFalse(LanguageFiles.undoRemove(app))
    }

    @Test
    fun `the file is read back from storage after a restart`() {
        LanguageFiles.importBytes(app, languageFile(RUSSIAN))
        LanguageFiles.resetForTest()

        LanguageFiles.install(app)

        assertEquals("Язык", resources.getString(R.string.settings_language))
        assertEquals(4, LanguageFiles.info.value?.applied)
    }

    @Test
    fun `status counts the strings applied and the share of the app they cover`() {
        LanguageFiles.importBytes(app, languageFile(RUSSIAN, name = "Русский"))

        val info = LanguageFiles.info.value!!

        assertEquals("ru", info.languageTag)
        assertEquals("Русский", info.languageName)
        assertEquals(4, info.applied)
        assertTrue(info.total > 1500)
        assertEquals(0, info.coverage)
    }

    @Test
    fun `the template carries every string with the file's text and imports back`() {
        val imported =
            LanguageFiles.importBytes(
                app,
                languageFile(RUSSIAN + mapOf("settings_category_action_option" to "%1\$d: %2\$s", "gone_in_this_version" to "Старое")),
            )

        val template = JSONObject(LanguageFiles.templateJson(app))

        assertEquals(1, template.getInt("schema_version"))
        assertEquals("ru", template.getString("language_code"))
        assertEquals("Русский", template.getString("language_name"))
        val translations = template.getJSONObject("translations")
        assertEquals(LanguageFiles.info.value!!.total + 1, translations.length())
        val language = translations.getJSONObject("settings_language")
        assertEquals("Language", language.getString("original"))
        assertEquals("Язык", language.getString("translation"))
        assertFalse(language.has("status"))
        val theme = translations.getJSONObject("settings_theme")
        assertEquals("", theme.getString("translation"))
        assertEquals("missing", theme.getString("status"))
        val broken = translations.getJSONObject("settings_category_action_option")
        assertEquals("%1\$d: %2\$s", broken.getString("translation"))
        assertEquals("needs_fix", broken.getString("status"))
        assertTrue(broken.getString("problem").isNotBlank())
        val plural = translations.getJSONObject("dashboard_scan_unique_numbers_scanned")
        val originalForms = plural.getJSONObject("original").keys()
        val translatedForms = plural.getJSONObject("translation").keys()
        assertEquals(listOf("one", "other"), originalForms.asSequence().toList())
        assertEquals(listOf("one", "few", "many", "other"), translatedForms.asSequence().toList())
        assertEquals("unused", translations.getJSONObject("gone_in_this_version").getString("status"))
        assertFalse(translations.has("detail_report_issue_type"))
        // Keys stay in a stable order: the app's strings, then the leftovers.
        assertEquals("gone_in_this_version", translations.keys().asSequence().last())

        val again = LanguageFiles.importBytes(app, template.toString().toByteArray())

        assertEquals(imported.applied, again.applied)
        assertEquals(imported.skipped, again.skipped)
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `with no file the template starts from the language the app shows`() {
        val translations = JSONObject(LanguageFiles.templateJson(app)).getJSONObject("translations")

        val language = translations.getJSONObject("settings_language")
        assertEquals(app.getString(R.string.settings_language), language.getString("translation"))
        assertFalse(language.has("status"))
        assertEquals("zh-CN", JSONObject(LanguageFiles.templateJson(app)).getString("language_code"))
    }

    @Test
    fun `exports go where the share provider serves them`() {
        val bytes = languageFile(RUSSIAN)
        LanguageFiles.importBytes(app, bytes)

        val template = LanguageFiles.exportTemplate(app)
        val active = LanguageFiles.exportActive(app)!!

        val exports = File(app.cacheDir, "exports")
        assertEquals(exports.canonicalFile, template.parentFile!!.canonicalFile)
        assertEquals(exports.canonicalFile, active.parentFile!!.canonicalFile)
        assertEquals("ru", JSONObject(template.readText()).getString("language_code"))
        assertArrayEquals(bytes, active.readBytes())
    }

    @Test
    fun `a file applies to its language, and to a region or script only when both name one`() {
        fun applies(
            file: String,
            shown: String,
        ) = LanguageTable.matches(Locale.forLanguageTag(file), Locale.forLanguageTag(shown))

        assertTrue(applies("ru", "ru-RU"))
        assertTrue(applies("ru-RU", "ru"))
        assertTrue(applies("he", "iw-IL"))
        assertTrue(applies("zh-Hant", "zh-TW"))
        assertFalse(applies("pt-BR", "pt-PT"))
        assertFalse(applies("zh-Hant", "zh-Hans-CN"))
        assertFalse(applies("ru", "uk"))
    }
}
