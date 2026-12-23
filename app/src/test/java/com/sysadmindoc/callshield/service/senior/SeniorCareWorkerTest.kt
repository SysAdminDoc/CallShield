package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SpamRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The ringer floor's check every 15 minutes, on the settings as they're stored. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SeniorCareWorkerTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val audio = application.getSystemService(AudioManager::class.java)
    private val max = audio.getStreamMaxVolume(AudioManager.STREAM_RING)
    private val instance = SpamRepository::class.java.getDeclaredField("instance").apply { isAccessible = true }
    private var before: Any? = null
    private lateinit var fixture: IsolatedRepositoryFixture
    private val floor = SeniorCareSettings(enabled = true, ringerFloor = true, ringerFloorPercent = 60)

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(application)
        before = instance.get(null)
        instance.set(null, fixture.repository)
    }

    @After
    fun tearDown() {
        SeniorCare.onSettings(application, SeniorCareSettings())
        instance.set(null, before)
        fixture.close()
    }

    private fun check(settings: SeniorCareSettings) {
        runBlocking { fixture.repository.editPreferences { settings.writeTo(it) } }
        val worker = TestListenableWorkerBuilder<SeniorCareWorker>(application).build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
    }

    @Test
    fun `a ring turned down goes back up to the floor`() {
        audio.setStreamVolume(AudioManager.STREAM_RING, 1, 0)

        check(floor)

        assertEquals(RingerFloor.floorIndex(max, 60), audio.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test
    fun `at night a phone on vibrate stays there, and by day it rings again`() {
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE

        // The same start and end is all day.
        check(floor.copy(softerAtNight = true, nightStartMinutes = 0, nightEndMinutes = 0))
        assertEquals(AudioManager.RINGER_MODE_VIBRATE, audio.ringerMode)

        check(floor)
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.ringerMode)
    }
}
