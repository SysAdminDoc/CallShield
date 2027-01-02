package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.telecom.TelecomManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.FakeFieldCipher
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.SeniorCareSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

/** #78: the missed call as a card over the screen, with two buttons nobody has to look for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS")
class MissedCallCardTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val settings = SeniorCareSettings(enabled = true, missedCallReminders = true, reminderCard = true)

    @Before
    fun setUp() {
        PrivateText.useCipherForTest(FakeFieldCipher())
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MissedCallCard.resetForTests()
    }

    @After
    fun tearDown() {
        audio.mode = AudioManager.MODE_NORMAL
        MissedCallReminders.clear(context)
        idle()
        MissedCallCard.resetForTests()
        ShadowSettings.setCanDrawOverlays(false)
        PrivateText.useCipherForTest(null)
    }

    @Test
    fun `the card says who called and how long ago, and keeps the time right`() {
        miss(DAUGHTER, "Daughter", minutesAgo = 5)

        assertEquals(listOf("Daughter", "Missed call, 5 minutes ago", "Call back", "OK"), texts())
        val params = card().layoutParams as WindowManager.LayoutParams
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
        assertEquals("the app under it can still be used", 0, params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
    }

    @Test
    fun `several calls from one person are counted, and other callers wait under the latest`() {
        miss(DAUGHTER, "Daughter", minutesAgo = 9)
        miss(DAUGHTER, "Daughter", minutesAgo = 7)
        miss(SON, "Son", minutesAgo = 20)

        assertEquals(listOf("Daughter", "2 missed calls, the last 7 minutes ago", "and 1 more caller", "Call back", "OK"), texts())

        button("OK").performClick()
        idle()
        assertEquals(listOf("Son", "Missed call, 20 minutes ago", "Call back", "OK"), texts())
        button("OK").performClick()
        idle()
        assertNull(MissedCallCard.shownForTests)
        assertEquals(emptyList<MissedCall>(), MissedCallReminders.open(context))
        assertEquals(0, context.getSystemService(NotificationManager::class.java).activeNotifications.size)
    }

    @Test
    fun `Call back dials by itself once that's allowed, and ends the reminder`() {
        shadowOf(context).grantPermissions(Manifest.permission.CALL_PHONE)
        miss(DAUGHTER, "Daughter")

        button("Call back").performClick()
        idle()

        val call = shadowOf(context.getSystemService(TelecomManager::class.java)).allOutgoingCalls.single()
        assertEquals("tel", call.address.scheme)
        assertEquals(DAUGHTER, call.address.schemeSpecificPart)
        assertNull("no dialer in between", shadowOf(context).nextStartedActivity)
        assertNull(MissedCallCard.shownForTests)
        assertEquals(emptyList<MissedCall>(), MissedCallReminders.open(context))
    }

    @Test
    fun `without the phone permission Call back opens the dialer with the number`() {
        miss(DAUGHTER, "Daughter")

        button("Call back").performClick()
        idle()

        val started = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, started.action)
        assertEquals(DAUGHTER, started.data?.schemeSpecificPart)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(MissedCallCard.shownForTests)
    }

    @Test
    fun `the card steps aside for a call and comes back once it's over`() {
        miss(DAUGHTER, "Daughter")
        audio.mode = AudioManager.MODE_IN_CALL

        MissedCallCard.pause()
        assertNull(MissedCallCard.shownForTests)
        // The end of the call is announced before the phone's own state has changed.
        MissedCallCard.resume(context)
        assertNull(MissedCallCard.shownForTests)

        audio.mode = AudioManager.MODE_NORMAL
        idleFor(2_500)
        assertNotNull(MissedCallCard.shownForTests)
    }

    @Test
    fun `an unlock leaves the card up, and talking to the person takes it away`() {
        miss(DAUGHTER, "Daughter")

        MissedCallReminders.userPresent(context)
        idle()
        assertNotNull(MissedCallCard.shownForTests)

        runBlocking { MissedCallReminders.talkedTo(context, DAUGHTER) }
        idle()
        assertNull(MissedCallCard.shownForTests)
    }

    @Test
    fun `a card lost with the process comes back at the next reminder, and goes when it's switched off`() {
        miss(DAUGHTER, "Daughter")
        MissedCallCard.resetForTests()

        runBlocking { MissedCallReminders.restoreCard(context, settings) }
        idle()
        assertEquals("Daughter", texts().first())

        runBlocking { MissedCallReminders.restoreCard(context, settings.copy(reminderCard = false)) }
        idle()
        assertNull(MissedCallCard.shownForTests)
    }

    @Test
    fun `with the card up the notification goes in without popping up over it`() {
        miss(DAUGHTER, "Daughter")
        assertEquals(Notification.GROUP_ALERT_SUMMARY, notice().groupAlertBehavior)

        MissedCallReminders.clear(context)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        miss(DAUGHTER, "Daughter")
        assertEquals("a locked phone shows no card yet", Notification.GROUP_ALERT_ALL, notice().groupAlertBehavior)

        MissedCallReminders.clear(context)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        MissedCallReminders.add(context, call(DAUGHTER, "Daughter"), settings.copy(reminderCard = false))
        idle()
        assertEquals(Notification.GROUP_ALERT_ALL, notice().groupAlertBehavior)
    }

    @Test
    fun `no card without its switch or without display over other apps`() {
        MissedCallReminders.add(context, call(DAUGHTER, "Daughter"), settings.copy(reminderCard = false))
        idle()
        assertNull(MissedCallCard.shownForTests)

        ShadowSettings.setCanDrawOverlays(false)
        miss(SON, "Son")
        assertNull(MissedCallCard.shownForTests)
    }

    @Test
    fun `the buttons are tall, large and say who they're for`() {
        miss(DAUGHTER, "Daughter")
        val density = context.resources.displayMetrics.density

        listOf("Call back" to "Call Daughter back", "OK" to "OK, I've seen the missed call from Daughter").forEach { (label, spoken) ->
            val button = button(label)
            assertTrue(label, button.minHeight >= 72 * density)
            assertEquals(spoken, button.contentDescription)
            assertFalse("$label isn't shouted", button.isAllCaps)
        }
    }

    @Test
    fun `the card and the notice change language with the app`() {
        miss(DAUGHTER, "Daughter")
        val english = texts()

        RuntimeEnvironment.setQualifiers("+tr")
        runBlocking { MissedCallReminders.languageChanged(context) }
        idle()

        assertNotEquals(english, texts())
        assertTrue(texts().contains(context.getString(R.string.post_call_call_back)))
        assertEquals(context.getString(R.string.senior_missed_call_text), notice().extras.getString(Notification.EXTRA_TEXT))
    }

    private fun notice(): Notification =
        context
            .getSystemService(NotificationManager::class.java)
            .activeNotifications
            .single()
            .notification

    private fun miss(
        number: String,
        name: String,
        minutesAgo: Int = 1,
    ) {
        MissedCallReminders.add(context, call(number, name, minutesAgo), settings)
        idle()
    }

    private fun call(
        number: String,
        name: String,
        minutesAgo: Int = 1,
    ) = MissedCall(number, name, System.currentTimeMillis() - minutesAgo * 60_000L)

    private fun card(): View = checkNotNull(MissedCallCard.shownForTests)

    private fun views(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun texts(): List<String> = views(card()).filterIsInstance<TextView>().map { it.text.toString() }

    private fun button(label: String): Button = views(card()).filterIsInstance<Button>().single { it.text.toString() == label }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private companion object {
        const val DAUGHTER = "+15551234567"
        const val SON = "+15559876543"
    }
}
