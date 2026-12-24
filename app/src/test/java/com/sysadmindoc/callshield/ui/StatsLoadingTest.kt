package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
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
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.screens.main.BlockedLogScreen
import com.sysadmindoc.callshield.ui.screens.stats.StatsScreen
import com.sysadmindoc.callshield.ui.screens.stats.StatsView
import com.sysadmindoc.callshield.ui.screens.stats.THIRTY_DAY_CARD_TAG
import com.sysadmindoc.callshield.ui.screens.stats.statsView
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
 * Insights counts the log before it can say anything about it. Until that first
 * count is in, it shows a progress indicator, not "No data yet".
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class StatsLoadingTest {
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
        runBlocking { fixture.repository.setOnboardingDone(true) }
        val adapter = SpamRepositoryAdapter(fixture.repository)
        viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        // The log pages through AndroidUiDispatcher.Main, which an earlier test can leave stuck.
        reviveAndroidUiDispatcher()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        SpamRepository.replaceInstanceForTests(null)
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `the first count decides between no data and the stats, and a spinner shows until then`() {
        showBeforeAnyCount({ StatsScreen(viewModel) }) {
            assertEquals("no data claimed before the count", 0, count(noData))
            assertEquals(1, count(spinner))
            assertEquals(0, count(stats))
        }

        await { count(noData) == 1 }
        assertEquals(0, count(spinner))

        logOneCall()
        await { count(stats) == 1 }
        assertEquals(0, count(noData))
        assertEquals(0, count(spinner))
    }

    @Test
    fun `a log that already has calls goes from the spinner straight to the stats`() {
        logOneCall()
        showBeforeAnyCount({ StatsScreen(viewModel) }) {
            assertEquals("no data claimed before the count", 0, count(noData))
            assertEquals(1, count(spinner))
        }

        await { count(stats) == 1 }
        assertEquals(0, count(noData))
        assertEquals(0, count(spinner))
    }

    /** Another screen may have counted the log already. The stats still wait for their own counts, or they read 0 for a moment. */
    @Test
    fun `a log counted elsewhere still waits for the stats' own counts`() {
        assertEquals(StatsView.LOADING, statsView(4, listOf(2, null, emptyList<Any>())))
        assertEquals(StatsView.STATS, statsView(4, listOf(2, 2, emptyList<Any>())))
        assertEquals("an empty log needs no other count", StatsView.NO_DATA, statsView(0, listOf(null)))
        assertEquals(StatsView.LOADING, statsView(null, listOf(2)))
    }

    /** The Blocked log reads the same count to tell an empty log from a filter that matches nothing. */
    @Test
    fun `an empty Blocked log never blames the filter while its count loads`() {
        val filterMatchesNothing = hasText(context.getString(R.string.blocked_log_empty_filter_title))
        showBeforeAnyCount({ BlockedLogScreen(viewModel) }) {
            assertEquals(1, count(spinner))
            assertEquals(0, count(filterMatchesNothing))
        }

        await {
            assertEquals(0, count(filterMatchesNothing))
            count(hasText(context.getString(R.string.blocked_log_empty_all_title))) == 1
        }
        assertEquals(1, count(hasText(context.getString(R.string.blocked_log_filter_all, 0))))
    }

    /** Shows [screen] while an open transaction keeps every query waiting, runs [check], then lets the queries go. */
    private fun showBeforeAnyCount(
        screen: @Composable () -> Unit,
        check: () -> Unit,
    ) {
        val database = fixture.sqlite
        database.beginTransaction()
        try {
            composeRule.setContent { CallShieldTheme { screen() } }
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            check()
        } finally {
            database.endTransaction()
        }
    }

    private fun logOneCall() {
        val call =
            BlockedCall(
                number = "+12129460101",
                timestamp = System.currentTimeMillis(),
                matchReason = BlockReasonCode.DATABASE.wireValue,
                reasonCode = BlockReasonCode.DATABASE,
            )
        runBlocking { fixture.dao.insertBlockedCall(call) }
    }

    private val noData = hasText(context.getString(R.string.stats_no_data))
    private val stats = hasTestTag(THIRTY_DAY_CARD_TAG)
    private val spinner =
        SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)

    private fun count(matcher: SemanticsMatcher): Int = composeRule.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun await(condition: () -> Boolean) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
