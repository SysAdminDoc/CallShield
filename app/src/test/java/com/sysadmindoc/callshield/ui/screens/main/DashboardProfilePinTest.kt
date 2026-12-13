package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.PIN_ENTRY_FIELD_TAG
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

/**
 * #66: a profile that turns protection down asks for the Settings PIN. Home
 * judged that against the switches it had on screen, which start out as the
 * Recommended defaults until the saved ones load, so a quick tap could lower
 * protection without the PIN.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class DashboardProfilePinTest {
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
        SpamRepository.replaceInstanceForTests(null)
        fixture.close()
    }

    @Test
    fun `leaving Strict asks for the PIN even before the saved switches show`() {
        await { BlockingProfiles.apply(context, BlockingProfiles.Profile.MAX) }
        await { fixture.repository.setSettingsPin("2468") }
        // Never started, so Home keeps the switches it starts with: the Recommended defaults.
        val notStarted = NotStartedOwner()
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides notStarted) {
                CallShieldTheme { DashboardScreen(viewModel) }
            }
        }

        composeRule
            .onNode(profileChip(context.getString(BlockingProfiles.Profile.WORK.labelRes)))
            .performScrollTo()
            .performClick()

        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (count(PIN_ENTRY_FIELD_TAG) == 0 && savedSettings() == BlockingProfiles.Profile.MAX.settings) {
            if (System.currentTimeMillis() >= deadline) break
            composeRule.waitForIdle()
            Thread.sleep(20)
        }
        assertEquals("Strict stays until the PIN is typed", BlockingProfiles.Profile.MAX.settings, savedSettings())
        assertEquals("the PIN is asked for", 1, count(PIN_ENTRY_FIELD_TAG))
    }

    @Test
    fun `a level that only turns protection up goes ahead without the PIN`() {
        await { fixture.repository.setSettingsPin("2468") }
        composeRule.setContent { CallShieldTheme { DashboardScreen(viewModel) } }

        composeRule
            .onNode(profileChip(context.getString(BlockingProfiles.Profile.MAX.labelRes)))
            .performScrollTo()
            .performClick()

        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (savedSettings() != BlockingProfiles.Profile.MAX.settings) {
            check(System.currentTimeMillis() < deadline) { "Strict never applied" }
            composeRule.waitForIdle()
            Thread.sleep(20)
        }
        assertEquals(0, count(PIN_ENTRY_FIELD_TAG))
    }

    @Test
    fun `with a PIN set the levels say lowering protection asks for it`() {
        val note = context.getString(R.string.dashboard_profile_pin_note)
        composeRule.setContent { CallShieldTheme { DashboardScreen(viewModel) } }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodes(hasText(note)).fetchSemanticsNodes().size)

        await { fixture.repository.setSettingsPin("2468") }

        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasText(note)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun profileChip(label: String): SemanticsMatcher = hasText(label) and hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    private fun count(tag: String): Int = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun savedSettings(): BlockingProfiles.Settings =
        await {
            val repo = fixture.repository
            BlockingProfiles.Settings(
                blockCalls = repo.blockCallsEnabled.first(),
                analyzeSms = repo.blockSmsEnabled.first(),
                blockHidden = repo.blockUnknownEnabled.first(),
                aggressive = repo.aggressiveModeEnabled.first(),
                quietHours = repo.timeBlockEnabled.first(),
                contactsOnly = repo.contactsOnlyEnabled.first(),
            )
        }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The settings store didn't answer")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private class NotStartedOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.CREATED }

        override val lifecycle: Lifecycle get() = registry
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
