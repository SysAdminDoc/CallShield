package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.BackupRestore.BackupSection
import com.sysadmindoc.callshield.data.BackupRestore.RestoreMode
import com.sysadmindoc.callshield.data.BackupRestore.RestorePayload
import com.sysadmindoc.callshield.data.BackupRestore.RestoreValidation
import com.sysadmindoc.callshield.data.model.BlockedCall
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A backed-up call log says which SIM each call came in on, and older backups still restore. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BackupSimLabelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val repo get() = fixture.repository
    private val dao get() = fixture.dao

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a backup round trip keeps the SIM`() =
        runBlocking {
            dao.insertBlockedCall(BlockedCall(number = CALLER, timestamp = 2_000L, logKey = "a", simLabel = "Verizon · 9034"))
            dao.insertBlockedCall(BlockedCall(number = CALLER, timestamp = 1_000L, logKey = "b"))
            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(dao, repo, LOGS))

            restore(json)

            assertEquals(listOf("Verizon · 9034", null), dao.getAllCallLogOnce().sortedByDescending { it.timestamp }.map { it.simLabel })
        }

    @Test
    fun `a backup from before SIMs were saved restores`() =
        runBlocking {
            restore("""{"version":9,"app":"CallShield","timestamp":1,"logs":[{"number":"$CALLER","timestamp":1000,"matchReason":"database"}]}""")

            val row = dao.getAllCallLogOnce().single()
            assertEquals(CALLER, row.number)
            assertNull(row.simLabel)
        }

    @Test
    fun `a SIM name in a backup is trimmed and kept short`() =
        runBlocking {
            restore(
                """{"version":9,"app":"CallShield","timestamp":1,"logs":[""" +
                    """{"number":"$CALLER","timestamp":2000,"simLabel":"  Verizon\n9034 ${"x".repeat(500)}"},""" +
                    """{"number":"$CALLER","timestamp":1000,"simLabel":"  "}]}""",
            )

            val (long, blank) = dao.getAllCallLogOnce().sortedByDescending { it.timestamp }.map { it.simLabel }
            assertTrue("$long", requireNotNull(long).startsWith("Verizon 9034 xxx") && long.length <= 80)
            assertNull(blank)
        }

    private suspend fun restore(json: String) {
        val validation = BackupRestore.validateBackupJson(json, LOGS)
        assertTrue("$validation", validation is RestoreValidation.Valid)
        val payload: RestorePayload = (validation as RestoreValidation.Valid).payload
        val result = BackupRestore.restorePayload(context, payload, RestoreMode.REPLACE, dao, repo, LOGS)
        assertTrue(result.message, result.success)
    }

    private companion object {
        const val CALLER = "+12125550111"
        val LOGS = setOf(BackupSection.LOGS)
    }
}
