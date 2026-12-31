package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.data.FakeFieldCipher
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.ui.CallBackActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadows.ShadowSettings

/** #78: a missed call that's been dealt with takes its reminders, notification and card with it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MissedCallSettledTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val settings = SeniorCareSettings(enabled = true, missedCallReminders = true)
    private val missedAt = System.currentTimeMillis() - 5 * MINUTE

    // CallShieldApp sets this in onCreate, which a plain Application never runs.
    private val appScope = CallShieldApp::class.java.getDeclaredField("appScope").apply { isAccessible = true }
    private val scopeBefore: Any? = appScope.get(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() {
        appScope.set(null, scope)
        PrivateText.useCipherForTest(FakeFieldCipher())
        MissedCallCard.resetForTests()
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS, Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        MissedCallReminders.clear(context)
        idle()
        scope.cancel()
        appScope.set(null, scopeBefore)
        ShadowSettings.setCanDrawOverlays(false)
        PhoneLog.rows = emptyList()
        Contacts.numbers = emptyMap()
        PrivateText.useCipherForTest(null)
    }

    @Test
    fun `calling the person back ends the reminder and takes its notification down`() {
        miss(DAUGHTER, "Daughter")
        miss(SON, "Son")
        log(PhoneLog.Row("5551234567", missedAt + 2 * MINUTE, CallLog.Calls.OUTGOING_TYPE))

        runBlocking { MissedCallReminders.settleFromCallLog(context) }

        assertEquals(listOf(SON), openNumbers())
        assertEquals(setOf(ReminderBook.notificationId(SON)), shownIds())
        assertNotNull("the other one still reminds", alarms.nextAlarm())
    }

    @Test
    fun `picking up when they ring again ends it, here or on another device`() {
        listOf(CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE).forEach { type ->
            miss(DAUGHTER, "Daughter")
            log(PhoneLog.Row(DAUGHTER, missedAt + MINUTE, type))

            runBlocking { MissedCallReminders.settleFromCallLog(context) }

            assertEquals("type $type", emptyList<String>(), openNumbers())
            assertEquals("type $type", emptySet<Int>(), shownIds())
            assertNull("type $type", alarms.nextAlarm())
        }
    }

    @Test
    fun `an earlier call, another missed one or a stranger's call settles nothing`() {
        miss(DAUGHTER, "Daughter")
        log(
            PhoneLog.Row(DAUGHTER, missedAt - MINUTE, CallLog.Calls.OUTGOING_TYPE),
            PhoneLog.Row(DAUGHTER, missedAt + MINUTE, CallLog.Calls.MISSED_TYPE),
            PhoneLog.Row(DAUGHTER, missedAt + MINUTE, CallLog.Calls.REJECTED_TYPE),
            PhoneLog.Row(SON, missedAt + MINUTE, CallLog.Calls.INCOMING_TYPE),
        )

        runBlocking { MissedCallReminders.settleFromCallLog(context) }

        assertEquals(listOf(DAUGHTER), openNumbers())
    }

    @Test
    fun `calling the same contact's other number counts`() {
        miss(DAUGHTER, "Daughter")
        Robolectric.setupContentProvider(Contacts::class.java, ContactsContract.AUTHORITY)
        Contacts.numbers = mapOf(DAUGHTER to "daughter-key", DAUGHTERS_WORK to "daughter-key", SON to "son-key")

        runBlocking { MissedCallReminders.talkedTo(context, SON) }
        assertEquals(listOf(DAUGHTER), openNumbers())

        runBlocking { MissedCallReminders.talkedTo(context, DAUGHTERS_WORK) }
        assertEquals(emptyList<String>(), openNumbers())
        assertEquals(emptySet<Int>(), shownIds())
    }

    @Test
    fun `after an unlock the notification stays, quiet, and calling back still takes it down`() {
        miss(DAUGHTER, "Daughter")

        MissedCallReminders.userPresent(context)

        assertNull("no more reminders", alarms.nextAlarm())
        assertEquals(emptyList<MissedCall>(), MissedCallReminders.due(context, settings))
        assertEquals(setOf(ReminderBook.notificationId(DAUGHTER)), shownIds())

        runBlocking { MissedCallReminders.talkedTo(context, DAUGHTER) }
        assertEquals(emptySet<Int>(), shownIds())
    }

    /** The unlock broadcast only reaches a running process, so a phone that had stopped CallShield went on reminding. */
    @Test
    fun `an unlock the app wasn't running for is noticed at the next reminder`() {
        shadowOf(keyguard).setKeyguardLocked(true)
        miss(DAUGHTER, "Daughter")
        assertFalse("still locked", MissedCallReminders.unlockedSince(context))

        shadowOf(keyguard).setKeyguardLocked(false)
        assertTrue(MissedCallReminders.unlockedSince(context))
    }

    @Test
    fun `a phone with no lock screen isn't taken for an unlocked one`() {
        shadowOf(keyguard).setKeyguardLocked(false)
        miss(DAUGHTER, "Daughter")

        assertFalse(MissedCallReminders.unlockedSince(context))
        assertFalse(MissedCallReminders.unlockedSince(context))
    }

    @Test
    fun `a swiped notification stops counting, and a swiped card's notification goes`() {
        miss(DAUGHTER, "Daughter")
        miss(SON, "Son")

        notifications.cancel(ReminderBook.notificationId(DAUGHTER))
        assertEquals(listOf(SON), MissedCallReminders.due(context, settings).map { it.number })

        MissedCallReminders.dismissed(context, SON)
        assertEquals(emptySet<Int>(), shownIds())
        assertNull(alarms.nextAlarm())
    }

    @Test
    fun `opening Recent calls ends them only with that switch on`() {
        miss(DAUGHTER, "Daughter")

        SeniorCare.onSettings(context, settings)
        runBlocking { MissedCallReminders.callsLookedAt(context) }
        assertEquals(listOf(DAUGHTER), openNumbers())

        SeniorCare.onSettings(context, settings.copy(recentsEndReminders = true))
        runBlocking { MissedCallReminders.callsLookedAt(context) }
        assertEquals(emptyList<String>(), openNumbers())
        assertEquals(emptySet<Int>(), shownIds())
        SeniorCare.onSettings(context, SeniorCareSettings())
        idle()
    }

    @Test
    fun `tapping the notification ends its reminder and opens the dialer with the number`() {
        miss(DAUGHTER, "Daughter")
        val posted = notifications.activeNotifications.single().notification
        val tap = shadowOf(posted.contentIntent)
        assertEquals(CallBackActivity::class.java.name, tap.savedIntent.component?.className)

        val activity = Robolectric.buildActivity(CallBackActivity::class.java, tap.savedIntent).create().get()

        assertTrue(activity.isFinishing)
        val dialed = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dialed.action)
        assertEquals("tel:" + Uri.encode(DAUGHTER, "+"), Uri.decode(dialed.dataString))
        assertEquals(emptyList<String>(), openNumbers())
        assertNull(alarms.nextAlarm())
    }

    private fun miss(
        number: String,
        name: String,
    ) = MissedCallReminders.add(context, MissedCall(number, name, missedAt), settings)

    private fun log(vararg rows: PhoneLog.Row) {
        PhoneLog.rows = rows.toList()
        Robolectric.setupContentProvider(PhoneLog::class.java, CallLog.AUTHORITY)
    }

    private fun openNumbers(): List<String> = MissedCallReminders.open(context).map { it.number }

    private fun shownIds(): Set<Int> = notifications.activeNotifications.map { it.id }.toSet()

    private fun AlarmManager.nextAlarm() = shadowOf(this).peekNextScheduledAlarm()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    class PhoneLog : ReadOnlyProvider() {
        data class Row(
            val number: String,
            val date: Long,
            val type: Int,
        )

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val after = requireNotNull(selectionArgs).single().toLong()
            return MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE, CallLog.Calls.CACHED_NAME)).apply {
                rows.filter { it.date > after }.forEach { addRow(arrayOf<Any?>(it.number, it.date, it.type, null)) }
            }
        }

        companion object {
            @Volatile
            var rows: List<Row> = emptyList()
        }
    }

    /** The phone's contacts, as the lookup by number answers: the key of the contact that has it. */
    class Contacts : ReadOnlyProvider() {
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(requireNotNull(projection)).apply {
                assertEquals(listOf(ContactsContract.PhoneLookup.LOOKUP_KEY), projection.toList())
                numbers[uri.lastPathSegment]?.let { addRow(arrayOf(it)) }
            }

        companion object {
            @Volatile
            var numbers: Map<String, String> = emptyMap()
        }
    }

    abstract class ReadOnlyProvider : ContentProvider() {
        override fun onCreate() = true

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

    private companion object {
        const val MINUTE = 60_000L
        const val DAUGHTER = "+15551234567"
        const val DAUGHTERS_WORK = "+15552223333"
        const val SON = "+15559876543"
    }
}
