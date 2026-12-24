package com.sysadmindoc.callshield.data

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.repository.SettingsRepository
import com.sysadmindoc.callshield.service.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException

/**
 * A phone that loses power mid-write can leave a settings file full of zeros or
 * cut short. The settings, Senior care, Caregiver and the Settings PIN among
 * them, come back from CallShield's own copy, and one notification says so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DamagedSettingsFileTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val settingsFile = context.preferencesDataStoreFile("callshield_prefs")
    private val privateFile = File(context.noBackupFilesDir, "datastore/callshield_private_prefs.preferences_pb")
    private val files = listOf(settingsFile, privateFile)

    /** One file access at a time: Windows, unlike a phone, won't replace a file something still reads. */
    private val io = Dispatchers.IO.limitedParallelism(1)

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        notifications.cancelAll()
    }

    @After
    fun tearDown() = notifications.cancelAll()

    @Test
    fun `settings files full of zeros come back from the last copy, and one notice says so`() {
        appRun {
            chooseSettings()
            settings.setSettingsPin(PIN)
            awaitCopies()
        }
        val sizes = files.map { it.length() }
        files.forEach(::fillWithZeros)

        appRun {
            assertChosenSettings()
            assertEquals(SettingsPin.Check.Wrong(0L), settings.checkSettingsPin("1357", NOW))
            assertEquals(SettingsPin.Check.Accepted, settings.checkSettingsPin(PIN, NOW))
            awaitNotice()
        }

        assertNotice(R.string.notif_settings_restored_title, R.string.notif_settings_restored_text)
        files.zip(sizes).forEach { (file, size) ->
            assertArrayEquals("the bad ${file.name} is kept", ByteArray(size.toInt()), damagedCopy(file).readBytes())
        }
        assertNextStartIsQuiet()
        appRun(keepCopies = false) { assertChosenSettings() }
    }

    @Test
    fun `with no copy the settings go back to their defaults and one notice asks for a look`() {
        appRun(keepCopies = false) {
            chooseSettings()
            settings.setSettingsPin(PIN)
        }
        files.forEach(::fillWithZeros)

        appRun {
            assertDefaultSettings()
            assertFalse(settings.settingsPinSet.first())
            awaitNotice()
        }

        assertNotice(R.string.notif_settings_reset_title, R.string.notif_settings_reset_text, R.string.notif_settings_reset_pin_text)
        files.forEach { assertTrue(damagedCopy(it).exists()) }
        assertNextStartIsQuiet()
    }

    @Test
    fun `only the private file lost its settings, so the notice is about the PIN`() {
        appRun(keepCopies = false) {
            chooseSettings()
            settings.setSettingsPin(PIN)
        }
        fillWithZeros(privateFile)

        appRun {
            assertChosenSettings()
            awaitNotice()
        }

        assertNotice(R.string.notif_settings_reset_title, R.string.notif_settings_reset_pin_text)
    }

    @Test
    fun `a copy that is damaged too counts as no copy`() {
        appRun {
            chooseSettings()
            settings.setSettingsPin(PIN)
            awaitCopies()
        }
        files.forEach(::fillWithZeros)
        fillWithZeros(copyOf(settingsFile))
        // Cut short, which a parser alone could take for a shorter file.
        copyOf(privateFile).run { writeBytes(readBytes().copyOf(CHECKSUM_BYTES)) }

        appRun {
            assertDefaultSettings()
            assertFalse(settings.settingsPinSet.first())
            awaitNotice()
        }

        assertNotice(R.string.notif_settings_reset_title, R.string.notif_settings_reset_text, R.string.notif_settings_reset_pin_text)
    }

    @Test
    fun `settings files cut to nothing come back too`() {
        appRun {
            chooseSettings()
            settings.setSettingsPin(PIN)
            settings.setProtectionRoleEverHeld()
            awaitCopies()
        }
        // DataStore reads an empty file as no settings, not as a damaged file.
        files.forEach { it.writeBytes(ByteArray(0)) }

        appRun {
            assertChosenSettings()
            assertEquals(SettingsPin.Check.Wrong(0L), settings.checkSettingsPin("1357", NOW))
            awaitNotice()
        }

        assertNotice(R.string.notif_settings_restored_title, R.string.notif_settings_restored_text)
    }

    @Test
    fun `a PIN removed just before the app closed stays removed`() {
        appRun {
            settings.setSettingsPin(PIN)
            awaitCopies()
        }
        appRun(keepCopies = false) { settings.removeSettingsPin() }
        assertEquals("nothing else was in the private file", 0L, privateFile.length())

        appRun { assertFalse(settings.settingsPinSet.first()) }
        assertNextStartIsQuiet()
    }

    @Test
    fun `without permission to notify, the notice waits for a later start`() {
        appRun(keepCopies = false) { chooseSettings() }
        fillWithZeros(settingsFile)
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        appRun {
            changeAndAwaitCopy()
            assertTrue(notifications.activeNotifications.isEmpty())
        }

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        appRun { awaitNotice() }

        assertNotice(R.string.notif_settings_reset_title, R.string.notif_settings_reset_text)
    }

    @Test
    fun `a normal start posts nothing and keeps no damaged file`() {
        appRun {
            chooseSettings()
            settings.setSettingsPin(PIN)
            awaitCopies()
        }

        assertNextStartIsQuiet()
        files.forEach { assertFalse(damagedCopy(it).exists()) }
    }

    @Test
    fun `a changed setting is copied soon, and what a sync writes waits a day`() {
        appRun {
            chooseSettings()
            awaitCopies()
            assertTrue("the first copy is there", copyOf(settingsFile).exists())

            stores.settings.edit { it[SpamRepository.KEY_LAST_SYNC] = 42L }
            delay(20 * SETTLE_MS)
            assertNull(readCopy(settingsFile)?.get(SpamRepository.KEY_LAST_SYNC))

            stores.settings.edit { it[SpamRepository.KEY_CLEANUP_DAYS] = 9 }
            awaitCopies()
            assertEquals(9, readCopy(settingsFile)?.get(SpamRepository.KEY_CLEANUP_DAYS))
            assertEquals(42L, readCopy(settingsFile)?.get(SpamRepository.KEY_LAST_SYNC))
        }

        assertTrue(copyOf(settingsFile).setLastModified(System.currentTimeMillis() - 25 * 60 * 60_000L))
        appRun {
            stores.settings.edit { it[SpamRepository.KEY_LAST_SYNC] = 43L }
            awaitCopies()
            assertEquals(43L, readCopy(settingsFile)?.get(SpamRepository.KEY_LAST_SYNC))
        }
    }

    @Test
    fun `the app opens its own settings through the same rescue`() {
        settingsFile.parentFile?.mkdirs()
        settingsFile.writeBytes(ByteArray(64))

        assertFalse(runBlocking { SpamRepository.readStrictOffline(context) })

        assertTrue(damagedCopy(settingsFile).exists())
    }

    /** files/datastore goes into Android's cloud backup and a phone transfer, the damaged copy beside it must not. */
    @Test
    fun `a damaged copy stays out of backups and phone transfers`() {
        val damaged = damagedCopy(settingsFile).relativeTo(context.filesDir).invariantSeparatorsPath
        listOf(R.xml.backup_rules, R.xml.data_extraction_rules).forEach { rules ->
            val paths = mutableListOf<Pair<String, String>>()
            val xml = context.resources.getXml(rules)
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.getAttributeValue(null, "domain") == "file") {
                    paths += xml.name to xml.getAttributeValue(null, "path")
                }
            }
            val backedUp = paths.count { it == "include" to "datastore/" }
            assertTrue("the settings file is backed up", backedUp > 0)
            assertEquals(backedUp, paths.count { it == "exclude" to damaged })
        }
    }

    private class AppRun(
        val stores: SettingsStores,
    ) {
        val settings = SettingsRepository(stores.settings, stores.privateSettings)
    }

    /** One app process: opens the settings files afresh, runs [block] and ends. */
    private fun appRun(
        keepCopies: Boolean = true,
        block: suspend AppRun.() -> Unit,
    ) = runBlocking {
        val process = SupervisorJob()
        val scope = CoroutineScope(process + io)
        val stores = SettingsStores(context, scope, settleMillis = SETTLE_MS)
        if (keepCopies) scope.launch { stores.keepCopies() }
        try {
            AppRun(stores).block()
        } finally {
            process.cancelAndJoin()
        }
    }

    private suspend fun AppRun.chooseSettings() {
        stores.settings.edit {
            it[SpamRepository.KEY_SENIOR_CARE] = true
            it[SpamRepository.KEY_CALL_TIME_LIMIT] = true
            it[SpamRepository.KEY_TRUSTED_PERSON_NAME] = "Ann"
            it[SpamRepository.KEY_BLOCK_SMS] = false
        }
    }

    private suspend fun AppRun.assertChosenSettings() {
        assertTrue(settings.seniorCare.first().enabled)
        assertTrue(settings.callTimeLimitSettings.first().enabled)
        assertEquals("Ann", stores.settings.data.first()[SpamRepository.KEY_TRUSTED_PERSON_NAME])
        assertFalse(settings.blockSmsEnabled.first())
    }

    private suspend fun AppRun.assertDefaultSettings() {
        assertFalse(settings.seniorCare.first().enabled)
        assertFalse(settings.callTimeLimitSettings.first().enabled)
        assertTrue(settings.blockSmsEnabled.first())
    }

    /** The copies start only after the notice was dealt with, so a copied change proves that step is done. */
    private suspend fun AppRun.changeAndAwaitCopy() {
        stores.settings.edit { it[SpamRepository.KEY_CLEANUP_DAYS] = (it[SpamRepository.KEY_CLEANUP_DAYS] ?: 30) + 1 }
        assertTrue("the change was copied", awaitCopies())
    }

    private fun assertNextStartIsQuiet() {
        notifications.cancelAll()
        appRun { changeAndAwaitCopy() }
        assertTrue(notifications.activeNotifications.isEmpty())
    }

    /** Waits until each copy holds what its store does; false when that never happens. */
    private suspend fun AppRun.awaitCopies(): Boolean =
        withTimeoutOrNull(WAIT_MS) {
            while (
                readCopy(settingsFile) != stores.settings.data.first() ||
                readCopy(privateFile) != stores.privateSettings.data.first()
            ) {
                delay(5 * SETTLE_MS)
            }
            true
        } ?: false

    private suspend fun awaitNotice() =
        withTimeoutOrNull(WAIT_MS) {
            while (notifications.activeNotifications.isEmpty()) delay(SETTLE_MS)
        }

    private fun assertNotice(
        title: Int,
        vararg text: Int,
    ) {
        val shown = notifications.activeNotifications.single()
        assertEquals(NotificationHelper.SETTINGS_DAMAGE_NOTIFICATION_ID, shown.id)
        assertEquals(NotificationHelper.CHANNEL_PROTECTION_HEALTH, shown.notification.channelId)
        assertEquals(context.getString(title), shown.notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(
            text.joinToString("\n") { context.getString(it) },
            shown.notification.extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)
                .toString(),
        )
    }

    private fun fillWithZeros(file: File) = file.writeBytes(ByteArray(file.length().toInt()))

    private fun damagedCopy(file: File) = File(file.path + ".corrupt")

    private fun copyOf(file: File) = File(context.noBackupFilesDir, "settings-copies/${file.name}.copy")

    /** The settings behind the copy's checksum. */
    private suspend fun readCopy(file: File): Preferences? =
        try {
            val saved = withContext(io) { copyOf(file).readBytes() }
            PreferencesSerializer.readFrom(Buffer().write(saved, CHECKSUM_BYTES, saved.size - CHECKSUM_BYTES))
        } catch (_: IOException) {
            null
        }

    private companion object {
        const val PIN = "2468"
        const val NOW = 1_000L
        const val SETTLE_MS = 20L
        const val WAIT_MS = 5_000L
        const val CHECKSUM_BYTES = 32
    }
}
