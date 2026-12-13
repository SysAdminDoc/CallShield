package com.sysadmindoc.callshield.ui.screens.settings

import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.Process
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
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

/** The Caregiver card's call controls: how the limit counts (#53, #59) and the access it needs. */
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
