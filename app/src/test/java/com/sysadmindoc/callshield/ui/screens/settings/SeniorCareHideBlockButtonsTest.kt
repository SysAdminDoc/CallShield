package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.PIN_ENTRY_FIELD_TAG
import com.sysadmindoc.callshield.ui.PIN_ENTRY_SUBMIT_TAG
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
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

/**
 * #55: Hide block buttons sits in the Senior care card. Turning it on is
 * free; turning it off, or turning Senior care off while it's on, brings the
 * Block buttons back, so a Settings PIN guards it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class SeniorCareHideBlockButtonsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        await { fixture.repository.setSeniorCareEnabled(true) }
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
    fun `turning Hide block buttons on needs no PIN`() {
        await { fixture.repository.setSettingsPin("2468") }
        show()

        hideSwitch().performScrollTo().performClick()

        awaitSettings { it.hidesBlockButtons }
        assertEquals(0, count(PIN_ENTRY_FIELD_TAG))
    }

    @Test
    fun `turning it off asks for the Settings PIN first`() {
        await {
            fixture.repository.setSettingsPin("2468")
            fixture.repository.updateSeniorCare { it.copy(hideBlockButtons = true) }
        }
        show()

        hideSwitch().performScrollTo().performClick()

        waitForTag(PIN_ENTRY_FIELD_TAG)
        assertEquals(true, settings().hideBlockButtons)
        enterPin("2468")
        awaitSettings { !it.hideBlockButtons }
    }

    @Test
    fun `without a PIN, turning it off is immediate`() {
        await { fixture.repository.updateSeniorCare { it.copy(hideBlockButtons = true) } }
        show()

        hideSwitch().performScrollTo().performClick()

        awaitSettings { !it.hideBlockButtons }
        assertEquals(0, count(PIN_ENTRY_FIELD_TAG))
    }

    @Test
    fun `turning Senior care off while block buttons are hidden asks for the PIN too`() {
        await {
            fixture.repository.setSettingsPin("2468")
            fixture.repository.updateSeniorCare { it.copy(hideBlockButtons = true) }
        }
        show()

        composeRule
            .onNode(hasText(context.getString(R.string.settings_senior_care_toggle)) and isToggleable())
            .performScrollTo()
            .performClick()

        waitForTag(PIN_ENTRY_FIELD_TAG)
        assertEquals(true, settings().enabled)
        enterPin("2468")
        awaitSettings { !it.enabled }
    }

    private fun show() {
        composeRule.setContent {
            CallShieldTheme {
                // Scrolls the way the Settings tab does, so a switch below the fold can be reached.
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SeniorCareSettings(
                        viewModel = viewModel,
                        notificationAccessGranted = true,
                        notificationsGranted = true,
                        onEnableNotifications = {},
                    )
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(HIDE) and isToggleable()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun hideSwitch() = composeRule.onNode(hasText(HIDE) and isToggleable())

    private fun settings(): SeniorCareSettings = await { fixture.repository.seniorCare.first() }

    private fun awaitSettings(condition: (SeniorCareSettings) -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!condition(settings())) {
            check(System.currentTimeMillis() < deadline) { "Senior care never got there: ${settings()}" }
            composeRule.waitForIdle()
        }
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

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The store didn't answer")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val HIDE = "Hide block buttons"
        const val TIMEOUT_MS = 20_000L
    }
}
