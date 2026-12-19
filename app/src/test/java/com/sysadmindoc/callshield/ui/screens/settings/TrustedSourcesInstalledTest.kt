package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.NotificationScreeningSources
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
import org.robolectric.shadows.ShadowTelephony

/**
 * #63: an app that isn't on the phone can't post anything, so the source
 * sheets show it off and locked, and every count covers installed apps only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class TrustedSourcesInstalledTest {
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
        ShadowTelephony.ShadowSms.reset()
    }

    @Test
    fun `a trusted source that isn't installed reads off and locked`() {
        install(UBER)
        composeRule.setContent {
            CallShieldTheme { PushAlertSourcesSheet(disabledPackages = emptySet(), onToggle = { _, _ -> }, onReset = {}, onDismiss = {}) }
        }
        assertShows("1/1 installed sources active")

        val uber = hasText(UBER) and isToggleable()
        val lyft = hasText(LYFT) and isToggleable()
        list().performScrollToNode(uber)
        composeRule.onNode(uber).assertIsOn().assertIsEnabled()
        list().performScrollToNode(lyft)
        composeRule.onNode(lyft).assertIsOff().assertIsNotEnabled()
    }

    @Test
    fun `screened apps that aren't installed read off, locked and uncounted`() {
        install(WHATSAPP)
        var toggled: Pair<String, Boolean>? = null
        composeRule.setContent {
            CallShieldTheme {
                NotificationScreeningSourcesSheet(
                    enabledPackages = NotificationScreeningSources.defaultEnabledPackages,
                    onToggle = { packageName, enabled -> toggled = packageName to enabled },
                    onReset = {},
                    onDismiss = {},
                )
            }
        }
        // Google and Samsung Messages are on by default, but neither is here.
        assertShows("0 of 1 enabled")

        val googleMessages = hasTestTag("${NOTIFICATION_SCREENING_SOURCE_TAG_PREFIX}com.google.android.apps.messaging")
        list().performScrollToNode(googleMessages)
        composeRule
            .onNode(googleMessages)
            .assertIsOff()
            .assertIsNotEnabled()
            .performClick()
        composeRule.runOnIdle { assertEquals(null, toggled) }

        val whatsApp = hasTestTag("$NOTIFICATION_SCREENING_SOURCE_TAG_PREFIX$WHATSAPP")
        list().performScrollToNode(whatsApp)
        composeRule
            .onNode(whatsApp)
            .assertIsOff()
            .assertIsEnabled()
            .performClick()

        composeRule.runOnIdle { assertEquals(WHATSAPP to true, toggled) }
    }

    @Test
    fun `a meeting app picked before it was removed reads off`() {
        install(TEAMS)
        composeRule.setContent {
            CallShieldTheme { MeetingAppsSheet(selectedPackages = setOf(ZOOM, TEAMS), onToggle = { _, _ -> }, onDismiss = {}) }
        }
        val teams = hasTestTag("$MEETING_APP_TAG_PREFIX$TEAMS")
        val zoom = hasTestTag("$MEETING_APP_TAG_PREFIX$ZOOM")
        waitFor(teams)

        list().performScrollToNode(teams)
        composeRule.onNode(teams).assertIsOn().assertIsEnabled()
        list().performScrollToNode(zoom)
        composeRule.onNode(zoom).assertIsOff().assertIsNotEnabled()
    }

    @Test
    fun `the Settings counts cover only apps on the phone`() {
        // The phone's own texting app is AOSP Messages, as on Huawei and Xiaomi phones.
        install(UBER, AOSP_MESSAGES, WHATSAPP, TEAMS)
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(AOSP_MESSAGES)
        await {
            fixture.repository.setRcsFilter(true)
            fixture.repository.setPushAlert(true)
            fixture.repository.setMeetingMode(true)
            fixture.repository.setMeetingModeApp(ZOOM, true)
            fixture.repository.setMeetingModeApp(TEAMS, true)
        }
        composeRule.setContent {
            CallShieldTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DetectionSettings(viewModel)
                    MeetingModeSection(viewModel, notificationAccessGranted = true)
                }
            }
        }

        // Trusted sources: Uber and AOSP Messages are installed, both on.
        assertShows("2 of 2 enabled")
        // Screened apps: AOSP Messages (on, as the phone's texting app) and WhatsApp (off).
        assertShows("1 of 2 sources enabled")
        // Meeting apps: Zoom was picked but isn't installed.
        assertShows("1 app picked")
    }

    private fun install(vararg packages: String) {
        val packageManager = shadowOf(context.packageManager)
        for (packageName in packages) {
            packageManager.installPackage(
                PackageInfo().apply {
                    this.packageName = packageName
                    applicationInfo =
                        ApplicationInfo().apply {
                            this.packageName = packageName
                            nonLocalizedLabel = packageName
                        }
                },
            )
        }
    }

    private fun list() = composeRule.onNode(hasScrollToIndexAction())

    private fun waitFor(matcher: SemanticsMatcher) {
        try {
            composeRule.waitUntil(WAIT_MS) { composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (_: ComposeTimeoutException) {
            // The assertion that follows names what's missing.
        }
    }

    private fun assertShows(text: String) {
        waitFor(hasText(text))
        composeRule.onNode(hasText(text)).assertExists()
    }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + WAIT_MS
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
        const val WAIT_MS = 20_000L
        const val UBER = "com.ubercab"
        const val LYFT = "com.lyft.android"
        const val WHATSAPP = "com.whatsapp"
        const val AOSP_MESSAGES = "com.android.mms"
        const val TEAMS = "com.microsoft.teams"
        const val ZOOM = "us.zoom.videomeetings"
    }
}
