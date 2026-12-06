package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #55: Senior care's Hide block buttons takes Block off CallShield's own
 * notifications too. Not spam, Report and Mark safe stay.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HiddenBlockNotificationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Before
    fun setUp() {
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        NotificationHelper.clearBlockedSummaryCount()
        NotificationHelper.resetRateLimitForTest()
        notificationManager.cancelAll()
    }

    @After
    fun tearDown() {
        NotificationHelper.clearBlockedSummaryCount()
        notificationManager.cancelAll()
    }

    @Test
    fun `a flagged text's alert leaves out Block forever while block buttons are hidden`() {
        NotificationHelper.notifyBlocked(context, "+12125550131", "sms_content", isCall = false, smsBody = "Claim your prize", hideBlock = true)

        val titles = actionTitles()
        assertEquals(false, "Block forever" in titles)
        assertEquals(true, "Report" in titles)
    }

    @Test
    fun `the after-call question leaves out Spam, which blocks, and keeps Not spam`() {
        NotificationHelper.notifyAfterCall(context, "+12125550132", hideBlock = true)

        assertEquals(listOf("Not spam"), actionTitles())
    }

    @Test
    fun `the repeated urgent call notice leaves out Block forever and keeps Mark safe`() {
        NotificationHelper.notifyRepeatedUrgentAllowed(context, "+12125550133", hideBlock = true)

        assertEquals(listOf("Mark safe"), actionTitles())
    }

    @Test
    fun `nothing changes while block buttons show`() {
        NotificationHelper.notifyAfterCall(context, "+12125550134")

        assertEquals(listOf("Spam", "Not spam"), actionTitles())
    }

    @Test
    fun `a text flagged while Senior care hides block buttons gets an alert without Block`() {
        IsolatedRepositoryFixture(context).use { fixture ->
            runBlocking {
                fixture.repository.setSeniorCareEnabled(true)
                fixture.repository.updateSeniorCare { it.copy(hideBlockButtons = true) }
                fixture.repository.logBlockedCall("+12125550135", isCall = false, smsBody = "Claim your prize", matchReason = "sms_content")
            }
        }

        val titles = actionTitles()
        assertEquals(false, "Block forever" in titles)
        assertEquals(true, "Report" in titles)
    }

    private fun actionTitles(): List<String> =
        shadowOf(notificationManager)
            .allNotifications
            .single { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            .actions
            .orEmpty()
            .map { it.title.toString() }
}
