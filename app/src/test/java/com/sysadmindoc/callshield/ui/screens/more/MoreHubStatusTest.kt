package com.sysadmindoc.callshield.ui.screens.more

import android.app.Application
import android.app.role.RoleManager
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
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

/** More said calls and texts were protected while Home said setup was needed. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class MoreHubStatusTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val roles = context.getSystemService(RoleManager::class.java)
    private val owner = Owner()
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
        val adapter = SpamRepositoryAdapter(fixture.repository)
        val viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                CallShieldTheme { MoreHub(viewModel = viewModel, onStats = {}, onSettings = {}, onChangelog = {}, onTest = {}) }
            }
        }
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `the status is setup needed until the role and the permissions are there`() {
        assertStatus(R.string.dashboard_setup_needed)

        val missing = CallShieldPermissions.missingEnabledProtectionPermissions(context, true, true)
        shadowOf(context as Application).grantPermissions(*missing.toTypedArray())
        comeBack()
        assertStatus(R.string.dashboard_setup_needed)

        shadowOf(roles).addAvailableRole(RoleManager.ROLE_CALL_SCREENING)
        shadowOf(roles).addHeldRole(RoleManager.ROLE_CALL_SCREENING)
        comeBack()
        assertStatus(R.string.more_snapshot_calls_texts)

        shadowOf(roles).removeHeldRole(RoleManager.ROLE_CALL_SCREENING)
        comeBack()
        assertStatus(R.string.dashboard_setup_needed)
    }

    /** Android's settings were on top, and the user came back. */
    private fun comeBack() {
        composeRule.runOnIdle {
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.waitForIdle()
    }

    private fun assertStatus(expected: Int) {
        val shown = listOf(R.string.dashboard_setup_needed, R.string.more_snapshot_calls_texts).filter { count(context.getString(it)) > 0 }
        assertEquals(listOf(context.getString(expected)), shown.map(context::getString))
    }

    private fun count(text: String): Int = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }

        override val lifecycle: Lifecycle get() = registry
    }
}
