package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.app.Application
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.data.SeniorCareSettings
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
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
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

    private fun ring() {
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
        SeniorCare.onPhoneState(application, TelephonyManager.EXTRA_STATE_RINGING, "5551234567", true) { null }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private companion object {
        const val QUIET = 2
    }
}
