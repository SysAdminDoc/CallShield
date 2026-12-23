package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.NightHours
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SpamRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Who "Softer at night" (#53) turns down, and who it never does. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class NightRulesTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val instance = SpamRepository::class.java.getDeclaredField("instance").apply { isAccessible = true }
    private var before: Any? = null
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var callLog: OutgoingCalls

    // The same start and end cover the whole day, so the clock doesn't matter.
    private val allDay = SeniorCareSettings(enabled = true, softerAtNight = true, nightStartMinutes = 0, nightEndMinutes = 0)

    @Before
    fun setUp() {
        callLog = Robolectric.setupContentProvider(OutgoingCalls::class.java, CallLog.Calls.CONTENT_URI.authority)
        fixture = IsolatedRepositoryFixture(application)
        before = instance.get(null)
        instance.set(null, fixture.repository)
        shadowOf(application).grantPermissions(Manifest.permission.READ_CALL_LOG)
    }

    @After
    fun tearDown() {
        instance.set(null, before)
        fixture.close()
    }

    private fun softens(
        number: String,
        settings: SeniorCareSettings = allDay,
    ): Boolean = runBlocking { NightRules.softensCall(application, settings, number) }

    private fun softensApp(
        name: String,
        settings: SeniorCareSettings = allDay,
    ): Boolean = runBlocking { NightRules.softensAppCall(application, settings, name) }

    @Test
    fun `an ordinary or hidden caller is kept soft, and only inside the hours`() {
        val now = NightHours.now()
        val later = allDay.copy(nightStartMinutes = (now + 60) % NightHours.MINUTES_PER_DAY, nightEndMinutes = (now + 120) % NightHours.MINUTES_PER_DAY)

        assertTrue(softens(STRANGER))
        assertTrue(softens(""))
        assertTrue(softensApp("Someone"))
        assertFalse(softens(STRANGER, later))
        assertFalse(softens(STRANGER, allDay.copy(enabled = false)))
    }

    @Test
    fun `an emergency number is never turned down`() {
        assertFalse(softens("911"))
        assertFalse(softens("911", allDay.copy(nightTrustedExempt = false)))
    }

    @Test
    fun `calls inside the emergency callback window ring as usual`() {
        val window = CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES * 60_000L
        callLog.dialed = listOf("911" to System.currentTimeMillis() - window / 2)
        assertFalse(softens(STRANGER))
        assertFalse(softens(""))
        assertFalse(softensApp("Someone", allDay.copy(nightTrustedExempt = false)))

        callLog.dialed = listOf("911" to System.currentTimeMillis() - window - 60_000L, STRANGER to System.currentTimeMillis())
        assertTrue(softens(STRANGER))

        // Settings can make the window longer; the switch next to it doesn't matter here.
        runBlocking {
            fixture.repository.editPreferences {
                it[SpamRepository.KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES] = CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES * 2
                it[SpamRepository.KEY_EMERGENCY_CALLBACK_GRACE] = false
            }
        }
        assertFalse(softens(STRANGER))
    }

    @Test
    fun `a number on the allow list rings as usual unless that switch is off`() {
        runBlocking { fixture.repository.addToWhitelist(FRIEND, name = "Daughter") }

        assertFalse(softens(FRIEND))
        assertTrue(softens(FRIEND, allDay.copy(nightTrustedExempt = false)))
        assertFalse("an app shows her name instead of the number", softensApp("daughter "))
        assertTrue(softensApp("Daughter", allDay.copy(nightTrustedExempt = false)))
        assertTrue(softensApp(""))
    }

    @Test
    fun `without call log access nothing is turned down`() {
        shadowOf(application).denyPermissions(Manifest.permission.READ_CALL_LOG)

        assertFalse(softens(STRANGER))
        assertFalse(softensApp("Someone"))
    }

    @Test
    fun `a lookup that fails leaves the ring alone`() {
        callLog.broken = true

        assertFalse(softens(STRANGER))
    }

    @Test
    fun `an allow list that can't be read leaves the ring alone`() {
        fixture.damageTable("whitelist")

        assertFalse(softens(FRIEND))
        assertFalse(softensApp("Daughter"))
        assertTrue("nothing to look up", softens(FRIEND, allDay.copy(nightTrustedExempt = false)))
    }

    /** The outgoing calls [CallbackDetector.hasRecentEmergencyCall] asks for, each as its number and time. */
    class OutgoingCalls : ContentProvider() {
        var dialed: List<Pair<String, Long>> = emptyList()
        var broken = false

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            check(!broken) { "the call log is broken" }
            val rows = MatrixCursor(arrayOf(CallLog.Calls.NUMBER))
            val args = selectionArgs.orEmpty()
            if (args.size == 2 && args[0] == CallLog.Calls.OUTGOING_TYPE.toString()) {
                dialed.filter { it.second > args[1].toLong() }.forEach { rows.addRow(arrayOf<Any>(it.first)) }
            }
            return rows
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
        const val STRANGER = "+12125550123"
        const val FRIEND = "+12125550177"
    }
}
