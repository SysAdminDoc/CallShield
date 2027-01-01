package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SoundTuning
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.service.SoundHold
import com.sysadmindoc.callshield.service.SoundHoldService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.shadows.util.DataSource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Duration

/** #65: a missed-call reminder in a voice the person knows, in place of the chime and the spoken words. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ReminderRecordingTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val calls = listOf(MissedCall("+12125550123", "Daughter", 1L))
    private val players = mutableListOf<ShadowMediaPlayer>()
    private var recordingMs = 3_000
    private var finished = 0

    // With the boost all the way up the chime needs a player of its own, so [players] sees it too.
    private val settings =
        SeniorCareSettings(enabled = true, missedCallReminders = true, spokenReminder = true, soundGainDb = SoundTuning.MAX_GAIN_DB)

    @Before
    fun setUp() {
        SoundHold.resetForTest()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(recordingMs, 0) }
        ShadowMediaPlayer.setCreateListener { _, shadow -> players += shadow }
    }

    @After
    fun tearDown() {
        // An alert a failed test left behind would hold the volume down for the next one.
        idleFor(20_000)
        SoundHold.resetForTest()
        ShadowMediaPlayer.setCreateListener(null)
        TrustedMedia.directory(context).deleteRecursively()
    }

    @Test
    fun `a due reminder plays the recording, and neither the chime nor the words`() {
        val recording = recording()

        play(settings.copy(reminderRecording = recording))

        assertEquals(listOf(source(recording)), players.map { it.dataSource })
        assertEquals(ShadowMediaPlayer.State.STARTED, players.single().state)
        idleFor(2_800)
        assertEquals("it plays to its own end", 0, finished)
        idleFor(400)
        assertEquals(1, finished)
        idleFor(10_000)
        assertEquals("nothing else played", 1, players.size)
        assertNull("nothing was spoken", ShadowTextToSpeech.getLastTextToSpeechInstance())
        assertEquals(1, finished)
    }

    @Test
    fun `with the recording's file gone the reminder chimes and speaks`() {
        play(settings.copy(reminderRecording = GONE))

        assertEquals("the chime", ShadowMediaPlayer.State.STARTED, players.last().state)
        assertNotNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
    }

    @Test
    fun `a recording that won't play gives way to the chime and the words`() {
        val recording = recording()
        ShadowMediaPlayer.addException(source(recording), IOException("not a sound"))

        play(settings.copy(reminderRecording = recording))
        idleFor(0)

        assertTrue("the chime came after the try", players.size > 1)
        assertEquals("the chime", ShadowMediaPlayer.State.STARTED, players.last().state)
        assertNotEquals(source(recording), players.last().dataSource)
        assertNotNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
        assertEquals(0, finished)
        idleFor(9_000)
        assertEquals(1, finished)
    }

    @Test
    fun `a soft reminder plays a long recording under the night cap, and stops it after nine seconds`() {
        val loud = audio.getStreamMaxVolume(AudioManager.STREAM_RING) - 1
        val cap = RingerFloor.capIndex(audio.getStreamMaxVolume(AudioManager.STREAM_RING), 40)
        audio.setStreamVolume(AudioManager.STREAM_RING, loud, 0)
        recordingMs = 30_000

        play(settings.copy(softerAtNight = true, nightCapPercent = 40, reminderRecording = recording()), soft = true)

        idleFor(8_500)
        assertEquals("held down for as long as it plays", cap, volume())
        assertEquals(ShadowMediaPlayer.State.STARTED, players.single().state)
        assertEquals(0, finished)
        idleFor(1_000)
        assertEquals(1, finished)
        assertEquals(ShadowMediaPlayer.State.END, players.single().state)
        assertEquals(loud, volume())
    }

    @Test
    fun `the recording follows how loud CallShield's own sounds are set`() {
        play(settings.copy(soundGainDb = -6, reminderRecording = recording()))

        assertEquals(0.501f, players.single().leftVolume, 0.001f)
    }

    @Test
    fun `on vibrate the recording stays quiet`() {
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE

        play(settings.copy(reminderRecording = recording()))

        assertEquals(0, players.size)
        assertEquals(1, finished)
    }

    /** A chime is over before anyone reacts; nine seconds of a voice isn't. */
    @Test
    fun `the recording stops for a call and once the person has seen the reminder`() {
        // Known and with nothing on, so the calls below only reach the reminder.
        SeniorCare.onSettings(context, SeniorCareSettings())
        idleFor(0)
        recordingMs = 30_000
        val recorded = settings.copy(reminderRecording = recording())
        val stops =
            mapOf(
                "a call rings" to { phone(TelephonyManager.EXTRA_STATE_RINGING) },
                "a call is answered" to { phone(TelephonyManager.EXTRA_STATE_OFFHOOK) },
                "the phone is unlocked" to { MissedCallReminders.userPresent(context) },
                "the notice is swiped away" to { MissedCallReminders.dismissed(context, calls.single().number) },
                "reminders are turned off" to { MissedCallReminders.clear(context) },
            )
        stops.forEach { (what, stop) ->
            players.clear()
            finished = 0
            play(recorded)
            assertEquals(what, ShadowMediaPlayer.State.STARTED, players.single().state)

            stop()
            idleFor(0)

            assertEquals(what, ShadowMediaPlayer.State.END, players.single().state)
            assertEquals(what, 1, finished)
        }
        phone(TelephonyManager.EXTRA_STATE_IDLE)
    }

    /**
     * Android hands an app one broadcast at a time. The alarm's, held until the
     * voice was done, kept the next call's ring waiting for up to nine seconds.
     */
    @Test
    fun `the alarm is let go once the sound is in the foreground, and a call still stops it`() {
        SeniorCare.onSettings(context, SeniorCareSettings())
        idleFor(0)
        recordingMs = 30_000

        play(settings.copy(reminderRecording = recording()))
        assertEquals("the broadcast is all that keeps the app going so far", 0, finished)

        Robolectric.buildService(SoundHoldService::class.java).create().startCommand(0, 1)
        assertEquals(1, finished)
        assertEquals(ShadowMediaPlayer.State.STARTED, players.single().state)
        val awake = ShadowPowerManager.getLatestWakeLock()
        assertTrue("the alarm no longer keeps the phone awake", awake.isHeld)

        phone(TelephonyManager.EXTRA_STATE_RINGING)
        idleFor(0)
        assertEquals(ShadowMediaPlayer.State.END, players.single().state)
        assertFalse(awake.isHeld)
        idleFor(20_000)
        assertEquals("let go once only", 1, finished)
        phone(TelephonyManager.EXTRA_STATE_IDLE)
    }

    private fun play(
        settings: SeniorCareSettings,
        soft: Boolean = false,
    ) = ReminderAlert.play(context, calls, settings, soft) { finished++ }

    private fun phone(state: String) = SeniorCare.onPhoneState(context, state, null, false) { null }

    /** A sound in the app's own files, stored the way a picked or recorded one is. */
    private fun recording(): String {
        val picked = Uri.parse("content://test/come-and-call-me")
        shadowOf(context.contentResolver).registerInputStreamSupplier(picked) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
        return TrustedMedia.importRing(context, picked)
    }

    private fun source(recording: String): DataSource = DataSource.toDataSource(checkNotNull(TrustedMedia.file(context, recording)).path)

    private fun volume() = audio.getStreamVolume(AudioManager.STREAM_RING)

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private companion object {
        const val GONE = "ring-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6c.mp3"
    }
}
