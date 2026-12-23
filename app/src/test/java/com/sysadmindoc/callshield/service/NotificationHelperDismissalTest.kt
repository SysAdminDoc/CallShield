package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.remote.StrictOffline
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationHelperDismissalTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val nm: NotificationManager = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        PhoneIdentityCanonicalizer.resetCacheForTests()
        NotificationHelper.createChannels(context)
        nm.cancelAll()
        NotificationHelper.clearBlockedSummaryCount()
        NotificationHelper.resetRateLimitForTest()
    }

    @After
    fun tearDown() {
        StrictOffline.resetForTest()
        nm.cancelAll()
        NotificationHelper.clearBlockedSummaryCount()
        NotificationHelper.resetRateLimitForTest()
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    /** #62: Report opens a website, which strict offline mode keeps the app away from. */
    @Test
    fun `a blocked call's Report button goes with strict offline on`() {
        val report = context.getString(R.string.notif_action_report)
        NotificationHelper.notifyBlocked(context, "+12125550101", "database", isCall = true)
        assertTrue(report in actionTitles())
        nm.cancelAll()
        NotificationHelper.resetRateLimitForTest()

        StrictOffline.set(true)
        NotificationHelper.notifyBlocked(context, "+12125550102", "database", isCall = true)

        val offline = actionTitles()
        assertTrue("the alert is up with its other buttons", offline.isNotEmpty())
        assertFalse(offline.toString(), report in offline)
    }

    /** #62: both notices ask for something the switch just stopped. */
    @Test
    fun `turning strict offline on takes down the update and feed notices and nothing else`() {
        NotificationHelper.showExpectingCall(context, System.currentTimeMillis() + 60_000L)
        val channel = NotificationHelper.CHANNEL_BLOCKED
        listOf(NotificationHelper.APP_UPDATE_NOTIFICATION_ID, NotificationHelper.FEED_TRUST_NOTIFICATION_ID).forEach { id ->
            nm.notify(id, Notification.Builder(context, channel).setSmallIcon(android.R.drawable.ic_dialog_info).build())
        }
        assertEquals(3, nm.activeNotifications.size)

        NotificationHelper.cancelNetworkNotices(context)

        assertEquals(listOf(NotificationHelper.EXPECTING_CALL_NOTIFICATION_ID), nm.activeNotifications.map { it.id })
    }

    private fun actionTitles(): List<String> =
        nm.activeNotifications.flatMap { shown ->
            shown.notification.actions
                .orEmpty()
                .map { it.title.toString() }
        }

    @Test
    fun `cancelAllBlockedNotifications clears blocked calls, flagged texts, Not spam refusals, and summary`() {
        NotificationHelper.notifyBlocked(context, "+12125550101", "database", isCall = true)
        NotificationHelper.resetRateLimitForTest()
        NotificationHelper.notifyBlocked(context, "+12125550102", "keyword", isCall = false)
        NotificationHelper.notifyNotSpamRefused(context, "+12125550103")
        assertTrue(activeChannelIds().contains(NotificationHelper.CHANNEL_BLOCKED))
        assertEquals(4, nm.activeNotifications.size)

        NotificationHelper.cancelAllBlockedNotifications(context)

        assertTrue(nm.activeNotifications.isEmpty())
    }

    @Test
    fun `cancelAllBlockedNotifications preserves call time limit, expecting call, protection health, sync, and phishing alerts`() {
        NotificationHelper.notifyBlocked(context, "+12125550101", "database", isCall = true)
        NotificationHelper.showExpectingCall(context, System.currentTimeMillis() + 60_000L)
        NotificationHelper.showSyncProgress(context)
        NotificationHelper.notifyPhishingUrl(context, "+12125550199", "known_spam_domain")
        NotificationHelper.showCallTimeLimitWarning(
            context = context,
            deadline = System.currentTimeMillis() + 30_000L,
            canExtend = true,
            callInstead = null,
        )
        NotificationHelper.notifyCallScreeningRoleLost(context)

        NotificationHelper.cancelAllBlockedNotifications(context)

        val remainingIds = nm.activeNotifications.map { it.id }.toSet()
        assertFalse(activeChannelIds().contains(NotificationHelper.CHANNEL_BLOCKED))
        assertTrue(NotificationHelper.EXPECTING_CALL_NOTIFICATION_ID in remainingIds)
        assertTrue(NotificationHelper.SYNC_NOTIFICATION_ID in remainingIds)
        assertTrue(NotificationHelper.CALL_TIME_LIMIT_WARNING_ID in remainingIds)
        assertTrue(NotificationHelper.PROTECTION_HEALTH_NOTIFICATION_ID in remainingIds)
        assertTrue(NotificationHelper.CHANNEL_PHISHING in activeChannelIds())
    }

    @Test
    fun `cancelAllBlockedNotifications resets summary counter for subsequent rate-limited bursts`() {
        NotificationHelper.notifyBlocked(context, "+12125550101", "database", isCall = true)
        NotificationHelper.notifyBlocked(context, "+12125550102", "database", isCall = true)
        assertEquals(expectedSummaryText(2), summaryText())

        NotificationHelper.cancelAllBlockedNotifications(context)
        assertTrue(nm.activeNotifications.isEmpty())

        // Next block within the rate-limit window increments from 0 -> 1, never 2 -> 3.
        NotificationHelper.notifyBlocked(context, "+12125550103", "database", isCall = true)
        assertEquals(expectedSummaryText(1), summaryText())
    }

    @Test
    fun `cancelBlockedNotificationForNumber cancels only that caller and keeps other callers and summary`() {
        val viewed = "+12125550111"
        val other = "+12125550122"
        NotificationHelper.notifyBlocked(context, viewed, "database", isCall = true)
        NotificationHelper.resetRateLimitForTest()
        NotificationHelper.notifyBlocked(context, viewed, "keyword", isCall = false)
        NotificationHelper.notifyNotSpamRefused(context, viewed)
        NotificationHelper.resetRateLimitForTest()
        NotificationHelper.notifyBlocked(context, other, "database", isCall = true)
        assertEquals(5, nm.activeNotifications.size)

        NotificationHelper.cancelBlockedNotificationForNumber(context, viewed)

        // Only `other` and the group summary remain.
        assertEquals(2, nm.activeNotifications.size)
        assertTrue(nm.activeNotifications.any { it.id == 1 })
        assertFalse(nm.activeNotifications.any { it.id == NotificationHelper.notSpamRefusedNotificationId(viewed) })
    }

    @Test
    fun `cancelBlockedNotificationForNumber clears group summary and resets counter when last alert is dismissed`() {
        val number = "+12125550133"
        NotificationHelper.notifyBlocked(context, number, "database", isCall = true)
        NotificationHelper.notifyBlocked(context, number, "database", isCall = true)
        assertEquals(2, nm.activeNotifications.size)
        assertEquals(expectedSummaryText(2), summaryText())

        NotificationHelper.cancelBlockedNotificationForNumber(context, number)

        assertTrue(nm.activeNotifications.isEmpty())
        NotificationHelper.notifyBlocked(context, "+12125550134", "database", isCall = true)
        assertEquals(expectedSummaryText(1), summaryText())
    }

    @Test
    fun `cancelBlockedNotificationForNumber matches raw formatted national SMS sender from canonical detail number`() {
        NotificationHelper.notifyBlocked(context, "(212) 867-5309", "keyword", isCall = false)
        assertEquals(2, nm.activeNotifications.size)

        NotificationHelper.cancelBlockedNotificationForNumber(context, "+12128675309")

        assertTrue(nm.activeNotifications.isEmpty())
    }

    @Test
    fun `cancelBlockedNotificationForNumber matches mixed-case alphanumeric SMS sender from canonical detail ID`() {
        NotificationHelper.notifyBlocked(context, "acme-sms", "keyword", isCall = false)
        assertEquals(2, nm.activeNotifications.size)

        NotificationHelper.cancelBlockedNotificationForNumber(context, "ACME-SMS")

        assertTrue(nm.activeNotifications.isEmpty())
    }

    private fun activeChannelIds(): Set<String> = nm.activeNotifications.mapNotNull { it.notification.channelId }.toSet()

    private fun expectedSummaryText(count: Int): String = context.resources.getQuantityString(R.plurals.notif_summary_text_recent, count, count)

    private fun summaryText(): String =
        nm.activeNotifications
            .first { it.id == 1 }
            .notification
            .extras
            .getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()
            .orEmpty()
}
