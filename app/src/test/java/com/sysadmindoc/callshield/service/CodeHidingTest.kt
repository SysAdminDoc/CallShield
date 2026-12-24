package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.os.Process
import android.provider.ContactsContract
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.MeetingModeRegistry
import com.sysadmindoc.callshield.data.OwnBlockBeatsContactTest
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** #75: a code's notification stays off the screen while a stranger, or anyone in a messenger, is on the line. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CodeHidingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val telephony = shadowOf(context.getSystemService(TelephonyManager::class.java))
    private val fixture = IsolatedRepositoryFixture(context)
    private val realSnoozer = RcsNotificationListener.snoozer
    private val snoozes = CopyOnWriteArrayList<Pair<String, Long>>()
    private lateinit var listener: RcsNotificationListener
    private val caller = "+12025550143"

    @Before
    fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_PHONE_STATE)
        NotificationHelper.createChannels(context)
        resetCalls()
        SpamRepository.replaceInstanceForTests(fixture.repository)
        runBlocking { fixture.repository.setHideCodesDuringCalls(true) }
        RcsNotificationListener.snoozer = { _, key, forMillis -> snoozes += key to forMillis }
        listener = Robolectric.setupService(RcsNotificationListener::class.java)
    }

    @After
    fun tearDown() {
        listener.onDestroy()
        resetCalls()
        RcsNotificationListener.snoozer = realSnoozer
        SpamRepository.replaceInstanceForTests(null)
        notificationManager.cancelAll()
        fixture.close()
    }

    @Test
    fun `a code during an unknown call is hidden and one notice says so`() {
        phoneCall()
        val code = chat(CODE)

        postUntil(code) { snoozes.isNotEmpty() }

        assertEquals(listOf(code.key to CodeHiding.HIDE_MS), snoozes.distinct())
        waitFor { notice() != null }
        assertEquals("the notice is the only word on it", 1, codeNotifications().size)
        val shown = notice()!!.extras.let { "${it.getCharSequence(Notification.EXTRA_TITLE)} ${it.getCharSequence(Notification.EXTRA_TEXT)}" }
        assertFalse(shown, shown.contains("482913") || shown.contains("Chase"))

        // It comes back mid-call and is hidden again without a second notice.
        notificationManager.cancel(NotificationHelper.CODE_HIDDEN_NOTIFICATION_ID)
        snoozes.clear()
        postUntil(code) { snoozes.isNotEmpty() }
        settle()
        assertNull(notice())
        assertTrue(codeNotifications().isEmpty())
    }

    @Test
    fun `a ringing call counts too`() {
        phoneCall(state = TelephonyManager.CALL_STATE_RINGING)

        postUntil(chat(CODE)) { snoozes.isNotEmpty() }
    }

    @Test
    fun `it works with message filtering off`() {
        runBlocking { fixture.repository.setRcsFilter(false) }
        phoneCall()

        postUntil(chat(CODE)) { snoozes.isNotEmpty() }
    }

    @Test
    fun `an ordinary message is left alone`() {
        phoneCall()

        postAndRead(chat("Running late, be there at 5"))

        assertLeftAlone()
    }

    @Test
    fun `with the switch off the code stays and only the warning shows`() {
        runBlocking { fixture.repository.setHideCodesDuringCalls(false) }
        phoneCall()

        postAndRead(chat(CODE))

        assertLeftAlone()
        waitFor { codeNotifications().isNotEmpty() }
    }

    @Test
    fun `nothing is hidden during a call from a contact`() {
        SpamHeuristics.clearContactCache()
        Robolectric.setupContentProvider(OwnBlockBeatsContactTest.EveryoneIsAContact::class.java, ContactsContract.AUTHORITY)
        phoneCall()
        try {
            postAndRead(chat(CODE))

            assertLeftAlone()
        } finally {
            SpamHeuristics.clearContactCache()
        }
    }

    @Test
    fun `nothing is hidden during a call from a trusted number`() {
        runBlocking { fixture.repository.addToWhitelist(caller, "Test") }
        phoneCall()

        postAndRead(chat(CODE))

        assertLeftAlone()
    }

    @Test
    fun `nothing is hidden with no call, or in the minutes after one`() {
        postAndRead(chat(CODE))
        assertLeftAlone()

        phoneCall(state = TelephonyManager.CALL_STATE_IDLE)
        postAndRead(chat(CODE))
        assertLeftAlone()
        waitFor("the warning still covers those minutes") { codeNotifications().isNotEmpty() }
    }

    @Test
    fun `nothing is hidden when the notice can't be shown`() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        phoneCall()

        postAndRead(chat(CODE))

        assertLeftAlone()
    }

    @Test
    fun `Show it now brings the code back and leaves it alone for the rest of the call`() {
        phoneCall()
        val code = chat(CODE)
        postUntil(code) { notice() != null }
        settle()
        val showNow = notice()!!.actions.single()
        assertEquals(context.getString(R.string.notif_code_hidden_show), showNow.title.toString())

        SpamActionReceiver().onReceive(context, shadowOf(showNow.actionIntent).savedIntent)

        assertEquals(code.key to CodeHiding.BRING_BACK_MS, snoozes.last())
        assertNull(notice())
        snoozes.clear()
        postAndRead(code)
        postAndRead(chat("Your new code is 771204", id = 5))
        assertLeftAlone()
    }

    @Test
    fun `a messenger call counts like an unknown call, and the code is back once it ends`() {
        val call = messengerCall()
        listener.onNotificationPosted(call)
        val code = chat(CODE)

        postUntil(code) { notice() != null }
        settle()
        listener.onNotificationRemoved(call)

        waitFor { snoozes.last() == code.key to CodeHiding.BRING_BACK_MS }
        waitFor { notice() == null }
    }

    @Test
    @Config(sdk = [35])
    fun `a code Android itself blanked out is hidden too`() {
        phoneCall()

        postUntil(chat(RcsNotificationListener.HIDDEN_CODE_PLACEHOLDER)) { snoozes.isNotEmpty() }
    }

    @Test
    fun `the notice takes the place of a warning the text already gave`() {
        phoneCall()
        // The SMS broadcast usually beats the texting app's notification.
        assertTrue(CodeDuringCallWarning.onMessage(context, CODE))
        assertEquals(1, codeNotifications().size)

        postUntil(chat(CODE)) { notice() != null }
        settle()

        assertEquals(listOf(context.getString(R.string.notif_code_hidden_title)), codeNotifications().map { it.extras.getString(Notification.EXTRA_TITLE) })
        assertFalse(CodeDuringCallWarning.onMessage(context, CODE))
    }

    @Test
    fun `a code in a group summary is hidden too`() {
        phoneCall()
        val summary = groupSummary("22396  Your code is 615208", "22395  Running late, be there at 5")

        postUntil(summary) { snoozes.isNotEmpty() }

        assertEquals(listOf(summary.key to CodeHiding.HIDE_MS), snoozes.distinct())
        waitFor { notice() != null }
    }

    @Test
    fun `a group summary with no code is left alone`() {
        phoneCall()
        val quiet = groupSummary("22395  Running late, be there at 5", "Mom  See you at 6")
        // A summary with a code, posted right after it, shows the listener has read the first.
        val code = groupSummary("22396  Your code is 615208", id = 1)

        postUntil(quiet, code) { snoozes.isNotEmpty() }
        settle()

        assertEquals(listOf(code.key), snoozes.map { it.first }.distinct())
    }

    @Test
    fun `the chats Android hides with a summary come back with it`() {
        val call = messengerCall()
        listener.onNotificationPosted(call)
        val promo = groupChat("Holiday sale ends tonight", id = 1)
        val codeChat = groupChat("Your code is 615208", id = 2)
        val elsewhere = chat("Running late", id = 9)
        val summary = groupSummary("22396  Your code is 615208", "22501  Holiday sale ends tonight")
        listOf(promo, codeChat, elsewhere, summary).forEach { shadowOf(listener).addActiveNotification(it) }

        postUntil(summary) { notice() != null }
        settle()
        listener.onNotificationRemoved(call)

        val broughtBack = { snoozes.filter { it.second == CodeHiding.BRING_BACK_MS }.map { it.first }.toSet() }
        waitFor("all three back") { broughtBack().size == 3 }
        assertEquals(setOf(summary.key, promo.key, codeChat.key), broughtBack())
    }

    @Test
    fun `what Android hid with a summary is renewed with it`() =
        runTest {
            startMessengerCall("call")
            val hidden = CodeHiding.onCodePosted(context, "summary", backgroundScope, { false }, listOf("promo", "code")) { key, ms -> snoozes += key to ms }
            assertTrue(hidden)
            assertEquals(listOf("summary" to CodeHiding.HIDE_MS), snoozes.toList())

            advanceTimeBy(CodeHiding.RENEW_MS + 1)
            assertEquals(listOf("summary", "promo", "code").map { it to CodeHiding.HIDE_MS }, snoozes.drop(1))

            MeetingModeRegistry.clear()
            advanceTimeBy(3 * CodeHiding.CHECK_MS)
            assertEquals(listOf("summary", "promo", "code").map { it to CodeHiding.BRING_BACK_MS }, snoozes.takeLast(3))
        }

    @Test
    fun `a sender's number in a group summary is not read as a code`() {
        // Each line starts with the sender, so a short code's digits beside "code" looked like one.
        assertFalse(RcsNotificationListener.showsCode(groupSummary("22395  Use promo code SAVE20").notification))
        assertFalse(RcsNotificationListener.showsCode(groupSummary("+1 (555) 010-4477  Promo code inside").notification))
        assertTrue(RcsNotificationListener.showsCode(groupSummary("22396  Your code is 615208").notification))
        assertTrue(RcsNotificationListener.showsCode(groupSummary("Bank  Your code is 4826").notification))
    }

    @Test
    fun `only a number before the gap counts as the sender`() {
        assertEquals("Use promo code SAVE20", RcsNotificationListener.withoutNumberSender("22395  Use promo code SAVE20"))
        assertEquals("Hi  code 4826", RcsNotificationListener.withoutNumberSender("+44 20 7946 0958  Hi  code 4826"))
        assertEquals("Mom  Code 4826", RcsNotificationListener.withoutNumberSender("Mom  Code 4826"))
        assertEquals("Code 4826", RcsNotificationListener.withoutNumberSender("Code 4826"))
        assertEquals("  4826 code", RcsNotificationListener.withoutNumberSender("  4826 code"))
    }

    @Test
    fun `a code higher up in a chat still counts as shown`() {
        val me = Person.Builder().setName("Me").build()
        val bank = Person.Builder().setName("Bank").build()
        val thread =
            Notification
                .Builder(context, "chats")
                .setSmallIcon(android.R.drawable.sym_def_app_icon)
                .setStyle(
                    Notification
                        .MessagingStyle(me)
                        .addMessage(CODE, 1L, bank)
                        .addMessage("Call us if this wasn't you", 2L, bank),
                ).build()

        assertTrue(RcsNotificationListener.showsCode(thread))
        assertFalse(RcsNotificationListener.showsCode(chat("Call us if this wasn't you").notification))
        assertFalse(RcsNotificationListener.showsCode(null))
    }

    @Test
    fun `a hidden code's snooze is renewed for as long as the call lasts`() =
        runTest {
            startMessengerCall("ringing")
            assertTrue(hide("chat"))

            advanceTimeBy(3 * CodeHiding.RENEW_MS + 1)
            assertEquals(List(4) { "chat" to CodeHiding.HIDE_MS }, snoozes.toList())

            // Answering swaps the ringing notification for the call's own, which isn't the end of the call.
            MeetingModeRegistry.clear()
            advanceTimeBy(CodeHiding.CHECK_MS)
            startMessengerCall("answered")
            advanceTimeBy(5 * CodeHiding.CHECK_MS)
            assertFalse(snoozes.any { it.second == CodeHiding.BRING_BACK_MS })

            MeetingModeRegistry.clear()
            advanceTimeBy(3 * CodeHiding.CHECK_MS)
            assertEquals("chat" to CodeHiding.BRING_BACK_MS, snoozes.last())
            assertNull(notice())
            val whenOver = snoozes.size
            advanceTimeBy(5 * CodeHiding.HIDE_MS)
            assertEquals("nothing is touched after the call", whenOver, snoozes.size)
        }

    @Test
    fun `Show it now lasts for that call only`() =
        runTest {
            startMessengerCall("first")
            assertTrue(hide("chat"))
            CodeHiding.showNow(context, backgroundScope)
            assertFalse(hide("chat"))

            MeetingModeRegistry.clear()
            advanceTimeBy(5 * CodeHiding.CHECK_MS)
            startMessengerCall("second")

            assertTrue(hide("chat"))
            assertNotNull(notice())
        }

    @Test
    fun `losing the listener takes the notice down and touches nothing more`() =
        runTest {
            startMessengerCall("call")
            assertTrue(hide("chat"))
            snoozes.clear()

            CodeHiding.onListenerChanged(context)
            advanceTimeBy(2 * CodeHiding.RENEW_MS)
            MeetingModeRegistry.clear()
            advanceTimeBy(5 * CodeHiding.CHECK_MS)

            assertNull(notice())
            assertEquals(emptyList<Pair<String, Long>>(), snoozes.toList())
        }

    private suspend fun TestScope.hide(key: String): Boolean = CodeHiding.onCodePosted(context, key, backgroundScope, { false }) { hidden, ms -> snoozes += hidden to ms }

    private fun startMessengerCall(key: String) = MeetingModeRegistry.onPosted(key, "com.whatsapp", isOngoing = true, category = "call")

    /** A call from someone the user doesn't know was let through, and the phone is now in [state]. */
    private fun phoneCall(state: Int = TelephonyManager.CALL_STATE_OFFHOOK) {
        UnknownCallWindow.shared.callStarted(caller)
        telephony.setCallState(state)
    }

    private fun resetCalls() {
        CodeHiding.resetForTests()
        UnknownCallWindow.shared.clear()
        MeetingModeRegistry.clear()
        context
            .getSharedPreferences("code_during_call", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        telephony.setCallState(TelephonyManager.CALL_STATE_IDLE)
    }

    private fun assertLeftAlone() {
        settle()
        assertEquals(emptyList<Pair<String, Long>>(), snoozes.toList())
        assertNull(notice())
    }

    private fun codeNotifications() = shadowOf(notificationManager).allNotifications.filter { it.channelId == NotificationHelper.CHANNEL_CODE_DURING_CALL }

    private fun notice(): Notification? = shadowOf(notificationManager).getNotification(NotificationHelper.CODE_HIDDEN_NOTIFICATION_ID)

    /** The listener reads nothing until the user's chosen apps have loaded, so it's posted until [done]. */
    private fun postUntil(
        vararg posted: StatusBarNotification,
        done: suspend () -> Boolean,
    ) = runBlocking {
        withTimeout(TIMEOUT_MS) {
            while (!done()) {
                posted.forEach { listener.onNotificationPosted(it) }
                delay(50L)
            }
        }
    }

    /** Posts [posted] until the listener has read it: recording what it held comes after the choice to hide it. */
    private fun postAndRead(posted: StatusBarNotification) {
        runBlocking { fixture.settingsStore.edit { it.remove(SpamRepository.KEY_NOTIFICATION_CAPABILITY_STATE) } }
        postUntil(posted) { fixture.repository.readPrefsSnapshot()[SpamRepository.KEY_NOTIFICATION_CAPABILITY_STATE] != null }
    }

    private fun waitFor(
        what: String = "",
        done: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!done()) {
            assertTrue("timed out waiting: $what", System.currentTimeMillis() < deadline)
            Thread.sleep(20L)
        }
    }

    /** Lets the posts [postUntil] made on its way finish. */
    private fun settle() = Thread.sleep(500L)

    private fun chat(
        body: String,
        id: Int = 1,
    ) = posted(
        "com.google.android.apps.messaging",
        id,
        Notification
            .Builder(context, "chats")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle("Chase")
            .setContentText(body)
            .build(),
    )

    /**
     * The summary Google Messages posts over two or more unread chats, read from
     * a real one on Android 12: a line for each chat with its sender and latest text.
     */
    private fun groupSummary(
        vararg lines: String,
        id: Int = 0,
    ) = posted(
        MESSAGES,
        id,
        Notification
            .Builder(context, "chats")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle("${lines.size} new messages")
            .setContentText(lines.joinToString { it.substringBefore("  ") })
            .setStyle(Notification.InboxStyle().also { style -> lines.forEach { style.addLine(it) } })
            .setGroup("$MESSAGES:sms")
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build(),
        tag = "$MESSAGES:sms",
    )

    /** One chat under that summary: Google Messages posts each with id 0 and the chat's number in the tag. */
    private fun groupChat(
        body: String,
        id: Int,
    ) = posted(
        MESSAGES,
        0,
        Notification
            .Builder(context, "chats")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle("2250$id")
            .setContentText(body)
            .setGroup("$MESSAGES:sms")
            .build(),
        tag = "$MESSAGES:sms:$id",
    )

    /** WhatsApp Business in a call: not in meeting mode's picker, but a messenger all the same. */
    private fun messengerCall() =
        posted(
            "com.whatsapp.w4b",
            23,
            Notification
                .Builder(context, "calls")
                .setSmallIcon(android.R.drawable.sym_def_app_icon)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .build(),
        )

    @Suppress("DEPRECATION")
    private fun posted(
        packageName: String,
        id: Int,
        notification: Notification,
        tag: String? = null,
    ) = StatusBarNotification(packageName, packageName, id, tag, Process.myUid(), 0, 0, notification, Process.myUserHandle(), System.currentTimeMillis())

    private companion object {
        const val CODE = "Your Chase verification code is 482913. Don't share it."
        const val MESSAGES = "com.google.android.apps.messaging"

        /** A sandbox's first number screen loads for several seconds on a busy machine. */
        const val TIMEOUT_MS = 30_000L
    }
}
