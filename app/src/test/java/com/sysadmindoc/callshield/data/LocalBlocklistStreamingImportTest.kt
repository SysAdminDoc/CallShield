package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalBlocklistStreamingImportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `imports 50000-row local CSV via chunked transactions without OOM and preserves metadata`() {
        val fixture = IsolatedRepositoryFixture(context)
        try {
            val csv = tempFolder.newFile("large-regional.csv")
            csv.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write("number,type,description\n")
                for (i in 0 until 50_000) {
                    val suffix = i.toString().padStart(7, '0')
                    writer.write("+1212$suffix,robocall,\"Campaign $i\"\n")
                }
            }
            assertTrue("50k CSV must exceed 1 MB remote cap", csv.length() > ExternalBlocklistParser.MAX_SUBSCRIPTION_BYTES)

            val result = runBlocking { BlocklistExporter.importLocalFile(context, fixture.repository, csv) }

            assertTrue(result.message, result.success)
            assertEquals(50_000, result.importedCount)
            val stored = runBlocking { fixture.dao.getUserBlockedNumbersSync() }
            assertEquals(50_000, stored.size)
            val first = runBlocking { fixture.dao.findByNumber("+12120000000") }
            val last = runBlocking { fixture.dao.findByNumber("+12120049999") }
            assertEquals("robocall", first?.type)
            assertEquals("Campaign 0", first?.description)
            assertEquals("Campaign 49999", last?.description)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `rolls back malformed CSV with unterminated quote without writing partial chunks to Room`() {
        val fixture = IsolatedRepositoryFixture(context)
        try {
            val csv = tempFolder.newFile("malformed.csv")
            csv.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write("phone,type,description\n")
                // Exceeds multiple IMPORT_TRANSACTION_CHUNK (250) batches before the malformed row.
                for (i in 0 until 1_000) {
                    val suffix = i.toString().padStart(7, '0')
                    writer.write("+1312$suffix,scam,Valid row $i\n")
                }
                writer.write("+13129999999,scam,\"Unterminated quote\n")
            }

            val result = runBlocking { BlocklistExporter.importLocalFile(context, fixture.repository, csv) }

            assertFalse(result.success)
            assertEquals(0, result.importedCount)
            val stored = runBlocking { fixture.dao.getUserBlockedNumbersSync() }
            assertTrue("Malformed CSV must not leave partial chunks in Room", stored.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `rolls back binary NUL byte file and row-cap overflow without writing to Room`() {
        val fixture = IsolatedRepositoryFixture(context)
        try {
            val binaryFile = tempFolder.newFile("corrupt.csv")
            binaryFile.writeBytes("+12125550101,spam,ok\n+12125550102\u0000,spam,bad\n".toByteArray(Charsets.UTF_8))

            val binaryResult = runBlocking { BlocklistExporter.importLocalFile(context, fixture.repository, binaryFile) }
            assertFalse(binaryResult.success)
            assertEquals(0, binaryResult.importedCount)

            val oversizeRowsFile = tempFolder.newFile("over-cap.txt")
            oversizeRowsFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (i in 0 until 501) {
                    writer.write("+1415${i.toString().padStart(7, '0')}\n")
                }
            }

            val capResult =
                runBlocking {
                    BlocklistExporter.importLocalFile(context, fixture.repository, oversizeRowsFile, maxRows = 500)
                }
            assertFalse(capResult.success)
            assertEquals(0, capResult.importedCount)
            val stored = runBlocking { fixture.dao.getUserBlockedNumbersSync() }
            assertTrue(stored.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `local TXT stream handles comments and tel links while remote HTTPS caps stay unchanged`() {
        assertEquals(1L * 1024L * 1024L, ExternalBlocklistParser.MAX_SUBSCRIPTION_BYTES)
        assertEquals(20_000, ExternalBlocklistParser.MAX_SUBSCRIPTION_ROWS)
        assertEquals(32L * 1024L * 1024L, ExternalBlocklistParser.MAX_LOCAL_IMPORT_BYTES)
        assertEquals(250_000, ExternalBlocklistParser.MAX_LOCAL_IMPORT_ROWS)

        val fixture = IsolatedRepositoryFixture(context)
        try {
            val txt: File = tempFolder.newFile("numbers.txt")
            txt.writeText(
                """
                # Regional export
                tel:+49 30 1234567 # inline comment
                +1 (212) 555-0188 // trailing comment
                not-a-number
                """.trimIndent(),
                Charsets.UTF_8,
            )

            val result = runBlocking { BlocklistExporter.importLocalFile(context, fixture.repository, txt) }

            assertTrue(result.success)
            assertEquals(2, result.importedCount)
            val stored =
                runBlocking {
                    fixture.dao
                        .getUserBlockedNumbersSync()
                        .map { it.number }
                        .toSet()
                }
            assertEquals(setOf("+49301234567", "+12125550188"), stored)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `an import skips trusted numbers in either spelling and keeps their entries`() {
        // A national spelling needs the phone's region; the fixture reads it fresh.
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        val fixture = IsolatedRepositoryFixture(context)
        try {
            runBlocking {
                fixture.dao.insertWhitelistEntry(WhitelistEntry(number = "+12125550141", name = "Aunt Rosa", photoFile = "rosa.jpg"))
                fixture.dao.insertWhitelistEntry(WhitelistEntry(number = "+12125550142", name = "Pharmacy"))
            }
            val txt = tempFolder.newFile("shared-list.txt")
            // One national spelling, one E.164; the app stores trusted numbers in E.164 once it knows the region.
            txt.writeText("(212) 555-0141\n+12125550142\n+12125550199\n", Charsets.UTF_8)

            val result = runBlocking { BlocklistExporter.importLocalFile(context, fixture.repository, txt) }

            assertTrue(result.message, result.success)
            assertEquals(1, result.importedCount)
            assertEquals(2, result.skippedTrusted)
            assertEquals("Imported 1 number, skipped 2 trusted ones", result.message)
            val blocked = runBlocking { fixture.dao.getUserBlockedNumbersSync().map { it.number } }
            assertEquals(listOf("+12125550199"), blocked)
            val rosa = runBlocking { fixture.dao.findWhitelistEntry("+12125550141") }
            assertEquals("Aunt Rosa" to "rosa.jpg", rosa?.let { it.name to it.photoFile })
            assertEquals("Pharmacy", runBlocking { fixture.dao.findWhitelistEntry("+12125550142") }?.name)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `local JSON export envelope continues to import through importLocalFile`() {
        val fixture = IsolatedRepositoryFixture(context)
        try {
            val jsonFile = tempFolder.newFile("export.json")
            jsonFile.writeText(
                """
                {
                  "version": 1,
                  "app": "CallShield",
                  "numbers": [
                    {"number": "+12125550191", "type": "fraud", "description": "JSON import"}
                  ]
                }
                """.trimIndent(),
                Charsets.UTF_8,
            )

            val result = runBlocking { BlocklistExporter.importLocalFile(context, fixture.repository, jsonFile) }

            assertTrue(result.success)
            assertEquals(1, result.importedCount)
            val row = runBlocking { fixture.dao.findByNumber("+12125550191") }
            assertEquals("fraud", row?.type)
            assertEquals("JSON import", row?.description)
        } finally {
            fixture.close()
        }
    }
}
