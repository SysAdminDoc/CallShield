package com.sysadmindoc.callshield.data

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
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
 * #53: a trusted number can carry a question the family agreed on, shown when
 * it calls. It's stored like the private name and travels in a backup; the
 * photo and ring sound (#60) never do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrustedRemindersTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val repository get() = fixture.repository

    @Before
    fun setUp() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a question is saved as one clean line and rides with the screening result`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            repository.setWhitelistName(entry(CAREGIVER).id, "Rosa", "", "  What's\nthe dog's   name? ")

            assertEquals(QUESTION, entry(CAREGIVER).reminder)
            // The popup gets it from the check itself, with no second query.
            val result = repository.isSpam(CAREGIVER)
            assertEquals("manual_whitelist", result.matchSource)
            assertEquals(QUESTION, result.trustedReminder)
            assertEquals(QUESTION, repository.trustedEntryFor(CAREGIVER)?.reminder)
            assertNull(repository.trustedEntryFor(STRANGER))
        }

    @Test
    fun `saving with no question given keeps the one set, a long one is cut, and Undo puts it back`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            val id = entry(CAREGIVER).id
            repository.setWhitelistName(id, "Rosa", "", QUESTION)

            repository.setWhitelistName(id, "Rosa M.", "mornings")
            assertEquals(QUESTION, entry(CAREGIVER).reminder)

            val previous = repository.setWhitelistName(id, "Rosa M.", "mornings", "x".repeat(200))!!
            assertEquals(TrustedReminder.MAX_LENGTH, entry(CAREGIVER).reminder.length)

            repository.setWhitelistName(previous.id, previous.name, previous.description, previous.reminder)
            assertEquals(QUESTION, entry(CAREGIVER).reminder)
        }

    @Test
    fun `allowing the number again keeps its question unless a new one is given`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            repository.setWhitelistName(entry(CAREGIVER).id, "Rosa", "", QUESTION)

            repository.addToWhitelist(CAREGIVER, "now evenings too")
            assertEquals(QUESTION, entry(CAREGIVER).reminder)

            repository.addToWhitelist(CAREGIVER, reminder = "Where did we go in June?")
            assertEquals("Where did we go in June?", entry(CAREGIVER).reminder)
        }

    /** The Settings PIN guards taking a check away, never adding one. */
    @Test
    fun `only clearing or changing a set question takes protection away`() {
        assertFalse("adding one", TrustedReminder.lowersProtection("", QUESTION))
        assertFalse("the same question, spaced differently", TrustedReminder.lowersProtection(QUESTION, "  What's the  dog's name? "))
        assertTrue("clearing it", TrustedReminder.lowersProtection(QUESTION, ""))
        assertTrue("clearing it with spaces", TrustedReminder.lowersProtection(QUESTION, "   "))
        assertTrue("changing it", TrustedReminder.lowersProtection(QUESTION, "Where did we go in June?"))
    }

    @Test
    fun `a backup carries the question, but never the photo or ring sound`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            val id = entry(CAREGIVER).id
            repository.setWhitelistName(id, "Rosa", "", QUESTION)
            repository.setWhitelistPhoto(id, PHOTO)
            repository.setWhitelistRing(id, RING)
            val sections = setOf(BackupRestore.BackupSection.WHITELIST)

            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(fixture.dao, repository, sections))
            assertTrue(json.contains("\"reminder\""))
            assertFalse("no photo file in the backup", json.contains(PHOTO) || json.contains("photoFile"))
            assertFalse("no ring sound file in the backup", json.contains(RING) || json.contains("ringFile"))

            fixture.dao.clearWhitelist()
            val payload = (BackupRestore.validateBackupJson(json) as BackupRestore.RestoreValidation.Valid).payload
            val restored = BackupRestore.restorePayload(context, payload, BackupRestore.RestoreMode.MERGE, fixture.dao, repository, sections)

            assertTrue(restored.message, restored.success)
            assertEquals(QUESTION, entry(CAREGIVER).reminder)
            assertEquals("" to "", entry(CAREGIVER).let { it.photoFile to it.ringFile })
        }

    @Test
    fun `a backup from before questions keeps the question on the phone`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            repository.setWhitelistName(entry(CAREGIVER).id, "Rosa", "", QUESTION)
            val sections = setOf(BackupRestore.BackupSection.WHITELIST)
            val old = """{"version":9,"app":"CallShield","whitelistNumbers":[{"number":"$CAREGIVER","description":"x","name":"Rosa"}]}"""
            val payload = (BackupRestore.validateBackupJson(old, sections) as BackupRestore.RestoreValidation.Valid).payload

            BackupRestore.restorePayload(context, payload, BackupRestore.RestoreMode.MERGE, fixture.dao, repository, sections)

            assertEquals(QUESTION, entry(CAREGIVER).reminder)
        }

    /** A replace restore clears the list first; numbers it brings back keep this phone's own files. */
    @Test
    fun `replacing the list from a backup keeps the photo and ring sound of numbers it brings back`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            val id = entry(CAREGIVER).id
            repository.setWhitelistPhoto(id, PHOTO)
            repository.setWhitelistRing(id, RING)
            val sections = setOf(BackupRestore.BackupSection.WHITELIST)
            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(fixture.dao, repository, sections))
            val payload = (BackupRestore.validateBackupJson(json) as BackupRestore.RestoreValidation.Valid).payload

            val restored = BackupRestore.restorePayload(context, payload, BackupRestore.RestoreMode.REPLACE, fixture.dao, repository, sections)

            assertTrue(restored.message, restored.success)
            assertEquals(PHOTO to RING, entry(CAREGIVER).let { it.photoFile to it.ringFile })
        }

    private suspend fun entry(number: String) =
        fixture.dao
            .getAllWhitelist()
            .first()
            .single { it.number == number }

    private companion object {
        const val CAREGIVER = "+12125550101"
        const val STRANGER = "+12125550199"
        const val QUESTION = "What's the dog's name?"
        const val PHOTO = "photo-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6b.jpg"
        const val RING = "ring-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6c.m4a"
    }
}
