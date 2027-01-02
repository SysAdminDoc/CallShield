package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #57: a messenger button calls the number in WhatsApp, Telegram or MAX.
 * The contact's own call row comes first, found by the app's account type,
 * and the app's chat link or the app itself is the fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MessengerCallsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val all = MessengerCalls.packageNames

    @Test
    fun `only installed apps that aren't switched off get a button, in catalog order`() {
        assertEquals(MessengerApp.entries, MessengerCalls.visible(installed = all, switchedOff = emptySet()))
        assertEquals(
            listOf(MessengerApp.TELEGRAM),
            MessengerCalls.visible(installed = setOf(TELEGRAM, "com.example.other"), switchedOff = emptySet()),
        )
        assertEquals(
            listOf(MessengerApp.MAX, MessengerApp.TELEGRAM),
            MessengerCalls.visible(installed = all, switchedOff = setOf(WHATSAPP)),
        )
        assertEquals(emptyList<MessengerApp>(), MessengerCalls.visible(installed = emptySet(), switchedOff = emptySet()))
    }

    @Test
    fun `a number's chosen app comes first, unless it has no button`() {
        assertEquals(
            listOf(MessengerApp.TELEGRAM, MessengerApp.MAX, MessengerApp.WHATSAPP),
            MessengerCalls.visible(installed = all, switchedOff = emptySet(), preferred = TELEGRAM),
        )
        assertEquals(
            listOf(MessengerApp.MAX, MessengerApp.TELEGRAM),
            MessengerCalls.visible(installed = all, switchedOff = setOf(WHATSAPP), preferred = WHATSAPP),
        )
    }

    @Test
    fun `voice call rows count, video calls and chat rows don't`() {
        assertTrue(MessengerCalls.isVoiceCallMime(WHATSAPP_VOICE))
        assertTrue(MessengerCalls.isVoiceCallMime(TELEGRAM_CALL))
        assertFalse(MessengerCalls.isVoiceCallMime(WHATSAPP_VIDEO))
        assertFalse(MessengerCalls.isVoiceCallMime(WHATSAPP_PROFILE))
        assertFalse(MessengerCalls.isVoiceCallMime(TELEGRAM_PROFILE))
        assertFalse(MessengerCalls.isVoiceCallMime(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE))
    }

    @Test
    fun `a contact with several call rows gets the one for this number`() {
        val home = ContactDataRow(1, WHATSAPP_VOICE, data1 = "12125550100@s.whatsapp.net")
        val mobile = ContactDataRow(2, WHATSAPP_VOICE, data1 = "12125550123@s.whatsapp.net")
        val video = ContactDataRow(3, WHATSAPP_VIDEO, data1 = "12125550123@s.whatsapp.net")

        assertEquals(mobile, MessengerCalls.pickCallRow(listOf(video, home, mobile), "+1 212-555-0123"))
        assertNull("another of the contact's numbers isn't called", MessengerCalls.pickCallRow(listOf(home, mobile), "+12125559999"))
        assertNull("not even when it's the only call row", MessengerCalls.pickCallRow(listOf(video, home), "+12125550123"))
        assertNull(MessengerCalls.pickCallRow(listOf(video), "+12125550123"))
        assertNull(MessengerCalls.pickCallRow(emptyList(), "+12125550123"))
    }

    /** Telegram's DATA1 is a user ID, and its summary only shows a number the person shares. */
    @Test
    fun `a call row that names no number is used only when it's the contact's one`() {
        val hidden = ContactDataRow(4, TELEGRAM_CALL, data1 = "5551234567890", summary = "Voice call")
        val other = ContactDataRow(5, TELEGRAM_CALL, data1 = "5559876543210", summary = "Voice call")
        val shown = ContactDataRow(6, TELEGRAM_CALL, data1 = "777", summary = "Voice call +1 212 555 0100")

        assertEquals(hidden, MessengerCalls.pickCallRow(listOf(hidden), "+12125550123"))
        assertNull("no guess between two", MessengerCalls.pickCallRow(listOf(hidden, other), "+12125550123"))
        assertEquals(shown, MessengerCalls.pickCallRow(listOf(hidden, shown), "+12125550100"))
        assertNull(MessengerCalls.pickCallRow(listOf(shown), "+12125550123"))
    }

    /** Work in New York and home in Los Angeles can share the last seven digits. */
    @Test
    fun `numbers that differ only in the area code aren't taken for each other`() {
        val newYork = ContactDataRow(7, WHATSAPP_VOICE, data1 = "12125550123@s.whatsapp.net", summary = "Voice call +1 212-555-0123")
        val losAngeles = ContactDataRow(8, WHATSAPP_VOICE, data1 = "13105550123@s.whatsapp.net", summary = "Voice call +1 310-555-0123")

        assertEquals(losAngeles, MessengerCalls.pickCallRow(listOf(newYork, losAngeles), "+13105550123"))
        assertNull(MessengerCalls.pickCallRow(listOf(newYork), "+13105550123"))
        assertEquals("no country code", losAngeles, MessengerCalls.pickCallRow(listOf(newYork, losAngeles), "(310) 555-0123"))
        val london = ContactDataRow(9, WHATSAPP_VOICE, data1 = "447700900123:4@s.whatsapp.net")
        assertEquals("a leading 0 for the country code", london, MessengerCalls.pickCallRow(listOf(london), "07700 900123", homes = listOf("GB")))
    }

    /** A hidden Telegram number is the contact's only one or it could be any of them. */
    @Test
    fun `a call row that names no number isn't used for a contact with several numbers`() {
        val hidden = ContactDataRow(4, TELEGRAM_CALL, data1 = "5551234567890", summary = "Voice call")

        assertNull(MessengerCalls.pickCallRow(listOf(hidden), "+12125550123") { false })
        assertEquals(hidden, MessengerCalls.pickCallRow(listOf(hidden), "+12125550123") { true })
    }

    @Test
    fun `the contact's saved numbers decide whether a hidden one can be called`() {
        val provider = contacts()
        provider.hideTelegramNumber = true

        fun telegram() = MessengerCalls.target(MessengerApp.TELEGRAM, NUMBER, true, context.contentResolver, context.packageManager)

        provider.phones = listOf("(212) 555-0123", "+1 212-555-0123")
        assertEquals("one number, spelled twice", Uri.parse("content://com.android.contacts/data/711"), telegram()!!.intent.data)

        provider.phones = listOf("(212) 555-0123", "(310) 555-0199")
        assertTrue("two numbers", telegram() is MessengerCallTarget.Fallback)
    }

    @Test
    fun `a call row opens in its own app with the row's type`() {
        val intent = MessengerCalls.callRowIntent(MessengerApp.WHATSAPP, ContactDataRow(42, WHATSAPP_VOICE))

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(Uri.parse("content://com.android.contacts/data/42"), intent.data)
        assertEquals(WHATSAPP_VOICE, intent.type)
        assertEquals(WHATSAPP, intent.`package`)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `without a call row WhatsApp opens a chat with the number`() {
        val intent = MessengerCalls.fallbackIntent(MessengerApp.WHATSAPP, "+1 (212) 555-0123", context.packageManager)!!

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://wa.me/12125550123", intent.dataString)
        assertEquals(WHATSAPP, intent.`package`)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `without a call row Telegram looks the number up`() {
        val intent = MessengerCalls.fallbackIntent(MessengerApp.TELEGRAM, "+12125550123", context.packageManager)!!

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("tg://resolve?phone=12125550123", intent.dataString)
        assertEquals(TELEGRAM, intent.`package`)
    }

    @Test
    fun `MAX has no number link, so it opens the app, and nothing when it's missing`() {
        assertNull(MessengerCalls.fallbackIntent(MessengerApp.MAX, "+79161234567", context.packageManager))

        installWithLauncher(MAX)
        val intent = MessengerCalls.fallbackIntent(MessengerApp.MAX, "+79161234567", context.packageManager)!!

        assertEquals(MAX, intent.component?.packageName ?: intent.`package`)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `the contact's call row wins, found by the app's account type`() {
        val provider = contacts()

        val target = MessengerCalls.target(MessengerApp.WHATSAPP, NUMBER, true, context.contentResolver, context.packageManager)

        assertTrue(target is MessengerCallTarget.CallRow)
        assertEquals(Uri.parse("content://com.android.contacts/data/701"), target!!.intent.data)
        assertEquals(WHATSAPP_VOICE, target.intent.type)
        assertEquals(WHATSAPP, target.intent.`package`)
        assertEquals(listOf(WHATSAPP), provider.accountTypes)

        val telegram = MessengerCalls.target(MessengerApp.TELEGRAM, NUMBER, true, context.contentResolver, context.packageManager)
        assertEquals(Uri.parse("content://com.android.contacts/data/711"), telegram!!.intent.data)
        assertEquals(TELEGRAM_CALL, telegram.intent.type)
    }

    @Test
    fun `without contacts access only the fallback is used and contacts aren't read`() {
        val provider = contacts()

        val target = MessengerCalls.target(MessengerApp.WHATSAPP, NUMBER, false, context.contentResolver, context.packageManager)

        assertTrue(target is MessengerCallTarget.Fallback)
        assertEquals("https://wa.me/12125550123", target!!.intent.dataString)
        assertEquals(0, provider.queries)
    }

    @Test
    fun `a number that isn't a contact, or a contact without the app, gets the fallback`() {
        contacts()

        val stranger = MessengerCalls.target(MessengerApp.WHATSAPP, "+12125559999", true, context.contentResolver, context.packageManager)
        assertTrue(stranger is MessengerCallTarget.Fallback)

        installWithLauncher(MAX)
        val noMaxAccount = MessengerCalls.target(MessengerApp.MAX, NUMBER, true, context.contentResolver, context.packageManager)
        assertTrue(noMaxAccount is MessengerCallTarget.Fallback)
    }

    @Test
    fun `a contacts provider that refuses leaves the fallback`() {
        contacts().refuse = true

        val target = MessengerCalls.target(MessengerApp.TELEGRAM, NUMBER, true, context.contentResolver, context.packageManager)

        assertTrue(target is MessengerCallTarget.Fallback)
        assertEquals("tg://resolve?phone=12125550123", target!!.intent.dataString)
    }

    @Test
    fun `MAX missing and no contact row means no target`() {
        contacts()

        assertNull(MessengerCalls.target(MessengerApp.MAX, NUMBER, true, context.contentResolver, context.packageManager))
    }

    @Test
    fun `each number's choice is kept up to the cap, the oldest dropped first`() {
        var map = LinkedHashMap<String, String>()
        repeat(MessengerCallDefaults.MAX_ENTRIES) { map = MessengerCallDefaults.with(map, "+1212555%04d".format(it), WHATSAPP) }
        assertEquals(MessengerCallDefaults.MAX_ENTRIES, map.size)

        // Choosing again moves a number to the newest end, so it outlives the rest.
        map = MessengerCallDefaults.with(map, "+12125550000", TELEGRAM)
        map = MessengerCallDefaults.with(map, "+19999999999", MAX)

        assertEquals(MessengerCallDefaults.MAX_ENTRIES, map.size)
        assertFalse("oldest dropped", "+12125550001" in map)
        assertEquals(TELEGRAM, map["+12125550000"])
        assertEquals(MAX, map["+19999999999"])
        assertEquals("+19999999999", map.keys.last())
    }

    @Test
    fun `Phone clears a number's choice and an unknown app is refused`() {
        val start = MessengerCallDefaults.with(emptyMap(), NUMBER, WHATSAPP)

        assertEquals(emptyMap<String, String>(), MessengerCallDefaults.with(start, NUMBER, null))
        assertEquals(emptyMap<String, String>(), MessengerCallDefaults.with(start, NUMBER, "com.example.other"))
    }

    @Test
    fun `stored choices survive a round trip and bad lines are dropped`() {
        val map = MessengerCallDefaults.with(MessengerCallDefaults.with(emptyMap(), NUMBER, WHATSAPP), "+447700900123", TELEGRAM)

        assertEquals(map, MessengerCallDefaults.decode(MessengerCallDefaults.encode(map)))
        val stored = listOf("junk", "=com.whatsapp", "+15550001=com.example.other", "$NUMBER=$MAX").joinToString("\n")
        assertEquals(mapOf(NUMBER to MAX), MessengerCallDefaults.decode(stored))
        assertEquals(emptyMap<String, String>(), MessengerCallDefaults.decode(null))
    }

    private fun installWithLauncher(packageName: String) {
        val pm = shadowOf(context.packageManager)
        pm.installPackage(
            PackageInfo().apply {
                this.packageName = packageName
                applicationInfo =
                    ApplicationInfo().apply {
                        this.packageName = packageName
                        name = packageName
                    }
            },
        )
        val component = ComponentName(packageName, "$packageName.MainActivity")
        pm.addActivityIfNotPresent(component)
        pm.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName),
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        this.packageName = packageName
                        name = component.className
                    }
            },
        )
    }

    private fun contacts(): FakeContacts = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()

    /**
     * One contact, NUMBER, with a WhatsApp raw contact (profile, voice and
     * video rows) and a Telegram one (profile and call rows).
     */
    class FakeContacts : ContentProvider() {
        var queries = 0
        var refuse = false
        var hideTelegramNumber = false
        var phones = listOf("+12125550123")
        val accountTypes = mutableListOf<String>()

        private val rawContacts = mapOf(70L to WHATSAPP, 71L to TELEGRAM)
        private val dataRows =
            listOf(
                arrayOf<Any?>(700L, 70L, WHATSAPP_PROFILE, "12125550123@s.whatsapp.net", "Message +1 212-555-0123"),
                arrayOf<Any?>(701L, 70L, WHATSAPP_VOICE, "12125550123@s.whatsapp.net", "Voice call +1 212-555-0123"),
                arrayOf<Any?>(702L, 70L, WHATSAPP_VIDEO, "12125550123@s.whatsapp.net", "Video call +1 212-555-0123"),
                arrayOf<Any?>(710L, 71L, TELEGRAM_PROFILE, "1234567", "Message +1 212-555-0123"),
                arrayOf<Any?>(711L, 71L, TELEGRAM_CALL, "1234567", "Call +1 212-555-0123"),
            )

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queries++
            if (refuse) throw SecurityException("no contacts access")
            val cursor = MatrixCursor(arrayOf(*projection.orEmpty()))
            val segments = uri.pathSegments
            if (uri.path == "/data/phones") {
                require(selection.orEmpty().contains("IN (7)")) { selection.orEmpty() }
                phones.forEach { cursor.addRow(arrayOf<Any?>(it)) }
                return cursor
            }
            when (segments.firstOrNull()) {
                "phone_lookup" -> {
                    val digits = segments.last().filter { it.isDigit() }
                    if (digits.endsWith("2125550123")) cursor.addRow(arrayOf<Any?>(7L))
                }

                "raw_contacts" -> {
                    val type = selectionArgs.orEmpty().single()
                    accountTypes += type
                    require(selection.orEmpty().contains("IN (7)")) { selection.orEmpty() }
                    rawContacts.filterValues { it == type }.keys.forEach { cursor.addRow(arrayOf<Any?>(it)) }
                }

                "data" -> {
                    val ids =
                        selection
                            .orEmpty()
                            .substringAfter("IN (")
                            .substringBefore(")")
                            .split(",")
                            .map { it.trim().toLong() }
                    dataRows.filter { (it[1] as Long) in ids }.forEach { row ->
                        val summary = if (hideTelegramNumber && row[1] == 71L) "Voice call" else row[4]
                        cursor.addRow(arrayOf(row[0], row[2], row[3], summary))
                    }
                }
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private companion object {
        const val NUMBER = "+12125550123"
        const val WHATSAPP = "com.whatsapp"
        const val TELEGRAM = "org.telegram.messenger"
        const val MAX = "ru.oneme.app"
        const val WHATSAPP_VOICE = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
        const val WHATSAPP_VIDEO = "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
        const val WHATSAPP_PROFILE = "vnd.android.cursor.item/vnd.com.whatsapp.profile"
        const val TELEGRAM_CALL = "vnd.android.cursor.item/vnd.org.telegram.messenger.android.call"
        const val TELEGRAM_PROFILE = "vnd.android.cursor.item/vnd.org.telegram.messenger.android.profile"
    }
}
