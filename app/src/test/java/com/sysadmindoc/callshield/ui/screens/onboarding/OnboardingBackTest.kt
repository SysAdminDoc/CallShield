package com.sysadmindoc.callshield.ui.screens.onboarding

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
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
import com.sysadmindoc.callshield.ui.CallShieldRoot
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.NAV_BAR_TAG
import com.sysadmindoc.callshield.ui.reviveAndroidUiDispatcher
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the system's Back does during setup, in the app's real root: on first
 * run it goes to the step before and leaves the app only from the first one,
 * and a "Run setup again" review closes from any step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class OnboardingBackTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel
    private lateinit var back: OnBackPressedDispatcher

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        shadowOf(context as Application).grantPermissions(*CallShieldPermissions.corePermissions.toTypedArray())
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
    fun `back on step 3 returns to step 2 with the access given there kept`() {
        showFirstRun()
        next()
        next()
        awaitStep(3)

        pressBack()

        awaitStep(2)
        assertShown(hasText(context.getString(R.string.onboarding_runtime_title)))
        assertShown(hasText(context.getString(R.string.onboarding_android_verified)))
        // Still granted, so the button moves on instead of asking again.
        next()
        awaitStep(3)
    }

    @Test
    fun `back walks from the last step to the first and keeps the level and Stay offline`() {
        showFirstRun()
        repeat(onboardingSteps.lastIndex) { next() }
        awaitStep(onboardingSteps.size)
        composeRule.onNodeWithTag(ONBOARDING_PROFILE_STRICT_TAG).performScrollTo().performClick()
        await { count(hasTestTag(ONBOARDING_PROFILE_STRICT_TAG) and isSelected()) == 1 }
        composeRule.onNodeWithTag(ONBOARDING_STAY_OFFLINE_TAG).performScrollTo().performClick()
        await { count(hasTestTag(ONBOARDING_STAY_OFFLINE_TAG) and isOn()) == 1 }

        for (step in onboardingSteps.lastIndex downTo 1) {
            pressBack()
            awaitStep(step)
        }
        assertFalse(back.hasEnabledCallbacks())

        repeat(onboardingSteps.lastIndex) { next() }
        awaitStep(onboardingSteps.size)
        composeRule.onNodeWithTag(ONBOARDING_PROFILE_STRICT_TAG).assertIsSelected()
        composeRule.onNodeWithTag(ONBOARDING_STAY_OFFLINE_TAG).assertIsOn()
    }

    @Test
    fun `back on the first step is left to Android`() {
        showFirstRun()

        assertFalse(back.hasEnabledCallbacks())
    }

    @Test
    fun `two quick presses on step 2 stop at the first step`() {
        showFirstRun()
        next()
        awaitStep(2)

        composeRule.runOnIdle {
            back.onBackPressed()
            back.onBackPressed()
        }
        idle()

        awaitStep(1)
        assertFalse(back.hasEnabledCallbacks())
    }

    @Test
    fun `a back swipe shrinks the step, a cancelled one stays on it, and a finished one goes back`() {
        showFirstRun()
        next()
        next()
        awaitStep(3)
        val atRest = buttonWidth(OnboardingSetupStep.CallScreening)

        swipeBackTo(0.5f)
        assertEquals(atRest * 0.95f, buttonWidth(OnboardingSetupStep.CallScreening), 0.5f)
        composeRule.runOnIdle { back.dispatchOnBackCancelled() }
        idle()
        awaitStep(3)
        assertEquals(atRest, buttonWidth(OnboardingSetupStep.CallScreening), 0.01f)

        swipeBackTo(0.8f)
        pressBack()
        awaitStep(2)
        assertEquals(atRest, buttonWidth(OnboardingSetupStep.RuntimePermissions), 0.01f)
    }

    @Test
    fun `leaving a step with back forgets the request made there`() {
        show {
            CallShieldTheme {
                OnboardingScreenContent(
                    setupState = allReady.copy(notificationAccessGranted = false),
                    onRequestRuntimePermissions = {},
                    onRequestScreener = {},
                    onRequestNotifications = {},
                    onRequestOverlay = {},
                    onRequestNotificationAccess = {},
                    onComplete = {},
                )
            }
        }
        val step = onboardingSteps.indexOf(OnboardingSetupStep.NotificationAccess) + 1
        val hint = hasText(context.getString(R.string.onboarding_restricted_settings_hint))
        repeat(step - 1) { next() }
        awaitStep(step)
        composeRule.onNodeWithTag(ONBOARDING_NOTIFICATION_ACCESS_BUTTON_TAG).performClick()
        idle()
        assertShown(hint)

        pressBack()
        awaitStep(step - 1)
        next()

        awaitStep(step)
        assertEquals(0, count(hint))
    }

    @Test
    fun `back still closes a setup review from its first step and from a later one`() {
        runBlocking { fixture.repository.setOnboardingDone(true) }
        show { CallShieldRoot(viewModel = viewModel) }
        await { count(hasTestTag(NAV_BAR_TAG)) == 1 }

        for (stepsIn in listOf(0, 2)) {
            composeRule.runOnIdle { viewModel.restartOnboarding() }
            awaitStep(1)
            repeat(stepsIn) { next() }
            awaitStep(stepsIn + 1)
            assertTrue(back.hasEnabledCallbacks())

            pressBack()

            assertFalse(viewModel.reviewingSetup.value)
            await { count(hasTestTag(NAV_BAR_TAG)) == 1 }
        }
    }

    @Test
    fun `with SMS refused, calls only goes on to the next step`() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
        showFirstRun()
        next()
        awaitStep(2)

        composeRule.onNodeWithTag(ONBOARDING_CALLS_ONLY_BUTTON_TAG).performClick()
        awaitStep(3)

        pressBack()
        awaitStep(2)
        assertEquals("already chosen", 0, count(hasTestTag(ONBOARDING_CALLS_ONLY_BUTTON_TAG)))
        next()
        awaitStep(3)
    }

    private fun showFirstRun() {
        show { CallShieldRoot(viewModel = viewModel) }
        awaitStep(1)
    }

    private fun show(content: @Composable () -> Unit) {
        composeRule.setContent {
            back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            content()
        }
        idle()
    }

    /** Taps the step's own button, or Skip for now where the phone hasn't given the access. */
    private fun next() {
        val shown = onboardingSteps.first { count(stepLabel(onboardingSteps.indexOf(it) + 1)) == 1 }
        val skip = hasTestTag(ONBOARDING_SKIP_OPTIONAL_BUTTON_TAG)
        composeRule.onNode(if (count(skip) == 1) skip else hasTestTag(primaryTag(shown))).performClick()
        idle()
    }

    private fun pressBack() {
        composeRule.runOnIdle { back.onBackPressed() }
        idle()
    }

    private fun swipeBackTo(progress: Float) {
        composeRule.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(touchX = 0f, touchY = 400f, progress = 0f, swipeEdge = BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(touchX = 120f, touchY = 400f, progress = progress, swipeEdge = BackEventCompat.EDGE_LEFT))
        }
        idle()
    }

    private fun buttonWidth(step: OnboardingSetupStep): Float =
        composeRule
            .onNodeWithTag(primaryTag(step))
            .fetchSemanticsNode()
            .boundsInWindow.width

    private fun awaitStep(number: Int) {
        try {
            await { count(stepLabel(number)) == 1 }
        } catch (e: ComposeTimeoutException) {
            val shown = (1..onboardingSteps.size).filter { count(stepLabel(it)) == 1 }
            throw AssertionError("Expected setup step $number, the screen shows step $shown", e)
        }
    }

    private fun stepLabel(number: Int) = hasText(context.getString(R.string.onboarding_step, number, onboardingSteps.size))

    private fun assertShown(matcher: SemanticsMatcher) = assertTrue(matcher.description, count(matcher) > 0)

    private fun count(matcher: SemanticsMatcher): Int = composeRule.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
    }

    private fun await(condition: () -> Boolean) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L

        val allReady =
            OnboardingSetupState(
                runtimePermissionsGranted = true,
                notificationsGranted = true,
                overlayGranted = true,
                notificationAccessGranted = true,
                screenerGranted = true,
                screenerSupported = true,
            )
    }
}
