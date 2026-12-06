package com.sysadmindoc.callshield.data

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.model.WhitelistEntry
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
import java.io.File

/**
 * #55: private names and notes on trusted numbers are stored encrypted. They
 * read back plain wherever the app shows or exports them, the call screening
 * check never opens one, and a name this phone can't open shows as no name
 * while the number stays trusted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrustedNameEncryptionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val cipher = FakeFieldCipher()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val repository get() = fixture.repository

    @Before
    fun setUp() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        PrivateText.useCipherForTest(cipher)
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() {
        fixture.close()
        PrivateText.useCipherForTest(null)
        File(context.noBackupFilesDir, "corruption-rescue.json").delete()
    }

    @Test
    fun `a name and note are stored sealed and read back plain`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, "weekday mornings", name = "Rosa")

            assertSealed(stored(CAREGIVER))
            val shown = repository.getAllWhitelist().first().single()
            assertEquals("Rosa" to "weekday mornings", shown.name to shown.description)
            assertEquals("Rosa", repository.privateNameFor(CAREGIVER))
            assertEquals(mapOf(CAREGIVER to "Rosa"), repository.privateNamesFor(listOf(CAREGIVER, STRANGER)))
        }

    @Test
    fun `renaming stores the new name sealed, and its Undo puts the old one back`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, "weekday mornings", name = "Rosa")
            val id = stored(CAREGIVER).id

            val previous = repository.setWhitelistName(id, "Rosa M.", " evenings ")!!

            assertSealed(stored(CAREGIVER))
            assertEquals("Rosa M." to "evenings", shown(CAREGIVER).let { it.name to it.description })
            repository.setWhitelistName(previous.id, previous.name, previous.description)
            assertEquals("Rosa" to "weekday mornings", shown(CAREGIVER).let { it.name to it.description })
        }

    @Test
    fun `call screening carries the sealed name and never opens it`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER, name = "Rosa")
            PrivateText.useCipherForTest(cipher)
            val before = cipher.decrypts

            val screened = repository.isSpam(CAREGIVER)

            assertEquals("manual_whitelist", screened.matchSource)
            assertTrue(screened.description, PrivateText.isSealed(screened.description))
            assertEquals(before, cipher.decrypts)
            // Lookup and the number's screen show the check's result, so they get the name.
            assertEquals("Rosa", repository.isSpam(CAREGIVER, realtimeCall = false).description)
        }

    @Test
    fun `the one-time pass seals plain rows from before and leaves sealed ones alone`() =
        runBlocking {
            fixture.dao.insertWhitelistEntry(WhitelistEntry(number = CAREGIVER, description = "weekday mornings", name = "Rosa"))
            val alreadySealed = WhitelistEntry(number = OFFICE, description = "", name = PrivateText.seal("Dr. Lee"))
            fixture.dao.insertWhitelistEntry(alreadySealed)
            fixture.dao.insertWhitelistEntry(WhitelistEntry(number = STRANGER, description = ""))

            repository.encryptTrustedNames()

            assertSealed(stored(CAREGIVER))
            assertEquals("Rosa" to "weekday mornings", shown(CAREGIVER).let { it.name to it.description })
            assertEquals(alreadySealed.name, stored(OFFICE).name)
            assertEquals("" to "", stored(STRANGER).let { it.name to it.description })
            assertEquals(true, fixture.settingsStore.data.first()[SpamRepository.KEY_TRUSTED_TEXT_ENCRYPTED])

            val afterFirst = fixture.dao.getAllWhitelist().first()
            repository.encryptTrustedNames()
            assertEquals(afterFirst, fixture.dao.getAllWhitelist().first())
        }

    @Test
    fun `the pass isn't marked done while a row is still plain`() =
        runBlocking {
            fixture.dao.insertWhitelistEntry(WhitelistEntry(number = CAREGIVER, description = "", name = "Rosa"))
            PrivateText.useCipherForTest(
                object : PrivateFieldCipher {
                    override fun encrypt(plain: ByteArray): ByteArray = error("key store busy")

                    override fun decrypt(sealed: ByteArray): ByteArray = error("key store busy")
                },
            )

            repository.encryptTrustedNames()

            assertEquals("Rosa", stored(CAREGIVER).name)
            assertNull(fixture.settingsStore.data.first()[SpamRepository.KEY_TRUSTED_TEXT_ENCRYPTED])
            PrivateText.useCipherForTest(cipher)
            repository.encryptTrustedNames()
            // The empty note stays empty; there's nothing in it to seal.
            assertTrue(PrivateText.isSealed(stored(CAREGIVER).name))
            assertEquals(true, fixture.settingsStore.data.first()[SpamRepository.KEY_TRUSTED_TEXT_ENCRYPTED])
        }

    @Test
    fun `a name this phone can't open shows as no name, and the number is still trusted`() =
        runBlocking {
            // A phone-to-phone transfer brings the database but not the key.
            PrivateText.useCipherForTest(FakeFieldCipher(key = 0x11))
            val movedName = PrivateText.seal("Rosa")
            val movedNote = PrivateText.seal("weekday mornings")
            PrivateText.useCipherForTest(cipher)
            fixture.dao.insertWhitelistEntry(WhitelistEntry(number = CAREGIVER, description = movedNote, name = movedName))

            val shown = repository.getAllWhitelist().first().single()
            assertEquals("" to "", shown.name to shown.description)
            assertNull(repository.privateNameFor(CAREGIVER))
            assertEquals(emptyMap<String, String>(), repository.privateNamesFor(listOf(CAREGIVER)))
            assertEquals("manual_whitelist", repository.isSpam(CAREGIVER).matchSource)
            assertEquals("", repository.isSpam(CAREGIVER, realtimeCall = false).description)
            assertEquals(
                listOf(TrustedTransferEntry(CAREGIVER, "", "")),
                TrustedListTransfer.parse(TrustedListTransfer.toCsv(repository.getPermanentWhitelist())).entries,
            )
        }

    @Test
    fun `the trusted list exports plain names, and importing it seals them again`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, "front desk", name = "Dr. Lee")

            val csv = TrustedListTransfer.toCsv(repository.getPermanentWhitelist())
            val json = TrustedListTransfer.toJson(repository.getPermanentWhitelist())

            val expected = listOf(TrustedTransferEntry(OFFICE, "Dr. Lee", "front desk"))
            assertEquals(expected, TrustedListTransfer.parse(csv).entries)
            assertEquals(expected, TrustedListTransfer.parse(json).entries)
            assertFalse(csv, csv.contains(PrivateText.PREFIX))

            fixture.dao.clearWhitelist()
            repository.importTrustedEntries(TrustedListTransfer.parse(csv).entries)
            assertSealed(stored(OFFICE))
            assertEquals("Dr. Lee" to "front desk", shown(OFFICE).let { it.name to it.description })

            // An import onto a number already trusted seals what it brings, too.
            repository.importTrustedEntries(listOf(TrustedTransferEntry(OFFICE, "Dr. Lee's office", "")))
            assertSealed(stored(OFFICE))
            assertEquals("Dr. Lee's office" to "front desk", shown(OFFICE).let { it.name to it.description })
        }

    @Test
    fun `a backup holds plain names, and restoring it seals them again`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, "front desk", name = "Dr. Lee")
            val sections = setOf(BackupRestore.BackupSection.WHITELIST)

            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(fixture.dao, repository, sections))

            assertTrue(json, json.contains("Dr. Lee") && json.contains("front desk"))
            assertFalse(json, json.contains(PrivateText.PREFIX))
            fixture.dao.clearWhitelist()
            val payload = (BackupRestore.validateBackupJson(json) as BackupRestore.RestoreValidation.Valid).payload
            val restored = BackupRestore.restorePayload(context, payload, BackupRestore.RestoreMode.MERGE, fixture.dao, repository, sections)
            assertTrue(restored.message, restored.success)
            assertSealed(stored(OFFICE))
            assertEquals("Dr. Lee" to "front desk", shown(OFFICE).let { it.name to it.description })
        }

    @Test
    fun `a database rescue keeps the sealed text exactly as it was`() =
        runBlocking {
            repository.addToWhitelist(OFFICE, "front desk", name = "Dr. Lee")
            val before = stored(OFFICE)
            IsolatedRepositoryFixture(context).use { rebuilt ->
                CorruptionRescue.save(context, fixture.sqlite)
                assertTrue(CorruptionRescue.importPending(context, rebuilt.dao, rebuilt.repository))

                val after =
                    rebuilt.dao
                        .getAllWhitelist()
                        .first()
                        .single()
                assertEquals(before.name to before.description, after.name to after.description)
                assertEquals("Dr. Lee", rebuilt.repository.privateNameFor(OFFICE))
            }
        }

    private fun assertSealed(entry: WhitelistEntry) {
        assertTrue(entry.name, PrivateText.isSealed(entry.name))
        assertTrue(entry.description, PrivateText.isSealed(entry.description))
    }

    private suspend fun stored(number: String) =
        fixture.dao
            .getAllWhitelist()
            .first()
            .single { it.number == number }

    private suspend fun shown(number: String) =
        repository
            .getAllWhitelist()
            .first()
            .single { it.number == number }

    private companion object {
        const val CAREGIVER = "+12125550101"
        const val STRANGER = "+12125550199"
        const val OFFICE = "+15552345678"
    }
}
