package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.model.CallerLabelCategory
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Reads a YACB ("Yet Another Call Blocker") database export, the `sia.zip`
 * its app downloads, into caller labels. Written from the format, not from
 * YACB's code.
 *
 * The zip holds slice files. A community slice (`data_slice_N.dat`) lists
 * numbers with vote counts and a category; a featured slice
 * (`featured_slice_N.dat`) lists numbers with a business name. Integers are
 * little-endian:
 *
 *  - community: "YABF", "MTZF" or "MTZD", one ignored byte, int32 version,
 *    two ignored bytes, int32 ignored, int32 item count; per item an int64
 *    number (international digits, no plus), then one byte each for the
 *    positive, negative, neutral and unknown votes and the category id;
 *    then "CP", int32 delete count and that many int64 numbers; then
 *    "YABEND" or "MTZEND".
 *  - featured: "YABX" or "MTZX", int32 version, int32 item count; per item
 *    an int64 number, int32 name length and that many UTF-8 bytes; then
 *    "CP", int32 extra count (always 0) and the end mark.
 *
 * A number is rated negative when its negative votes outnumber the positive
 * and neutral ones together, positive the other way round, else neutral,
 * as YACB rates them. Negative numbers become spam-type labels and block;
 * positive and neutral ones only label, and only when their category says
 * something (a business, a safe caller) or a featured slice names them.
 *
 * Nothing in the file is trusted: the zip is read as a stream with caps on
 * entries and on the bytes each entry and the whole archive inflate to,
 * counts and lengths are checked against fixed limits before use, and
 * every slice must end with its end mark.
 */
@Suppress("MagicNumber", "TooManyFunctions")
internal object YacbDatabaseParser {
    const val MAX_ZIP_ENTRIES = 256
    const val MAX_ENTRY_BYTES = 64L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 256L * 1024L * 1024L

    /** Items read across all slices; a real export holds a few million at most. */
    const val MAX_ITEMS = 8_000_000

    /** Longest featured name read, in bytes; YACB's are short business names. */
    const val MAX_NAME_BYTES = 512

    private const val MAX_DELETES = 8_000_000
    private const val MIN_DIGITS = 7
    private const val MAX_DIGITS = 15
    private const val READ_BUFFER_BYTES = 64 * 1024

    private val communityHeaders = setOf("YABF", "MTZF", "MTZD")
    private val featuredHeaders = setOf("YABX", "MTZX")
    private val endMarks = setOf("YABEND", "MTZEND")
    private val communityName = Regex("""data_slice_\d{1,6}\.dat""")
    private val featuredName = Regex("""featured_slice_\d{1,6}\.dat""")

    /** YACB category ids, from its NumberCategory list. */
    private const val TELEMARKETER = 1
    private const val DEBT_COLLECTOR = 2
    private const val UNSOLICITED_CALL = 5
    private const val CALL_CENTER = 6
    private const val NON_PROFIT = 8
    private const val SCAM = 10
    private const val FINANCE_SERVICE = 15
    private const val COMPANY = 16
    private const val SERVICE = 17
    private val safeIds = setOf(100, 101, 102)
    private val businessIds = setOf(NON_PROFIT, FINANCE_SERVICE, COMPANY, SERVICE)

    /** Caps on the archive, from the constants above; tests pass smaller ones. */
    data class Limits(
        val entries: Int = MAX_ZIP_ENTRIES,
        val entryBytes: Long = MAX_ENTRY_BYTES,
        val totalBytes: Long = MAX_TOTAL_BYTES,
    )

    /** How a community slice rates a number, and its YACB category id. */
    private data class Rated(
        val negative: Boolean,
        val positive: Boolean,
        val category: Int,
    )

