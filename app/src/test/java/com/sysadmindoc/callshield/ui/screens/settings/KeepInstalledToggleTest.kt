package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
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
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.CallShieldDeviceAdmin
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.PIN_ENTRY_FIELD_TAG
import com.sysadmindoc.callshield.ui.PIN_ENTRY_SUBMIT_TAG
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #53: Keep CallShield on the phone. Turning it on goes through Android's own
 * device admin screen; turning it off asks for the Settings PIN when one is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class KeepInstalledToggleTest {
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
    fun `turning it on opens Android's confirm screen for CallShield's admin`() {
        show()

        toggle().performScrollTo().assertIsOff().performClick()

        val started = shadowOf(context as Application).nextStartedActivity
        assertEquals(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN, started.action)
        assertEquals(
            CallShieldDeviceAdmin.component(context),
            started.getParcelableExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ComponentName::class.java),
        )
        assertFalse(CallShieldDeviceAdmin.isActive(context))
    }

    @Test
    fun `turning it off asks for the Settings PIN before the admin goes`() {
        shadowOf(context.getSystemService(DevicePolicyManager::class.java)).setActiveAdmin(CallShieldDeviceAdmin.component(context))
        await { fixture.repository.setSettingsPin("2468") }
        show()

        toggle().performScrollTo().assertIsOn().performClick()

        composeRule.waitUntil(TIMEOUT_MS) { count(PIN_ENTRY_FIELD_TAG) > 0 }
        assertTrue(CallShieldDeviceAdmin.isActive(context))
        enterPin("2468")
        composeRule.waitUntil(TIMEOUT_MS) { !CallShieldDeviceAdmin.isActive(context) }
        toggle().assertIsOff()
    }

    @Test
    fun `Android's turn-off page gets a warning to show`() {
        assertEquals(
            context.getString(R.string.device_admin_disable_warning),
            CallShieldDeviceAdmin().onDisableRequested(context, Intent()),
        )
    }

    private fun show() {
        composeRule.setContent {
            CallShieldTheme {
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
        composeRule.waitUntil(TIMEOUT_MS) { count(KEEP_INSTALLED_TOGGLE_TAG) > 0 }
    }

    private fun toggle() = composeRule.onNodeWithTag(KEEP_INSTALLED_TOGGLE_TAG)

    private fun enterPin(pin: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(PIN_ENTRY_FIELD_TAG) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(PIN_ENTRY_FIELD_TAG).performTextInput(pin)
        composeRule.onNodeWithTag(PIN_ENTRY_SUBMIT_TAG).performClick()
    }

    private fun count(tag: String): Int = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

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
        const val TIMEOUT_MS = 20_000L
    }
}
