package com.sysadmindoc.callshield.i18n

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Android can't say at runtime which strings are translatable="false", so the
 * catalog keeps its own list. It has to follow values/strings.xml.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LanguageFileCatalogTest {
    private val resources =
        DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml"))
            .documentElement

    private fun names(
        tag: String,
        translatable: Boolean,
    ): Set<String> {
        val nodes = resources.getElementsByTagName(tag)
        return (0 until nodes.length)
            .map { nodes.item(it) as Element }
            .filter { (it.getAttribute("translatable") != "false") == translatable }
            .map { it.getAttribute("name") }
            .toSet()
    }

    @Test
    fun `the English-only list is exactly the strings marked translatable false`() {
        val marked = names("string", translatable = false) + names("plurals", translatable = false)

        // qa_app_name comes from a resValue in QA builds, not strings.xml.
        assertEquals(marked, LanguageFileCatalog.ENGLISH_ONLY - "qa_app_name")
    }

    @Test
    fun `the catalog holds every translatable string and plural with its English text`() {
        val catalog = LanguageFileCatalog.build(ApplicationProvider.getApplicationContext())

        assertEquals(names("string", translatable = true), catalog.strings.keys)
        assertEquals(names("plurals", translatable = true), catalog.plurals.keys)
        assertEquals("Language", catalog.strings.getValue("settings_language").english)
        assertEquals(
            mapOf("one" to "%1\$s unique number scanned", "other" to "%1\$s unique numbers scanned"),
            catalog.plurals.getValue("dashboard_scan_unique_numbers_scanned").english,
        )
    }

    @Test
    fun `release builds keep the resource names the catalog reads`() {
        // R8 inlines resource ids and drops R's fields, which would leave a release
        // build with an empty catalog: every entry of every file skipped as unknown.
        val rules = File("proguard-rules.pro").readText()

        for (holder in listOf("string", "plurals")) {
            assertTrue(holder, "-keep class com.sysadmindoc.callshield.R\$$holder { public static <fields>; }" in rules)
        }
    }
}
