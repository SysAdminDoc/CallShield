package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Level
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Moment
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

/** The record survives the process, and the silent notification follows it (#81). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class EmergencyAlertStatusTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var switchedOn = true
    private var minute = 0

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        EmergencyAlertStatus.readSwitch = { switchedOn }
        EmergencyAlertStatus.clock = { Moment(START + minute * MINUTE, UPTIME + minute * MINUTE, 1) }
    }

    @After
    fun tearDown() {
        EmergencyAlertStatus.resetForTests(context)
    }

    @Test
    fun `an alert stays in a silent notification until its cancel, which can be swiped away`() {
        text("РАКЕТНАЯ ОПАСНОСТЬ в Курской области. Тел. 112")

        val on = checkNotNull(posted())
        assertEquals("Missile danger", on.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(NotificationHelper.CHANNEL_EMERGENCY_ALERT, on.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(on.channelId).importance)
        assertEquals(Notification.FLAG_ONGOING_EVENT, on.flags and Notification.FLAG_ONGOING_EVENT)

        minute = 20
        text("Отбой ракетной опасности! Тел. 112")

        val over = checkNotNull(posted())
        assertEquals("Missile danger: cancel text received", over.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(0, over.flags and Notification.FLAG_ONGOING_EVENT)
    }

    @Test
    fun `time alone moves it on, and nothing is kept after a day`() {
        text("БЕСПИЛОТНАЯ ОПАСНОСТЬ в Курской области. Тел. 112")
        val work = WorkManager.getInstance(context).getWorkInfosForUniqueWork("emergency_alert_status").get()
        assertEquals(listOf(WorkInfo.State.ENQUEUED), work.map { it.state })

        minute = 6 * 60
        runBlocking { EmergencyAlertStatus.refresh(context) }
        assertEquals("Drone danger: may still be on", posted()?.extras?.getString(Notification.EXTRA_TITLE))

        minute = 24 * 60
        runBlocking { EmergencyAlertStatus.refresh(context) }
        assertNull(posted())
        minute = 0
        assertEquals("the text is gone from storage too", Level.NONE, EmergencyAlertStatus.view(context).level)
    }

    @Test
    fun `turning it off forgets the texts, and a restart brings the notification back`() {
        text("РАКЕТНАЯ ОПАСНОСТЬ в Курской области. Тел. 112")
        manager.cancelAll()
        runBlocking { EmergencyAlertStatus.restore(context) }
        assertNotNull(posted())

        switchedOn = false
        runBlocking { EmergencyAlertStatus.turnedOff(context) }

        assertNull(posted())
        assertEquals(Level.NONE, EmergencyAlertStatus.view(context).level)
    }

    @Test
    fun `it follows the app's language, and one that was swiped away stays away`() {
        text("РАКЕТНАЯ ОПАСНОСТЬ в Курской области. Тел. 112")
        val turkish = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("tr")) })

        runBlocking { EmergencyAlertStatus.catchUp(turkish) }

        assertEquals(turkish.getString(R.string.emergency_alert_missile), posted()?.extras?.getString(Notification.EXTRA_TITLE))

        manager.cancel(NotificationHelper.EMERGENCY_ALERT_NOTIFICATION_ID)
        runBlocking { EmergencyAlertStatus.catchUp(context) }

        assertNull(posted())
    }

    private fun text(body: String) = runBlocking { EmergencyAlertStatus.onMessage(context, "RSCHS", body, sentAt = START + minute * MINUTE) }

    private fun posted(): Notification? = shadowOf(manager).getNotification(NotificationHelper.EMERGENCY_ALERT_NOTIFICATION_ID)

    private companion object {
        const val MINUTE = 60_000L
        const val START = 1_800_000_000_000L
        const val UPTIME = 5_000_000L
    }
}
