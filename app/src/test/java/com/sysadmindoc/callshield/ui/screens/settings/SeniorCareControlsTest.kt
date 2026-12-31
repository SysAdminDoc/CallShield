package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.time.Duration
import java.time.LocalDate
import java.util.Locale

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
        TrustedMedia.directory(context).deleteRecursively()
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
    fun `an own attention sound can be removed, and its file goes once the Undo has passed`() {
        val file = TrustedMedia.importRing(context, sound("bell"))
        await { fixture.repository.updateSeniorCare { it.copy(attentionSound = true, ownSounds = listOf(OwnSound(file, "Doorbell"))) } }
        show()

        removeOwnSound("Doorbell")

        awaitSettings { it.ownSounds.isEmpty() }
        waitFor(R.string.settings_senior_attention_own_removed)
        composeRule.onNode(hasText(UNDO)).assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(UNDO_STILL_UP_MS)
        assertNotNull("Undo still needs it", TrustedMedia.file(context, file))
        composeRule.mainClock.advanceTimeBy(UNDO_OVER_MS)
        awaitGone(file)
        assertEquals(emptyList<OwnSound>(), settings().ownSounds)
    }

    @Test
    fun `Undo puts an own attention sound back where it was, ticked or not`() {
        val own =
            listOf("one", "two", "three").map { name ->
                OwnSound(TrustedMedia.importRing(context, sound(name)), name, picked = name != "two")
            }
        await { fixture.repository.updateSeniorCare { it.copy(attentionSound = true, ownSounds = own) } }
        show()

        removeOwnSound("two")
        awaitSettings { it.ownSounds.size == 2 }
        waitFor(R.string.settings_senior_attention_own_removed)
        composeRule.onNode(hasText(UNDO)).assertIsDisplayed().performClick()

        awaitSettings { it.ownSounds.size == 3 }
        assertEquals(own, settings().ownSounds)
        composeRule.mainClock.advanceTimeBy(UNDO_OVER_MS)
        composeRule.waitForIdle()
        assertNotNull(TrustedMedia.file(context, own[1].file))
    }

    /** #65 */
    @Test
    fun `a reminder recording is kept, takes the spoken words' place and comes off with Undo`() {
        show()
        waitFor(R.string.settings_senior_reminder_recording)
        assertEquals("nothing to play or remove yet", 0, countButtons(R.string.trusted_ring_remove))
        assertEquals(0, count(R.string.settings_senior_spoken_reminder_recording))

        viewModel.setReminderRecording(sound("come-and-call-me"))
        awaitSettings { it.reminderRecording.isNotEmpty() }
        val file = settings().reminderRecording
        awaitToast(R.string.settings_senior_reminder_recording_saved)
        assertNotNull(TrustedMedia.file(context, file))
        composeRule.waitUntil(TIMEOUT_MS) { countButtons(R.string.trusted_ring_remove) == 1 }
        assertEquals("the switch says so", 1, composeRule.onAllNodes(spokenReminderNote()).fetchSemanticsNodes().size)

        button(R.string.trusted_ring_remove).performScrollTo().performClick()
        awaitSettings { it.reminderRecording.isEmpty() }
        waitFor(R.string.settings_senior_reminder_recording_removed)
        composeRule.onNode(hasText(UNDO)).assertIsDisplayed().performClick()
        awaitSettings { it.reminderRecording == file }
        assertNotNull(TrustedMedia.file(context, file))

        composeRule.waitUntil(TIMEOUT_MS) { countButtons(R.string.trusted_ring_remove) == 1 }
        button(R.string.trusted_ring_remove).performScrollTo().performClick()
        awaitSettings { it.reminderRecording.isEmpty() }
        waitFor(R.string.settings_senior_reminder_recording_removed)
        assertNotNull("Undo still needs it", TrustedMedia.file(context, file))
        composeRule.mainClock.advanceTimeBy(UNDO_OVER_MS)
        awaitGone(file)
    }

    /** #78: the card asks for what it needs only once it's on, and only for what's missing. */
    @Test
    fun `the missed-call card shows what it still needs, and only while it's on`() {
        show()
        assertFalse(settings().reminderCard)
        assertEquals(0, count(R.string.settings_senior_card_overlay_note))
        assertEquals(0, count(R.string.settings_senior_card_call_note))

        toggle(R.string.settings_senior_reminder_card)

        awaitSettings { it.reminderCard }
        waitFor(R.string.settings_senior_card_overlay_note)
        waitFor(R.string.settings_senior_card_call_note)
    }

    @Test
    fun `with both already allowed the card has nothing to ask for`() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(application).grantPermissions(Manifest.permission.CALL_PHONE)
        try {
            await { fixture.repository.updateSeniorCare { it.copy(reminderCard = true) } }
            show()

            assertEquals(1, count(R.string.settings_senior_reminder_card))
            assertEquals(0, count(R.string.settings_senior_card_overlay_note))
            assertEquals(0, count(R.string.settings_senior_card_call_note))
        } finally {
            ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test
    fun `a new reminder recording takes the old one's place, and the old file goes`() {
        // With nothing on screen, each waitForIdle below waits seconds for a screen to appear.
        show()
        viewModel.setReminderRecording(sound("first"))
        awaitSettings { it.reminderRecording.isNotEmpty() }
        val first = settings().reminderRecording

        viewModel.setReminderRecording(sound("second"))
        awaitSettings { it.reminderRecording != first }

        awaitGone(first)
        assertNotNull(TrustedMedia.file(context, settings().reminderRecording))
    }

    /** The Play button plays what a reminder would, so a long recording is cut where a reminder cuts it. */
    @Test
    fun `the reminder recording's Play plays it once, for no longer than a reminder would`() {
        val players = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(30_000, 0) }
        ShadowMediaPlayer.setCreateListener { _, shadow -> players += shadow }
        try {
            val file = TrustedMedia.importRing(context, sound("voice"))
            await { fixture.repository.updateSeniorCare { it.copy(reminderRecording = file) } }
            show()
            composeRule.waitUntil(TIMEOUT_MS) { countButtons(R.string.trusted_ring_play) == 1 }

            button(R.string.trusted_ring_play).performScrollTo().performClick()

            composeRule.waitUntil(TIMEOUT_MS) { countButtons(R.string.trusted_ring_stop) == 1 }
            assertEquals(ShadowMediaPlayer.State.STARTED, players.single().state)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9_100))
            assertEquals(ShadowMediaPlayer.State.END, players.single().state)
            composeRule.waitUntil(TIMEOUT_MS) { countButtons(R.string.trusted_ring_play) == 1 }
        } finally {
            ShadowMediaPlayer.setCreateListener(null)
        }
    }

    @Test
    fun `with no recorder app the reminder recording says how to make one`() {
        show()
        waitFor(R.string.trusted_ring_record_hint)
        assertEquals(1, countButtons(R.string.trusted_ring_pick))
        assertEquals(0, countButtons(R.string.trusted_ring_record))
    }

    @Test
    fun `with a recorder app the reminder recording can be recorded there`() {
        resolves(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
        show()

        composeRule.waitUntil(TIMEOUT_MS) { countButtons(R.string.trusted_ring_record) == 1 }
        assertEquals(0, count(R.string.trusted_ring_record_hint))
    }

    @Test
    fun `without missed call reminders there's no recording to set`() {
        await { fixture.repository.updateSeniorCare { it.copy(missedCallReminders = false) } }
        show()

        assertEquals(0, count(R.string.settings_senior_reminder_recording))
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

    @Test
    fun `Softer at night shows its hours and cap once it's on`() {
        // #53
        await { fixture.repository.updateSeniorCare { it.copy(ringerFloor = false, escalatingRing = false) } }
        show()
        assertEquals("nothing to set while it's off", 0, count(R.string.settings_senior_night_cap))

        toggle(R.string.settings_senior_night)
        awaitSettings { it.softerAtNight }
        waitFor(R.string.settings_senior_night_cap)
        assertEquals("it can't tell who calls yet", 1, count(R.string.settings_senior_night_call_log))
        composeRule.onNode(hasContentDescription("Start, 10:00 PM")).performScrollTo().performClick()
        composeRule.onNode(hasText("9:30 PM")).performScrollTo().performClick()
        awaitSettings { it.nightStartMinutes == 21 * 60 + 30 }

        composeRule
            .onNode(hasContentDescription(context.getString(R.string.settings_increase_value)))
            .performScrollTo()
            .performClick()
        awaitSettings { it.nightCapPercent == 50 }
        toggle(R.string.settings_senior_night_trusted)
        awaitSettings { !it.nightTrustedExempt }

        assertEquals(0, count(R.string.settings_senior_night_all_day))
        await { fixture.repository.updateSeniorCare { it.copy(nightEndMinutes = it.nightStartMinutes) } }
        waitFor(R.string.settings_senior_night_all_day)
    }

    @Test
    fun `night times follow the phone's 12 or 24-hour clock`() {
        assertEquals("12:00 AM", nightTimeLabel(0, use24Hour = false, Locale.US))
        assertEquals("9:30 PM", nightTimeLabel(21 * 60 + 30, use24Hour = false, Locale.US))
        assertEquals("21:30", nightTimeLabel(21 * 60 + 30, use24Hour = true, Locale.US))
        assertEquals("07:00", nightTimeLabel(7 * 60, use24Hour = true, Locale.US))
    }

    private fun sound(name: String): Uri =
        Uri.parse("content://test/$name").also { uri ->
            shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
        }

    private fun removeOwnSound(name: String) =
        composeRule
            .onNode(hasContentDescription(context.getString(R.string.settings_senior_attention_own_remove, name)))
            .performScrollTo()
            .performClick()

    private fun awaitGone(file: String) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (TrustedMedia.file(context, file) != null && System.currentTimeMillis() < deadline) composeRule.waitForIdle()
        assertNull(TrustedMedia.file(context, file))
    }

    private fun awaitToast(label: Int) = composeRule.waitUntil(TIMEOUT_MS) { ShadowToast.getTextOfLatestToast() == context.getString(label) }

    /** A media button's label comes after its icon, with a space between. */
    private fun mediaButton(label: Int) = hasText(" " + context.getString(label)) and hasClickAction()

    private fun button(label: Int) = composeRule.onNode(mediaButton(label))

    private fun countButtons(label: Int): Int = composeRule.onAllNodes(mediaButton(label)).fetchSemanticsNodes().size

    /** The spoken reminder's switch, saying the recording plays in its place. */
    private fun spokenReminderNote() =
        isToggleable() and
            hasText(context.getString(R.string.settings_senior_spoken_reminder)) and
            hasText(context.getString(R.string.settings_senior_spoken_reminder_recording))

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
        const val UNDO = "Undo"

        // A snackbar with an action stays 10 seconds.
        const val UNDO_STILL_UP_MS = 8_000L
        const val UNDO_OVER_MS = 15_000L
    }
}
