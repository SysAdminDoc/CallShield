package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.LocalPermissionHints
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.PermissionHintsHost
import com.sysadmindoc.callshield.ui.rememberPermissionHints
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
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

/** Meeting mode's "During calendar events" switch: when it asks for calendar access and what each answer does. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class MeetingCalendarSettingsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    /** Android's answer to the next request. */
    private var grants = false
    private val asked = mutableListOf<String>()

    private val permissionDialog =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val permissions = (input as Array<*>).map { it as String }
                        asked += permissions
                        if (grants) shadowOf(context).grantPermissions(*permissions.toTypedArray())
                        dispatchResult(requestCode, permissions.associateWith { grants })
                    }
                }
        }

    @Before
    fun setUp() {
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALENDAR)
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
        await { fixture.repository.setMeetingMode(true) }
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `it asks for calendar access only when turned on, and saves once allowed`() {
        grants = true
        show()
        switch().assertIsOff()
        assertEquals(emptyList<String>(), asked)
        assertEquals(1, count(R.string.settings_meeting_mode_apps_none))

        switch().performClick()
        waitFor { viewModel.meetingModeCalendar.value }

        assertEquals(listOf(Manifest.permission.READ_CALENDAR), asked)
        switch().assertIsOn()
        // Meeting mode works now, with no app picked.
        assertEquals(0, count(R.string.settings_meeting_mode_apps_none))

        switch().performClick()
        waitFor { !viewModel.meetingModeCalendar.value }
        switch().assertIsOff()
        switch().performClick()
        waitFor { viewModel.meetingModeCalendar.value }
        assertEquals("allowed already, so it doesn't ask again", 1, asked.size)
    }

    @Test
    fun `refused, it stays off, says why and points to App info`() {
        show()
        switch().performClick()
        waitFor { count(R.string.settings_meeting_mode_calendar_in_app_info) == 1 }

        switch().assertIsOff()
        assertEquals(1, count(R.string.settings_meeting_mode_calendar_refused))
        assertEquals(1, count(R.string.permission_hint_app_info))
        assertTrue(SpamRepository.KEY_MEETING_MODE_CALENDAR !in preferences().asMap())
    }

    @Test
    fun `access given in App info after a refusal finishes turning it on`() {
        show()
        switch().performClick()
        waitFor { count(R.string.settings_meeting_mode_calendar_refused) == 1 }

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor { viewModel.meetingModeCalendar.value }

        switch().assertIsOn()
        assertEquals(0, count(R.string.settings_meeting_mode_calendar_refused))
    }

    @Test
    fun `access taken away later reads as off and asks again when turned on`() {
        await { fixture.repository.setMeetingModeCalendar(true) }
        show()
        waitFor { count(R.string.settings_meeting_mode_calendar_access_off) == 1 }
        switch().assertIsOff()
        assertEquals(1, count(R.string.settings_meeting_mode_apps_none))

        grants = true
        switch().performClick()
        waitFor { count(R.string.settings_meeting_mode_calendar_access_off) == 0 }
        switch().assertIsOn()
        assertEquals(listOf(Manifest.permission.READ_CALENDAR), asked)
    }

    private fun show() {
        composeRule.setContent {
            CallShieldTheme {
                val hints = rememberPermissionHints()
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides permissionDialog,
                    LocalPermissionHints provides hints,
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        MeetingModeSection(viewModel, notificationAccessGranted = true)
                        PermissionHintsHost(hints)
                    }
                }
            }
        }
        waitFor { count(R.string.settings_meeting_mode_calendar) == 1 }
    }

    private fun switch() = composeRule.onNodeWithTag(MEETING_CALENDAR_TAG).performScrollTo()

    private fun count(id: Int): Int = composeRule.onAllNodes(hasText(context.getString(id))).fetchSemanticsNodes().size

    private fun preferences(): Preferences = await { fixture.settingsStore.data.first() }

    private fun waitFor(condition: () -> Boolean) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        composeRule.waitForIdle()
    }

    /** Off the main thread, which DataStore's own Main collectors need while this waits. */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The call didn't finish")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
