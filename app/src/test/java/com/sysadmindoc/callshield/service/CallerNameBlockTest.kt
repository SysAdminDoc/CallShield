package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageInfo
import android.os.Process
import android.provider.CallLog
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.service.senior.SeniorVoipCalls
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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

/**
 * Blocked caller names work from the phone app's ringing notification, the
 * only place Android shows a screening app the name. Each test posts through
 * the real listener.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallerNameBlockTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val telephony = shadowOf(context.getSystemService(TelephonyManager::class.java))
    private val endedCalls = CopyOnWriteArrayList<String>()
    private lateinit var listener: RcsNotificationListener
    private var now = 1_000_000L

    /** How many tries find no ringing call from the number yet. */
    @Volatile private var triesBeforeNumber = 0

    @Before
    fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        NotificationHelper.resetRateLimitForTest()
        SpamRepository.replaceInstanceForTests(fixture.repository)
        runBlocking { fixture.repository.setCnapBlockPatterns(setOf("SCAM LIKELY*")) }
        shadowOf(context.getSystemService(TelecomManager::class.java)).setDefaultDialerPackage(DIALER)
        telephony.setCallState(TelephonyManager.CALL_STATE_RINGING)
        CallerNameBlock.clock = { now }
        CallerNameBlock.isContact = { _, _ -> false }
        CallerNameBlock.endCall = { _, number -> if (triesBeforeNumber-- > 0) false else endedCalls.add(number) }
        listener = Robolectric.setupService(RcsNotificationListener::class.java)
    }

    @After
    fun tearDown() {
        listener.onDestroy()
        CallerNameBlock.resetForTests()
        SpamRepository.replaceInstanceForTests(null)
        context.getSystemService(NotificationManager::class.java).cancelAll()
        fixture.close()
    }

    @Test
    fun `a ringing call with a blocked name is hung up, logged and announced`() {
        letThrough()

        listener.onNotificationPosted(ringing("Scam Likely"))

        awaitLog()
        assertEquals(listOf(CALLER), endedCalls.toList())
        assertEquals(listOf(CallerNameBlock.MATCH_SOURCE), log().map { it.matchReason })
        assertTrue(CallerNameBlock.hungUpOn(CALLER))
        val label = context.getString(R.string.lookup_checker_caller_name)
        awaitUntil { notices().any { it.contains(label) } }
    }

    @Test
    fun `a call ended for its name is logged with the SIM it came in on`() {
        val phone = PhoneCallLogWithSims.install(context)
        CallerNameBlock.simLookupWaits = List(20) { 200L }
        letThrough()

        listener.onNotificationPosted(ringing("Scam Likely"))

        awaitLog()
        phone.rows = listOf(PhoneCallLogWithSims.Row(CALLER, System.currentTimeMillis(), "2", CallLog.Calls.REJECTED_TYPE))
        awaitUntil { log().single().simLabel == PhoneCallLogWithSims.SECOND_SIM }
    }

    @Test
    fun `a name that doesn't match, or a caller shown by number, keeps ringing`() {
        letThrough()

        listener.onNotificationPosted(ringing("City Hospital"))
        listener.onNotificationPosted(ringing("(212) 555-0123"))

        assertNothingEnded()
    }

    /** The phone app marks a shown number left-to-right with invisible characters, and could do so to a name. */
    @Test
    fun `invisible characters around the name don't hide it`() {
        letThrough()

        listener.onNotificationPosted(ringing("\u2068Scam Likely\u2069"))

        awaitLog()
    }

    @Test
    fun `a call an allow rule let through is never ended for its name`() {
        letThrough(matchSource = "manual_whitelist")

        listener.onNotificationPosted(ringing("Scam Likely"))

        assertNothingEnded()
    }

    @Test
    fun `a contact's call is never ended for its name, even with contacts not trusted`() {
        CallerNameBlock.isContact = { _, number -> number == CALLER }
        letThrough()

        listener.onNotificationPosted(ringing("Scam Likely Sam"))

        assertNothingEnded()
    }

    @Test
    fun `only the phone's own ringing notification counts`() {
        letThrough()

        listener.onNotificationPosted(ringing("Scam Likely", packageName = "org.example.chat"))
        listener.onNotificationPosted(ringing("Scam Likely", callType = 2))
        listener.onNotificationPosted(ringing("Scam Likely", category = Notification.CATEGORY_MISSED_CALL))

        assertNothingEnded()
    }

    /** Samsung rings from a call screen app that isn't the default phone app. */
    @Test
    fun `a maker's own call screen counts as the phone app`() {
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = CALL_SCREEN
                requestedPermissions = arrayOf("android.permission.CONTROL_INCALL_EXPERIENCE")
                requestedPermissionsFlags = intArrayOf(PackageInfo.REQUESTED_PERMISSION_GRANTED)
            },
        )
        letThrough()

        listener.onNotificationPosted(ringing("Scam Likely", packageName = CALL_SCREEN))

        awaitLog()
    }

    @Test
    fun `it keeps trying until Android says which number is ringing`() {
        triesBeforeNumber = 2
        letThrough()

        listener.onNotificationPosted(ringing("Scam Likely"))

        awaitLog()
        assertEquals(listOf(CALLER), endedCalls.toList())
    }

    @Test
    fun `another caller while it rings doesn't save a call with a blocked name`() {
        CallerNameBlock.endCall = { _, number -> number == CALLER && endedCalls.add(number) }
        letThrough()
        letThrough(number = "+12125550188")
        letThrough(number = "+12125550199", matchSource = "manual_whitelist")

        listener.onNotificationPosted(ringing("Scam Likely"))

        awaitLog()
        assertEquals(listOf(CALLER), log().map { it.number })
    }

    @Test
    fun `a call that stopped ringing isn't logged as blocked`() {
        telephony.setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        letThrough()

        listener.onNotificationPosted(ringing("Scam Likely"))

        assertNothingEnded()
    }

    @Test
    fun `a later notification doesn't reach back to an old call`() {
        letThrough()
        now += 90_000L

        listener.onNotificationPosted(ringing("Scam Likely"))

        assertNothingEnded()
    }

    private fun letThrough(
        matchSource: String = "",
        number: String = CALLER,
    ) {
        val prefs = runBlocking { fixture.repository.readPrefsSnapshot() }
        CallerNameBlock.onCallLetThrough(number, matchSource, prefs)
    }

    private fun notices() =
        shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.map {
            it.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        }

    private fun log() = runBlocking { fixture.dao.getBlockedCalls().first() }

    private fun awaitLog() = awaitUntil { log().isNotEmpty() }

    private fun assertNothingEnded() {
        // The listener works in the background, so give a wrong hang-up the time to land.
        runBlocking { delay(300L) }
        assertEquals(emptyList<String>(), endedCalls.toList())
        assertTrue(log().isEmpty())
        assertFalse(CallerNameBlock.hungUpOn(CALLER))
    }

    private fun awaitUntil(condition: () -> Boolean) =
        runBlocking {
            withTimeout(5_000L) {
                while (!condition()) delay(10L)
            }
        }

    @Suppress("DEPRECATION")
    private fun ringing(
        name: String,
        packageName: String = DIALER,
        callType: Int = SeniorVoipCalls.CALL_TYPE_INCOMING,
        category: String = Notification.CATEGORY_CALL,
    ) = StatusBarNotification(
        packageName,
        packageName,
        1,
        null,
        Process.myUid(),
        0,
        0,
        Notification
            .Builder(context, "calls")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle(name)
            .setCategory(category)
            .setOngoing(true)
            .build()
            .apply { extras.putInt(SeniorVoipCalls.EXTRA_CALL_TYPE, callType) },
        Process.myUserHandle(),
        System.currentTimeMillis(),
    )

    private companion object {
        const val CALLER = "+12125550123"
        const val DIALER = "com.example.dialer"
        const val CALL_SCREEN = "com.example.incallui"
    }
}
