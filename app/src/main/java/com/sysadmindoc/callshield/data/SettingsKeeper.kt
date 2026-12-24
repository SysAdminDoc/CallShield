package com.sysadmindoc.callshield.data

import android.util.Log
import androidx.datastore.core.DataMigration
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Keeps one settings file's contents through damage to the file. A phone that
 * loses power mid-write can leave it full of zeros, cut short or empty, and
 * DataStore would carry on with every switch at its default.
 *
 * [followChanges] keeps a copy of the settings in [folder], which no backup or
 * phone transfer reads. When DataStore can't read the file, [corruptionHandler]
 * keeps the bad file beside it as `.corrupt`, answers with the copy and leaves a
 * note of what happened, which [SettingsStores] turns into one notification.
 *
 * [alwaysSet] is a key the app sets once and never removes. A file that reads
 * without it while the copy has it lost its end, or all of it, even though what
 * is left still parses, so [lostSettings] puts the copy back then too.
 */
internal class SettingsKeeper(
    val file: File,
    private val folder: File,
    private val alwaysSet: Preferences.Key<Boolean>,
    private val syncState: Set<Preferences.Key<*>> = emptySet(),
    private val settleMillis: Long = SETTLE_MS,
) {
    /** What became of a damaged file. Declared from mild to serious. */
    enum class Loss {
        RESTORED,
        RESET,
    }

    private val copy = File(folder, "${file.name}.copy")
    private val note = File(folder, "${file.name}.note")

    /** What this run found, for when a full disk refused the note. */
    @Volatile
    private var foundLoss: Loss? = null

    val corruptionHandler = ReplaceFileCorruptionHandler<Preferences> { runBlocking { recover() } }

    val lostSettings: DataMigration<Preferences> =
        object : DataMigration<Preferences> {
            override suspend fun shouldMigrate(currentData: Preferences): Boolean = currentData[alwaysSet] == null && readCopy()?.get(alwaysSet) != null

            override suspend fun migrate(currentData: Preferences): Preferences = recover()

            override suspend fun cleanUp() = Unit
        }

    /** What the user still has to be told about, or null. */
    fun untoldLoss(): Loss? =
        foundLoss ?: try {
            if (note.exists()) Loss.entries.firstOrNull { it.name == note.readText() } else null
        } catch (e: IOException) {
            Log.w(TAG, "Can't read the note on ${file.name}", e)
            null
        }

    fun forgetLoss() {
        foundLoss = null
        note.delete()
    }

    /**
     * Rewrites the copy once a changed setting has settled, and at most once a
     * day when only [syncState] moved. Reads nothing but [settings] as it comes,
     * so a call being screened never waits on it.
     */
    suspend fun followChanges(settings: Flow<Preferences>) {
        var copied = readCopy()
        settings
            .catch { Log.w(TAG, "Stopped copying ${file.name}, which can't be read", it) }
            .collectLatest { current ->
                delay(delayBeforeCopy(copied, current) ?: return@collectLatest)
                try {
                    writeCopy(current)
                    copied = current
                } catch (e: IOException) {
                    Log.w(TAG, "Couldn't copy ${file.name}; the next change or start tries again", e)
                }
            }
    }

    private fun delayBeforeCopy(
        copied: Preferences?,
        current: Preferences,
    ): Long? =
        when {
            copied == current -> null
            copied == null || settingsOf(copied) != settingsOf(current) -> settleMillis
            else -> (copy.lastModified() + DAY_MS - System.currentTimeMillis()).coerceIn(settleMillis, DAY_MS)
        }

    private fun settingsOf(preferences: Preferences) = preferences.asMap().filterKeys { it !in syncState }

    private suspend fun recover(): Preferences {
        // An empty copy brings nothing back, so it counts as none.
        val copied = readCopy()?.takeIf { it.asMap().isNotEmpty() }
        val loss = if (copied == null) Loss.RESET else Loss.RESTORED
        Log.w(TAG, "${file.name} is damaged: ${loss.name}")
        keepDamagedFile()
        leaveNote(maxOf(loss, untoldLoss() ?: loss))
        return copied ?: emptyPreferences()
    }

    /**
     * Copied, never moved: DataStore reads the file again before it writes what
     * [recover] returned, and a missing file would read as empty settings.
     */
    private fun keepDamagedFile() {
        try {
            if (file.exists()) file.copyTo(File(file.path + DAMAGED_SUFFIX), overwrite = true)
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't keep the damaged ${file.name}", e)
        }
    }

    private fun leaveNote(loss: Loss) {
        foundLoss = loss
        try {
            folder.mkdir()
            note.writeText(loss.name)
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save the note on ${file.name}", e)
        }
    }

    /** The copy, or null when there's none or its checksum says it's damaged too. */
    private suspend fun readCopy(): Preferences? {
        if (!copy.exists()) return null
        return try {
            val saved = copy.readBytes().toByteString()
            val checksum = saved.substring(0, minOf(CHECKSUM_BYTES, saved.size))
            val settings = saved.substring(checksum.size)
            if (settings.sha256() != checksum) throw IOException("Its checksum doesn't match")
            PreferencesSerializer.readFrom(Buffer().write(settings))
        } catch (e: IOException) {
            Log.w(TAG, "The copy of ${file.name} can't be read", e)
            null
        }
    }

    /** Written beside the copy and moved over it, so a power cut leaves one whole copy or the other. */
    private suspend fun writeCopy(current: Preferences) {
        val settings = Buffer().also { PreferencesSerializer.writeTo(current, it) }.readByteString()
        folder.mkdir()
        val temp = File(copy.path + ".tmp")
        FileOutputStream(temp).use { out ->
            settings.sha256().write(out)
            settings.write(out)
            out.fd.sync()
        }
        Files.move(temp.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private const val TAG = "SettingsKeeper"
        const val SETTLE_MS = 5_000L
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val CHECKSUM_BYTES = 32

        /** Backup rules name the main file's damaged copy, so keep them in step. */
        const val DAMAGED_SUFFIX = ".corrupt"
    }
}
