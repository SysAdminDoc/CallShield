package com.sysadmindoc.callshield.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android 17: sounds played with no screen open hold a foreground service while they play. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SoundHoldTest {
    private val application: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = SoundHold.resetForTest()

    @After
    fun tearDown() = SoundHold.resetForTest()

    @Test
    fun theServiceStartsOnceAndStopsWhenTheLastHolderLetsGo() {
        var ran = false
        SoundHold.hold(application, SoundHold.SCREENING)
        SoundHold.hold(application, SoundHold.RING) { ran = true }

        val started = shadowOf(application).nextStartedService
        assertEquals(SoundHoldService::class.java.name, started.component?.className)
        assertNull("one service for every holder", shadowOf(application).nextStartedService)
        assertFalse("the block waits until the service is in the foreground", ran)

        val service =
            Robolectric
                .buildService(SoundHoldService::class.java)
                .create()
                .startCommand(0, 1)
                .get()
        assertTrue(ran)
        assertTrue(SoundHold.isForeground)
        assertEquals(NotificationHelper.SOUND_HOLD_NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)

        SoundHold.release(SoundHold.SCREENING)
        assertFalse(shadowOf(service).isStoppedBySelf)
        SoundHold.release(SoundHold.RING)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(SoundHold.isForeground)
    }

    @Test
    fun aServiceLetGoOfBeforeItStartedStopsRightAfterStartForeground() {
        SoundHold.hold(application, SoundHold.REMINDER)
        SoundHold.release(SoundHold.REMINDER)

        val service =
            Robolectric
                .buildService(SoundHoldService::class.java)
                .create()
                .startCommand(0, 1)
                .get()
        assertEquals(NotificationHelper.SOUND_HOLD_NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(SoundHold.isForeground)
    }
}
