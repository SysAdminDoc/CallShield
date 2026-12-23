package com.sysadmindoc.callshield.i18n

import android.app.Application
import android.content.res.Resources
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.i18n.LanguageFileException.Problem
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** #7: a .zip language file, holding a JSON file or a language's strings.xml and plurals.xml. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "ru")
class LanguageFileArchiveTest {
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
    fun `strings xml and plurals xml import the same text as the equivalent json`() {
        val fromJson = LanguageFiles.importBytes(app, languageFile(RUSSIAN))
        val jsonText = russianText()
        LanguageFiles.remove(app)

        val fromZip =
            LanguageFiles.importBytes(
                app,
                zip(
                    "res/drawable/icon.png" to byteArrayOf(1, 2, 3),
                    "res/values/strings.xml" to resourcesXml(string("settings_language", "Language")),
                    "res/values-en-rGB/strings.xml" to resourcesXml(string("settings_language", "Language")),
                    "__MACOSX/res/values-ru/._strings.xml" to byteArrayOf(0, 5, 22, 7),
                    "res/values-ru/strings.xml" to
                        resourcesXml(
                            string("settings_language", "Язык"),
                            string("settings_appearance", "\n        Оформление\n    "),
                            string("settings_category_actions_summary", "Настроено: <xliff:g id=\"count\" example=\"3\">%1\$d</xliff:g>"),
                        ),
                    "res/values-ru/plurals.xml" to
                        resourcesXml(
                            """
                            <plurals name="dashboard_scan_unique_numbers_scanned">
                                <item quantity="one">%1${'$'}s номер проверен</item>
                                <item quantity="few">%1${'$'}s номера проверено</item>
                                <item quantity="many">%1${'$'}s номеров проверено</item>
                                <item quantity="other">%1${'$'}s номера проверено</item>
                            </plurals>
                            """.trimIndent(),
                        ),
                ),
            )

        assertTrue(fromZip.imported)
        assertNull(fromZip.problem)
        assertEquals(fromJson.applied, fromZip.applied)
        assertEquals(fromJson.skipped, fromZip.skipped)
        assertEquals("ru", fromZip.languageTag)
        assertEquals("Русский", fromZip.languageName)
        assertEquals(jsonText, russianText())
        // What's stored, and exported, is the JSON language file the resources make.
        val stored = JSONObject(String(LanguageFiles.exportActive(app)!!.readBytes(), Charsets.UTF_8))
        assertEquals("ru", stored.getString("language_code"))
        assertEquals("Язык", stored.getJSONObject("translations").getJSONObject("settings_language").getString("translation"))
        LanguageFiles.resetForTest()
        LanguageFiles.install(app)
        assertEquals("Язык", resources.getString(R.string.settings_language))
    }

    @Test
    fun `a zip holding one json language file imports it as the json does`() {
        val json = languageFile(RUSSIAN)
        val fromJson = LanguageFiles.importBytes(app, json)
        LanguageFiles.remove(app)

        val fromZip = LanguageFiles.importBytes(app, zip("readme.txt" to "hi".toByteArray(), "ru/callshield-language-ru.json" to json))

        assertTrue(fromZip.imported)
        assertEquals(fromJson.applied, fromZip.applied)
        assertEquals("Язык", resources.getString(R.string.settings_language))
    }

    @Test
    fun `Android's escapes, quotes and inline tags come out as the text Android shows`() {
        val report =
            LanguageFiles.importBytes(
                app,
                zip(
                    "values-ru/strings.xml" to
                        resourcesXml(
                            string("settings_language", "Язык"),
                            string("settings_theme", "Don\\'t \\\"quote\\\" me\\n<b>bold</b> \\@home \\?q  \"  two  spaces  \""),
                            string("settings_appearance", "  Tom &amp; Jerry\t\n  &lt;3 " + unicodeA + "\\\\"),
                            string("settings_theme_light", "@string/settings_language"),
                        ),
                ),
            )

        assertTrue(report.imported)
        assertEquals("Don't \"quote\" me\nbold @home ?q   two  spaces  ", resources.getString(R.string.settings_theme))
        assertEquals("Tom & Jerry <3 A\\", resources.getString(R.string.settings_appearance))
        // A reference has no text of its own here, so the app's own text shows.
        assertEquals(app.getString(R.string.settings_theme_light), resources.getString(R.string.settings_theme_light))
    }

