package com.sysadmindoc.callshield.ui.screens.lookup

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A text shared to CallShield lands in Lookup's message field and is checked without another tap. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LookupSharedTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `a shared scam text shows its verdict right away`() {
        val adapter = SpamRepositoryAdapter(fixture.repository)
        val viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        composeRule.setContent { CallShieldTheme { LookupScreen(viewModel) } }

        viewModel.openSharedMessage(SCAM)

        val verdict = context.getString(R.string.lookup_message_spam_title)
        composeRule.waitUntil(10_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithText(verdict).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(SCAM).assertExists()
        assertFalse(viewModel.sharedMessageWaiting.value)
    }

    private companion object {
        const val SCAM = "URGENT: your bank account is suspended. Verify now at http://secure-bank-login.xyz/verify or you will be arrested"
    }
}
