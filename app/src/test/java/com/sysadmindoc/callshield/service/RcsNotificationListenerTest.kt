package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallForwardingCode
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.MeetingModeRegistry
import com.sysadmindoc.callshield.data.MessageCapabilityState
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.PushAlertRegistry
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import com.sysadmindoc.callshield.data.remote.UrlSafetyChecker
import com.sysadmindoc.callshield.data.remote.UrlThreatCategory
import com.sysadmindoc.callshield.data.remote.UrlThreatSource
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.ui.urlThreatLabels
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** Texts that only reach CallShield as a messaging app's notification, as RCS chats do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RcsNotificationListenerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val fixture = IsolatedRepositoryFixture(context)
    private lateinit var listener: RcsNotificationListener
    private val caller = "+12025550143"

    @Before
    fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        UnknownCallWindow.shared.clear()
        SpamRepository.replaceInstanceForTests(fixture.repository)
        listener = Robolectric.setupService(RcsNotificationListener::class.java)
    }

    @After
    fun tearDown() {
        listener.onDestroy()
        SpamRepository.replaceInstanceForTests(null)
        UnknownCallWindow.shared.clear()
        PushAlertRegistry.clear()
        notificationManager.cancelAll()
        fixture.close()
    }

    @Test
    fun `a code in a chat notification during an unknown call warns`() {
        UnknownCallWindow.shared.callStarted(caller)

        postUntil(chatNotification("Your Chase verification code is 482913. Don't share it.")) { codeWarnings().isNotEmpty() }

        assertEquals(
            context.getString(R.string.notif_code_during_call_text, PhoneFormatter.formatIsolated(caller)),
            codeWarnings().single().extras.getString(Notification.EXTRA_TEXT),
        )
    }

    @Test
    fun `a call-forwarding code in a chat notification warns once`() {
        val chat = chatNotification("Hi, it's the courier. Dial **21*5551234567# so I can reach you", sender = "Jo")

        postUntil(chat) { forwardingWarnings().isNotEmpty() }
        listener.onNotificationPosted(chat)

        val warning = forwardingWarnings().single()
        assertEquals(context.getString(R.string.notif_call_forwarding_text, PhoneFormatter.isolate("Jo")), warning.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test
    fun `a screened message with a forwarding code names the code, not the check`() {
        val verdict = RcsNotificationListener.contentVerdict("Dial *21*+12125550143# to keep your number", enabled = true, aggressive = false)
        val label = context.getString(R.string.signal_call_forwarding_code)

        assertTrue(verdict.isSpam)
        assertEquals(label, RcsNotificationListener.screenedMessageReason(context, null, verdict))
        assertEquals(
            label,
            RcsNotificationListener.screenedMessageReason(
                context,
                SpamCheckResult(isSpam = true, matchSource = "sms_content", signals = listOf("spam_keywords", CallForwardingCode.SIGNAL)),
                null,
            ),
        )
    }

    @Test
    @Config(sdk = [35])
    fun `a code Android hid during an unknown call still warns`() {
        UnknownCallWindow.shared.callStarted(caller)

        postUntil(hiddenCodeNotification()) { codeWarnings().isNotEmpty() }
    }

    @Test
    @Config(sdk = [35])
    fun `a hidden code with no sender is recorded as a hidden body`() {
        postUntil(hiddenCodeNotification(), COLD_SCREEN_TIMEOUT) { notificationCapability() == MessageCapabilityState.BODY_REDACTED.name }
    }

    @Test
    @Config(sdk = [35])
    fun `a hidden code with the app's name for a title is recorded the same way`() {
        postUntil(hiddenCodeNotification(title = "Messages"), COLD_SCREEN_TIMEOUT) { notificationCapability() == MessageCapabilityState.BODY_REDACTED.name }
    }

    @Test
    fun `a group summary doesn't overwrite what the last message showed`() {
        postUntil(chatNotification(NOTES, sender = caller), COLD_SCREEN_TIMEOUT) { notificationCapability() == MessageCapabilityState.FULL_CONTENT.name }

        listener.onNotificationPosted(groupSummaryNotification())
        // Recording the capability is the first thing processing does.
        Thread.sleep(1_000L)

        assertEquals(MessageCapabilityState.FULL_CONTENT.name, runBlocking { notificationCapability() })
    }

    @Test
    fun `a group summary is never screened as spam`() {
        runBlocking { fixture.repository.blockNumber(caller, type = "test") }
        // The number's own text is logged, so the block would reach a summary that got screened.
        postUntil(chatNotification(NOTES, sender = caller), COLD_SCREEN_TIMEOUT) { callLogRows() > 0 }
        val rowsBefore = callLogRows()

        // A summary over one chat can carry that chat's sender as its title.
        listener.onNotificationPosted(groupSummaryNotification(title = caller, text = "Running late, be there at 5"))
        // Screening logged a block within milliseconds of the text above.
        Thread.sleep(1_000L)

        assertEquals(rowsBefore, callLogRows())
    }

    @Test
    @Config(sdk = [35])
    fun `a hidden code from a blocked number isn't screened as spam`() {
        runBlocking { fixture.repository.blockNumber(caller, type = "test") }
        // The same number's readable text is logged, so the block applies to it.
        postUntil(chatNotification(NOTES, sender = caller), COLD_SCREEN_TIMEOUT) { callLogRows() > 0 }
        val rowsBefore = callLogRows()

        // A phone that keeps the sender as the title is the case a block could reach.
        postUntil(hiddenCodeNotification(title = caller)) { notificationCapability() == MessageCapabilityState.BODY_REDACTED.name }
        // Screening logged a block within milliseconds of recording the capability.
        Thread.sleep(1_000L)

        assertEquals(rowsBefore, callLogRows())
    }

    @Test
    @Config(sdk = [35])
    fun `the hidden code placeholder is the phone's own string, from Android 15 on`() {
        val system = RcsNotificationListener.systemHiddenCodePlaceholder()

        assertEquals(RcsNotificationListener.HIDDEN_CODE_PLACEHOLDER, system)
        assertTrue(RcsNotificationListener.isHiddenCodePlaceholder("Contenu sensible masqué", 35, "Contenu sensible masqué"))
        assertFalse(RcsNotificationListener.isHiddenCodePlaceholder(RcsNotificationListener.HIDDEN_CODE_PLACEHOLDER, 34, system))
        assertFalse(RcsNotificationListener.isHiddenCodePlaceholder("Your code is 482913", 35, system))
    }

    @Test
    fun `a chat flagged by its words alone keeps the number it asks you to call`() {
        val scam = "Congratulations, you have won. Claim your prize now at bit.ly/example or call +1 800 345 1234"

        postUntil(chatNotification(scam, sender = "Prize Center")) {
            fixture.repository.lastFlaggedTextSighting("+18003451234", System.currentTimeMillis()) != null
        }
    }

    @Test
    fun `a keyword rule catches a text from a short code`() {
        runBlocking { fixture.repository.addKeywordRule("Stop2Stop") }

        postUntil(chatNotification("Early voting starts Monday at the library. Stop2Stop", sender = "22395"), COLD_SCREEN_TIMEOUT) {
            flaggedTexts().isNotEmpty()
        }

        assertEquals(listOf("rcs_keyword"), runBlocking { flaggedTexts() }.map { it.second })
    }

    @Test
    fun `a keyword rule catches a text from a sender shown only by name`() {
        runBlocking { fixture.repository.addKeywordRule("End2End") }

        postUntil(chatNotification("Your ballot is on its way! End2End", sender = "Vote Smith"), COLD_SCREEN_TIMEOUT) {
            flaggedTexts().isNotEmpty()
        }

        assertEquals(listOf("rcs_keyword"), runBlocking { flaggedTexts() }.map { it.second })
    }

    @Test
    fun `a link check that throws doesn't take the app down`() {
        val crashes = CopyOnWriteArrayList<Throwable>()
        val checked = CountDownLatch(1)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val realCheck = RcsNotificationListener.urlCheck
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        RcsNotificationListener.urlCheck = { _, _, _, _ ->
            checked.countDown()
            error("threat feed unreadable")
        }
        try {
            postUntil(chatNotification("Here are the notes from today https://example.com/notes", sender = "Dana")) { checked.count == 0L }
            // An escaped throw reaches the handler right after the check, on the listener's thread.
            Thread.sleep(500L)
            assertEquals(emptyList<Throwable>(), crashes.toList())
        } finally {
            RcsNotificationListener.urlCheck = realCheck
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test
    fun `a flagged link in an opted-in WhatsApp message gets the phishing alert from on-device checks alone`() {
        runBlocking { fixture.repository.setNotificationScreeningPackages(setOf(GOOGLE_MESSAGES, WHATSAPP)) }
        val onDeviceOnlyAsked = withFlaggingLinkCheck()
        try {
            postUntil(chatNotification(NOTES, sender = "Dana", packageName = WHATSAPP)) { phishingAlerts().isNotEmpty() }

            assertEquals(
                context.getString(R.string.notif_phishing_app_text, "WhatsApp", "Dana", urlThreatLabels(context, listOf(PHISHING_LINK))),
                phishingAlerts().single().extras.getString(Notification.EXTRA_TEXT),
            )
            val bigText =
                phishingAlerts()
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue(bigText, bigText.endsWith(context.getString(R.string.link_opened_title) + " " + context.getString(R.string.link_opened_steps)))
            assertEquals(listOf(true), onDeviceOnlyAsked.distinct())
            assertEquals(0, callLogRows())
        } finally {
            RcsNotificationListener.urlCheck = realUrlCheck
        }
    }

    @Test
    fun `an RCS text whose screening hits an error keeps a diagnostic row`() {
        withKeywordCheckFailing()

        postUntil(chatNotification(NOTES, sender = caller), COLD_SCREEN_TIMEOUT) { callLogTypes().isNotEmpty() }

        assertEquals(setOf("screening_diagnostic"), callLogTypes().toSet())
    }

    @Test
    fun `a WhatsApp message whose screening hits an error writes no diagnostic row`() {
        runBlocking { fixture.repository.setNotificationScreeningPackages(setOf(GOOGLE_MESSAGES, WHATSAPP)) }
        // The RCS test above shows this failure writes a row for a text.
        withKeywordCheckFailing()
        withFlaggingLinkCheck()
        try {
            // The link check runs only once no row was written, so either one ends the wait.
            postUntil(chatNotification(NOTES, sender = caller, packageName = WHATSAPP), COLD_SCREEN_TIMEOUT) {
                phishingAlerts().isNotEmpty() || callLogTypes().isNotEmpty()
            }

            assertEquals(emptyList<String>(), callLogTypes())
        } finally {
            RcsNotificationListener.urlCheck = realUrlCheck
        }
    }

    @Test
    fun `an RCS link check still uses the lookups the user turned on`() {
        val onDeviceOnlyAsked = withFlaggingLinkCheck()
        try {
            postUntil(chatNotification(NOTES, sender = "Dana")) { phishingAlerts().isNotEmpty() }

            assertEquals(
                context.getString(R.string.notif_phishing_app_text, "Google Messages", "Dana", urlThreatLabels(context, listOf(PHISHING_LINK))),
                phishingAlerts().single().extras.getString(Notification.EXTRA_TEXT),
            )
            assertEquals(listOf(false), onDeviceOnlyAsked.distinct())
        } finally {
            RcsNotificationListener.urlCheck = realUrlCheck
        }
    }

    /** Google Messages shows a texted number formatted, and a contact by name; the SMS receiver has the bare number. */
    @Test
    fun `a flagged text the SMS receiver already reported posts no second alert`() {
        withFlaggingLinkCheck()
        val label = urlThreatLabels(context, listOf(PHISHING_LINK))
        try {
            NotificationHelper.notifyPhishingUrl(context, "5550177300", "from the receiver", links = listOf(PHISHING_LINK.url))
            postUntil(chatNotification(NOTES, sender = "Dana")) { phishingAlerts().any { label in it.extras.getString(Notification.EXTRA_TEXT).orEmpty() } }

            assertEquals(1, phishingAlerts().size)
        } finally {
            RcsNotificationListener.urlCheck = realUrlCheck
        }
    }

    @Test
    fun `a meeting app's background Connected notification doesn't start meeting mode, its call does`() {
        MeetingModeRegistry.clear()

        listener.onNotificationPosted(teamsNotification(id = 1) { setContentTitle("Microsoft Teams").setContentText("Connected") })
        assertEquals(emptySet<String>(), MeetingModeRegistry.activePackages())

        val colleague = Person.Builder().setName("Dana Whitfield").build()
        val hangUp = PendingIntent.getBroadcast(context, 0, Intent("hang_up"), PendingIntent.FLAG_IMMUTABLE)
        listener.onNotificationPosted(teamsNotification(id = 2) { setStyle(Notification.CallStyle.forOngoingCall(colleague, hangUp)) })
        assertEquals(setOf(TEAMS), MeetingModeRegistry.activePackages())
    }

    /** An ongoing notification from Teams, the way a foreground service posts one. */
    @Suppress("DEPRECATION")
    private fun teamsNotification(
        id: Int,
        configure: Notification.Builder.() -> Unit,
    ) = StatusBarNotification(
        TEAMS,
        TEAMS,
        id,
        null,
        Process.myUid(),
        0,
        0,
        Notification
            .Builder(context, "calls")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setOngoing(true)
            .apply(configure)
            .build(),
        Process.myUserHandle(),
        System.currentTimeMillis(),
    )

    /** The listener reads nothing until the user's chosen apps have loaded, so it's posted until [done]. */
    private fun postUntil(
        chat: StatusBarNotification,
        timeoutMillis: Long = 5_000L,
        done: suspend () -> Boolean,
    ) = runBlocking {
        withTimeout(timeoutMillis) {
            while (!done()) {
                listener.onNotificationPosted(chat)
                delay(50L)
            }
        }
    }

    private fun codeWarnings() = shadowOf(notificationManager).allNotifications.filter { it.channelId == NotificationHelper.CHANNEL_CODE_DURING_CALL }

    private suspend fun notificationCapability() = fixture.repository.readPrefsSnapshot()[SpamRepository.KEY_NOTIFICATION_CAPABILITY_STATE]

    private fun phishingAlerts() = shadowOf(notificationManager).allNotifications.filter { it.channelId == NotificationHelper.CHANNEL_PHISHING }

    private fun forwardingWarnings() = shadowOf(notificationManager).allNotifications.filter { it.channelId == NotificationHelper.CHANNEL_CALL_FORWARDING }

    private fun callLogRows() =
        fixture.sqlite.query("SELECT COUNT(*) FROM call_log").use {
            it.moveToFirst()
            it.getInt(0)
        }

    /** Makes [caller]'s screening come back clean but with the keyword check failed, so it carries a diagnostic. */
    private fun withKeywordCheckFailing() {
        // The scorer flags the number on its own, which would end screening before the keyword check.
        runBlocking { fixture.repository.setMlScorer(false) }
        fixture.damageTable("sms_keyword_rules")
    }

    private suspend fun flaggedTexts() =
        fixture.dao
            .getAllCallLogOnce()
            .filter { !it.isCall }
            .map { it.number to it.matchReason }

    private fun callLogTypes() =
        fixture.sqlite.query("SELECT type FROM call_log").use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }

    private val realUrlCheck = RcsNotificationListener.urlCheck

    /** Flags every link, so the alert doesn't depend on a feed, and returns what each check was asked. */
    private fun withFlaggingLinkCheck(): List<Boolean> {
        val onDeviceOnlyAsked = CopyOnWriteArrayList<Boolean>()
        RcsNotificationListener.urlCheck = { _, _, _, onDeviceOnly ->
            onDeviceOnlyAsked += onDeviceOnly
            listOf(PHISHING_LINK)
        }
        return onDeviceOnlyAsked
    }

    @Suppress("DEPRECATION")
    private fun chatNotification(
        body: String,
        sender: String? = null,
        packageName: String = GOOGLE_MESSAGES,
    ) = StatusBarNotification(
        packageName,
        packageName,
        1,
        null,
        Process.myUid(),
        0,
        0,
        Notification
            .Builder(context, "chats")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle(sender)
            .setContentText(body)
            .build(),
        Process.myUserHandle(),
        System.currentTimeMillis(),
    )

    /**
     * The summary Google Messages posts after each message, read from a real
     * one on Android 17: flagged a group summary, with no title or text.
     */
    @Suppress("DEPRECATION")
    private fun groupSummaryNotification(
        title: String? = null,
        text: String? = null,
    ) = StatusBarNotification(
        GOOGLE_MESSAGES,
        GOOGLE_MESSAGES,
        7,
        "incoming_message_group_key",
        Process.myUid(),
        0,
        0,
        Notification
            .Builder(context, "chats")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle(title)
            .setContentText(text)
            .setGroup("incoming_message_group_key")
            .setGroupSummary(true)
            .build(),
        Process.myUserHandle(),
        System.currentTimeMillis(),
    )

    /**
     * A code notification as Android hands it to a listener it doesn't trust
     * with one, read from a real code in Google Messages on Android 17: an empty
     * title, the placeholder for every text, and an empty sender on the message.
     * A notification that isn't MessagingStyle gets the app's name for a title.
     */
    @Suppress("DEPRECATION")
    private fun hiddenCodeNotification(title: String = "") =
        StatusBarNotification(
            GOOGLE_MESSAGES,
            GOOGLE_MESSAGES,
            2,
            null,
            Process.myUid(),
            0,
            0,
            Notification
                .Builder(context, "chats")
                .setSmallIcon(android.R.drawable.sym_def_app_icon)
                .setContentTitle(title)
                .setContentText(RcsNotificationListener.HIDDEN_CODE_PLACEHOLDER)
                .setStyle(
                    Notification
                        .MessagingStyle(Person.Builder().setName("").build())
                        .addMessage(
                            Notification.MessagingStyle.Message(
                                RcsNotificationListener.HIDDEN_CODE_PLACEHOLDER,
                                System.currentTimeMillis(),
                                Person.Builder().setName(title).build(),
                            ),
                        ),
                ).build(),
            Process.myUserHandle(),
            System.currentTimeMillis(),
        )

    private companion object {
        const val GOOGLE_MESSAGES = "com.google.android.apps.messaging"
        const val WHATSAPP = "com.whatsapp"
        const val TEAMS = "com.microsoft.teams"
        const val NOTES = "Here are the notes from today https://example.com/notes"

        /** A sandbox's first number screen loads for several seconds on a busy machine (5.2 s seen). */
        const val COLD_SCREEN_TIMEOUT = 30_000L
        val PHISHING_LINK =
            UrlSafetyChecker.UrlCheckResult(
                url = "https://example.com",
                isMalicious = true,
                source = UrlThreatSource.OPENPHISH,
                category = UrlThreatCategory.PHISHING,
            )
    }
}
