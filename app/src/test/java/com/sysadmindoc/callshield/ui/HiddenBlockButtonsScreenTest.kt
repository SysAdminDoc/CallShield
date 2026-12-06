package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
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
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.screens.details.NumberDetailScreen
import com.sysadmindoc.callshield.ui.screens.lookup.LookupScreen
import com.sysadmindoc.callshield.ui.screens.main.BlockedLogScreen
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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

/**
 * #55: with Senior care's Hide block buttons on, the number's screen, Lookup
 * and the Blocked log leave out their Block actions until Show block buttons
 * is tapped. Unblock and Not spam stay where they were.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class HiddenBlockButtonsScreenTest {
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
        SpamRepository.replaceInstanceForTests(fixture.repository)
        await {
            fixture.repository.setSeniorCareEnabled(true)
            fixture.repository.updateSeniorCare { it.copy(hideBlockButtons = true) }
        }
        reviveAndroidUiDispatcher()
    }

    @After
    fun tearDown() {
        SpamRepository.replaceInstanceForTests(null)
        if (::viewModel.isInitialized) ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `the number's screen hides Block and the area code block until asked`() {
        showDetail()

        assertEquals(0, clickable("Block"))
        assertEquals(0, clickable(AREA_CODE_BLOCK, substring = true))
        assertTrue(clickable("Not spam") > 0)
        composeRule.onNode(hasText(SHOW) and hasClickAction()).performScrollTo().performClick()

        awaitClickable("Block")
        assertTrue(clickable(AREA_CODE_BLOCK, substring = true) > 0)
    }

    @Test
    fun `a number already blocked keeps its Unblock and can still show the area code block`() {
        await { fixture.repository.blockNumber(NUMBER) }

        showDetail(waitFor = "Unblock")

        assertTrue(clickable("Unblock") > 0)
        assertEquals(0, clickable(AREA_CODE_BLOCK, substring = true))
        composeRule.onNode(hasText(SHOW) and hasClickAction()).performScrollTo().performClick()

        awaitClickable(AREA_CODE_BLOCK, substring = true)
    }

    @Test
    fun `Lookup hides Block this number until asked`() {
        lookUp()

        assertEquals(0, clickable("Block this number"))
        assertEquals(0, clickable(AREA_CODE_BLOCK, substring = true))
        composeRule.onNode(hasText(SHOW) and hasClickAction()).performScrollTo().performClick()

        awaitClickable("Block this number")
    }

    @Test
    fun `Lookup on a flagged number keeps This is not spam and hides Block`() {
        await { fixture.dao.insertNumber(SpamNumber(number = NUMBER, type = "robocall", source = "github")) }

        lookUp(waitFor = "This is not spam")

        assertEquals(0, clickable("Block"))
        composeRule.onNode(hasText(SHOW) and hasClickAction()).performScrollTo().performClick()
        awaitClickable("Block")
    }

    @Test
    fun `a Blocked log row offers Delete but not Block to TalkBack or a swipe`() {
        await { fixture.dao.insertBlockedCall(BlockedCall(number = NUMBER, timestamp = 1_000L)) }
        viewModel = newViewModel()
        composeRule.setContent { CallShieldTheme { BlockedLogScreen(viewModel) } }
        awaitText(PhoneFormatter.formatIsolated(NUMBER))
        // The Senior care setting arrives from the store on its own schedule.
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            viewModel.seniorCare.value.hidesBlockButtons
        }
        composeRule.waitForIdle()

        val labels =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
                .fetchSemanticsNodes()
                .flatMap { node -> node.config[SemanticsActions.CustomActions].map { it.label } }
        assertTrue(labels.toString(), context.getString(R.string.blocked_log_action_delete) in labels)
        assertTrue(labels.toString(), context.getString(R.string.blocked_log_action_block) !in labels)
    }

    private fun showDetail(waitFor: String = "No risk detected") {
        viewModel = newViewModel()
        composeRule.setContent { CallShieldTheme { NumberDetailScreen(NUMBER, viewModel, onBack = {}) } }
        awaitText(waitFor)
        // The Senior care setting arrives from the store after the first frame.
        awaitText(SHOW)
    }

    private fun lookUp(waitFor: String = "Report") {
        viewModel = newViewModel()
        composeRule.setContent { CallShieldTheme { LookupScreen(viewModel) } }
        composeRule.onNode(hasSetTextAction()).performTextInput(NUMBER)
        composeRule.onNodeWithText("Check number").performClick()
        awaitClickable(waitFor)
        awaitText(SHOW)
    }

    private fun newViewModel(): MainViewModel {
        val adapter = SpamRepositoryAdapter(fixture.repository)
        return MainViewModel(
            appContext = context,
            repo = fixture.repository,
            syncDatabase = SyncDatabaseUseCase(adapter),
            manageBlocklist = ManageBlocklistUseCase(adapter),
            exportLogs = ExportLogsUseCase(context),
        ).also { shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun clickable(
        text: String,
        substring: Boolean = false,
    ): Int = composeRule.onAllNodes(hasText(text, substring = substring) and hasClickAction()).fetchSemanticsNodes().size

    private fun awaitClickable(
        text: String,
        substring: Boolean = false,
    ) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            clickable(text, substring) > 0
        }
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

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
        const val NUMBER = "+12129460193"
        const val SHOW = "Show block buttons"
        const val AREA_CODE_BLOCK = "Block all"
        const val TIMEOUT_MS = 20_000L
    }
}
