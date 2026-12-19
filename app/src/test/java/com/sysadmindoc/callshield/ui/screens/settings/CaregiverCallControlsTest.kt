package com.sysadmindoc.callshield.ui.screens.settings

import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.Process
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import org.robolectric.shadows.ShadowSettings

/**
 * The Caregiver card's call controls: how the limit counts (#53, #59), the
 * ring timeout for placed calls (#53), the access both need, the note that
 * offers the warning card (#60) and the fake-caller warning (#53).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class CaregiverCallControlsTest {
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
        ShadowSettings.setCanDrawOverlays(false)
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `without call control the limit says a placed call counts from dialing and shows the command`() {
        callControl(granted = false)
        await { fixture.repository.setCallTimeLimitEnabled(true) }
        show()

        waitForText(R.string.settings_call_time_limit_counts_from_dialing)
        assertEquals(0, texts(R.string.settings_call_time_limit_counts_from_answer))
        assertEquals(1, count(CALL_CONTROL_ACCESS_TAG))
    }

    @Test
    fun `with call control every call counts from the answer`() {
        callControl(granted = true)
        await { fixture.repository.setCallTimeLimitEnabled(true) }
        show()

        waitForText(R.string.settings_call_time_limit_counts_from_answer)
        assertEquals(0, texts(R.string.settings_call_time_limit_counts_from_dialing))
        assertEquals(0, count(CALL_CONTROL_ACCESS_TAG))
    }

    @Test
    fun `call control isn't asked for while nothing needs it`() {
        callControl(granted = false)
        show()

        composeRule.waitForIdle()
        assertEquals(0, count(CALL_CONTROL_ACCESS_TAG))
    }

    @Test
    fun `the ring timeout starts off and turning it on rings for up to 25 seconds`() {
        callControl(granted = true)
        show()

        composeRule
            .onNodeWithTag(OUTGOING_RING_TIMEOUT_TAG)
            .performScrollTo()
            .assertIsOff()
            .performClick()

        waitForText(R.string.settings_outgoing_ring_timeout_after)
        assertEquals(1, composeRule.onAllNodes(hasText("25 seconds")).fetchSemanticsNodes().size)
        val saved = await { fixture.repository.callTimeLimitSettings.first() }
        assertTrue(saved.ringTimeout)
        assertEquals(25, saved.ringTimeoutSeconds)
        assertEquals("the limit itself stays off", false, saved.enabled)
    }

    @Test
    fun `the ring timeout without call control shows the command it needs`() {
        callControl(granted = false)
        await { fixture.repository.setOutgoingRingTimeout(true) }
        show()

        composeRule.waitUntil(TIMEOUT_MS) { count(CALL_CONTROL_ACCESS_TAG) == 1 }
        assertEquals(0, texts(R.string.settings_call_time_limit_counts_from_dialing))
    }

    @Test
    fun `the ring timeout's steps stay between 10 and 60 seconds`() {
        callControl(granted = true)
        await { fixture.repository.setOutgoingRingTimeout(true) }
        await { fixture.repository.setOutgoingRingTimeoutSeconds(90) }
        assertEquals(60, await { fixture.repository.callTimeLimitSettings.first() }.ringTimeoutSeconds)
        await { fixture.repository.setOutgoingRingTimeoutSeconds(3) }
        assertEquals(10, await { fixture.repository.callTimeLimitSettings.first() }.ringTimeoutSeconds)
    }

    @Test
    fun `without overlay access the limit offers the big warning card and opens Android's screen for it`() {
        ShadowSettings.setCanDrawOverlays(false)
        await { fixture.repository.setCallTimeLimitEnabled(true) }
        show()

        waitForText(R.string.settings_call_time_limit_card_note)
        composeRule
            .onNode(hasText(context.getString(R.string.settings_call_time_limit_card_note)))
            .performScrollTo()
            .performClick()

        val started = shadowOf(context as Application).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, started.action)
        assertEquals("package:${context.packageName}", started.dataString)
    }

    @Test
    fun `with overlay access the card note stays away`() {
        ShadowSettings.setCanDrawOverlays(true)
        await { fixture.repository.setCallTimeLimitEnabled(true) }
        show()

        waitForText(R.string.settings_hang_up_delay)
        assertEquals(0, texts(R.string.settings_call_time_limit_card_note))
    }

    @Test
    fun `the trusted person comes with a warning that a caller's number and voice can be faked`() {
        show()
        composeRule.waitForIdle()
        assertEquals(0, texts(R.string.caregiver_fake_caller_warning))

        await { fixture.repository.setCallTimeLimitEnabled(true) }

        waitForText(R.string.caregiver_fake_caller_warning)
        val person = composeRule.onNode(hasTestTag(TRUSTED_PERSON_ROW_TAG)).fetchSemanticsNode().boundsInRoot
        val warning = composeRule.onNode(hasText(context.getString(R.string.caregiver_fake_caller_warning))).fetchSemanticsNode().boundsInRoot
        assertTrue("right under the trusted person", warning.top >= person.bottom && warning.top - person.bottom < 50f)
    }

    private fun callControl(granted: Boolean) {
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            "android:manage_ongoing_calls",
            Process.myUid(),
            context.packageName,
            if (granted) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED,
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

    private fun waitForText(res: Int) {
        composeRule.waitUntil(TIMEOUT_MS) { texts(res) > 0 }
    }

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
        const val TIMEOUT_MS = 20_000L
    }
}
