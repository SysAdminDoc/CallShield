package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.os.VibratorManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AttentionRotation
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.OwnSound
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SoundShape
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.data.VibrationPattern
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.senior.StrongVibration
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.time.LocalDate

/** The Senior care card's own controls, as someone setting it up taps them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class SeniorCareControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val application: Application get() = context as Application
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        await { fixture.repository.setSeniorCareEnabled(true) }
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
        shadowOf(application).checkActivities(false)
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `Android flash notifications opens Android's own page where the phone has one`() {
        // #58: the row opened the top of Accessibility, where CallShield isn't
        // listed and the flash setting is one row among many.
        show()
        resolves(FLASH_NOTIFICATIONS_ACTION)
        resolves(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        shadowOf(application).checkActivities(true)
        forgetStartedActivities()

        flashNotificationsRow().performScrollTo().performClick()

        assertEquals(FLASH_NOTIFICATIONS_ACTION, shadowOf(application).nextStartedActivity?.action)
    }

    @Test
    fun `without that page it opens Accessibility and says where to look`() {
        show()
        resolves(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        shadowOf(application).checkActivities(true)
        forgetStartedActivities()

        flashNotificationsRow().performScrollTo().performClick()

        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(application).nextStartedActivity?.action)
        assertEquals("Look for Flash notifications here.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `Start getting louder after moves one second at a time`() {
        // #59: the ring wait only moved in steps of 5 seconds.
        await { fixture.repository.updateSeniorCare { it.copy(ringerFloor = false, escalatingRing = true, escalateAfterSeconds = 10) } }
        show()

        composeRule
            .onNode(hasContentDescription(context.getString(R.string.settings_increase_value)))
            .performScrollTo()
            .performClick()

        awaitSettings { it.escalateAfterSeconds != 10 }
        assertEquals(11, settings().escalateAfterSeconds)
    }

    @Test
    fun `Keep the call volume up turns on and its level moves in tens`() {
        // #60: a call turned down mid-call by a cheek on the side key.
        await { fixture.repository.updateSeniorCare { it.copy(ringerFloor = false, escalatingRing = false) } }
        show()

        composeRule
            .onNode(hasText(context.getString(R.string.settings_senior_call_volume)) and isToggleable())
            .performScrollTo()
            .performClick()
        awaitSettings { it.callVolumeFloor }
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(context.getString(R.string.settings_senior_call_volume_level))).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNode(hasContentDescription(context.getString(R.string.settings_increase_value)))
            .performScrollTo()
            .performClick()

        awaitSettings { it.callVolumePercent != SeniorCareSettings.DEFAULT_CALL_VOLUME_PERCENT }
        assertEquals(80, settings().callVolumePercent)
    }

    @Test
    fun `Flash the light carries a note for people sensitive to flashing light`() {
        // #53
        show()

        composeRule
            .onNode(hasText(context.getString(R.string.settings_senior_flash_safety)))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `the attention sounds show with their switch, and when to change them with two picked`() {
        // #53
        show()
        assertEquals("nothing to pick while it's off", 0, count(R.string.settings_senior_attention_horn))

        toggle(R.string.settings_senior_attention)
        awaitSettings { it.attentionSound }
        waitFor(R.string.settings_senior_attention_horn)
        assertEquals("one sound has no order", 0, count(R.string.settings_senior_attention_rotation))

        toggle(R.string.settings_senior_attention_horn)
        awaitSettings { it.attentionPicks == listOf("twin_bell", "horn") }
        waitFor(R.string.settings_senior_attention_week)
        composeRule.onNode(hasText(context.getString(R.string.settings_senior_attention_week))).performScrollTo().performClick()

        awaitSettings { it.attentionRotation == AttentionRotation.WEEK }
        assertEquals("the turns count from today", LocalDate.now().toEpochDay().toInt(), settings().attentionSince)
    }

    @Test
    fun `an own attention sound can be removed, and its file goes too`() {
        val sound = Uri.parse("content://test/bell")
        shadowOf(context.contentResolver).registerInputStreamSupplier(sound) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
        val file = TrustedMedia.importRing(context, sound)
        await { fixture.repository.updateSeniorCare { it.copy(attentionSound = true, ownSounds = listOf(OwnSound(file, "Doorbell"))) } }
        show()

        composeRule
            .onNode(hasContentDescription(context.getString(R.string.settings_senior_attention_own_remove, "Doorbell")))
            .performScrollTo()
            .performClick()

        awaitSettings { it.ownSounds.isEmpty() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (TrustedMedia.file(context, file) != null && System.currentTimeMillis() < deadline) composeRule.waitForIdle()
        assertNull(TrustedMedia.file(context, file))
    }

    @Test
    fun `a vibration pattern can be picked, and Try it plays one round of it`() {
        // #53
        show()
        waitFor(R.string.settings_senior_vibration_sos)
        composeRule.onNode(hasText(context.getString(R.string.settings_senior_vibration_sos))).performScrollTo().performClick()
        awaitSettings { it.vibrationPattern == VibrationPattern.SOS }
        composeRule.waitForIdle()

        val vibrator = shadowOf(context.getSystemService(VibratorManager::class.java).defaultVibrator)
        val tryIt = composeRule.onNode(hasText(context.getString(R.string.settings_senior_vibration_try)))
        tryIt.performScrollTo().performClick()
        assertArrayEquals(StrongVibration.ring(VibrationPattern.SOS), vibrator.pattern)
        assertEquals("once, not until the call ends", -1, vibrator.repeat)

        context.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_SILENT
        tryIt.performClick()
        assertEquals(context.getString(R.string.settings_senior_vibration_silent), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `CallShield's own sounds can be turned down and shaped`() {
        // #53
        show()
        val slider = composeRule.onNode(hasContentDescription(context.getString(R.string.settings_senior_sound_gain)))
        slider.performScrollTo().assert(hasStateDescription("+10 dB"))

        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(-6f) }
        awaitSettings { it.soundGainDb != 10 }
        assertEquals(-6, settings().soundGainDb)
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasStateDescription("-6 dB")).fetchSemanticsNodes().isNotEmpty() }

        composeRule.onNode(hasText(context.getString(R.string.settings_senior_sound_shape_walls))).performScrollTo().performClick()
        awaitSettings { it.soundShape == SoundShape.THROUGH_WALLS }
    }

    @Test
    fun `with no aid that makes a sound there's nothing to turn down`() {
        await { fixture.repository.updateSeniorCare { SeniorCareSettings(enabled = true, hideBlockButtons = true) } }
        show()

        assertEquals(0, count(R.string.settings_senior_sound_gain))
        assertEquals(0, count(R.string.settings_senior_sound_shape))
    }

    private fun toggle(label: Int) =
        composeRule
            .onNode(hasText(context.getString(label)) and isToggleable())
            .performScrollTo()
            .performClick()

    private fun count(label: Int): Int = composeRule.onAllNodes(hasText(context.getString(label))).fetchSemanticsNodes().size

    private fun waitFor(label: Int) = composeRule.waitUntil(TIMEOUT_MS) { count(label) > 0 }

    private fun show() {
        composeRule.setContent {
            CallShieldTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SeniorCareSettings(
                        viewModel = viewModel,
                        notificationAccessGranted = true,
                        notificationsGranted = true,
                        onEnableNotifications = {},
                    )
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(HIDE) and isToggleable()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun flashNotificationsRow() = composeRule.onNode(hasText(context.getString(R.string.settings_senior_flash_notifications)))

    private fun resolves(action: String) {
        shadowOf(context.packageManager).addResolveInfoForIntent(
            Intent(action),
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.android.settings"
                        name = "com.android.settings.SubSettings"
                    }
            },
        )
    }

    private fun forgetStartedActivities() {
        while (shadowOf(application).nextStartedActivity != null) Unit
    }

    private fun settings(): SeniorCareSettings = await { fixture.repository.seniorCare.first() }

    private fun awaitSettings(condition: (SeniorCareSettings) -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!condition(settings())) {
            check(System.currentTimeMillis() < deadline) { "Senior care never got there: ${settings()}" }
            composeRule.waitForIdle()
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
        const val HIDE = "Hide block buttons"
        const val FLASH_NOTIFICATIONS_ACTION = "android.settings.FLASH_NOTIFICATIONS_SETTINGS"
        const val TIMEOUT_MS = 20_000L
    }
}