    @Test
    fun `a placeholder that doesn't match the English is skipped as it is in json`() {
        val report =
            LanguageFiles.importBytes(
                app,
                zip(
                    "values-ru/strings.xml" to
                        resourcesXml(
                            string("settings_language", "Язык"),
                            string("settings_category_actions_summary", "Настроено: %1\$s"),
                            string("no_such_key", "Нет"),
                        ),
                ),
            )

        assertEquals(1, report.applied)
        assertEquals(listOf("settings_category_actions_summary"), report.skipped[SkipReason.PLACEHOLDERS])
        assertEquals(listOf("no_such_key"), report.skipped[SkipReason.UNKNOWN_KEY])
    }

    @Test
    fun `an entry whose path leaves the archive refuses the whole zip`() {
        val strings = resourcesXml(string("settings_language", "Язык"))
        listOf("../../values-ru/strings.xml", "/data/values-ru/strings.xml", "..\\values-ru\\strings.xml", "C:/values-ru/strings.xml").forEach { name ->
            val report = LanguageFiles.importBytes(app, zip("values-ru/plurals.xml" to resourcesXml(), name to strings))

            assertEquals(name, Problem.ARCHIVE_PATH, report.problem)
            assertFalse(report.imported)
        }
        assertNull(LanguageFiles.info.value)
    }

    @Test
    fun `a zip bomb stops at the unpacked size cap`() {
        // 17 MB of zeros packs into a few kilobytes.
        val bomb = zipStreaming("values-ru/strings.xml" to resourcesXml(string("settings_language", "Язык")), "big.bin" to LanguageFileArchive.MAX_UNPACKED_BYTES + 1_000_000)
        assertTrue(bomb.size < 100_000)
        assertEquals(Problem.ARCHIVE_SIZE, LanguageFiles.importBytes(app, bomb).problem)

        val bigStrings = zipStreaming("values-ru/strings.xml" to LanguageFileReader.MAX_FILE_BYTES + 1)
        assertEquals(Problem.ARCHIVE_SIZE, LanguageFiles.importBytes(app, bigStrings).problem)

        // Each under the cap for one file, held in memory together until the archive ends.
        val half = LanguageFileReader.MAX_FILE_BYTES / 2 + 1
        val several = zipStreaming("a/values-ru/strings.xml" to half, "b/values-ru/strings.xml" to half)
        val report = LanguageFiles.importBytes(app, several)
        assertEquals(Problem.ARCHIVE_SIZE, report.problem)

        val manyEntries = zip(*Array(LanguageFileArchive.MAX_ENTRIES + 1) { "junk/$it.txt" to byteArrayOf(1) })
        assertEquals(Problem.ARCHIVE_SIZE, LanguageFiles.importBytes(app, manyEntries).problem)
        assertNull(LanguageFiles.info.value)
    }

    /** The size check for a plain file came before anything looked inside, so a zip of every language was "couldn't be read". */
    @Test
    fun `a picked zip larger than a plain language file still imports`() {
        val filler = ByteArray(LanguageFileReader.MAX_FILE_BYTES + 1).also { Random(7).nextBytes(it) }
        val big = zip("values-ru/strings.xml" to resourcesXml(string("settings_language", "Язык")), "screens.png" to filler)
        assertTrue(big.size > LanguageFileReader.MAX_FILE_BYTES)

        val report = importPicked(big)

        assertNull(report.problem)
        assertEquals(1, report.applied)
    }

    @Test
    fun `a picked file over its cap is refused, and a zip says it's the archive`() {
        val zipHeader = byteArrayOf(0x50, 0x4B, 3, 4)
        assertEquals(Problem.ARCHIVE_SIZE, importPicked(zipHeader + ByteArray(LanguageFileArchive.MAX_ARCHIVE_BYTES)).problem)
        assertEquals(Problem.READ, importPicked(ByteArray(LanguageFileReader.MAX_FILE_BYTES + 1) { ' '.code.toByte() }).problem)
        assertNull(LanguageFiles.info.value)
    }

    private fun importPicked(bytes: ByteArray): ImportReport {
        val uri = Uri.parse("content://com.example.files/language")
        shadowOf(app.contentResolver).registerInputStream(uri, bytes.inputStream())
        return runBlocking { LanguageFiles.import(app, uri) }
    }

