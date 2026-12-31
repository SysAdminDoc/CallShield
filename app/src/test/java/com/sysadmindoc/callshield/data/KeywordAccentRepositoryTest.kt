package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.BackupRestore.BackupSection
import com.sysadmindoc.callshield.data.BackupRestore.RestoreMode
import com.sysadmindoc.callshield.data.BackupRestore.RestoreValidation
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** #79: Ignore accents reaches the text and notification checks, a backup, and the rescue of a damaged database. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class KeywordAccentRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val repository = fixture.repository
    private val dao = fixture.dao

    @After
    fun tearDown() {
        fixture.close()
        File(context.noBackupFilesDir, "corruption-rescue.json").delete()
    }

    @Test
    fun `a text and a notification written without accents are caught once a rule ignores them`() =
        runBlocking {
            repository.addKeywordRule("operação")
            repository.addKeywordRule("alfândega")
            assertNull(repository.checkKeywordRules(CUSTOMS_TEXT))

            repository.addKeywordRule("alfândega", ignoreAccents = true)

            assertEquals(listOf(true, false), rules().map { it.ignoreAccents })
            val text = repository.isSpamSms(SENDER, CUSTOMS_TEXT)
            assertTrue(text.isSpam)
            assertEquals(BlockReasonCode.KEYWORD, text.reasonCode)
            assertNotNull(repository.checkKeywordRules(CUSTOMS_TEXT))
        }

    @Test
    fun `a backup round trip keeps the choice`() =
        runBlocking {
            repository.addKeywordRule("alfândega", ignoreAccents = true)
            repository.addKeywordRule("operação")

            restore(BackupRestore.backupToJson(BackupRestore.buildBackup(dao, repository, KEYWORDS)))

            assertEquals(mapOf("alfândega" to true, "operação" to false), rules().associate { it.keyword to it.ignoreAccents })
        }

    @Test
    fun `a backup from before the choice restores with it off`() =
        runBlocking {
            restore(
                """{"version":9,"app":"CallShield","timestamp":1,"keywordRules":[""" +
                    """{"keyword":"alfândega","caseSensitive":false,"description":"","enabled":true}]}""",
            )

            assertEquals(listOf("alfândega" to false), rules().map { it.keyword to it.ignoreAccents })
        }

    @Test
    fun `the restore preview counts a rule that differs only in accents, since it's replaced`() =
        runBlocking {
            repository.addKeywordRule("alfândega", ignoreAccents = true)
            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(dao, repository, KEYWORDS))
            repository.addKeywordRule("alfândega", ignoreAccents = false)

            val preview = BackupRestore.previewRestoreJson(context, json, dao).preview

            assertEquals(1, preview?.conflicts?.keywordRules)
        }

    @Test
    fun `a damaged database gives the choice back`() =
        runBlocking {
            dao.insertKeywordRule(SmsKeywordRule(keyword = "alfândega", ignoreAccents = true))
            dao.insertKeywordRule(SmsKeywordRule(keyword = "gift card", caseSensitive = true))

            val rescued = rescue().associate { it.keyword to it.ignoreAccents }

            assertEquals(mapOf("alfândega" to true, "gift card" to false), rescued)
        }

    /** A query naming a column the table hasn't got fails whole, which would lose every keyword rule. */
    @Test
    fun `a damaged database from before the choice keeps its rules`() =
        runBlocking {
            fixture.sqlite.execSQL("DROP TABLE sms_keyword_rules")
            fixture.sqlite.execSQL(V27_TABLE)
            fixture.sqlite.execSQL("INSERT INTO sms_keyword_rules VALUES (1, 'gift card', 1, 'mine', 0, 31, 9, 17)")

            val rule = rescue().single()

            assertEquals(listOf("gift card", true, "mine", false, 31, 9, 17, false), rule.run { listOf(keyword, caseSensitive, description, enabled, scheduleDays, scheduleStartHour, scheduleEndHour, ignoreAccents) })
        }

    private suspend fun rescue(): List<SmsKeywordRule> {
        CorruptionRescue.save(context, fixture.sqlite)
        val rebuilt = IsolatedRepositoryFixture(context)
        return try {
            CorruptionRescue.importPending(context, rebuilt.dao, rebuilt.repository)
            rebuilt.dao.getAllKeywordRules().first()
        } finally {
            rebuilt.close()
        }
    }

    private suspend fun rules() = dao.getAllKeywordRules().first()

    private suspend fun restore(json: String) {
        val validation = BackupRestore.validateBackupJson(json, KEYWORDS)
        assertTrue("$validation", validation is RestoreValidation.Valid)
        val payload = (validation as RestoreValidation.Valid).payload
        val result = BackupRestore.restorePayload(context, payload, RestoreMode.REPLACE, dao, repository, KEYWORDS)
        assertTrue(result.message, result.success)
    }

    private companion object {
        const val SENDER = "+351912345678"
        const val CUSTOMS_TEXT = "A sua encomenda ficou retida na alfandega"
        val KEYWORDS = setOf(BackupSection.KEYWORD_RULES)
        const val V27_TABLE =
            "CREATE TABLE sms_keyword_rules (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, keyword TEXT NOT NULL, " +
                "caseSensitive INTEGER NOT NULL, description TEXT NOT NULL, enabled INTEGER NOT NULL, " +
                "scheduleDays INTEGER NOT NULL, scheduleStartHour INTEGER NOT NULL, scheduleEndHour INTEGER NOT NULL)"
    }
}
