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
import com.sysadmindoc.callshield.data.SeniorCareSettings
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

    @Before
    fun setUp() {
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
