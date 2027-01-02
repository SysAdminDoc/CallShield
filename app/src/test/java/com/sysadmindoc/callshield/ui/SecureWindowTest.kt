package com.sysadmindoc.callshield.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.CallLog
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.data.FakeFieldCipher
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.screens.details.NumberDetailScreen
import com.sysadmindoc.callshield.ui.screens.main.AddWhitelistDialog
import com.sysadmindoc.callshield.ui.screens.main.BlockedCallItem
import com.sysadmindoc.callshield.ui.screens.main.EditTrustedNameDialog
import com.sysadmindoc.callshield.ui.screens.main.WhitelistItem
import com.sysadmindoc.callshield.ui.screens.recent.RecentCall
import com.sysadmindoc.callshield.ui.screens.recent.RecentCallItem
import com.sysadmindoc.callshield.ui.screens.settings.CaregiverSettings
import com.sysadmindoc.callshield.ui.screens.settings.SETTINGS_PIN_NEW_TAG
import com.sysadmindoc.callshield.ui.screens.settings.SETTINGS_PIN_ROW_TAG
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * A caller who has talked someone into sharing their screen must not read the
 * Settings PIN, a trusted number's private name, or the question that proves a
 * trusted caller. The window is secure while one of those shows and only then,
 * so Home and the ordinary lists can still go into a bug report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class SecureWindowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel
    private var activity: Activity? = null

    @Before
    fun setUp() {
        PrivateText.useCipherForTest(FakeFieldCipher())
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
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
        SpamRepository.replaceInstanceForTests(null)
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
        PrivateText.useCipherForTest(null)
    }

    @Test
    fun `a screen with nothing private on it can be captured`() {
        show { Text("Home") }

        assertFalse(screenIsSecure())
    }

    /** Two named rows, or the old and the new tab during a change of screen, hold the window at once. */
    @Test
    fun `the window stays secure until the last private item has left it`() {
        var held by mutableIntStateOf(2)
        show { repeat(held) { SecureWindow() } }
        assertTrue(screenIsSecure())

        composeRule.runOnIdle { held = 1 }
        composeRule.waitForIdle()
        assertTrue(screenIsSecure())

        composeRule.runOnIdle { held = 0 }
        composeRule.waitForIdle()
        assertFalse(screenIsSecure())
    }

    @Test
    fun `Settings is secure while it asks for the PIN and can be captured once it's open`() {
        await { fixture.repository.setSettingsPin(PIN) }
        show { SettingsPinGate(viewModel) { Text("Settings body") } }
        awaitTag(PIN_ENTRY_FIELD_TAG)
        assertTrue(screenIsSecure())

        enterPin()
        awaitText("Settings body")

        assertFalse(screenIsSecure())
    }

    @Test
    fun `the sheet that asks for the PIN is secure`() {
        await { fixture.repository.setSettingsPin(PIN) }
        show {
            val guard = rememberSettingsPinGuard(viewModel)
            Button(onClick = { guard {} }) { Text("Lower") }
        }
        composeRule.onNodeWithText("Lower").performClick()
        awaitTag(PIN_ENTRY_FIELD_TAG)

        assertTrue(latestDialogIsSecure())
    }

    @Test
    fun `the sheet that sets the PIN is secure`() {
        show {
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
        composeRule.onNodeWithTag(SETTINGS_PIN_ROW_TAG).performScrollTo().performClick()
        awaitTag(SETTINGS_PIN_NEW_TAG)

        assertTrue(latestDialogIsSecure())
    }

    @Test
    fun `the PIN screen the tiles open is secure`() {
        // Android grants this one at install.
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        val intent = Intent(context, PinGateActivity::class.java).setAction(PinGateActivity.ACTION_PROTECTION_OFF)
        Robolectric.buildActivity(PinGateActivity::class.java, intent).use { controller ->
            controller.create()

            assertTrue(isSecure(controller.get().window))
        }
    }

    @Test
    fun `the trusted list is secure only while a named caller or a question is on it`() {
        var entry by mutableStateOf(WhitelistEntry(id = 1, number = NUMBER))
        show { WhitelistItem(entry, onRemove = {}, onToggleEmergency = {}) }
        assertFalse(screenIsSecure())

        composeRule.runOnIdle { entry = entry.copy(name = "Rosa") }
        composeRule.waitForIdle()
        assertTrue(screenIsSecure())

        composeRule.runOnIdle { entry = entry.copy(name = "") }
        composeRule.waitForIdle()
        assertFalse(screenIsSecure())

        composeRule.runOnIdle { entry = entry.copy(reminder = QUESTION) }
        composeRule.waitForIdle()
        assertTrue(screenIsSecure())
    }

    @Test
    fun `the editor for a trusted number's name and question is secure`() {
        show { EditTrustedNameDialog(WhitelistEntry(id = 1, number = NUMBER), onDismiss = {}, onSave = { _, _, _ -> }) }

        assertTrue(latestDialogIsSecure())
    }

    @Test
    fun `adding a trusted number, name and all, is secure`() {
        show { AddWhitelistDialog(onDismiss = {}, onAdd = { _, _, _, _ -> }) }

        assertTrue(latestDialogIsSecure())
    }

    @Test
    fun `a number's own screen is secure when it shows its private name or question`() {
        await { fixture.repository.addToWhitelist(NUMBER, name = "Rosa") }
        show { NumberDetailScreen(NUMBER, viewModel, onBack = {}) }
        awaitText("Rosa")

        assertTrue(screenIsSecure())
    }

    @Test
    fun `a number's own screen without a private name can be captured`() {
        show { NumberDetailScreen(NUMBER, viewModel, onBack = {}) }
        awaitText("No risk detected")

        assertFalse(screenIsSecure())
    }

    @Test
    fun `Recent is secure for a private name and not for a contact's`() {
        val call = RecentCall(number = NUMBER, type = CallLog.Calls.INCOMING_TYPE, date = 1_700_000_000_000L, duration = 30)
        var shown by mutableStateOf(call.copy(contactName = "Ann", privateName = "Rosa"))
        show { RecentCallItem(shown, onOpenDetail = {}, onTemporaryAllow = {}, onTemporaryBlock = {}) }
        assertFalse(screenIsSecure())

        composeRule.runOnIdle { shown = call.copy(privateName = "Rosa") }
        composeRule.waitForIdle()
        assertTrue(screenIsSecure())
    }

    @Test
    fun `the log is secure only while a row shows a private name`() {
        var name by mutableStateOf<String?>(null)
        show {
            BlockedCallItem(
                BlockedCall(id = 1, number = NUMBER, isCall = true),
                callerName = name,
                onTap = {},
                onTemporaryAllow = {},
                onTemporaryBlock = {},
                onSelect = {},
            )
        }
        assertFalse(screenIsSecure())

        composeRule.runOnIdle { name = "Rosa" }
        composeRule.waitForIdle()
        assertTrue(screenIsSecure())
    }

    @Test
    fun `the after-call screen is secure for a private name and not for a contact's`() {
        var private by mutableStateOf(false)
        show {
            PostCallScreen(
                details = PostCallDetails(NUMBER, TelecomManager.DURATION_SHORT, DisconnectCause.REMOTE),
                callerName = "Rosa",
                callerNameIsPrivate = private,
                onMarkSpam = {},
                onCallBack = {},
                onAddContact = {},
                onDismiss = {},
            )
        }
        assertFalse(screenIsSecure())

        composeRule.runOnIdle { private = true }
        composeRule.waitForIdle()
        assertTrue(screenIsSecure())
    }

    private fun show(content: @Composable () -> Unit) {
        composeRule.setContent {
            val current = LocalActivity.current
            SideEffect { activity = current }
            CallShieldTheme { content() }
        }
        composeRule.waitForIdle()
    }

    private fun screenIsSecure(): Boolean = isSecure(checkNotNull(activity).window)

    private fun latestDialogIsSecure(): Boolean = isSecure(checkNotNull(ShadowDialog.getLatestDialog()?.window))

    private fun isSecure(window: Window): Boolean = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun enterPin() {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(PIN_ENTRY_FIELD_TAG) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(PIN_ENTRY_FIELD_TAG).performTextInput(PIN)
        composeRule.onNodeWithTag(PIN_ENTRY_SUBMIT_TAG).performClick()
    }

    /** Off the main thread, with the main looper kept moving (SettingsPinUiTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            check(System.currentTimeMillis() < deadline) { "The store didn't answer" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private fun awaitTag(tag: String) =
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }

    private fun awaitText(text: String) =
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }

    private companion object {
        const val NUMBER = "+12129460192"
        const val PIN = "2468"
        const val QUESTION = "What's the dog's name?"
        const val TIMEOUT_MS = 20_000L
    }
}
