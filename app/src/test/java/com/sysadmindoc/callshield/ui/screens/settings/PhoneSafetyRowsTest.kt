package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import com.sysadmindoc.callshield.util.SettingsPages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Safety's phone help rows: mobile network security and the 2G call
 * notice (#68), which apps can read the call log and texts (#62), and the
 * emergency alert status (#81).
 * Each button to an Android page shows only when the phone
 * has one of the pages it tries, in order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class PhoneSafetyRowsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val application = context as Application
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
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
        fixture.close()
    }

    @Test
    fun `mobile network settings try the operator page, then roaming, then wireless`() {
        val operator = Settings.ACTION_NETWORK_OPERATOR_SETTINGS
        val roaming = Settings.ACTION_DATA_ROAMING_SETTINGS
        val wireless = Settings.ACTION_WIRELESS_SETTINGS
        val tried = mutableListOf<String?>()

        assertEquals(operator, firstOf(SettingsPages.MOBILE_NETWORK, setOf(operator, roaming, wireless)))
        assertEquals(roaming, firstOf(SettingsPages.MOBILE_NETWORK, setOf(roaming, wireless)))
        assertEquals(wireless, firstOf(SettingsPages.MOBILE_NETWORK, setOf(wireless)))
        assertNull(
            SettingsPages.firstThatOpens(SettingsPages.MOBILE_NETWORK) {
                tried += it.action
                false
            },
        )
        assertEquals(listOf(operator, roaming, wireless), tried)
    }

    @Test
    fun `the page lookup asks the phone and opens a new task`() {
        assertNull(SettingsPages.firstThatOpens(context.packageManager, SettingsPages.MOBILE_NETWORK))

        resolves(Settings.ACTION_WIRELESS_SETTINGS)
        val intent = SettingsPages.firstThatOpens(context.packageManager, SettingsPages.MOBILE_NETWORK)!!

        assertEquals(Settings.ACTION_WIRELESS_SETTINGS, intent.action)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `the 2G notice is off by default and its switch saves the setting`() {
        show()

        composeRule
            .onNodeWithTag(SETTINGS_TWO_G_CALL_NOTICE_TAG)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            // The save finishes on the main looper, which a wait without a Compose query never runs.
            shadowOf(Looper.getMainLooper()).idle()
            viewModel.twoGCallNotice.value
        }

        composeRule.onNodeWithTag(SETTINGS_TWO_G_CALL_NOTICE_TAG).assertIsOn()
        assertEquals(true, await { fixture.settingsStore.data.first()[SpamRepository.KEY_TWO_G_CALL_NOTICE] })
    }

    @Test
    fun `the switch says when the phone permission is missing`() {
        await { fixture.repository.setTwoGCallNotice(true) }
        show()
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.twoGCallNotice.value }

        composeRule.onNodeWithText(NEEDS_PHONE).assertExists()
    }

    @Test
    fun `with the phone permission there's no note`() {
        shadowOf(application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        await { fixture.repository.setTwoGCallNotice(true) }
        show()
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.twoGCallNotice.value }

        assertEquals(0, composeRule.onAllNodes(hasText(NEEDS_PHONE)).fetchSemanticsNodes().size)
    }

    @Test
    fun `the emergency alert switch is off by default, saves, and says when it can't see texts`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        composeRule.setContent { CallShieldTheme { Column { EmergencyAlertRow(viewModel) } } }

        assertEquals(0, composeRule.onAllNodes(hasText(NEEDS_SMS)).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag(SETTINGS_EMERGENCY_ALERT_STATUS_TAG).assertIsOff().performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            viewModel.emergencyAlertStatus.value
        }

        composeRule.onNodeWithTag(SETTINGS_EMERGENCY_ALERT_STATUS_TAG).assertIsOn()
        composeRule.onNodeWithText(NEEDS_SMS).assertExists()
        assertEquals(true, await { fixture.settingsStore.data.first()[SpamRepository.KEY_EMERGENCY_ALERT_STATUS] })
    }

    @Test
    fun `the help sheet opens the first network page the phone has`() {
        resolves(Settings.ACTION_DATA_ROAMING_SETTINGS)
        resolves(Settings.ACTION_WIRELESS_SETTINGS)
        show()

        composeRule.onNodeWithTag(SETTINGS_MOBILE_NETWORK_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(MOBILE_NETWORK_OPEN_TAG).performScrollTo().performClick()

        assertEquals(Settings.ACTION_DATA_ROAMING_SETTINGS, shadowOf(application).nextStartedActivity?.action)
    }

    @Test
    fun `without any network page the sheet has no button`() {
        show()

        composeRule.onNodeWithTag(SETTINGS_MOBILE_NETWORK_TAG).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodes(hasTestTag(MOBILE_NETWORK_OPEN_TAG)).fetchSemanticsNodes().size)
        composeRule.onNodeWithText(ANDROID_16, substring = true).assertExists()
    }

    @Test
    fun `call log access tries Privacy, then the app list`() {
        val privacy = Settings.ACTION_PRIVACY_SETTINGS
        val apps = Settings.ACTION_APPLICATION_SETTINGS

        assertEquals(privacy, firstOf(SettingsPages.PRIVACY, setOf(privacy, apps)))
        assertEquals(apps, firstOf(SettingsPages.PRIVACY, setOf(apps)))
        assertNull(firstOf(SettingsPages.PRIVACY, emptySet()))
    }

    @Test
    fun `the call log row explains itself and its sheet has the Pixel and Samsung steps`() {
        resolves(Settings.ACTION_PRIVACY_SETTINGS)
        resolves(Settings.ACTION_APPLICATION_SETTINGS)
        showCallLogRow()

        composeRule.onNodeWithText("Check which apps can read your call log and texts").assertExists()
        composeRule.onNodeWithText("An app with this access sees who you talk to and the codes your bank texts you.").assertExists()
        composeRule.onNodeWithTag(SETTINGS_CALL_LOG_ACCESS_TAG).performClick()

        composeRule.onNodeWithText("Pixel: ", substring = true).assertExists()
        composeRule.onNodeWithText("Samsung: ", substring = true).assertExists()
        composeRule.onNodeWithTag(CALL_LOG_ACCESS_OPEN_TAG).performScrollTo().performClick()
        assertEquals(Settings.ACTION_PRIVACY_SETTINGS, shadowOf(application).nextStartedActivity?.action)
    }

    @Test
    fun `without a Privacy page the call log sheet opens the app list`() {
        resolves(Settings.ACTION_APPLICATION_SETTINGS)
        showCallLogRow()

        composeRule.onNodeWithTag(SETTINGS_CALL_LOG_ACCESS_TAG).performClick()
        composeRule.onNodeWithTag(CALL_LOG_ACCESS_OPEN_TAG).performScrollTo().performClick()

        assertEquals(Settings.ACTION_APPLICATION_SETTINGS, shadowOf(application).nextStartedActivity?.action)
    }

    @Test
    fun `with neither page the call log sheet keeps its steps and has no button`() {
        showCallLogRow()

        composeRule.onNodeWithTag(SETTINGS_CALL_LOG_ACCESS_TAG).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Samsung: ", substring = true).assertExists()
        assertEquals(0, composeRule.onAllNodes(hasTestTag(CALL_LOG_ACCESS_OPEN_TAG)).fetchSemanticsNodes().size)
    }

    private fun showCallLogRow() {
        composeRule.setContent { CallShieldTheme { Column { CallLogAccessRow() } } }
    }

    private fun show() {
        composeRule.setContent {
            CallShieldTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MobileNetworkRows(viewModel)
                }
            }
        }
    }

    private fun firstOf(
        actions: List<String>,
        pages: Set<String>,
    ): String? = SettingsPages.firstThatOpens(actions) { it.action in pages }?.action

    private fun resolves(action: String) {
        shadowOf(context.packageManager).addResolveInfoForIntent(
            Intent(action),
            ResolveInfo().apply {
                isDefault = true
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.android.settings"
                        name = "com.android.settings.SubSettings"
                        applicationInfo = ApplicationInfo().apply { packageName = "com.android.settings" }
                    }
            },
        )
    }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The call didn't finish")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val NEEDS_PHONE = "Needs the Phone permission, which CallShield doesn't have yet."
        const val NEEDS_SMS = "Needs the SMS permission, which CallShield doesn't have yet."
        const val ANDROID_16 = "Mobile network security > Network notifications"
    }
}
