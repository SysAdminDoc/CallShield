package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.TrustedPerson
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.PhoneFormatter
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #80: turning on the emergency contacts on the lock screen, picking them, and what's still missing for them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class LockScreenCallControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel
    private var notificationsAsked = 0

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
    fun `it starts off, and turning it on asks for the first person right away`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.CALL_PHONE)
        show()
        assertEquals(0, count(LOCK_SCREEN_CALL_PERSON_TAG + 0))

        composeRule
            .onNodeWithTag(LOCK_SCREEN_CALL_TOGGLE_TAG)
            .performScrollTo()
            .assertIsOff()
            .performClick()

        composeRule.waitUntil(TIMEOUT_MS) { count(TRUSTED_PERSON_NAME_TAG) == 1 }
        assertTrue(texts(R.string.settings_lock_screen_call_person_desc) == 1)
        composeRule.onNodeWithTag(TRUSTED_PERSON_NAME_TAG).performTextInput("Ann")
        composeRule.onNodeWithTag(TRUSTED_PERSON_NUMBER_TAG).performTextInput("555 123 4567")
        composeRule.onNode(hasText(context.getString(R.string.settings_save))).performScrollTo().performClick()

        composeRule.waitUntil(TIMEOUT_MS) { saved().people == listOf(TrustedPerson("Ann", "5551234567")) }
        assertTrue(saved().enabled)
        composeRule.waitUntil(TIMEOUT_MS) { count(LOCK_SCREEN_CALL_PERSON_TAG + 1) == 1 }
        assertEquals("nothing is missing", 0, texts(R.string.settings_lock_screen_call_permission))
    }

    @Test
    fun `911 is refused with what calls it, and nothing is saved`() {
        show()
        composeRule.onNodeWithTag(LOCK_SCREEN_CALL_TOGGLE_TAG).performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { count(TRUSTED_PERSON_NUMBER_TAG) == 1 }
        composeRule.onNodeWithTag(TRUSTED_PERSON_NUMBER_TAG).performTextInput("911")

        val note = context.getString(R.string.lock_screen_call_emergency_number, PhoneFormatter.formatIsolated("911"))
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasText(note, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        composeRule
            .onNode(hasText(context.getString(R.string.settings_save)))
            .performScrollTo()
            .assertIsNotEnabled()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<TrustedPerson>(), saved().people)
    }

    @Test
    fun `two people are the most, and a removed one comes back with Undo`() {
        await { fixture.repository.updateLockScreenCall { LockScreenCallSettings(enabled = true, people = listOf(ANN, BEN)) } }
        show()
        composeRule.waitUntil(TIMEOUT_MS) { count(LOCK_SCREEN_CALL_PERSON_TAG + 1) == 1 }
        assertEquals(0, count(LOCK_SCREEN_CALL_PERSON_TAG + 2))

        composeRule.onNodeWithTag(LOCK_SCREEN_CALL_PERSON_TAG + 0).performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { texts(R.string.keyword_preset_remove) == 1 }
        composeRule.onNode(hasText(context.getString(R.string.keyword_preset_remove))).performScrollTo().performClick()

        composeRule.waitUntil(TIMEOUT_MS) { saved().people == listOf(BEN) }
        composeRule.waitUntil(TIMEOUT_MS) { texts(R.string.lock_screen_call_removed) == 1 }
        composeRule.onNode(hasText(context.getString(R.string.profile_undo))).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { saved().people == listOf(ANN, BEN) }
    }

    @Test
    fun `while it's on it says what Android still keeps from it`() {
        await { fixture.repository.updateLockScreenCall { LockScreenCallSettings(enabled = true, people = listOf(ANN)) } }
        show(notifications = false)

        composeRule.waitUntil(TIMEOUT_MS) { texts(R.string.settings_lock_screen_call_permission) == 1 }
        composeRule
            .onNode(hasText(context.getString(R.string.settings_lock_screen_call_notifications)))
            .performScrollTo()
            .performClick()
        assertEquals(1, notificationsAsked)
    }

    @Test
    fun `while it's off nothing is asked for`() {
        show(notifications = false)

        composeRule.waitForIdle()
        assertEquals(0, texts(R.string.settings_lock_screen_call_permission))
        assertEquals(0, texts(R.string.settings_lock_screen_call_notifications))
    }

    private fun show(notifications: Boolean = true) {
        composeRule.setContent {
            CallShieldTheme {
                val snackbar = remember { SnackbarHostState() }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LockScreenCallControls(viewModel, notifications, { notificationsAsked++ }, snackbar)
                    SnackbarHost(snackbar)
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MS) { count(LOCK_SCREEN_CALL_TOGGLE_TAG) == 1 }
    }

    private fun saved(): LockScreenCallSettings = await { fixture.repository.lockScreenCall.first() }

    private fun texts(res: Int): Int = composeRule.onAllNodes(hasText(context.getString(res))).fetchSemanticsNodes().size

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
        val ANN = TrustedPerson("Ann", "+15551234567")
        val BEN = TrustedPerson("Ben", "5559876543")
        const val TIMEOUT_MS = 20_000L
    }
}
