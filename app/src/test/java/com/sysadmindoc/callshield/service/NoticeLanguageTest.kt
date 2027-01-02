package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Notices that stay up for a while follow the app's language, and so do the channel names in Android's settings. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class NoticeLanguageTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val fixture = IsolatedRepositoryFixture(context)

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        EmergencyAlertStatus.readSwitch = { false }
        NotificationHelper.createChannels(context)
        catchUp()
    }

    @After
    fun tearDown() {
        EmergencyAlertStatus.resetForTests(context)
        fixture.close()
    }

    @Test
    fun `notices that are up and the channels change language, and a swiped one stays away`() {
        runBlocking { ExpectingCallController.start(context, fixture.repository, ExpectingCall.Length.entries.first()) }
        NotificationHelper.notifyCallScreeningRoleLost(context)
        NotificationHelper.notifyNotificationAccessLost(context)
        manager.cancel(NotificationHelper.LISTENER_LOST_NOTIFICATION_ID)
        val english = title(NotificationHelper.PROTECTION_HEALTH_NOTIFICATION_ID)

        RuntimeEnvironment.setQualifiers("+tr")
        catchUp()

        assertNotEquals(english, context.getString(R.string.notif_role_lost_title))
        assertEquals(context.getString(R.string.notif_role_lost_title), title(NotificationHelper.PROTECTION_HEALTH_NOTIFICATION_ID))
        assertEquals(context.getString(R.string.expecting_call_title), title(NotificationHelper.EXPECTING_CALL_NOTIFICATION_ID))
        assertNull(title(NotificationHelper.LISTENER_LOST_NOTIFICATION_ID))
        assertEquals(context.getString(R.string.notif_channel_blocked), manager.getNotificationChannel(NotificationHelper.CHANNEL_BLOCKED).name)
    }

    private fun catchUp() = runBlocking { NoticeLanguage.catchUp(context, fixture.repository) }

    private fun title(id: Int): String? = shadowOf(manager).getNotification(id)?.extras?.getString(Notification.EXTRA_TITLE)
}
