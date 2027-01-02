package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** A backup saved with the system's file picker restores, and with a passphrase nothing in it can be read. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BackupSaveTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val target = Uri.parse("content://test/callshield_backup")

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `a saved backup restores, with and without a passphrase`() =
        runBlocking {
            fixture.repository.blockNumber(CALLER)
            val json = BackupRestore.backupToJson(BackupRestore.buildBackup(fixture.dao, fixture.repository, setOf(BackupRestore.BackupSection.BLOCKED_NUMBERS)))

            val plain = saved(json, passphrase = null)
            val locked = saved(json, passphrase = PASSPHRASE)
            val opened = PortableBackupCrypto.decrypt(locked, PASSPHRASE.toCharArray()) as PortableBackupCrypto.DecryptionResult.Success

            assertEquals(1, previewedNumbers(plain))
            assertEquals(1, previewedNumbers(opened.plaintext))
            assertTrue(CALLER.drop(1) !in String(locked, Charsets.ISO_8859_1))
        }

    private suspend fun saved(
        json: String,
        passphrase: String?,
    ): ByteArray {
        val file = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(target, file)
        BackupRestore.saveBackupJson(context, target, json, passphrase?.toCharArray())
        return file.toByteArray()
    }

    private suspend fun previewedNumbers(bytes: ByteArray): Int? =
        BackupRestore
            .previewRestoreJson(context, String(bytes, Charsets.UTF_8), fixture.dao)
            .preview
            ?.counts
            ?.blockedNumbers

    private companion object {
        const val CALLER = "+12125550146"
        const val PASSPHRASE = "correct horse battery"
    }
}
