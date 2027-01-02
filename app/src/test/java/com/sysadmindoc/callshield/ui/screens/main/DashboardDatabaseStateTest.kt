package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import android.app.role.RoleManager
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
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
 * Home took a database count it hadn't read yet for an empty database, so every
 * start said "Setup needed" for a moment, and so did the first minute after
 * setup, while the database was still on its way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class DashboardDatabaseStateTest {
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
        val needed = CallShieldPermissions.missingEnabledProtectionPermissions(context, callsEnabled = true, smsEnabled = true)
        shadowOf(context as Application).grantPermissions(*needed.toTypedArray())
        with(shadowOf(context.getSystemService(RoleManager::class.java))) {
            addAvailableRole(RoleManager.ROLE_CALL_SCREENING)
            addHeldRole(RoleManager.ROLE_CALL_SCREENING)
        }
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
    fun `a count that isn't read yet doesn't ask for setup`() {
        // Never started, so Home keeps what it starts with, as on the first frame.
        val notStarted = NotStartedOwner()
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides notStarted) {
                CallShieldTheme { DashboardScreen(viewModel) }
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, shown(R.string.dashboard_setup_needed))
        assertEquals(0, shown(R.string.dashboard_database_waiting))
        assertEquals("calls and texts have what they need", 0, shown(R.string.dashboard_status_needed))
    }

    @Test
    fun `an empty database is waited for, and isn't unfinished setup`() {
        composeRule.setContent { CallShieldTheme { DashboardScreen(viewModel) } }

        composeRule.waitUntil(TIMEOUT_MS) { shown(R.string.dashboard_database_waiting) == 1 }
        assertEquals(1, shown(R.string.dashboard_database_waiting_hint))
        assertEquals(0, shown(R.string.dashboard_setup_needed))
        assertEquals(0, shown(R.string.dashboard_finish_setup_hint))
        assertEquals(0, shown(R.string.dashboard_status_needed))
    }

    @Test
    fun `TalkBack speaks a sync's result as it appears`() {
        composeRule.setContent { CallShieldTheme { DashboardScreen(viewModel) } }
        val spoken = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        assertEquals(0, composeRule.onAllNodes(spoken).fetchSemanticsNodes().size)

        // Unit tests reach no server, so this one ends in an error.
        viewModel.sync()

        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodes(spoken).fetchSemanticsNodes().size == 1
        }
    }

    private fun shown(text: Int): Int = composeRule.onAllNodes(hasText(context.getString(text))).fetchSemanticsNodes().size

    private class NotStartedOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.CREATED }

        override val lifecycle: Lifecycle get() = registry
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
