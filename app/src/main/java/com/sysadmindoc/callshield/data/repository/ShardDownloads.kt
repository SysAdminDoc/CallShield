package com.sysadmindoc.callshield.data.repository

import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Database parts that arrived in a sync that then failed, one file each, named
 * by the hash the signed manifest gives them. The next sync checks each one
 * against that hash again and downloads only what's missing. Losing a file
 * costs a second download, so a full disk never fails a sync.
 */
internal class ShardDownloads(
    private val folder: File,
) {
    fun read(sha256: String): String? =
        try {
            fileFor(sha256).takeIf(File::isFile)?.readText()
        } catch (e: IOException) {
            Log.w(TAG, "Could not read a kept database part", e)
            null
        }

    fun keep(
        sha256: String,
        body: String,
    ) {
        try {
            folder.mkdirs()
            val partial = File(folder, "$sha256.part")
            partial.writeText(body)
            if (!partial.renameTo(fileFor(sha256))) partial.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Could not keep a database part", e)
        }
    }

    /** Drops the parts of an older database, which no later sync will ask for. */
    fun keepOnly(hashes: Set<String>) {
        folder
            .listFiles()
            ?.filter { it.nameWithoutExtension !in hashes }
            ?.forEach { it.delete() }
    }

    fun clear() {
        folder.deleteRecursively()
    }

    private fun fileFor(sha256: String) = File(folder, "$sha256.json")

    companion object {
        private const val TAG = "ShardDownloads"
        const val FOLDER = "spam_shards"
    }
}
