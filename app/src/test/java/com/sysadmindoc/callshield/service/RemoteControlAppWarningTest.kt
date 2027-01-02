package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.UnknownCallWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A phone scammer talks someone into installing AnyDesk or a similar app and
 * takes over the phone. An app like that arriving during a stranger's call, or
 * in the 10 minutes after it, gets one warning that names it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class RemoteControlAppWarningTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var now = 1_700_000_000_000L
    private var enabled = true
    private var known = emptySet<String>()
    private val window = UnknownCallWindow { now }
    private var call = 0L

    @Before
    fun setUp() {
        // Any test that lets a call through can leave one being watched.
        runBlocking { RemoteControlAppWarning.resetForTests(context) }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        RemoteControlAppWarning.scope = CoroutineScope(Dispatchers.Unconfined)
        RemoteControlAppWarning.readEnabled = { enabled }
        RemoteControlAppWarning.isKnownCaller = { _, number -> number in known }
    }

    @After
    fun tearDown() {
        runBlocking { RemoteControlAppWarning.resetForTests(context) }
        window.clear()
    }

    @Test
    fun `an app installed during a stranger's call gets one warning that names it`() {
        strangerCalls()
        now += 2 * MINUTE
        install(ANYDESK)

        val warning = warnings().single()
        assertEquals("Hang up and remove AnyDesk", warning.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(
            context.getString(R.string.notif_remote_control_app_text, PhoneFormatter.formatIsolated(STRANGER)),
            warning.extras.getString(Notification.EXTRA_TEXT),
        )
        assertEquals(NotificationHelper.CHANNEL_CODE_DURING_CALL, warning.channelId)
        val opens = shadowOf(warning.contentIntent).savedIntent
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opens.action)
        assertEquals(Uri.parse("package:$ANYDESK"), opens.data)
    }

    @Test
    fun `removing the app takes its warning down, and putting it back warns again`() {
        strangerCalls()
        install(ANYDESK)
        install(RUSTDESK)

        val gone = Intent(Intent.ACTION_PACKAGE_FULLY_REMOVED, Uri.parse("package:$ANYDESK"))
        RemoteControlAppRemovedReceiver().onReceive(context, gone)
        assertEquals("Hang up and remove RustDesk", warnings().single().extras.getString(Notification.EXTRA_TITLE))

        now += MINUTE
        install(ANYDESK)
        assertEquals(2, warnings().size)
    }

    /** Hearing about it twice is still the one warning. */
    @Test
    fun `the same app warns once per call and another one still warns`() {
        strangerCalls()
        install(ANYDESK)
        notificationManager.cancelAll()

        now += MINUTE
        install(ANYDESK)
        assertTrue("the same app again", warnings().isEmpty())

        install(RUSTDESK)
        assertEquals("Hang up and remove RustDesk", warnings().single().extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun `Supremo, HopToDesk and Getscreen are on the list`() {
        strangerCalls()
        for ((app, name) in listOf("it.nanosystems.Supremo" to "Supremo", "com.hoptodesk.app" to "HopToDesk", "me.getscreen.agent" to "Getscreen.me")) {
            install(app)
            assertEquals("Hang up and remove $name", warnings().single().extras.getString(Notification.EXTRA_TITLE))
            notificationManager.cancelAll()
        }
    }

    @Test
    fun `an app installed in the 10 minutes after the call still warns, and later it doesn't`() {
        strangerCalls()
        hangUp()
        now += UnknownCallWindow.AFTER_CALL_MS
        install(ANYDESK)
        assertEquals(1, warnings().size)

        now += 1
        install(RUSTDESK)
        assertEquals("only the first", 1, warnings().size)
    }

    @Test
    fun `nothing for an app that isn't on the list`() {
        strangerCalls()
        install("com.example.notes")

        assertTrue(warnings().isEmpty())
    }

    @Test
    fun `nothing with no call from a stranger`() {
        install(ANYDESK)
        assertTrue("no call", warnings().isEmpty())

        screeningAllows(STRANGER, matchSource = "manual_whitelist")
        install(RUSTDESK)
        assertTrue("a trusted caller", warnings().isEmpty())
    }

    /** The way in from the screening service. Nothing can read the phone state here, so the call ends when it rang. */
    @Test
    fun `a call screening let through is watched, saved by a dead process or not`() {
        screeningAllows(STRANGER)
        install(ANYDESK)
        assertEquals("Hang up and remove AnyDesk", warnings().single().extras.getString(Notification.EXTRA_TITLE))
        notificationManager.cancelAll()
        now += MINUTE
        addPackage(RUSTDESK, installedAt = now)

        RemoteControlAppWarning.forgetForTests(context)
        runBlocking { RemoteControlAppWarning.look(context, UnknownCallWindow { now }) }

        assertEquals("only the new one", "Hang up and remove RustDesk", warnings().single().extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun `nothing for a caller saved as a contact or trusted during the call`() {
        strangerCalls()
        known = setOf(STRANGER)
        install(ANYDESK)

        assertTrue(warnings().isEmpty())
    }

    @Test
    fun `a hidden number is a stranger, and is never looked up`() {
        RemoteControlAppWarning.isKnownCaller = { _, _ -> error("a hidden number is never looked up") }
        strangerCalls(number = "")
        install(ANYDESK)

        assertEquals(
            context.getString(R.string.notif_remote_control_app_text, context.getString(R.string.notif_code_during_call_hidden_caller)),
            warnings().single().extras.getString(Notification.EXTRA_TEXT),
        )
    }

    @Test
    fun `nothing with the switch off, and nothing listens`() {
        enabled = false
        strangerCalls()
        assertEquals(0, listeners())
        install(ANYDESK)

        assertTrue(warnings().isEmpty())
    }

    @Test
    fun `nothing for an app that was there before the call, updated during it or not`() {
        addPackage(ANYDESK, installedAt = now - 1)
        strangerCalls()
        now += MINUTE
        // An update keeps the date the app was first installed.
        announce(ANYDESK)
        closeWindow()

        assertTrue(warnings().isEmpty())
    }

    /** Android holds the broadcast back while CallShield is frozen, and drops it when the process ends. */
    @Test
    fun `apps that arrived unheard are found when the window closes, each with its own warning`() {
        strangerCalls()
        now += 3 * MINUTE
        addPackage(ANYDESK, installedAt = now)
        now += MINUTE
        addPackage(RUSTDESK, installedAt = now)
        assertTrue("nobody was told yet", warnings().isEmpty())

        closeWindow()

        assertEquals(
            setOf("Hang up and remove AnyDesk", "Hang up and remove RustDesk"),
            warnings().map { it.extras.getString(Notification.EXTRA_TITLE) }.toSet(),
        )
    }

    @Test
    fun `the closing look leaves out what came after the window, and says nothing twice`() {
        strangerCalls()
        install(ANYDESK)
        notificationManager.cancelAll()
        hangUp()
        now += UnknownCallWindow.AFTER_CALL_MS + 1
        addPackage(RUSTDESK, installedAt = now)
        look()
        assertTrue("already warned, or too late", warnings().isEmpty())

        look()
        assertTrue("a second look after the end", warnings().isEmpty())
    }

    @Test
    fun `a second stranger's call doesn't lose what arrived during the first`() {
        strangerCalls()
        now += MINUTE
        addPackage(ANYDESK, installedAt = now)
        now += MINUTE
        screeningAllows("+12025550199")

        assertEquals(
            context.getString(R.string.notif_remote_control_app_text, PhoneFormatter.formatIsolated(STRANGER)),
            warnings().single().extras.getString(Notification.EXTRA_TEXT),
        )
    }

    @Test
    fun `it listens only while the window is open, and the next look follows the call`() {
        assertEquals(0, listeners())
        strangerCalls()
        assertEquals(1, listeners())
        assertEquals("during the call", RemoteControlAppWarning.RECHECK_MS, look())
        assertEquals("still one receiver", 1, listeners())

        hangUp()
        val afterCall = checkNotNull(look())
        assertTrue("just after the 10 minutes: $afterCall", afterCall > UnknownCallWindow.AFTER_CALL_MS && afterCall < UnknownCallWindow.AFTER_CALL_MS + MINUTE)
        assertEquals(1, listeners())

        now += afterCall
        assertNull(look())
        assertEquals(0, listeners())
        assertFalse("no trace of the call is kept", context.getSharedPreferences("remote_control_app", Context.MODE_PRIVATE).contains("call_started_at"))
    }

    @Test
    fun `a call from a stranger schedules the look`() {
        strangerCalls()

        val work = WorkManager.getInstance(context).getWorkInfosForUniqueWork("callshield_remote_control_app_check").get()
        assertEquals(listOf(WorkInfo.State.ENQUEUED), work.map { it.state })
    }

    private fun screeningAllows(
        number: String,
        matchSource: String = "",
    ) = CodeDuringCallWarning.onCallAllowed(CoroutineScope(Dispatchers.Unconfined), context, number, matchSource, window)

    /** A call that goes on until [hangUp]. */
    private fun strangerCalls(number: String = STRANGER) {
        call = window.callStarted(number)
        RemoteControlAppWarning.callStarted(context, window)
    }

    private fun hangUp() {
        window.callEnded(call)
        RemoteControlAppWarning.callEnded(context, window)
    }

    private fun closeWindow() {
        hangUp()
        now += UnknownCallWindow.AFTER_CALL_MS + 1
        look()
    }

    private fun look(): Long? = runBlocking { RemoteControlAppWarning.look(context, window) }

    private fun install(packageName: String) {
        addPackage(packageName, installedAt = now)
        announce(packageName)
    }

    private fun addPackage(
        packageName: String,
        installedAt: Long,
    ) {
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                this.packageName = packageName
                firstInstallTime = installedAt
                lastUpdateTime = installedAt
            },
        )
    }

    private fun announce(packageName: String) {
        context.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.fromParts("package", packageName, null)))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun listeners(): Int = shadowOf(context).registeredReceivers.count { it.intentFilter.hasAction(Intent.ACTION_PACKAGE_ADDED) }

    private fun warnings(): List<Notification> = shadowOf(notificationManager).allNotifications

    private companion object {
        const val MINUTE = 60_000L
        const val STRANGER = "+12025550143"
        const val ANYDESK = "com.anydesk.anydeskandroid"
        const val RUSTDESK = "com.carriez.flutter_hbb"
    }
}
