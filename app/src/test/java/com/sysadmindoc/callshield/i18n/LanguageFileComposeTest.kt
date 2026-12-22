package com.sysadmindoc.callshield.i18n

import android.app.Application
import android.app.LocaleManager
import android.os.LocaleList
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.service.CallShieldTileService
import com.sysadmindoc.callshield.ui.PinGateActivity
import com.sysadmindoc.callshield.ui.PostCallActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Compose reads text through LocalContext's resources, the activity's in the
 * app, so a context that carries the file's text has to reach stringResource,
 * pluralStringResource and a plain Context.getString alike.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "ru")
class LanguageFileComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        LanguageFiles.install(app)
        LanguageFiles.importBytes(app, languageFile(RUSSIAN))
    }

    @After
    fun tearDown() {
        LanguageFiles.remove(app)
        LanguageFiles.resetForTest()
    }

    @Test
    fun `composed text shows the file until it's removed`() {
        var generation by mutableIntStateOf(0)
        composeRule.setContent {
            // A new generation stands in for the activity recreation that follows an import or removal.
            key(generation) {
                val host = LocalContext.current
                CompositionLocalProvider(LocalContext provides remember { LanguageFiles.wrap(host) }) {
                    Column {
                        // Read through the context on purpose: code that does so must get the file too.
                        @Suppress("LocalContextGetResourceValueCall")
                        val viaContext = LocalContext.current.getString(R.string.settings_appearance)
                        Text(stringResource(R.string.settings_language))
                        Text(viaContext)
                        Text(pluralStringResource(R.plurals.dashboard_scan_unique_numbers_scanned, 5, "5"))
                        Text(stringResource(R.string.settings_category_actions_summary, 2))
                    }
                }
            }
        }

        composeRule.onNodeWithText("Язык").assertExists()
        composeRule.onNodeWithText("Оформление").assertExists()
        composeRule.onNodeWithText("5 номеров проверено").assertExists()
        composeRule.onNodeWithText("Настроено: 2").assertExists()

        LanguageFiles.remove(app)
        generation++

        composeRule.onNodeWithText("Language").assertExists()
        composeRule.onNodeWithText("Appearance").assertExists()
        composeRule.onNodeWithText("5 unique numbers scanned").assertExists()
    }

    @Test
    fun `activities and services read the file through their own resources`() {
        val activity = Robolectric.buildActivity(PostCallActivity::class.java).get()
        val tile = Robolectric.buildService(CallShieldTileService::class.java).get()

        assertEquals("Язык", activity.getString(R.string.settings_language))
        assertEquals("Язык", activity.resources.getString(R.string.settings_language))
        assertEquals("Оформление", tile.getString(R.string.settings_appearance))
    }

    @Test
    fun `the Settings PIN screen reads the file too`() {
        val gate = Robolectric.buildActivity(PinGateActivity::class.java).get()

        assertEquals("Язык", gate.getString(R.string.settings_language))
        assertEquals("Оформление", gate.resources.getString(R.string.settings_appearance))
    }

    @Test
    fun `activities mirror to RTL for an unshipped Persian file and return to LTR when removed`() {
        val localeManager = app.getSystemService(LocaleManager::class.java)
        try {
            localeManager.applicationLocales = LocaleList.forLanguageTags("fa")
            LanguageFiles.importBytes(app, languageFile(mapOf("settings_language" to "زبان"), code = "fa", name = "فارسی"))

            val postCall = Robolectric.buildActivity(PostCallActivity::class.java).get()
            val gate = Robolectric.buildActivity(PinGateActivity::class.java).get()

            assertEquals("زبان", postCall.getString(R.string.settings_language))
            assertEquals(View.LAYOUT_DIRECTION_RTL, postCall.resources.configuration.layoutDirection)
            assertEquals(View.LAYOUT_DIRECTION_RTL, gate.resources.configuration.layoutDirection)

            LanguageFiles.remove(app)
            localeManager.applicationLocales = LocaleList.getEmptyLocaleList()

            val restoredPostCall = Robolectric.buildActivity(PostCallActivity::class.java).get()
            val restoredGate = Robolectric.buildActivity(PinGateActivity::class.java).get()

            assertEquals(View.LAYOUT_DIRECTION_LTR, restoredPostCall.resources.configuration.layoutDirection)
            assertEquals(View.LAYOUT_DIRECTION_LTR, restoredGate.resources.configuration.layoutDirection)
        } finally {
            localeManager.applicationLocales = LocaleList.getEmptyLocaleList()
        }
    }
}
