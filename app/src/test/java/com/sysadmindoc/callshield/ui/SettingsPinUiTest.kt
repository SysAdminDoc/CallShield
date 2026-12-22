package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.screens.settings.CaregiverSettings
import com.sysadmindoc.callshield.ui.screens.settings.SETTINGS_PIN_NEW_TAG
import com.sysadmindoc.callshield.ui.screens.settings.SETTINGS_PIN_REMOVE_TAG
import com.sysadmindoc.callshield.ui.screens.settings.SETTINGS_PIN_REPEAT_TAG
import com.sysadmindoc.callshield.ui.screens.settings.SETTINGS_PIN_ROW_TAG
import com.sysadmindoc.callshield.ui.screens.settings.SETTINGS_PIN_SAVE_TAG
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import com.sysadmindoc.callshield.ui.viewmodel.MAIN_VIEW_MODEL_TAG
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * The Settings PIN on screen: Settings stays behind it, Home asks for it before
 * lowering protection, and the Caregiver card sets and removes it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class SettingsPinUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel
    private val settingsBody = "Settings body"
    private val notAutofillable = SemanticsMatcher.expectValue(SemanticsProperties.ContentDataType, ContentDataType.None)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        val adapter = SpamRepositoryAdapter(fixture.repository)
        viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `without a PIN Settings opens at once`() {
        composeRule.setContent { CallShieldTheme { SettingsPinGate(viewModel) { Text(settingsBody) } } }

        waitForText(settingsBody)
        assertEquals(0, count(PIN_ENTRY_FIELD_TAG))
    }

    @Test
    fun `with a PIN Settings stays behind it until the right one is typed`() {
        await { fixture.repository.setSettingsPin("2468") }
        composeRule.setContent { CallShieldTheme { SettingsPinGate(viewModel) { Text(settingsBody) } } }
        waitForTag(PIN_ENTRY_FIELD_TAG)
        composeRule.onNodeWithText(context.getString(R.string.pin_entry_settings)).assertExists()

        enterPin("1111")
        waitForText(context.getString(R.string.pin_entry_wrong))
        assertEquals(0, composeRule.onAllNodes(hasText(settingsBody)).fetchSemanticsNodes().size)

        enterPin("2468")
        waitForText(settingsBody)
    }

    /** A password manager offered to save the PIN, and would have filled it in for whoever holds the phone. */
    @Test
    fun `no PIN field is offered to autofill`() {
        await { fixture.repository.setSettingsPin("2468") }
        composeRule.setContent { CallShieldTheme { SettingsPinGate(viewModel) { Text(settingsBody) } } }
        waitForTag(PIN_ENTRY_FIELD_TAG)

        composeRule.onNodeWithTag(PIN_ENTRY_FIELD_TAG).assert(notAutofillable)
    }

    @Test
    fun `lowering protection from Home asks for the PIN and goes ahead only after it`() {
        await { fixture.repository.setSettingsPin("2468") }
        var lowered = 0
        composeRule.setContent {
            CallShieldTheme {
                val guard = rememberSettingsPinGuard(viewModel)
                Button(onClick = { guard { lowered++ } }) { Text("Lower") }
            }
        }

        composeRule.onNodeWithText("Lower").performClick()
        waitForTag(PIN_ENTRY_FIELD_TAG)
        composeRule.onNodeWithText(context.getString(R.string.pin_entry_protection)).assertExists()
        assertEquals(0, lowered)

        enterPin("2468")
        composeRule.waitUntil(TIMEOUT_MS) { lowered == 1 }
        composeRule.waitUntil(TIMEOUT_MS) { count(PIN_ENTRY_FIELD_TAG) == 0 }
    }

    @Test
    fun `without a PIN lowering protection from Home goes ahead at once`() {
        var lowered = 0
        composeRule.setContent {
            CallShieldTheme {
                val guard = rememberSettingsPinGuard(viewModel)
                Button(onClick = { guard { lowered++ } }) { Text("Lower") }
            }
        }

        composeRule.onNodeWithText("Lower").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { lowered == 1 }
        assertEquals(0, count(PIN_ENTRY_FIELD_TAG))
    }

    @Test
    fun `the Caregiver card sets the PIN, and removing it offers Undo`() {
        composeRule.setContent {
            CallShieldTheme {
                // Scrolls like Settings does; the card is taller than this screen.
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CaregiverSettings(
                        viewModel = viewModel,
                        contactsPermissionGranted = true,
                        allowContacts = {},
                        notificationsGranted = true,
                        onEnableNotifications = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(SETTINGS_PIN_ROW_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(SETTINGS_PIN_NEW_TAG).assert(notAutofillable).performTextInput("2468")
        composeRule.onNodeWithTag(SETTINGS_PIN_REPEAT_TAG).assert(notAutofillable).performTextInput("2469")
        composeRule.onNodeWithText(context.getString(R.string.settings_pin_mismatch)).assertExists()
        composeRule.onNodeWithTag(SETTINGS_PIN_SAVE_TAG).performClick()
        assertEquals(false, await { fixture.repository.settingsPinSet.first() })

        composeRule.onNodeWithTag(SETTINGS_PIN_REPEAT_TAG).performTextClearance()
        composeRule.onNodeWithTag(SETTINGS_PIN_REPEAT_TAG).performTextInput("2468")
        composeRule.onNodeWithTag(SETTINGS_PIN_SAVE_TAG).performClick()
        waitForPinSet(true)
        waitForText(context.getString(R.string.settings_pin_saved))
        waitForText(context.getString(R.string.settings_pin_on))

        composeRule.onNodeWithTag(SETTINGS_PIN_ROW_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(SETTINGS_PIN_REMOVE_TAG).performClick()
        waitForPinSet(false)
        waitForText(context.getString(R.string.settings_pin_removed))

        // The bar sits at the card's end, below this screen until the page scrolls to it.
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.profile_undo)).assertIsDisplayed().performClick()
        waitForPinSet(true)
        assertEquals(
            SettingsPin.Check.Accepted,
            await { fixture.repository.checkSettingsPin("2468") },
        )
    }

    private fun enterPin(pin: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(PIN_ENTRY_FIELD_TAG) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(PIN_ENTRY_FIELD_TAG).performTextInput(pin)
        composeRule.onNodeWithTag(PIN_ENTRY_SUBMIT_TAG).performClick()
    }

    private fun count(tag: String): Int = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun waitForTag(tag: String) = composeRule.waitUntil(TIMEOUT_MS) { count(tag) > 0 }

    private fun waitForText(text: String) =
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }

    private fun waitForPinSet(expected: Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (await { fixture.repository.settingsPinSet.first() } != expected) {
            check(System.currentTimeMillis() < deadline) {
                "The PIN never became set=$expected. Logged: ${ShadowLog.getLogsForTag(MAIN_VIEW_MODEL_TAG).map { it.msg to it.throwable }}"
            }
            composeRule.waitForIdle()
        }
    }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The PIN store didn't answer")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
