package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.BackupRestore.BackupSection
import com.sysadmindoc.callshield.data.BackupRestore.RestoreMode
import com.sysadmindoc.callshield.data.BackupRestore.RestoreValidation
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.WildcardRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar

/** Wildcard and range rules that end on their own, through screening, an Undo, a backup and a database rescue. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RuleEndTest {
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
    fun `a seven day rule stops matching once its seven days are over`() {
        val end = START + 7 * DAY
        val wildcard = WildcardRule(pattern = "+1832555*", expiresAt = end)
        val range = HashWildcardRule(pattern = "+1832555####", expiresAt = end)

        fun matchesAt(time: Long): List<Boolean> {
            val calendar = Calendar.getInstance().apply { timeInMillis = time }
            return listOf(wildcard.matchesNow(NUMBER, calendar), range.matchesNow(NUMBER, calendar))
        }

        assertEquals(listOf(true, true), matchesAt(START))
        assertEquals(listOf(true, true), matchesAt(end - 1))
        assertEquals(listOf(false, false), matchesAt(end))
        assertEquals(listOf(false, false), matchesAt(end + DAY))
    }

    @Test
    fun `turning an ended rule back on blocks again, and Undo of a delete keeps its end`() =
        runBlocking {
            // Not 832-555, which the app's own ranges call suspicious without any rule.
            val line = "+17208675309"
            repository.addWildcardRule("+1720867*", expiresAt = now() - DAY)
            assertFalse(repository.isSpam(line).isSpam)

            val nextWeek = now() + 7 * DAY
            repository.renewWildcardRule(wildcards().single().id, nextWeek)
            assertTrue(repository.isSpam(line).isSpam)

            val rule = wildcards().single()
            repository.deleteWildcardRule(rule)
            repository.restoreWildcardRule(rule)
            assertEquals(nextWeek, wildcards().single().expiresAt)
        }

    @Test
    fun `a backup keeps the end dates where an older app won't read them as rules for good`() =
        runBlocking {
            val ended = now() - DAY
            val running = now() + 7 * DAY
            dao.insertWildcardRule(WildcardRule(pattern = "+1832555*", expiresAt = running))
            dao.insertWildcardRule(WildcardRule(pattern = "+1900*"))
            dao.insertHashWildcardRule(HashWildcardRule(pattern = "+1646555####", expiresAt = ended))
            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(dao, repository, RULES))

            val asOlderAppsReadIt = requireNotNull(JsonMoshi.shared.adapter(BackupRestore.Backup::class.java).fromJson(json))
            assertEquals(listOf("+1900*"), asOlderAppsReadIt.wildcardRules.map { it.pattern })
            assertTrue(asOlderAppsReadIt.rangeRules.isEmpty())

            restore(json, RestoreMode.REPLACE)
            assertEquals(mapOf("+1832555*" to running, "+1900*" to null), wildcards().associate { it.pattern to it.expiresAt })
            assertEquals(listOf("+1646555####" to ended), ranges().map { it.pattern to it.expiresAt })
        }

    @Test
    fun `restoring an ended rule doesn't switch off the same rule running here`() =
        runBlocking {
            dao.insertWildcardRule(WildcardRule(pattern = "+1832555*", expiresAt = now() - DAY))
            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(dao, repository, RULES))
            repository.addWildcardRule("+1832555*")

            restore(json, RestoreMode.MERGE)

            assertEquals(listOf("+1832555*" to null), wildcards().map { it.pattern to it.expiresAt })
        }

    @Test
    fun `a backup from before end dates restores rules that stay, and an absurd date is brought in range`() =
        runBlocking {
            restore(
                """{"version":9,"app":"CallShield","timestamp":1,""" +
                    """"wildcardRules":[{"pattern":"+1900*","isRegex":false,"description":"","enabled":true}],""" +
                    """"endingRangeRules":[{"pattern":"+1646555####","description":"","enabled":true,"expiresAt":-5}]}""",
                RestoreMode.REPLACE,
            )

            assertEquals(listOf("+1900*" to null), wildcards().map { it.pattern to it.expiresAt })
            assertEquals(listOf("+1646555####" to 1L), ranges().map { it.pattern to it.expiresAt })
        }

    @Test
    fun `a damaged database gives the end dates back`() =
        runBlocking {
            val end = now() + 7 * DAY
            dao.insertWildcardRule(WildcardRule(pattern = "+1832555*", expiresAt = end))
            dao.insertHashWildcardRule(HashWildcardRule(pattern = "+1646555####", expiresAt = end))
            CorruptionRescue.save(context, fixture.sqlite)
            val rebuilt = IsolatedRepositoryFixture(context)
            try {
                CorruptionRescue.importPending(context, rebuilt.dao, rebuilt.repository)
                assertEquals(listOf<Long?>(end), rebuilt.dao.getActiveWildcardRules().map { it.expiresAt })
                assertEquals(listOf<Long?>(end), rebuilt.dao.getActiveHashWildcardRules().map { it.expiresAt })
            } finally {
                rebuilt.close()
            }
        }

    private fun now() = System.currentTimeMillis()

    private suspend fun wildcards() = dao.getAllWildcardRules().first()

    private suspend fun ranges() = dao.getAllHashWildcardRules().first()

    private suspend fun restore(
        json: String,
        mode: RestoreMode,
    ) {
        val validation = BackupRestore.validateBackupJson(json, RULES)
        assertTrue("$validation", validation is RestoreValidation.Valid)
        val payload = (validation as RestoreValidation.Valid).payload
        val result = BackupRestore.restorePayload(context, payload, mode, dao, repository, RULES)
        assertTrue(result.message, result.success)
    }

    private companion object {
        const val NUMBER = "+18325551234"
        const val DAY = 24L * 60 * 60 * 1000
        const val START = 1_790_000_000_000L
        val RULES = setOf(BackupSection.WILDCARD_RULES, BackupSection.RANGE_RULES)
    }
}
