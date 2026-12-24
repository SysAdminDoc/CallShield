package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Companion.SECOND_SIM
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.screens.main.BlockedLogScreen
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Blocked log names the SIM a call came in on, on a phone with more than one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class BlockedLogSimTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val now = System.currentTimeMillis()

    // The log's list pages through AndroidUiDispatcher.Main, which an earlier test can leave stuck.
    @Before
    fun setUp() = reviveAndroidUiDispatcher()

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a blocked call on the second SIM shows that SIM`() {
        val phone = PhoneCallLogWithSims.install(context)
        phone.rows = listOf(PhoneCallLogWithSims.Row(CALLER, now - 1_000L, "2"))
        log(simLabel = null)

        show()

        awaitText(SECOND_SIM)
    }

    @Test
    fun `a phone with one SIM shows no SIM`() {
        PhoneCallLogWithSims.install(context, sims = 1)
        log(simLabel = SECOND_SIM)

        show()

        awaitText(PhoneFormatter.formatIsolated(CALLER))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(SECOND_SIM).assertDoesNotExist()
    }

    private fun log(simLabel: String?) =
        runBlocking {
            fixture.dao.insertBlockedCall(BlockedCall(number = CALLER, timestamp = now, matchReason = "user_blocklist", simLabel = simLabel))
        }

    private fun show() {
        val adapter = SpamRepositoryAdapter(fixture.repository)
        val viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        composeRule.setContent { CallShieldTheme { BlockedLogScreen(viewModel) } }
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val CALLER = "+12125550111"
        const val TIMEOUT_MS = 5_000L
    }
}
