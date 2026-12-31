package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.telecom.TelecomManager
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.TrustedPerson
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.OutgoingCallGuard
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.ui.LockScreenCallActivity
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
import org.robolectric.shadows.ShadowToast

/** #80: one or two people a notification on the lock screen calls with one tap and no PIN. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LockScreenCallTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private var now = 1_000_000L

    @Before
    fun setUp() {
        LockScreenCall.clock = { now }
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.CALL_PHONE)
    }

    @After
    fun tearDown() {
        LockScreenCall.apply(context, LockScreenCallSettings())
        LockScreenCall.clock = SystemClock::elapsedRealtime
        OutgoingCallGuard.resetForTests()
    }

    @Test
    fun `nothing shows while it's off or has nobody to call`() {
        LockScreenCall.apply(context, LockScreenCallSettings(enabled = false, people = listOf(ANN)))
        assertNull(shown())
        LockScreenCall.apply(context, LockScreenCallSettings(enabled = true))
        assertNull(shown())
    }

    @Test
    fun `the notification stays, shows in full on the lock screen and makes no sound`() {
        on(ANN, BEN)

        val posted = shown()!!
        assertEquals(Notification.VISIBILITY_PUBLIC, posted.visibility)
        assertTrue(posted.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val channel = notifications.getNotificationChannel(LockScreenCall.CHANNEL)
        assertEquals("a silent channel is left off many lock screens", NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
    }

    @Test
    fun `turning it off or taking the last person off takes the notification down`() {
        on(ANN)
        LockScreenCall.apply(context, LockScreenCallSettings(enabled = false, people = listOf(ANN)))
        assertNull(shown())

        on(ANN)
        on()
        assertNull(shown())
    }

    @Test
    fun `each person has a button in the notification's own row, and one person has the row alone`() {
        on(ANN, BEN)
        listOf(shown()!!.contentView, shown()!!.bigContentView).forEach { views ->
            val row = views.apply(context, FrameLayout(context))
            assertEquals(listOf("Call Ann", "Call Ben"), buttons(row).map { it.text.toString() })
        }

        on(TrustedPerson("", "5559876543"))
        val row = shown()!!.contentView.apply(context, FrameLayout(context))
        assertEquals("someone with no name shows by number", 1, buttons(row).size)
        assertTrue(buttons(row).single().text.contains("987"))
    }

    @Test
    fun `a button calls that person with a broadcast, which a locked phone lets through`() {
        on(ANN, BEN)
        val row = shown()!!.contentView.apply(context, FrameLayout(context))

        buttons(row)[1].performClick()

        val sent = shadowOf(context).broadcastIntents.last { it.action == LockScreenCall.ACTION_CALL }
        assertEquals(LockScreenCallReceiver::class.java.name, sent.component?.className)
        LockScreenCallReceiver().onReceive(context, sent)
        assertEquals("tel:" + BEN.number, called().single())
    }

    @Test
    fun `without Android's Phone permission a button opens the screen behind the notification`() {
        shadowOf(context).denyPermissions(Manifest.permission.CALL_PHONE)
        on(ANN)
        val row = shown()!!.contentView.apply(context, FrameLayout(context))

        buttons(row).single().performClick()

        assertEquals(LockScreenCallActivity::class.java.name, shadowOf(context).nextStartedActivity.component?.className)
        assertEquals(emptyList<String>(), called())
    }

    @Test
    fun `a permission taken away since says so and turns the buttons into the screen's`() {
        on(ANN)
        shadowOf(context).denyPermissions(Manifest.permission.CALL_PHONE)

        tapped(ANN.number)

        assertEquals(context.getString(R.string.lock_screen_call_failed), ShadowToast.getTextOfLatestToast())
        val row = shown()!!.contentView.apply(context, FrameLayout(context))
        buttons(row).single().performClick()
        assertEquals(LockScreenCallActivity::class.java.name, shadowOf(context).nextStartedActivity.component?.className)
    }

    @Test
    fun `only someone still on the list is called`() {
        on(ANN)
        tapped(BEN.number)
        LockScreenCall.apply(context, LockScreenCallSettings(enabled = false, people = listOf(ANN)))
        tapped(ANN.number)

        assertEquals(emptyList<String>(), called())
    }

    @Test
    fun `two quick taps place one call, and a later one calls again`() {
        on(ANN)
        tapped(ANN.number)
        now += 1_500L
        tapped(ANN.number)
        assertEquals(1, called().size)

        now += 10_000L
        tapped(ANN.number)
        assertEquals(2, called().size)
    }

    @Test
    fun `the outgoing-call check lets the call through`() {
        on(ANN)
        val identity = PhoneIdentityCanonicalizer.cachedFromContext(context)
        val key = OutgoingCallGuard.bypassKey(identity.canonicalizePhone(ANN.number), identity.homeRegionIso)
        assertFalse(OutgoingCallGuard.isBypassed(key, now))

        tapped(ANN.number)

        assertTrue(OutgoingCallGuard.isBypassed(key, now + 5_000L))
    }

    @Test
    fun `a call counts as placed from here for a minute, by that number only`() {
        on(ANN, BEN)
        assertFalse(LockScreenCall.placed(context, ANN.number))
        tapped(ANN.number)

        now += 30_000L
        assertTrue(LockScreenCall.placed(context, "555-123-4567"))
        assertFalse(LockScreenCall.placed(context, BEN.number))
        assertFalse("a hidden number only right after the tap", LockScreenCall.placed(context, ""))
        now += 31_000L
        assertFalse(LockScreenCall.placed(context, ANN.number))
        now = 5L
        assertFalse("the clock started over with the phone", LockScreenCall.placed(context, ANN.number))
    }

    @Test
    fun `swiped away, it comes back`() {
        on(ANN)
        val swipe = shadowOf(shown()!!.deleteIntent).savedIntent
        notifications.cancelAll()

        LockScreenCallReceiver().onReceive(context, swipe)

        assertEquals("Ann", shown()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun `before the first unlock a restart puts it back from the copy that can be read then`() {
        on(ANN)
        notifications.cancelAll()
        assertTrue(
            context
                .createDeviceProtectedStorageContext()
                .getSharedPreferences("lock_screen_call", Context.MODE_PRIVATE)
                .getString("people", null)
                .orEmpty()
                .contains(ANN.number),
        )

        BootReceiver().onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))

        assertEquals(ANN.name, shown()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun `the full-size screen shows over the lock, calls on a tap and closes`() {
        on(ANN, BEN)
        val screen = Robolectric.buildActivity(LockScreenCallActivity::class.java).setup().get()
        val labels = texts(screen.window.decorView)
        assertTrue(labels.toString(), labels.any { it.startsWith("Call Ann") } && labels.any { it.startsWith("Call Ben") })

        allText(screen.window.decorView).first { it.contentDescription == "Call Ann" }.performClick()

        assertEquals("tel:" + ANN.number, called().single())
        assertTrue(screen.isFinishing)
    }

    @Test
    fun `on that screen without the permission a tap opens the dialer with the number`() {
        shadowOf(context).denyPermissions(Manifest.permission.CALL_PHONE)
        on(ANN)
        val screen = Robolectric.buildActivity(LockScreenCallActivity::class.java).setup().get()

        allText(screen.window.decorView).first { it.contentDescription == "Call Ann" }.performClick()

        val dialed = shadowOf(screen).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dialed.action)
        assertEquals("tel:" + ANN.number, dialed.data?.let { "tel:" + it.schemeSpecificPart })
        assertTrue(screen.isFinishing)
    }

    @Test
    fun `the full-size screen opened after it was turned off closes by itself`() {
        on()
        val screen = Robolectric.buildActivity(LockScreenCallActivity::class.java).setup().get()

        assertTrue(screen.isFinishing)
    }

    private fun on(vararg people: TrustedPerson) = LockScreenCall.apply(context, LockScreenCallSettings(enabled = true, people = people.toList()))

    private fun tapped(number: String) =
        LockScreenCallReceiver().onReceive(
            context,
            Intent(context, LockScreenCallReceiver::class.java).setAction(LockScreenCall.ACTION_CALL).putExtra(LockScreenCall.EXTRA_NUMBER, number),
        )

    private fun shown(): Notification? = shadowOf(notifications).getNotification(NotificationHelper.LOCK_SCREEN_CALL_NOTIFICATION_ID)

    private fun called(): List<String> = shadowOf(telecom).allOutgoingCalls.map { "tel:" + it.address.schemeSpecificPart }

    private fun buttons(row: View): List<TextView> =
        listOf(R.id.lock_screen_call_first, R.id.lock_screen_call_second)
            .mapNotNull { row.findViewById<TextView>(it) }
            .filter { it.visibility == View.VISIBLE }

    private fun texts(view: View): List<String> = allText(view).map { it.text.toString() }

    private fun allText(view: View): List<TextView> =
        when (view) {
            is TextView -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { allText(view.getChildAt(it)) }
            else -> emptyList()
        }

    private companion object {
        val ANN = TrustedPerson("Ann", "+15551234567")
        val BEN = TrustedPerson("Ben", "5559876543")
    }
}
