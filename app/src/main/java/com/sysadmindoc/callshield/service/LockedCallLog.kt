package com.sysadmindoc.callshield.service

import android.content.Context
import android.util.Log
import com.sysadmindoc.callshield.data.SpamRepository
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * The calls turned away after a restart and before the first unlock, kept until
 * the database opens and they can go in the log.
 *
 * Storage that opens before the unlock can be read without the phone's PIN, so a
 * call is encrypted to a public key kept there. The private key sits with the
 * database, in storage that opens only with the unlock. One file per call: two
 * calls at once can't overwrite each other, and one cut off by a dead battery
 * takes no other with it. None of these files is ever in a backup.
 */
internal object LockedCallLog {
    data class SavedCall(
        /** Goes with the call into the log, which takes each of these only once. */
        val id: String,
        val number: String,
        val reason: String,
        val timestamp: Long,
    )

    /** More than a locked phone gets in a night. The oldest goes first. */
    internal const val MAX_CALLS = 100

    private const val TAG = "LockedCallLog"
    private const val FOLDER = "locked_calls"
    private const val PUBLIC_KEY_FILE = "locked_calls.pub"
    private const val PRIVATE_KEY_FILE = "locked_calls.key"
    private const val CALL_SUFFIX = ".call"
    private const val KEY_ALGORITHM = "RSA"
    private const val KEY_BITS = 2048
    private const val TRANSFORMATION = "RSA/ECB/OAEPPadding"
    private const val FIELDS = 3

    /** Spelled out, since Android and the JVM disagree on MGF1's digest when it isn't. */
    private val padding = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

    /**
     * Saves one call while the phone is still locked. False when it couldn't,
     * which an install never unlocked since it got this far can't either, and
     * the call is turned away all the same.
     */
    fun save(
        context: Context,
        number: String,
        reason: String,
        timestamp: Long,
    ): Boolean =
        try {
            val key = readPublicKey(context)
            if (key == null) {
                false
            } else {
                val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key, padding) }
                val sealed = cipher.doFinal("$timestamp\n$reason\n$number".toByteArray())
                savedFiles(context).dropLast(MAX_CALLS - 1).forEach(File::delete)
                writeWhole(File(folder(context), UUID.randomUUID().toString() + CALL_SUFFIX), sealed, modifiedAt = timestamp)
                true
            }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save a call blocked before the unlock", e)
            false
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Couldn't encrypt a call blocked before the unlock", e)
            false
        }

    /** Once the phone is unlocked: puts the saved calls in the log. */
    suspend fun moveIntoLog(
        context: Context,
        repository: SpamRepository,
    ) {
        val moved =
            drain(context) { call ->
                repository.enqueuePendingBlockedCallLog(
                    idempotencyKey = call.id,
                    number = call.number,
                    matchReason = call.reason,
                    timestamp = call.timestamp,
                )
            }
        if (moved == 0) return
        var logged = false
        while (repository.flushPendingBlockedCallLogs() > 0) logged = true
        if (logged) repository.fillCallSims()
        PendingBlockedCallLogWorker.schedule(context)
    }

    /**
     * Hands each saved call to [store], oldest first, and deletes its file once
     * that returns. A [store] that throws leaves its call and the rest for the
     * next try. One that can't be read is gone for good, and means the keys
     * need replacing. Returns how many were stored.
     */
    internal suspend fun drain(
        context: Context,
        store: suspend (SavedCall) -> Unit,
    ): Int {
        val files = savedFiles(context)
        if (files.isEmpty()) return 0
        val key = readPrivateKey(context)
        var stored = 0
        for (file in files) {
            val call = key?.let { open(file, it) }
            if (call != null) {
                store(call)
                stored++
            }
            file.delete()
        }
        if (stored < files.size) {
            publicKeyFile(context).delete()
            prepareKeys(context)
        }
        return stored
    }

    /** Makes the key pair when either half is missing. Runs only once the phone is unlocked. */
    @Synchronized
    fun prepareKeys(context: Context) {
        if (readPublicKey(context) != null && readPrivateKey(context) != null) return
        try {
            // The public half goes first and comes back last, so one that's there always has its other half.
            publicKeyFile(context).delete()
            privateKeyFile(context).delete()
            val pair = KeyPairGenerator.getInstance(KEY_ALGORITHM).apply { initialize(KEY_BITS) }.generateKeyPair()
            writeWhole(privateKeyFile(context), pair.private.encoded)
            writeWhole(publicKeyFile(context), pair.public.encoded)
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't keep a key pair", e)
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Couldn't make a key pair", e)
        }
    }

    /** Oldest first. */
    internal fun savedFiles(context: Context): List<File> =
        folder(context)
            .listFiles { file -> file.name.endsWith(CALL_SUFFIX) }
            .orEmpty()
            .sortedBy(File::lastModified)

    private fun open(
        file: File,
        key: PrivateKey,
    ): SavedCall? =
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, padding) }
            val fields = cipher.doFinal(file.readBytes()).decodeToString().split('\n', limit = FIELDS)
            val timestamp = fields.first().toLongOrNull()
            if (fields.size < FIELDS || timestamp == null) {
                null
            } else {
                SavedCall(id = file.name.removeSuffix(CALL_SUFFIX), number = fields[2], reason = fields[1], timestamp = timestamp)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't read a call saved before the unlock", e)
            null
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Couldn't decrypt a call saved before the unlock", e)
            null
        }

    private fun readPublicKey(context: Context): PublicKey? =
        readKey(publicKeyFile(context)) { KeyFactory.getInstance(KEY_ALGORITHM).generatePublic(X509EncodedKeySpec(it)) }

    private fun readPrivateKey(context: Context): PrivateKey? =
        readKey(privateKeyFile(context)) { KeyFactory.getInstance(KEY_ALGORITHM).generatePrivate(PKCS8EncodedKeySpec(it)) }

    private fun <K> readKey(
        file: File,
        decode: (ByteArray) -> K,
    ): K? =
        try {
            if (file.exists()) decode(file.readBytes()) else null
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't read a key", e)
            null
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "A key file is damaged", e)
            null
        }

    /** The whole file or none of it, even when the battery dies halfway. */
    private fun writeWhole(
        target: File,
        bytes: ByteArray,
        modifiedAt: Long? = null,
    ) {
        val parent = checkNotNull(target.parentFile)
        if (!parent.mkdirs() && !parent.isDirectory) throw IOException("Couldn't make ${parent.name}")
        val temporary = File(parent, target.name + ".tmp")
        FileOutputStream(temporary).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        modifiedAt?.let(temporary::setLastModified)
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("Couldn't put ${target.name} in place")
        }
    }

    private fun folder(context: Context) = File(context.createDeviceProtectedStorageContext().noBackupFilesDir, FOLDER)

    private fun publicKeyFile(context: Context) = File(context.createDeviceProtectedStorageContext().noBackupFilesDir, PUBLIC_KEY_FILE)

    private fun privateKeyFile(context: Context) = File(context.noBackupFilesDir, PRIVATE_KEY_FILE)
}
