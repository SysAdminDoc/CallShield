package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * A trusted caller can carry a private name ("Mom's caregiver") the app shows
 * in place of the number, for people the user doesn't want in their contacts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrustedNamesTest {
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
    fun `a name given when allowing a number is kept clean and rides with the allow`() =
        runBlocking {
            assertTrue(repository.addToWhitelist(CAREGIVER, "weekday mornings", name = "  Mom's\ncaregiver "))

            assertEquals("Mom's caregiver", entry(CAREGIVER).name)
            assertEquals("weekday mornings", entry(CAREGIVER).description)
            assertEquals("Mom's caregiver", repository.privateNameFor(CAREGIVER))
            // The screening result carries it, so the popup needs no second query.
            val result = repository.isSpam(CAREGIVER)
            assertEquals("manual_whitelist", result.matchSource)
            assertEquals("Mom's caregiver", result.description)
            assertNull(repository.privateNameFor(STRANGER))
        }

    @Test
    fun `allowing the number again keeps its name unless a new one is given`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Mom's caregiver")

            repository.addToWhitelist(CAREGIVER, "now evenings too")
            assertEquals("Mom's caregiver", entry(CAREGIVER).name)

            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            assertEquals("Rosa", entry(CAREGIVER).name)
        }

    @Test
    fun `renaming hands back the entry as it was, which puts it back`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, "old note", name = "Mom's caregiver")
            val id = entry(CAREGIVER).id

            val previous = repository.setWhitelistName(id, "Rosa", "  new note ")!!
            assertEquals("Rosa" to "new note", entry(CAREGIVER).let { it.name to it.description })
            assertEquals("Mom's caregiver" to "old note", previous.name to previous.description)

            repository.setWhitelistName(previous.id, previous.name, previous.description)
            assertEquals("Mom's caregiver" to "old note", entry(CAREGIVER).let { it.name to it.description })
            assertNull(repository.setWhitelistName(id + 99, "Nobody", ""))
        }

    @Test
    fun `a named block names every number in it, and an exact entry's own name comes first`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, name = "Dr. Lee's office")
            repository.setWhitelistRange(entry(OFFICE).id, 2)
            repository.addToWhitelist(OFFICE_NURSE, name = "Nurse line")

            assertEquals("Dr. Lee's office", repository.privateNameFor(OFFICE_SIBLING))
            assertEquals("Nurse line", repository.privateNameFor(OFFICE_NURSE))
            assertEquals(
                mapOf(OFFICE_SIBLING to "Dr. Lee's office", OFFICE_NURSE to "Nurse line", CAREGIVER to "Mom's caregiver"),
                run {
                    repository.addToWhitelist(CAREGIVER, name = "Mom's caregiver")
                    repository.privateNamesFor(listOf(OFFICE_SIBLING, OFFICE_NURSE, CAREGIVER, STRANGER))
                },
            )
        }

    @Test
    fun `a temporary allow that ran out names nobody`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, expiresAt = System.currentTimeMillis() + 60_000L, name = "Delivery driver")
            assertEquals("Delivery driver", repository.privateNameFor(CAREGIVER))

            fixture.dao.insertWhitelistEntry(entry(CAREGIVER).copy(expiresAt = System.currentTimeMillis() - 1L))

            assertNull(repository.privateNameFor(CAREGIVER))
            assertEquals(emptyMap<String, String>(), repository.privateNamesFor(listOf(CAREGIVER)))
        }

    @Test
    fun `an import adds new callers, names ones already trusted, and skips rows with no number`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, "front desk", name = "Dr. Lee")
            repository.addToWhitelist(OFFICE_NURSE, "keep this note", name = "Nurse line")

            val counts =
                repository.importTrustedEntries(
                    listOf(
                        TrustedTransferEntry(CAREGIVER, "Mom's caregiver", "weekday mornings"),
                        TrustedTransferEntry(OFFICE, "Dr. Lee's office"),
                        TrustedTransferEntry(OFFICE_NURSE, "", ""),
                        TrustedTransferEntry("", "Nobody"),
                    ),
                )

            assertEquals(1, counts.added)
            assertEquals(2, counts.updated)
            assertEquals(1, counts.skipped)
            assertEquals("Mom's caregiver" to "weekday mornings", entry(CAREGIVER).let { it.name to it.description })
            // An import with no note keeps the note that's there.
            assertEquals("Dr. Lee's office" to "front desk", entry(OFFICE).let { it.name to it.description })
            assertEquals("Nurse line" to "keep this note", entry(OFFICE_NURSE).let { it.name to it.description })
        }

    @Test
    fun `a picked file is read and its callers added, with a count to show`() =
        runBlocking {
            val file = File.createTempFile("trusted", ".csv", context.cacheDir)
            try {
                file.writeText("number,name,note\n+12125550101,Mom's caregiver,\n'+15552345678,Dr. Lee,front desk\n")

                val message = TrustedListTransfer.importFromUri(context, repository, Uri.fromFile(file))

                assertEquals("Added or renamed 2 trusted numbers", message)
                assertEquals("Dr. Lee", entry(OFFICE).name)
                val missing = TrustedListTransfer.importFromUri(context, repository, Uri.fromFile(File(file.parentFile, "gone.csv")))
                assertEquals(context.getString(com.sysadmindoc.callshield.R.string.trusted_import_could_not_read), missing)
            } finally {
                file.delete()
            }
        }

    @Test
    fun `an export lists permanent entries only, with their names`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, "front desk", name = "Dr. Lee")
            repository.addToWhitelist(CAREGIVER, expiresAt = System.currentTimeMillis() + 60_000L, name = "Delivery driver")

            val csv = TrustedListTransfer.toCsv(repository.getPermanentWhitelist())

            assertEquals(listOf(TrustedTransferEntry(OFFICE, "Dr. Lee", "front desk")), TrustedListTransfer.parse(csv).entries)
        }

    @Test
    fun `a backup carries names, and one from before names keeps the names on the phone`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, "front desk", name = "Dr. Lee")
            val sections = setOf(BackupRestore.BackupSection.WHITELIST)
            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(fixture.dao, repository, sections))
            fixture.dao.clearWhitelist()

            val payload = (BackupRestore.validateBackupJson(json) as BackupRestore.RestoreValidation.Valid).payload
            assertEquals("Dr. Lee", payload.whitelistNumbers.single().name)
            val restored = BackupRestore.restorePayload(context, payload, BackupRestore.RestoreMode.MERGE, fixture.dao, repository, sections)
            assertTrue(restored.message, restored.success)
            assertEquals("Dr. Lee", entry(OFFICE).name)

            // A backup made before names were saved has none to give.
            val old = """{"version":9,"app":"CallShield","whitelistNumbers":[{"number":"$OFFICE","description":"front desk"}]}"""
            val oldPayload = (BackupRestore.validateBackupJson(old, sections) as BackupRestore.RestoreValidation.Valid).payload
            BackupRestore.restorePayload(context, oldPayload, BackupRestore.RestoreMode.MERGE, fixture.dao, repository, sections)
            assertEquals("Dr. Lee", entry(OFFICE).name)
        }

    @Test
    fun `restoring onto a phone that already trusts the number fills in a name it lacks`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, "added on this phone")
            val backup =
                BackupRestore.Backup(
                    whitelistNumbers = listOf(BackupRestore.BackupWhitelist(OFFICE, "from the backup", name = "Dr. Lee")),
                )
            val sections = setOf(BackupRestore.BackupSection.WHITELIST)
            val payload = (BackupRestore.validateBackupForRestore(backup, sections) as BackupRestore.RestoreValidation.Valid).payload

            BackupRestore.restorePayload(context, payload, BackupRestore.RestoreMode.MERGE, fixture.dao, repository, sections)

            // The phone's own allow stays as it was; only the missing name comes in.
            assertEquals("Dr. Lee" to "added on this phone", entry(OFFICE).let { it.name to it.description })
        }

    private suspend fun entry(number: String) =
        fixture.dao
            .getAllWhitelist()
            .first()
            .single { it.number == number }

    private companion object {
        const val CAREGIVER = "+12125550101"
        const val STRANGER = "+12125550199"
        const val OFFICE = "+15552345678"
        const val OFFICE_SIBLING = "+15552345601"
        const val OFFICE_NURSE = "+15552345699"
    }
}
