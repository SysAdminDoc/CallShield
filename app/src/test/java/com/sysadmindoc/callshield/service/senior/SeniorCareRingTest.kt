package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.TrustedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.ByteArrayInputStream
import java.time.Duration

/**
 * Senior care as a ringing phone call reaches it: PHONE_STATE broadcasts in,
 * the ring volume out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SeniorCareRingTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val audio = application.getSystemService(AudioManager::class.java)
    private val phone = application.getSystemService(TelephonyManager::class.java)

    // CallShieldApp sets this in onCreate, which a plain Application never runs.
    private val appScope = CallShieldApp::class.java.getDeclaredField("appScope").apply { isAccessible = true }
    private val scopeBefore: Any? = appScope.get(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() {
        appScope.set(null, scope)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            application,
            Configuration
                .Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(NoWork)
                .build(),
        )
        shadowOf(application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        audio.setStreamVolume(AudioManager.STREAM_RING, QUIET, 0)
        SeniorCare.onSettings(
            application,
            SeniorCareSettings(enabled = true, escalatingRing = true, escalateAfterSeconds = 5),
        )
        idle()
    }

    @After
    fun tearDown() {
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
        SeniorCare.onSettings(application, SeniorCareSettings())
        SeniorCareCallNotes.clear()
        MissedCallReminders.clear(application)
        idle()
        scope.cancel()
        appScope.set(null, scopeBefore)
    }

    @Test
    fun `an idle broadcast while the call still rings leaves the louder ring up`() {
        // #67 (Huawei, Android 10): the ring climbed, then fell back to the quiet
        // level set before the call while the phone kept ringing. Ending the ring
        // on a broadcast Telecom's own state doesn't back (another SIM's, or an
        // early one) put the volume back mid-ring.
        ring()
        idleFor(8_000)
        val raised = audio.getStreamVolume(AudioManager.STREAM_RING)
        assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_RING), raised)

        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
        idleFor(2_000)
        assertEquals("the call still rings", raised, audio.getStreamVolume(AudioManager.STREAM_RING))

        // The real end puts the ring back where it was.
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
        idle()
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `answering the call ends the louder ring`() {
        ring()
        idleFor(8_000)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_OFFHOOK, null, false) { null }
        idle()

        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `turning Senior care off puts back the ring volume it raised`() {
        // #53, on a Galaxy S25: the ring went 6 to 9 when Senior care went on and stayed there after it was off.
        val floor = SeniorCareSettings(enabled = true, ringerFloor = true, ringerFloorPercent = 60)
        SeniorCare.onSettings(application, floor)
        idle()
        val raised = RingerFloor.floorIndex(audio.getStreamMaxVolume(AudioManager.STREAM_RING), 60)
        assertEquals(raised, audio.getStreamVolume(AudioManager.STREAM_RING))

        SeniorCare.onSettings(application, floor.copy(enabled = false))
        idle()
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `Senior care turned off during a ring puts the volume back when the ring ends`() {
        val floor =
            SeniorCareSettings(enabled = true, escalatingRing = true, escalateAfterSeconds = 5, ringerFloor = true, ringerFloorPercent = 60)
        SeniorCare.onSettings(application, floor)
        ring()
        idleFor(8_000)
        SeniorCare.onSettings(application, floor.copy(enabled = false))
        idle()

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
        idle()

        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `with the call volume kept up, a call turned down mid-call goes back up until it ends`() {
        // #60: a cheek or hand on the side key turned the call down mid-call.
        SeniorCare.onSettings(application, SeniorCareSettings(enabled = true, callVolumeFloor = true, callVolumePercent = 70))
        idle()
        val level = RingerFloor.floorIndex(audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 70)
        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 1, 0)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_OFFHOOK, null, false) { null }
        idle()
        assertEquals(level, audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL))

        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 1, 0)
        idleFor(CallVolumeFloor.CHECK_MS)
        assertEquals(level, audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL))

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
        idle()
        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 1, 0)
        idleFor(5 * CallVolumeFloor.CHECK_MS)
        assertEquals("left alone after the call", 1, audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL))
    }

    @Test
    fun `the call volume is left alone while that switch is off`() {
        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 1, 0)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_OFFHOOK, null, false) { null }
        idleFor(5 * CallVolumeFloor.CHECK_MS)

        assertEquals(1, audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL))
    }

    /** #53: turned down for the call, never blocked, and back where it was afterwards. */
    @Test
    fun `at night a stranger's call comes down to the cap and goes back after`() {
        shadowOf(application).grantPermissions(Manifest.permission.READ_CALL_LOG)
        softAllDay()
        val loud = max() - 1
        audio.setStreamVolume(AudioManager.STREAM_RING, loud, 0)

        ring()
        awaitVolume(RingerFloor.capIndex(max(), 40))
        idleFor(12_000)
        assertEquals("the louder ring stays off", RingerFloor.capIndex(max(), 40), audio.getStreamVolume(AudioManager.STREAM_RING))

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
        idle()
        assertEquals(loud, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `at night without call log access the ring goes up to the floor as by day`() {
        shadowOf(application).denyPermissions(Manifest.permission.READ_CALL_LOG)
        softAllDay()
        audio.setStreamVolume(AudioManager.STREAM_RING, 1, 0)

        ring()
        idle()

        assertEquals(RingerFloor.floorIndex(max(), 60), audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `a night call whose number never comes rings as by day after a short wait`() {
        shadowOf(application).grantPermissions(Manifest.permission.READ_CALL_LOG)
        softAllDay()
        audio.setStreamVolume(AudioManager.STREAM_RING, 1, 0)

        ring(hasNumber = false)
        idleFor(4_000)
        assertEquals(1, audio.getStreamVolume(AudioManager.STREAM_RING))
        idleFor(2_000)

        assertEquals(RingerFloor.floorIndex(max(), 60), audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    /** Normal would only change how the next call sounds, long after someone put the phone on vibrate for the night. */
    @Test
    fun `a night call whose number never comes leaves a phone on vibrate on vibrate`() {
        shadowOf(application).grantPermissions(Manifest.permission.READ_CALL_LOG)
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        softAllDay()

        ring(hasNumber = false)
        idleFor(6_000)

        assertEquals(AudioManager.RINGER_MODE_VIBRATE, audio.ringerMode)
    }

    @Test
    fun `at night without call log access a ring leaves a phone on vibrate on vibrate`() {
        shadowOf(application).denyPermissions(Manifest.permission.READ_CALL_LOG)
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        softAllDay()

        ring()
        idleFor(6_000)

        assertEquals(AudioManager.RINGER_MODE_VIBRATE, audio.ringerMode)
    }

    @Test
    fun `by day a ring still takes a phone off vibrate`() {
        SeniorCare.onSettings(application, FLOOR)
        idle()
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE

        ring()
        idle()

        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.ringerMode)
    }

    /** The reminder's end put the raised level back, with the floor that raised it already gone. */
    @Test
    fun `a floor turned off during a soft reminder puts the volume back when the reminder ends`() {
        SeniorCare.onSettings(application, FLOOR)
        idle()
        assertEquals(RingerFloor.floorIndex(max(), 60), audio.getStreamVolume(AudioManager.STREAM_RING))
        ReminderAlert.play(application, CALLS, FLOOR.copy(softerAtNight = true), soft = true) {}
        assertEquals("held down", RingerFloor.capIndex(max(), 40), audio.getStreamVolume(AudioManager.STREAM_RING))

        SeniorCare.onSettings(application, FLOOR.copy(enabled = false))
        idleFor(10_000)

        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    /** #65: nine seconds of a voice over a ring would hide who's calling now. */
    @Test
    fun `a reminder that comes due while a call rings leaves its recording for the next one`() {
        val players = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(3_000, 0) }
        val picked = Uri.parse("content://test/recording")
        shadowOf(application.contentResolver).registerInputStreamSupplier(picked) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
        val recording = TrustedMedia.importRing(application, picked)
        val source = DataSource.toDataSource(checkNotNull(TrustedMedia.file(application, recording)).path)
        val reminders = SeniorCareSettings(enabled = true, missedCallReminders = true, reminderRecording = recording)
        ShadowMediaPlayer.setCreateListener { _, shadow -> players += shadow }
        try {
            ring()
            ReminderAlert.play(application, CALLS, reminders) {}
            idleFor(10_000)
            assertEquals("only the chime", 0, players.count { it.dataSource == source })

            shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
            SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
            idle()
            ReminderAlert.play(application, CALLS, reminders) {}
            assertEquals(1, players.count { it.dataSource == source })
            idleFor(10_000)
        } finally {
            ShadowMediaPlayer.setCreateListener(null)
            TrustedMedia.directory(application).deleteRecursively()
        }
    }

    /** The ringer floor's own check runs on every settings change and every 15 minutes, at night too. */
    @Test
    fun `at night the ringer floor leaves a phone on vibrate on vibrate`() {
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        softAllDay()
        assertEquals(AudioManager.RINGER_MODE_VIBRATE, audio.ringerMode)

        SeniorCare.onSettings(application, FLOOR)
        idle()
        assertEquals("by day it goes back to ringing", AudioManager.RINGER_MODE_NORMAL, audio.ringerMode)
    }

    @Test
    fun `a floor turned off on vibrate puts the volume back once the phone is off vibrate`() {
        SeniorCare.onSettings(application, FLOOR)
        idle()
        val raised = audio.getStreamVolume(AudioManager.STREAM_RING)
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        SeniorCare.onSettings(application, FLOOR.copy(enabled = false))
        idle()
        assertEquals("setting a volume would end vibrate", raised, audio.getStreamVolume(AudioManager.STREAM_RING))

        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_IDLE, null, false) { null }
        idle()
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `a ring left at the top by a process that died goes back before the floor looks at it`() {
        PrefsVolumeMemory(application).save(QUIET, max())
        audio.setStreamVolume(AudioManager.STREAM_RING, max(), 0)

        SeniorCare.onSettings(application, FLOOR)
        idle()
        assertEquals(RingerFloor.floorIndex(max(), 60), audio.getStreamVolume(AudioManager.STREAM_RING))

        SeniorCare.onSettings(application, FLOOR.copy(enabled = false))
        idle()
        assertEquals("the person's own level", QUIET, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `a settings change while the ring is up leaves it up`() {
        ring()
        idleFor(8_000)

        SeniorCare.onSettings(application, SeniorCareSettings(enabled = true, escalatingRing = true, escalateAfterSeconds = 10))
        idle()

        assertEquals(max(), audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    /** #78: the person called back or picked up, so the reminder and its notification have nothing left to say. */
    @Test
    fun `a call with the person ends the reminder for the one missed from them`() {
        val reminding = SeniorCareSettings(enabled = true, missedCallReminders = true)
        SeniorCare.onSettings(application, reminding)
        MissedCallReminders.add(application, MissedCall("+15551234567", "Daughter", System.currentTimeMillis() - 60_000L), reminding)
        MissedCallReminders.add(application, MissedCall("+15559876543", "Son", System.currentTimeMillis() - 50_000L), reminding)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_OFFHOOK, null, false) { null }
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_OFFHOOK, "5551234567", true) { null }

        awaitOpen("+15559876543")
    }

    /** Off hook names the call that was just turned down or let ring, not the one still going on. */
    @Test
    fun `a second call let ring during a call doesn't pass for one with that person`() {
        val reminding = SeniorCareSettings(enabled = true, missedCallReminders = true)
        SeniorCare.onSettings(application, reminding)
        MissedCallReminders.add(application, MissedCall("+15551234567", "Daughter", System.currentTimeMillis() - 60_000L), reminding)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_OFFHOOK, "5550001111", true) { null }
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_RINGING, "5551234567", true) { null }
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_OFFHOOK, "5551234567", true) { null }
        Thread.sleep(200)
        idle()

        assertEquals(listOf("+15551234567"), MissedCallReminders.open(application).map { it.number })
    }

    private fun awaitOpen(vararg numbers: String) {
        val deadline = System.currentTimeMillis() + 20_000L
        while (MissedCallReminders.open(application).map { it.number } != numbers.toList() && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(5)
        }
        assertEquals(numbers.toList(), MissedCallReminders.open(application).map { it.number })
    }

    private fun softAllDay() {
        SeniorCare.onSettings(
            application,
            SeniorCareSettings(
                enabled = true,
                ringerFloor = true,
                ringerFloorPercent = 60,
                escalatingRing = true,
                escalateAfterSeconds = 8,
                softerAtNight = true,
                nightStartMinutes = 0,
                nightEndMinutes = 0,
            ),
        )
        idle()
    }

    private fun max(): Int = audio.getStreamMaxVolume(AudioManager.STREAM_RING)

    /** The answer comes from a background thread, so the clock the ring runs on stands still here. */
    private fun awaitVolume(level: Int) {
        val deadline = System.currentTimeMillis() + 20_000L
        while (audio.getStreamVolume(AudioManager.STREAM_RING) != level && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(5)
        }
        assertEquals(level, audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    private fun ring(hasNumber: Boolean = true) {
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        shadowOf(audio).setActivePlaybackConfigurationsFor(
            listOf(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            ),
        )
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_RINGING, "5551234567".takeIf { hasNumber }, hasNumber) { null }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    /**
     * The ringer floor's worker reads the stored settings, which are empty here,
     * over the ones a test handed to [SeniorCare.onSettings], so it doesn't run.
     */
    private object NoWork : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker =
            object : Worker(appContext, workerParameters) {
                override fun doWork(): Result = Result.success()
            }
    }

    private companion object {
        const val QUIET = 2
        val CALLS = listOf(MissedCall("+12125550123", "Daughter", 1L))
        val FLOOR = SeniorCareSettings(enabled = true, ringerFloor = true, ringerFloorPercent = 60)
    }
}
