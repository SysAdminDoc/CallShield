package com.sysadmindoc.callshield.service

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

// Not CallShieldApp, whose own start would empty the folder under the test.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LockedCallLogTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openFolder: File = context.createDeviceProtectedStorageContext().noBackupFilesDir

    @Before
    fun setUp() {
        openFolder.deleteRecursively()
        LockedCallLog.prepareKeys(context)
    }

    @Test
    fun `a saved call comes back whole, and nothing readable waits for the unlock`() {
        assertTrue(LockedCallLog.save(context, NUMBER, "user_blocklist", BLOCKED_AT))

        val waiting = openFolder.walk().filter(File::isFile).toList()
        assertEquals(2, waiting.size)
        waiting.forEach { file ->
            val text = file.readBytes().toString(Charsets.ISO_8859_1)
            listOf(NUMBER.drop(1), "user_blocklist", BLOCKED_AT.toString()).forEach { assertFalse(file.name, it in text) }
        }

        val calls = drained()
        assertEquals(listOf(Triple(NUMBER, "user_blocklist", BLOCKED_AT)), calls.map { Triple(it.number, it.reason, it.timestamp) })
        assertTrue(LockedCallLog.savedFiles(context).isEmpty())
    }

    @Test
    fun `the oldest call makes room once a hundred wait`() {
        repeat(LockedCallLog.MAX_CALLS + 1) { assertTrue(LockedCallLog.save(context, NUMBER, "hidden_number", BLOCKED_AT + it * 1_000L)) }

        val calls = drained()
        assertEquals(LockedCallLog.MAX_CALLS, calls.size)
        assertEquals(BLOCKED_AT + 1_000L, calls.first().timestamp)
    }

    @Test
    fun `a call whose turn in the log failed waits for the next try`() {
        repeat(2) { LockedCallLog.save(context, NUMBER, "user_blocklist", BLOCKED_AT + it * 1_000L) }

        val first = mutableListOf<Long>()
        val failure =
            runCatching {
                runBlocking {
                    LockedCallLog.drain(context) { call ->
                        check(first.isEmpty()) { "the disk is full" }
                        first += call.timestamp
                    }
                }
            }

        assertTrue(failure.isFailure)
        assertEquals(listOf(BLOCKED_AT), first)
        assertEquals(listOf(BLOCKED_AT + 1_000L), drained().map { it.timestamp })
    }

    @Test
    fun `a lost private key costs its calls and gets a new pair`() {
        LockedCallLog.save(context, NUMBER, "user_blocklist", BLOCKED_AT)
        assertTrue(File(context.noBackupFilesDir, "locked_calls.key").delete())

        assertTrue(drained().isEmpty())
        assertTrue(LockedCallLog.save(context, NUMBER, "user_blocklist", BLOCKED_AT))
        assertEquals(1, drained().size)
    }

    private fun drained(): List<LockedCallLog.SavedCall> {
        val calls = mutableListOf<LockedCallLog.SavedCall>()
        runBlocking { LockedCallLog.drain(context) { calls += it } }
        return calls
    }

    private companion object {
        const val NUMBER = "+12125550179"
        const val BLOCKED_AT = 1_767_000_000_000L
    }
}
