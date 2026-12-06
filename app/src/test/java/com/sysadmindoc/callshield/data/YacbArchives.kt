package com.sysadmindoc.callshield.data

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds YACB database archives byte by byte, from the format
 * [YacbDatabaseParser] documents, so no test needs a real export.
 */
internal object YacbArchives {
    /** Header (4), ignored byte, version (4), "ww" (2), ignored int (4), then the count. */
    const val COUNT_OFFSET = 15

    /** One community slice entry: the number and its votes and category id. */
    data class Item(
        val number: Long,
        val positive: Int,
        val negative: Int,
        val neutral: Int,
        val unknown: Int,
        val category: Int,
    )

    fun community(
        vararg items: Item,
        deletes: List<Long> = emptyList(),
    ): ByteArray =
        little(4 + 1 + 4 + 2 + 4 + 4 + items.size * 13 + 2 + 4 + deletes.size * 8 + 6) {
            put("YABF".toByteArray())
            put(1.toByte())
            putInt(1)
            put("ww".toByteArray())
            putInt(0)
            putInt(items.size)
            items.forEach { item ->
                putLong(item.number)
                listOf(item.positive, item.negative, item.neutral, item.unknown, item.category).forEach { put(it.toByte()) }
            }
            put("CP".toByteArray())
            putInt(deletes.size)
            deletes.forEach { putLong(it) }
            put("YABEND".toByteArray())
        }

    fun featured(vararg items: Pair<Long, String>): ByteArray {
        val names = items.map { it.second.toByteArray(Charsets.UTF_8) }
        return little(4 + 4 + 4 + items.size * 12 + names.sumOf { it.size } + 2 + 4 + 6) {
            put("YABX".toByteArray())
            putInt(1)
            putInt(items.size)
            items.forEachIndexed { index, (number, _) ->
                putLong(number)
                putInt(names[index].size)
                put(names[index])
            }
            put("CP".toByteArray())
            putInt(0)
            put("MTZEND".toByteArray())
        }
    }

    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun putInt(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, value)
    }

    private fun little(
        size: Int,
        write: ByteBuffer.() -> Unit,
    ): ByteArray =
        ByteBuffer
            .allocate(size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply(write)
            .array()
}
