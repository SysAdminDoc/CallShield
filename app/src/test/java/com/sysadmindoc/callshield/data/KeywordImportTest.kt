package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.Charset
import java.util.Locale

/** #79: a picked keyword file adds only what's new, says what it did, and can be taken back. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class KeywordImportTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val repository = fixture.repository
    private val folder = File(context.cacheDir, "kw").apply { mkdirs() }

    @After
    fun tearDown() {
        fixture.close()
        folder.deleteRecursively()
    }

    @Test
    fun `an import adds what's new in the file's order and leaves the rules already there alone`() =
        runBlocking {
            repository.addKeywordRule("Alfândega", caseSensitive = true, description = "mine", schedule = TimeSchedule(31, 9, 17))
            val own = rules().single()
            repository.toggleKeywordRule(own.id, enabled = false)

            val outcome = importFile("lista.csv", "keyword,description,case_sensitive\n alfândega ,theirs,false\nalfandega,,\noperação,Burla,true\nx,,\ntaxa,,\nTAXA,,\n")

            assertEquals("Added 3 keywords, 2 already in your list, 1 row skipped", outcome.message)
            assertEquals(listOf("alfandega", "operação", "taxa", "Alfândega"), rules().map { it.keyword })
            assertEquals(own.copy(enabled = false), rules().last())
            assertEquals(SmsKeywordRule(rules()[1].id, "operação", caseSensitive = true, description = "Burla", ignoreAccents = true), rules()[1])
            assertEquals(rules().take(3).map { it.id }.toSet(), outcome.addedIds.toSet())
        }

    @Test
    fun `Undo takes out what the import added and nothing else`() =
        runBlocking {
            repository.addKeywordRule("banco")
            val outcome = importFile("lista.txt", "banco\nalfândega\noperação\n")
            repository.addKeywordRule("taxa")
            // Switched off since, and still the import's.
            repository.toggleKeywordRule(outcome.addedIds.first(), enabled = false)

            repository.removeKeywordRules(outcome.addedIds)

            assertEquals(listOf("taxa", "banco"), rules().map { it.keyword })
        }

    @Test
    fun `an import and its Undo reach the text check at once`() =
        runBlocking {
            assertTrue(repository.isSpamSms(SENDER, TEXT).reasonCode != BlockReasonCode.KEYWORD)

            val outcome = importFile("lista.txt", "alfândega\n")
            assertEquals(BlockReasonCode.KEYWORD, repository.isSpamSms(SENDER, TEXT).reasonCode)

            repository.removeKeywordRules(outcome.addedIds)
            assertTrue(repository.isSpamSms(SENDER, TEXT).reasonCode != BlockReasonCode.KEYWORD)
        }

    @Test
    fun `a file Excel saved in Portuguese keeps its accents`() =
        runBlocking {
            val csv = "Palavra-chave;Descrição;Maiúsculas;Ignorar acentos\r\nalfândega;Burla da operação;FALSO;VERDADEIRO\r\noperação;;;\r\n"

            val outcome = importFile("Lista de burlas.csv", csv.toByteArray(Charset.forName("windows-1252")))

            assertEquals("Added 2 keywords", outcome.message)
            assertEquals(listOf("alfândega" to "Burla da operação", "operação" to ""), rules().map { it.keyword to it.description })
            assertTrue(rules().all { it.ignoreAccents && !it.caseSensitive })
        }

    @Test
    fun `importing the same file again adds nothing and offers no Undo`() =
        runBlocking {
            importFile("lista.json", """["alfândega","operação"]""")

            val again = importFile("lista.json", """["alfândega","operação"]""")

            assertEquals(KeywordImportOutcome("No new keywords, 2 already in your list"), again)
            assertEquals(2, rules().size)
        }

    @Test
    fun `a file that can't be used says why and changes nothing`() =
        runBlocking {
            assertEquals(KeywordImportOutcome(string(R.string.keyword_import_empty)), importFile("lista.txt", "# only a comment\nx\n"))
            assertEquals(KeywordImportOutcome(string(R.string.keyword_import_unreadable)), importFile("lista.json", "{\"entries\":["))
            assertEquals(KeywordImportOutcome(string(R.string.keyword_import_unreadable)), importFile("lista.csv", byteArrayOf(0x50, 0x4B, 3, 4, 0, 0xE2.toByte())))
            val long = List(KeywordListParser.MAX_KEYWORDS + 1) { "taxa $it" }.joinToString("\n")
            assertEquals(KeywordImportOutcome(string(R.string.keyword_import_too_many)), importFile("lista.txt", long))
            assertTrue("the message names the limit", string(R.string.keyword_import_too_many).contains("%,d".format(Locale.US, KeywordListParser.MAX_KEYWORDS)))
            val missing = KeywordListTransfer.importFromUri(context, repository, Uri.fromFile(File(folder, "gone.txt")))
            assertEquals(KeywordImportOutcome(string(R.string.trusted_import_could_not_read)), missing)
            assertEquals(emptyList<SmsKeywordRule>(), rules())
        }

    @Test
    fun `a long list goes in and comes out again whole`() =
        runBlocking {
            val outcome = importFile("lista.txt", List(KeywordListParser.MAX_KEYWORDS) { "taxa $it" }.joinToString("\n"))

            assertEquals(KeywordListParser.MAX_KEYWORDS, outcome.addedIds.size)
            assertEquals(KeywordListParser.MAX_KEYWORDS, rules().size)
            repository.removeKeywordRules(outcome.addedIds)
            assertEquals(emptyList<SmsKeywordRule>(), rules())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `each export shares a file an import reads back`() {
        // As in FileShareGrantTest: the share hops to Main, and FileProvider finds no root on a Windows host.
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val realUriForFile = FileShareIntent.uriForFile
        var shared: File? = null
        FileShareIntent.uriForFile = { _, file ->
            shared = file
            Uri.parse("content://${context.packageName}.fileprovider/exports/${file.name}")
        }
        try {
            runBlocking { importFile("lista.csv", "keyword,description\nalfândega,Burla\noperação,") }
            val before = runBlocking { rules() }
            assertEquals(listOf("alfândega" to true, "operação" to true), before.map { it.keyword to it.ignoreAccents })
            mapOf("csv" to "text/csv", "json" to "application/json", "txt" to "text/plain").forEach { (format, mimeType) ->
                runBlocking { KeywordListTransfer.exportAndShare(context, before, format) }

                val file = requireNotNull(shared)
                assertTrue(file.name, file.name.startsWith("callshield_keywords_") && file.extension == format)
                val chooser = shadowOf(context).nextStartedActivity
                val share = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
                assertEquals(mimeType, share?.type)
                assertEquals(1, share?.clipData?.itemCount)
                assertEquals("$format has the mark Excel needs", format == "csv", file.readBytes().take(3) == listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                val again =
                    runBlocking {
                        before.forEach { repository.deleteKeywordRule(it) }
                        KeywordListTransfer.importFromUri(context, repository, Uri.fromFile(file))
                        rules()
                    }
                assertEquals(before.map { it.keyword to it.ignoreAccents }, again.map { it.keyword to it.ignoreAccents })
                runBlocking { again.forEach { repository.deleteKeywordRule(it) } }
            }
        } finally {
            FileShareIntent.uriForFile = realUriForFile
            Dispatchers.resetMain()
        }
    }

    private suspend fun importFile(
        name: String,
        text: String,
    ) = importFile(name, text.toByteArray())

    private suspend fun importFile(
        name: String,
        bytes: ByteArray,
    ): KeywordImportOutcome {
        val file = File(folder, name).apply { writeBytes(bytes) }
        return KeywordListTransfer.importFromUri(context, repository, Uri.fromFile(file))
    }

    private suspend fun rules() = fixture.dao.getAllKeywordRules().first()

    private fun string(id: Int) = context.getString(id)

    private companion object {
        const val SENDER = "+351912345678"
        const val TEXT = "A sua encomenda ficou retida na alfandega"
    }
}
