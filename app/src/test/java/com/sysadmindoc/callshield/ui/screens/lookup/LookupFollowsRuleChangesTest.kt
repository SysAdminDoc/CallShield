package com.sysadmindoc.callshield.ui.screens.lookup

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeOutcome
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeResult
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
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
 * Lookup's card kept the verdict from before a rule changed under it. A number
 * blocked from the card went on reading "No risk detected" beside Block this
 * number until Check number was pressed again. Only the network is faked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class LookupFollowsRuleChangesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val number = "+12129460191"
    private val originalTransport = CommunityContributor.transport
    private val originalRepository = CommunityContributor.repositoryFor
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        CommunityContributor.repositoryFor = { fixture.repository }
        CommunityContributor.transport = {
            ContributeResult(true, ContributeOutcome.REPORTED_SPAM.name, ContributeOutcome.REPORTED_SPAM)
        }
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
        composeRule.setContent { CallShieldTheme { LookupScreen(viewModel) } }
    }

    @After
    fun tearDown() {
        CommunityContributor.transport = originalTransport
        CommunityContributor.repositoryFor = originalRepository
        SpamRepository.replaceInstanceForTests(null)
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `blocking from the card shows the block without another check`() {
        lookUp()

        tap("Block this number")

        awaitButton("Remove my rule")
        assertEquals(
            true,
            viewModel.lookupOutcome.value
                ?.result
                ?.isSpam,
        )
        assertEquals(0, composeRule.onAllNodes(hasText("No risk detected")).fetchSemanticsNodes().size)
    }

    @Test
    fun `removing the rule from the card clears the verdict again`() {
        lookUp()
        tap("Block this number")
        awaitButton("Remove my rule")

        tap("Remove my rule")

        awaitButton("Block this number")
        assertEquals(
            false,
            viewModel.lookupOutcome.value
                ?.result
                ?.isSpam,
        )
        // Nothing called, so the card can't say a call got through.
        assertEquals(0, composeRule.onAllNodes(hasText(context.getString(R.string.reasoning_allowed_headline))).fetchSemanticsNodes().size)
    }

    @Test
    fun `a block made away from the card reaches it too`() {
        lookUp()

        runBlocking { fixture.repository.blockNumber(number, "spam", "") }

        awaitButton("Remove my rule")
    }

    /** A check that wrote to a list it watches would run again for ever. */
    @Test
    fun `the card comes to rest after a change`() {
        lookUp()
        tap("Block this number")
        awaitButton("Remove my rule")

        var last = viewModel.lookupOutcome.value
        var unchanged = 0
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
            val now = viewModel.lookupOutcome.value
            if (now === last) {
                unchanged++
            } else {
                unchanged = 0
                last = now
            }
            unchanged >= 20
        }
    }

    private fun lookUp() {
        composeRule.onNode(hasSetTextAction()).performTextInput(number)
        composeRule.onNodeWithText("Check number").performClick()
        awaitButton("Block this number")
    }

    private fun tap(label: String) {
        composeRule.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
    }

    // The check runs on the IO dispatcher, which waitForIdle doesn't wait for.
    private fun awaitButton(label: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
