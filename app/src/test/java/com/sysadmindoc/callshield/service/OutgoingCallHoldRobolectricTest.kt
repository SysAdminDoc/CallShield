package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.ContactsContract
import android.telecom.CallRedirectionService
import android.telecom.PhoneAccountHandle
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.OutgoingCallGuard
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.UnknownCallWindow
import com.sysadmindoc.callshield.ui.CallAnywayActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.text.DateFormat
import java.time.Duration
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutgoingCallHoldRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val number = "+19005550123"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        notificationManager.cancelAll()
        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        OutgoingCallGuard.resetForTests()
        SpamHeuristics.clearContactCache()
        fixture = IsolatedRepositoryFixture(context)
        runBlocking { fixture.repository.setOutgoingCallHold(true) }
    }

    @After
    fun tearDown() {
        scope.cancel()
        fixture.close()
        SpamHeuristics.clearContactCache()
        notificationManager.cancelAll()
        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        OutgoingCallGuard.resetForTests()
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    /** Telecom's end of one outgoing call: records how CallShield answered it. */
    private class TelecomCall {
        val answers = CopyOnWriteArrayList<String>()
        val adapter: Any =
            Proxy.newProxyInstance(ADAPTER.classLoader, arrayOf(ADAPTER)) { proxy, method, args ->
                when (method.name) {
                    "asBinder" -> null
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "TelecomCall"
                    else -> answers.add(method.name).let { null }
                }
            }
    }

    private fun redirectionService() =
        Robolectric.setupService(CallShieldRedirectionService::class.java).also {
            it.repository = fixture.repository
            it.scope = scope
        }

    /** Hands a call to the service the way Telecom does, through its binder. */
    private fun CallShieldRedirectionService.place(
        dialed: String,
        call: TelecomCall,
        interactive: Boolean = true,
    ) {
        val binder = onBind(Intent(CallRedirectionService.SERVICE_INTERFACE))
        val account = PhoneAccountHandle(ComponentName(context, "Telecom"), "sim")
        PLACE_CALL.invoke(binder, call.adapter, Uri.fromParts("tel", dialed, null), account, interactive)
    }

    /** Telecom giving up on a call, which it does without naming the call. */
    private fun CallShieldRedirectionService.timeOut() {
        NOTIFY_TIMEOUT.invoke(onBind(Intent(CallRedirectionService.SERVICE_INTERFACE)))
    }

    private fun TelecomCall.awaitAnswers(): List<String> {
        // Wall time: Robolectric's SystemClock only moves when a test moves it.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (answers.isEmpty() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10L)
        }
        return answers.toList()
    }

    /** Gives a check that is still running time to answer, if it (wrongly) would. */
    private fun settle() =
        repeat(50) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10L)
        }

    @Test
    fun `a call forwarding code is held only during or just after an unknown call, and Call anyway lets it through`() {
        val code = "*21*+15551234567#"
        val window = UnknownCallWindow.shared
        window.clear()
        try {
            val before = TelecomCall()
            redirectionService().place(code, before)
            assertEquals(listOf("placeCallUnmodified"), before.awaitAnswers())

            window.callStarted("+15550100199")
            val during = TelecomCall()
            redirectionService().place(code, during)
            assertEquals(listOf("cancelCall"), during.awaitAnswers())
            val notification = shadowOf(notificationManager).allNotifications.single()
            assertEquals(context.getString(R.string.notif_forwarding_held_title), notification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(context.getString(R.string.outgoing_hold_reason_forwarding), notification.extras.getString(Notification.EXTRA_TEXT))

            OutgoingCallGuard.allow(code, SystemClock.elapsedRealtime())
            val anyway = TelecomCall()
            redirectionService().place(code, anyway)
            assertEquals(listOf("placeCallUnmodified"), anyway.awaitAnswers())
        } finally {
            window.clear()
        }
    }

    @Test
    fun `a call to a premium-rate number is held and the notification says why`() {
        val call = TelecomCall()
        redirectionService().place(number, call)

        assertEquals(listOf("cancelCall"), call.awaitAnswers())
        val notification = shadowOf(notificationManager).allNotifications.single()
        assertEquals(context.getString(R.string.outgoing_hold_reason_premium), notification.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test
    fun `a call to a number from a flagged text is held with the text's date`() {
        val callback = "+18003451234"
        val seenAt = System.currentTimeMillis() - 2 * DAY_MS
        runBlocking {
            fixture.repository.logFlaggedText("+12025550143", "Order on hold. Call 1-800-345-1234 to cancel.", "sms_content", 80, timestamp = seenAt)
        }
        val call = TelecomCall()
        redirectionService().place(callback, call)

        assertEquals(listOf("cancelCall"), call.awaitAnswers())
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(seenAt))
        assertEquals(
            context.getString(R.string.outgoing_hold_reason_flagged_text, date),
            heldNotifications().single().extras.getString(Notification.EXTRA_TEXT),
        )
    }

    /** Logging the flagged text posts its own alert; only the hold's channel matters here. */
    private fun heldNotifications() = shadowOf(notificationManager).allNotifications.filter { it.channelId == NotificationHelper.CHANNEL_OUTGOING_HOLD }

    @Test
    fun `a number from a flagged text that's on the allow list rings through`() {
        val callback = "+18003451234"
        runBlocking {
            fixture.repository.logFlaggedText("+12025550143", "Order on hold. Call 1-800-345-1234 to cancel.", "sms_content", 80)
            fixture.repository.addToWhitelist(callback)
        }
        val call = TelecomCall()
        redirectionService().place(callback, call)

        assertEquals(listOf("placeCallUnmodified"), call.awaitAnswers())
        assertTrue(heldNotifications().isEmpty())
    }

    @Test
    fun `a contact rings through unless the user blocked the number themselves`() {
        Robolectric.setupContentProvider(EveryoneIsAContact::class.java, ContactsContract.AUTHORITY)
        val blocked = "+17208675309"
        runBlocking { fixture.repository.blockNumber(blocked) }

        val toContact = TelecomCall()
        redirectionService().place(number, toContact)
        assertEquals(listOf("placeCallUnmodified"), toContact.awaitAnswers())

        val toBlocked = TelecomCall()
        redirectionService().place(blocked, toBlocked)
        assertEquals(listOf("cancelCall"), toBlocked.awaitAnswers())
        assertEquals(
            context.getString(R.string.outgoing_hold_reason_blocklist),
            heldNotifications().single().extras.getString(Notification.EXTRA_TEXT),
        )
    }

    class EveryoneIsAContact : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(arrayOf(ContactsContract.PhoneLookup._ID)).apply { addRow(arrayOf<Any>(1L)) }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }

    @Test
    fun `with Do Not Disturb on, a call that would be held goes through`() {
        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val call = TelecomCall()
        redirectionService().place(number, call)

        assertEquals(listOf("placeCallUnmodified"), call.awaitAnswers())
        settle()
        assertEquals(listOf("placeCallUnmodified"), call.answers)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun `in car mode a call that would be held goes through`() {
        val call = TelecomCall()
        redirectionService().place(number, call, interactive = false)

        assertEquals(listOf("placeCallUnmodified"), call.awaitAnswers())
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun `an earlier call's answer never lands on the call placed after it`() {
        val service = redirectionService()
        val first = TelecomCall()
        val second = TelecomCall()
        // The second call arrives before the first is answered, which gives it
        // the first call's reply channel. The first call's check finishes
        // quickly (car mode places it); the second one is held.
        service.place("+12125550123", first, interactive = false)
        service.place(number, second)

        assertEquals(listOf("cancelCall"), second.awaitAnswers())
        settle()
        assertEquals(listOf("cancelCall"), second.answers)
        assertEquals(emptyList<String>(), first.answers)
        assertEquals(1, shadowOf(notificationManager).allNotifications.size)
    }

    @Test
    fun `an earlier call's timeout leaves the call placed after it alone`() {
        val service = redirectionService()
        val first = TelecomCall()
        val second = TelecomCall()
        // The second call takes the first call's reply channel before the first
        // answers, so Telecom times the first one out while the second checks.
        service.place("+12125550123", first, interactive = false)
        service.place(number, second)
        service.timeOut()

        assertEquals(listOf("cancelCall"), second.awaitAnswers())
        settle()
        assertEquals(emptyList<String>(), first.answers)
    }

    @Test
    fun `a call that times out is never answered late`() {
        val service = redirectionService()
        val call = TelecomCall()
        service.place(number, call)
        service.timeOut()

        settle()
        assertEquals(emptyList<String>(), call.answers)
    }

    @Test
    fun `a call long past Telecom's timeout doesn't take a newer call's timeout`() {
        val service = redirectionService()
        val stranded = TelecomCall()
        val next = TelecomCall()
        // The first call loses its reply channel to the next one and is never
        // timed out (it ended some other way)...
        service.place("+12125550123", stranded, interactive = false)
        service.place("+12125550124", next, interactive = false)
        assertEquals(listOf("placeCallUnmodified"), next.awaitAnswers())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        // ...so a timeout a minute later belongs to the call placed then.
        val late = TelecomCall()
        service.place(number, late)
        service.timeOut()

        settle()
        assertEquals(emptyList<String>(), late.answers)
        assertEquals(emptyList<String>(), stranded.answers)
    }

    @Test
    fun `a hold waits for a notification that pops up through Do Not Disturb`() {
        val channel = notificationManager.getNotificationChannel(NotificationHelper.CHANNEL_OUTGOING_HOLD)
        assertTrue(NotificationHelper.canShowOutgoingHold(context))

        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        assertFalse("Do Not Disturb hides it", NotificationHelper.canShowOutgoingHold(context))
        channel.setBypassDnd(true)
        assertTrue("the channel may break through", NotificationHelper.canShowOutgoingHold(context))
        channel.setBypassDnd(false)
        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        assertTrue(NotificationHelper.canShowOutgoingHold(context))

        channel.importance = NotificationManager.IMPORTANCE_DEFAULT
        assertFalse("below high importance it doesn't pop up over the dialer", NotificationHelper.canShowOutgoingHold(context))
    }

    @Test
    fun `total silence and alarms only hide the hold even from a channel that may break through`() {
        notificationManager.getNotificationChannel(NotificationHelper.CHANNEL_OUTGOING_HOLD).setBypassDnd(true)
        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        assertTrue(NotificationHelper.canShowOutgoingHold(context))

        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
        assertFalse("total silence", NotificationHelper.canShowOutgoingHold(context))
        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        assertFalse("alarms only", NotificationHelper.canShowOutgoingHold(context))
    }

    @Test
    fun `a held call says why and offers call anyway`() {
        assertTrue(NotificationHelper.notifyOutgoingCallHeld(context, number, OutgoingCallGuard.Reason.PREMIUM_RATE))

        val notification = shadowOf(notificationManager).allNotifications.single()
        assertEquals(NotificationHelper.CHANNEL_OUTGOING_HOLD, notification.channelId)
        assertEquals(
            context.getString(R.string.outgoing_hold_reason_premium),
            notification.extras.getString(Notification.EXTRA_TEXT),
        )
        val action = notification.actions.single()
        assertEquals(context.getString(R.string.notif_outgoing_call_anyway), action.title.toString())
        val tap = shadowOf(action.actionIntent).savedIntent
        assertEquals(CallAnywayActivity::class.java.name, tap.component?.className)
        assertEquals(number, tap.getStringExtra(CallAnywayActivity.EXTRA_NUMBER))
    }

    @Test
    fun `call anyway lets the number through and opens the dialer with it`() {
        val intent =
            Intent(context, CallAnywayActivity::class.java)
                .putExtra(CallAnywayActivity.EXTRA_NUMBER, number)
        val activity = Robolectric.buildActivity(CallAnywayActivity::class.java, intent).create().get()

        assertTrue(OutgoingCallGuard.isBypassed(number, SystemClock.elapsedRealtime()))
        val dial = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals(number, dial.data?.schemeSpecificPart)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `a hold only happens when its notification can reach the user`() {
        assertTrue(NotificationHelper.canShowOutgoingHold(context))

        shadowOf(notificationManager).setNotificationsEnabled(false)
        assertFalse("app notifications off", NotificationHelper.canShowOutgoingHold(context))
        shadowOf(notificationManager).setNotificationsEnabled(true)

        val channel = notificationManager.getNotificationChannel(NotificationHelper.CHANNEL_OUTGOING_HOLD)
        notificationManager.deleteNotificationChannel(NotificationHelper.CHANNEL_OUTGOING_HOLD)
        notificationManager.createNotificationChannel(NotificationChannel(channel.id, channel.name, NotificationManager.IMPORTANCE_NONE))
        assertFalse("hold channel blocked", NotificationHelper.canShowOutgoingHold(context))
        NotificationHelper.createChannels(context)

        shadowOf(context.applicationContext as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse("permission denied", NotificationHelper.canShowOutgoingHold(context))
    }

    @Test
    fun `call anyway on a national-format number also covers its plus-one redial`() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        PhoneIdentityCanonicalizer.resetCacheForTests()
        val intent =
            Intent(context, CallAnywayActivity::class.java)
                .putExtra(CallAnywayActivity.EXTRA_NUMBER, "6495550123")
        Robolectric.buildActivity(CallAnywayActivity::class.java, intent).create().get()

        val now = SystemClock.elapsedRealtime()
        assertTrue(OutgoingCallGuard.isBypassed(OutgoingCallGuard.bypassKey("+16495550123", "US"), now))
        assertTrue(OutgoingCallGuard.isBypassed(OutgoingCallGuard.bypassKey("16495550123", "US"), now))
    }

    @Test
    fun `Telecom can bind the redirection service only through its permission`() {
        val service =
            context.packageManager.getServiceInfo(
                ComponentName(context, CallShieldRedirectionService::class.java),
                PackageManager.GET_META_DATA,
            )
        val resolved =
            context.packageManager.queryIntentServices(
                Intent(CallRedirectionService.SERVICE_INTERFACE).setPackage(context.packageName),
                0,
            )

        assertEquals(Manifest.permission.BIND_CALL_REDIRECTION_SERVICE, service.permission)
        assertTrue(service.exported)
        assertEquals(listOf(CallShieldRedirectionService::class.java.name), resolved.map { it.serviceInfo.name })
    }

    private companion object {
        const val DAY_MS = 86_400_000L

        // Telecom's side of the redirection binder is hidden API, so the test
        // reaches it the way the framework does, by interface.
        val ADAPTER: Class<*> = Class.forName("com.android.internal.telecom.ICallRedirectionAdapter")
        val PLACE_CALL: Method =
            Class
                .forName("com.android.internal.telecom.ICallRedirectionService")
                .getMethod("placeCall", ADAPTER, Uri::class.java, PhoneAccountHandle::class.java, Boolean::class.javaPrimitiveType)
        val NOTIFY_TIMEOUT: Method =
            Class
                .forName("com.android.internal.telecom.ICallRedirectionService")
                .getMethod("notifyTimeout")
    }
}