    /**
     * The (number, label, category) rows in the archive [input], at most
     * [maxRows] of them. Blocking rows are kept first, then named ones, then
     * the rest, so a cut drops the least useful rows.
     */
    fun parse(
        input: InputStream,
        maxRows: Int,
        limits: Limits = Limits(),
    ): List<Triple<String, String, String>> {
        val blocking = LinkedHashMap<Long, Rated>()
        val other = LinkedHashMap<Long, Rated>()
        val names = LinkedHashMap<Long, String>()
        var items = 0
        var slices = 0
        // Counted as the entries inflate, never from the sizes the archive declares.
        val total = ByteBudget(limits.totalBytes)
        try {
            ZipInputStream(NonClosing(input)).use { zip ->
                var entries = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > limits.entries) throw invalid("more than ${limits.entries} files in the archive")
                    val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    val counted = CountingStream(NonClosing(zip), ByteBudget(limits.entryBytes), total)
                    val stream = DataInputStream(BufferedInputStream(counted, READ_BUFFER_BYTES))
                    when {
                        communityName.matches(name) -> {
                            items += readCommunity(stream, MAX_ITEMS - items, blocking, other, maxRows)
                            slices++
                        }

                        featuredName.matches(name) -> {
                            items += readFeatured(stream, MAX_ITEMS - items, names, maxRows)
                            slices++
                        }
                    }
                    // Whatever is left (another file, bytes after an end mark) is read
                    // through the counter too, so it can't inflate past the caps unseen.
                    stream.skipAll()
                    zip.closeEntry()
                }
            }
        } catch (e: ExternalBlocklistValidationException) {
            throw e
        } catch (e: EOFException) {
            throw invalid("a slice ends early")
        } catch (e: ZipException) {
            throw invalid("not a zip archive: ${e.message.orEmpty()}")
        }
        if (slices == 0) throw invalid("no YACB slices in the archive")
        return rows(blocking, other, names, maxRows)
    }

    private fun rows(
        blocking: Map<Long, Rated>,
        other: Map<Long, Rated>,
        names: Map<Long, String>,
        maxRows: Int,
    ): List<Triple<String, String, String>> {
        val rows = ArrayList<Triple<String, String, String>>()
        val used = HashSet<Long>()
        fun add(
            number: Long,
            category: String,
        ) {
            if (rows.size < maxRows && used.add(number)) rows += Triple("+$number", names[number].orEmpty(), category)
        }
        blocking.forEach { (number, rated) -> add(number, blockingCategory(rated.category)) }
        names.keys.forEach { number -> add(number, other[number]?.let { labelCategory(it) } ?: CallerLabelCategory.BUSINESS) }
        other.forEach { (number, rated) -> labelCategory(rated).takeIf { it != CallerLabelCategory.NEUTRAL }?.let { add(number, it) } }
        return rows
    }

    /** The category a negatively rated number blocks as. */
    private fun blockingCategory(id: Int): String =
        when (id) {
            TELEMARKETER, UNSOLICITED_CALL, CALL_CENTER -> CallerLabelCategory.TELEMARKETER
            DEBT_COLLECTOR -> CallerLabelCategory.DEBT_COLLECTOR
            SCAM -> CallerLabelCategory.SCAM
            else -> CallerLabelCategory.SPAM
        }

    /** What a number that isn't rated negative is labeled as, or neutral for nothing worth showing. */
    private fun labelCategory(rated: Rated): String =
        when {
            rated.category in safeIds -> CallerLabelCategory.SAFE
            rated.category in businessIds -> CallerLabelCategory.BUSINESS
            rated.positive -> CallerLabelCategory.SAFE
            else -> CallerLabelCategory.NEUTRAL
        }

    private fun readCommunity(
        stream: DataInputStream,
        budget: Int,
        blocking: MutableMap<Long, Rated>,
        other: MutableMap<Long, Rated>,
        maxRows: Int,
    ): Int {
        if (stream.ascii(4).uppercase() !in communityHeaders) throw invalid("unknown community slice header")
        stream.readUnsignedByte()
        stream.int32()
        stream.ascii(2)
        stream.int32()
        val count = stream.int32()
        if (count < 0 || count > budget) throw invalid("community slice claims $count items")
        repeat(count) {
            val number = stream.int64()
            val positive = stream.readUnsignedByte()
            val negative = stream.readUnsignedByte()
            val neutral = stream.readUnsignedByte()
            stream.readUnsignedByte()
            val category = stream.readUnsignedByte()
            if (!isUsableNumber(number)) return@repeat
            val rated = Rated(negative > positive + neutral, positive > neutral + negative, category)
            if (rated.negative) {
                other.remove(number)
                if (blocking.size < maxRows || number in blocking) blocking[number] = rated
            } else {
                blocking.remove(number)
                // Most numbers carry no category; keeping them would only fill the cap.
                if (labelCategory(rated) == CallerLabelCategory.NEUTRAL) {
                    other.remove(number)
                } else if (other.size < maxRows || number in other) {
                    other[number] = rated
                }
            }
        }
        if (stream.ascii(2) != "CP") throw invalid("community slice has no divider")
        val deletes = stream.int32()
        if (deletes < 0 || deletes > MAX_DELETES) throw invalid("community slice claims $deletes deletions")
        repeat(deletes) {
            val number = stream.int64()
            blocking.remove(number)
            other.remove(number)
        }
        if (stream.ascii(6).uppercase() !in endMarks) throw invalid("community slice has no end mark")
        return count
    }

    private fun readFeatured(
        stream: DataInputStream,
        budget: Int,
        names: MutableMap<Long, String>,
        maxRows: Int,
    ): Int {
        if (stream.ascii(4).uppercase() !in featuredHeaders) throw invalid("unknown featured slice header")
        stream.int32()
        val count = stream.int32()
        if (count < 0 || count > budget) throw invalid("featured slice claims $count items")
        val buffer = ByteArray(MAX_NAME_BYTES)
        repeat(count) {
            val number = stream.int64()
            val length = stream.int32()
            if (length < 0 || length > MAX_NAME_BYTES) throw invalid("featured name of $length bytes")
            stream.readFully(buffer, 0, length)
            val name = String(buffer, 0, length, Charsets.UTF_8)
            if (isUsableNumber(number) && name.isNotBlank() && (names.size < maxRows || number in names)) names[number] = name
        }
        if (stream.ascii(2) != "CP") throw invalid("featured slice has no divider")
        if (stream.int32() != 0) throw invalid("featured slice has extra data")
        if (stream.ascii(6).uppercase() !in endMarks) throw invalid("featured slice has no end mark")
        return count
    }

    private fun isUsableNumber(number: Long): Boolean = number > 0 && number.toString().length in MIN_DIGITS..MAX_DIGITS

    private fun DataInputStream.int32(): Int = Integer.reverseBytes(readInt())

    private fun DataInputStream.int64(): Long = java.lang.Long.reverseBytes(readLong())

    private fun DataInputStream.ascii(length: Int): String {
        val bytes = ByteArray(length)
        readFully(bytes)
        return String(bytes, Charsets.US_ASCII)
    }

    private fun InputStream.skipAll() {
        val sink = ByteArray(8192)
        while (read(sink) >= 0) Unit
    }

    private fun invalid(message: String) = ExternalBlocklistValidationException(ExternalBlocklistFailureReason.INVALID_FORMAT, "YACB database: $message")

    /** Bytes allowed through; fails once more than [limit] have come. */
    private class ByteBudget(
        private val limit: Long,
    ) {
        private var used = 0L

        fun spend(bytes: Long) {
            used += bytes
            if (used > limit) {
                throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "YACB database inflates past $limit bytes")
            }
        }
    }

    /** Charges every byte read to each of [budgets]. */
    private class CountingStream(
        input: InputStream,
        private vararg val budgets: ByteBudget,
    ) : FilterInputStream(input) {
        override fun read(): Int {
            val value = super.read()
            if (value >= 0) add(1)
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            val read = super.read(b, off, len)
            if (read > 0) add(read.toLong())
            return read
        }

        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0) add(skipped)
            return skipped
        }

        private fun add(bytes: Long) = budgets.forEach { it.spend(bytes) }
    }

    /** Lets a slice reader close its stream without closing the zip. */
    private class NonClosing(
        input: InputStream,
    ) : FilterInputStream(input) {
        override fun close() = Unit
    }
}