    @Test
    fun `xml declaring entities is refused before any is expanded`() {
        val laughs =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE resources [
              <!ENTITY a "aaaaaaaaaa">
              <!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">
              <!ENTITY c "&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;">
              <!ENTITY d "&c;&c;&c;&c;&c;&c;&c;&c;&c;&c;">
              <!ENTITY e "&d;&d;&d;&d;&d;&d;&d;&d;&d;&d;">
              <!ENTITY f "&e;&e;&e;&e;&e;&e;&e;&e;&e;&e;">
              <!ENTITY g "&f;&f;&f;&f;&f;&f;&f;&f;&f;&f;">
              <!ENTITY h "&g;&g;&g;&g;&g;&g;&g;&g;&g;&g;">
            ]>
            <resources><string name="settings_language">&h;</string></resources>
            """.trimIndent().toByteArray()
        val external =
            """
            <?xml version="1.0"?>
            <!DOCTYPE resources [<!ENTITY x SYSTEM "file:///etc/hosts">]>
            <resources><string name="settings_language">&x;</string></resources>
            """.trimIndent().toByteArray()

        assertEquals(Problem.ARCHIVE_XML, LanguageFiles.importBytes(app, zip("values-ru/strings.xml" to laughs)).problem)
        assertEquals(Problem.ARCHIVE_XML, LanguageFiles.importBytes(app, zip("values-ru/strings.xml" to external)).problem)
        assertEquals(Problem.ARCHIVE_XML, LanguageFiles.importBytes(app, zip("values-ru/strings.xml" to "<resources><string name=\"a\">x</resources>".toByteArray())).problem)
        assertNull(LanguageFiles.info.value)
    }

    @Test
    fun `a zip with no language file, several languages or damage says which`() {
        val russian = resourcesXml(string("settings_language", "Язык"))
        val ukrainian = resourcesXml(string("settings_language", "Мова"))

        assertEquals(Problem.ARCHIVE_EMPTY, LanguageFiles.importBytes(app, zip("readme.txt" to "hi".toByteArray(), "values/strings.xml" to russian)).problem)
        // Only the end record: java.util.zip won't write a zip with no entries.
        val empty = byteArrayOf(0x50, 0x4B, 5, 6) + ByteArray(18)
        assertEquals(Problem.ARCHIVE_EMPTY, LanguageFiles.importBytes(app, empty).problem)
        assertEquals(
            Problem.ARCHIVE_LANGUAGES,
            LanguageFiles.importBytes(app, zip("values-ru/strings.xml" to russian, "values-uk/strings.xml" to ukrainian)).problem,
        )
        assertEquals(
            Problem.ARCHIVE_LANGUAGES,
            LanguageFiles.importBytes(app, zip("values-ru/strings.xml" to russian, "ru.json" to languageFile(RUSSIAN))).problem,
        )
        val whole = zip("values-ru/strings.xml" to russian)
        assertEquals(Problem.ARCHIVE, LanguageFiles.importBytes(app, whole.copyOf(whole.size / 2)).problem)
        assertNull(LanguageFiles.info.value)
    }

    @Test
    fun `a region or BCP 47 folder names the file's language`() {
        val strings = resourcesXml(string("settings_language", "Idioma"))

        assertEquals("pt-BR", LanguageFiles.importBytes(app, zip("app/src/main/res/values-pt-rBR/strings.xml" to strings)).languageTag)
        assertEquals("sr-Latn", LanguageFiles.importBytes(app, zip("values-b+sr+Latn/strings.xml" to strings)).languageTag)
    }

    // Android's backslash-u escape for A, put together so no escape sits in this file.
    private val unicodeA = "\\" + "u0041"

    private fun russianText(): List<String> =
        listOf(
            resources.getString(R.string.settings_language),
            resources.getString(R.string.settings_appearance),
            resources.getString(R.string.settings_category_actions_summary, 3),
            resources.getQuantityString(R.plurals.dashboard_scan_unique_numbers_scanned, 1, "1"),
            resources.getQuantityString(R.plurals.dashboard_scan_unique_numbers_scanned, 3, "3"),
            resources.getQuantityString(R.plurals.dashboard_scan_unique_numbers_scanned, 5, "5"),
            resources.getString(R.string.settings_theme),
        )

    private fun string(
        name: String,
        content: String,
    ) = "<string name=\"$name\">$content</string>"

    private fun resourcesXml(vararg elements: String): ByteArray =
        (
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<resources xmlns:xliff=\"urn:oasis:names:tc:xliff:document:1.2\">\n" +
                elements.joinToString("\n") +
                "\n</resources>\n"
        ).toByteArray(Charsets.UTF_8)

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // Entries given as bytes, or as a count of zero bytes written in pieces.
    private fun zipStreaming(vararg entries: Pair<String, Any>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                when (content) {
                    is ByteArray -> {
                        zip.write(content)
                    }

                    is Int -> {
                        val piece = ByteArray(64 * 1024)
                        var left = content
                        while (left > 0) {
                            val count = minOf(left, piece.size)
                            zip.write(piece, 0, count)
                            left -= count
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
