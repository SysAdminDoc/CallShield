package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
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
import com.sysadmindoc.callshield.ui.screens.main.EngineToggles
import com.sysadmindoc.callshield.ui.screens.main.protectionPaths
import com.sysadmindoc.callshield.ui.screens.main.runnableEngineCount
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
 * #67: Android 10 hands apps no carrier verdict, so the STIR/SHAKEN switches
 * there read off and locked with a note, and Home doesn't count the engine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29], qualifiers = "en-rUS-w411dp-h891dp")
class StirBelowAndroid11Test {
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
    fun `Home doesn't count caller ID verification on Android 10`() {
        val allOn =
            EngineToggles(
                stirShaken = true,
                heuristics = true,
                smsContent = true,
                neighborSpoof = true,
                mlScorer = true,
                rcsFilter = true,
                freqEscalation = true,
            )
        val everyPath =
            protectionPaths(
                blockCallsEnabled = true,
                callScreenerReady = true,
                blockSmsEnabled = true,
                smsPermissionsReady = true,
                rcsFilter = true,
                notificationAccessGranted = true,
            )

        assertEquals(7, runnableEngineCount(allOn, everyPath, true))
    }

    @Test
    fun `every STIR-SHAKEN switch reads off and locked with a note on Android 10`() {
        composeRule.setContent {
            CallShieldTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { DetectionSettings(viewModel) }
            }
        }
        val stirTitle = context.getString(R.string.settings_stir_shaken)
        val trustedTitle = context.getString(R.string.settings_stir_trusted_allow)
        val contactWarningTitle = context.getString(R.string.settings_contact_verify_warning)
        try {
            composeRule.waitUntil(WAIT_MS) { count(stirTitle) > 0 }
        } catch (_: ComposeTimeoutException) {
            // assertIsOff below names what's missing.
        }

        for (title in listOf(stirTitle, trustedTitle, contactWarningTitle)) {
            composeRule
                .onNode(hasText(title) and isToggleable())
                .assertIsOff()
                .assertIsNotEnabled()
        }
        assertEquals(
            3,
            composeRule
                .onAllNodes(hasText("Needs Android 11 or later, so it's off on this phone.", substring = true))
                .fetchSemanticsNodes()
                .size,
        )
    }

    private fun count(title: String): Int = composeRule.onAllNodes(hasText(title) and isToggleable()).fetchSemanticsNodes().size

    private companion object {
        const val WAIT_MS = 20_000L
    }
}
