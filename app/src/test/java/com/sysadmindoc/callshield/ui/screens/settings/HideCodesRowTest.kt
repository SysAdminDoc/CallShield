package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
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

/** "Hide codes during calls" (#75): off until turned on, and it names whatever it still lacks. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class HideCodesRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val application = context as Application
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel
    private var notificationsAsked = 0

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
    fun `it's off by default and its switch saves the setting`() {
        show(access = false, notifications = false)
        assertEquals("nothing is missing while it's off", 0, count(R.string.settings_hide_codes_needs_access))

        composeRule
            .onNodeWithTag(SETTINGS_HIDE_CODES_TAG)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        waitUntilOn()

        composeRule.onNodeWithTag(SETTINGS_HIDE_CODES_TAG).assertIsOn()
        assertEquals(true, await { fixture.settingsStore.data.first()[SpamRepository.KEY_HIDE_CODES_DURING_CALLS] })
    }

    @Test
    fun `without notification access it says so and opens the page that grants it`() {
        turnOn()
        show(access = false, notifications = true)

        composeRule.onNodeWithText(context.getString(R.string.settings_hide_codes_needs_access)).assertExists()
        assertEquals(0, count(R.string.settings_hide_codes_needs_notifications))
        composeRule.onNodeWithText(context.getString(R.string.settings_access_grant)).performScrollTo().performClick()

        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, shadowOf(application).nextStartedActivity?.action)
    }

    @Test
    fun `without notifications it says why they matter and asks for them`() {
        turnOn()
        show(access = true, notifications = false)

        composeRule.onNodeWithText(context.getString(R.string.settings_hide_codes_needs_notifications)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.settings_access_grant)).performScrollTo().performClick()

        assertEquals(1, notificationsAsked)
    }

    @Test
    fun `the phone permission note goes once it's granted`() {
        turnOn()
        shadowOf(application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        show(access = true, notifications = true)

        assertEquals(0, count(R.string.settings_hide_codes_needs_phone))
        assertEquals(0, count(R.string.settings_hide_codes_needs_access))
        assertEquals(0, count(R.string.settings_hide_codes_needs_notifications))
    }

    @Test
    fun `without the phone permission it says phone calls don't count`() {
        turnOn()
        show(access = true, notifications = true)

        composeRule.onNodeWithText(context.getString(R.string.settings_hide_codes_needs_phone)).assertExists()
    }

    private fun turnOn() {
        await { fixture.repository.setHideCodesDuringCalls(true) }
    }

    private fun show(
        access: Boolean,
        notifications: Boolean,
    ) {
        val on = await { fixture.settingsStore.data.first()[SpamRepository.KEY_HIDE_CODES_DURING_CALLS] } == true
        composeRule.setContent {
            CallShieldTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    HideCodesRow(viewModel, access, notifications) { notificationsAsked++ }
                }
            }
        }
        if (on) waitUntilOn()
        composeRule.waitForIdle()
    }

    private fun waitUntilOn() =
        composeRule.waitUntil(TIMEOUT_MS) {
            // The save finishes on the main looper, which a wait without a Compose query never runs.
            shadowOf(Looper.getMainLooper()).idle()
            viewModel.hideCodesDuringCalls.value
        }

    private fun count(text: Int) = composeRule.onAllNodes(hasText(context.getString(text))).fetchSemanticsNodes().size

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
    }
}
