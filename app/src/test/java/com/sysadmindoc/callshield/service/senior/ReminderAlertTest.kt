package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.SeniorCareSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** How loud a missed-call reminder is at night (#53). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ReminderAlertTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val loud = audio.getStreamMaxVolume(AudioManager.STREAM_RING) - 1
    private val settings =
        SeniorCareSettings(enabled = true, missedCallReminders = true, softerAtNight = true, ringerFloor = true, ringerFloorPercent = 60)
    private val calls = listOf(MissedCall("+12125550123", "Daughter", 1L))
    private var finished = 0

    private fun volume() = audio.getStreamVolume(AudioManager.STREAM_RING)

    private fun play(soft: Boolean) = ReminderAlert.play(context, calls, settings, soft) { finished++ }

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    @Test
    fun `a soft reminder holds the ring volume at the cap until it's over`() {
        audio.setStreamVolume(AudioManager.STREAM_RING, loud, 0)

        play(soft = true)
        assertEquals(RingerFloor.capIndex(audio.getStreamMaxVolume(AudioManager.STREAM_RING), 40), volume())

        idleFor(3_000)
        assertEquals(1, finished)
        assertEquals(loud, volume())
        assertNull(PrefsVolumeMemory(context).load())
    }

    @Test
    fun `the ringer check during a soft reminder leaves the volume held down`() {
        val night = settings.copy(nightStartMinutes = 0, nightEndMinutes = 0)
        audio.setStreamVolume(AudioManager.STREAM_RING, loud, 0)
        play(soft = true)

        SeniorCare.checkRinger(context, night)
        assertEquals(RingerFloor.capIndex(audio.getStreamMaxVolume(AudioManager.STREAM_RING), 40), volume())

        idleFor(3_000)
        assertEquals(loud, volume())

        // The next one a dead process left behind goes back again.
        PrefsVolumeMemory(context).save(loud, 1)
        audio.setStreamVolume(AudioManager.STREAM_RING, 1, 0)
        SeniorCare.checkRinger(context, night)
        assertEquals(loud, volume())
    }

    @Test
    fun `a soft reminder leaves a phone on vibrate on vibrate`() {
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE

        play(soft = true)
        idleFor(3_000)

        assertEquals(AudioManager.RINGER_MODE_VIBRATE, audio.ringerMode)
        assertEquals(1, finished)
    }

    /** A caller let through at night gets the usual reminder, but the phone stays the way it was put to bed. */
    @Test
    fun `at night any other reminder leaves a phone on vibrate on vibrate too`() {
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        val night = settings.copy(nightStartMinutes = 0, nightEndMinutes = 0)
        ReminderAlert.play(context, calls, night, soft = false) { finished++ }
        idleFor(10_000)
        assertEquals(AudioManager.RINGER_MODE_VIBRATE, audio.ringerMode)

        ReminderAlert.play(context, calls, settings.copy(softerAtNight = false), soft = false) { finished++ }
        assertEquals("by day it rings", AudioManager.RINGER_MODE_NORMAL, audio.ringerMode)
    }

    @Test
    fun `any other reminder keeps the volume it has, up to the floor`() {
        audio.setStreamVolume(AudioManager.STREAM_RING, 1, 0)

        play(soft = false)

        assertEquals(RingerFloor.floorIndex(audio.getStreamMaxVolume(AudioManager.STREAM_RING), 60), volume())
    }
}
