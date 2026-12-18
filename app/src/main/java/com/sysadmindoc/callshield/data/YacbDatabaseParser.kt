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
 *
 * Memory stays flat however big the export is: only the rows that can be
 * kept are held, at most [parse]'s row cap of each kind. A full export
 * names millions of numbers from every country, so when the cap is reached
 * numbers from the phone's own country push out ones from elsewhere, and
 * what still doesn't fit is counted and reported, never dropped silently.
 */
@Suppress("MagicNumber", "TooManyFunctions")
internal object YacbDatabaseParser {
    const val MAX_ZIP_ENTRIES = 256
    const val MAX_ENTRY_BYTES = 64L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 256L * 1024L * 1024L

    /** Bytes one community item takes: an int64 number and five vote and category bytes. */
    private const val COMMUNITY_ITEM_BYTES = 13

    /**
     * Items read across all slices: as many as [MAX_TOTAL_BYTES] can hold, so a
     * database within the byte cap is never refused for its count. The byte
     * cap is what bounds the work; memory is bounded by the row cap.
     */
    val MAX_ITEMS: Int = (MAX_TOTAL_BYTES / COMMUNITY_ITEM_BYTES).toInt()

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

    /** The rows read, and how many more were worth keeping but didn't fit under the row cap. */
    data class Result(
        val rows: List<Triple<String, String, String>>,
        val leftOut: Int,
    )

    /** [read]'s rows alone. */
    fun parse(
        input: InputStream,
        maxRows: Int,
        limits: Limits = Limits(),
        preferredCallingCode: String? = null,
    ): List<Triple<String, String, String>> = read(input, maxRows, limits, preferredCallingCode).rows

    /**
     * The (number, label, category) rows in the archive [input], at most
     * [maxRows] of them. Blocking rows are kept first, then named ones, then
     * the rest, so a cut drops the least useful rows; within each, numbers
     * under [preferredCallingCode] (the phone's own country, digits with no
     * plus) come before the rest.
     */
    fun read(
        input: InputStream,
        maxRows: Int,
        limits: Limits = Limits(),
        preferredCallingCode: String? = null,
    ): Result {
        val preferred: (Long) -> Boolean =
            preferredCallingCode?.takeIf { it.isNotEmpty() }?.let { code -> { number -> number.toString().startsWith(code) } } ?: { false }
        val blocking = Kept<Rated>(maxRows, preferred)
        val other = Kept<Rated>(maxRows, preferred)
        val names = Kept<String>(maxRows, preferred)
        var items = 0
        var slices = 0
        // Counted as the entries inflate, never from the sizes the archive declares.
        val total = ByteBudget(limits.totalBytes)
        try {
            ZipInputStream(NonClosing(input)).use { zip ->
                var entries = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > limits.entries) refuse("more than ${limits.entries} files in the archive")
                    val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    val counted = CountingStream(NonClosing(zip), ByteBudget(limits.entryBytes), total)
                    val stream = DataInputStream(BufferedInputStream(counted, READ_BUFFER_BYTES))
                    when {
                        communityName.matches(name) -> {
                            items += readCommunity(stream, MAX_ITEMS - items, blocking, other)
                            slices++
                        }

                        featuredName.matches(name) -> {
                            items += readFeatured(stream, MAX_ITEMS - items, names)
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
            refuse("a slice ends early", e)
        } catch (e: ZipException) {
            refuse("not a zip archive: ${e.message.orEmpty()}", e)
        }
        if (slices == 0) refuse("no YACB slices in the archive")
        return rows(blocking, other, names, maxRows)
    }

    private fun rows(
        blocking: Kept<Rated>,
        other: Kept<Rated>,
        names: Kept<String>,
        maxRows: Int,
    ): Result {
        val rows = ArrayList<Triple<String, String, String>>()
        val used = HashSet<Long>()
        var leftOut = blocking.leftOut + other.leftOut + names.leftOut

        fun add(
            number: Long,
            category: String,
        ) {
            if (number in used) return
            if (rows.size < maxRows) {
                used += number
                rows += Triple("+$number", names[number].orEmpty(), category)
            } else {
                leftOut++
            }
        }
        blocking.forEach { number, rated -> add(number, blockingCategory(rated.category)) }
        names.forEach { number, _ -> add(number, other[number]?.let { labelCategory(it) } ?: CallerLabelCategory.BUSINESS) }
        other.forEach { number, rated -> labelCategory(rated).takeIf { it != CallerLabelCategory.NEUTRAL }?.let { add(number, it) } }
        return Result(rows, leftOut)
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
        blocking: Kept<Rated>,
        other: Kept<Rated>,
    ): Int {
        if (stream.ascii(4).uppercase() !in communityHeaders) refuse("unknown community slice header")
        stream.readUnsignedByte()
        stream.int32()
        stream.ascii(2)
        stream.int32()
        val count = stream.int32()
        if (count < 0 || count > budget) refuse("community slice claims $count items")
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
                blocking.put(number, rated)
            } else {
                blocking.remove(number)
                // Most numbers carry no category; keeping them would only fill the cap.
                if (labelCategory(rated) == CallerLabelCategory.NEUTRAL) {
                    other.remove(number)
                } else {
                    other.put(number, rated)
                }
            }
        }
        if (stream.ascii(2) != "CP") refuse("community slice has no divider")
        val deletes = stream.int32()
        if (deletes < 0 || deletes > MAX_DELETES) refuse("community slice claims $deletes deletions")
        repeat(deletes) {
            val number = stream.int64()
            blocking.remove(number)
            other.remove(number)
        }
        if (stream.ascii(6).uppercase() !in endMarks) refuse("community slice has no end mark")
        return count
    }

    private fun readFeatured(
        stream: DataInputStream,
        budget: Int,
        names: Kept<String>,
    ): Int {
        if (stream.ascii(4).uppercase() !in featuredHeaders) refuse("unknown featured slice header")
        stream.int32()
        val count = stream.int32()
        if (count < 0 || count > budget) refuse("featured slice claims $count items")
        val buffer = ByteArray(MAX_NAME_BYTES)
        repeat(count) {
            val number = stream.int64()
            val length = stream.int32()
            if (length < 0 || length > MAX_NAME_BYTES) refuse("featured name of $length bytes")
            stream.readFully(buffer, 0, length)
            val name = String(buffer, 0, length, Charsets.UTF_8)
            if (isUsableNumber(number) && name.isNotBlank()) names.put(number, name)
        }
        if (stream.ascii(2) != "CP") refuse("featured slice has no divider")
        if (stream.int32() != 0) refuse("featured slice has extra data")
        if (stream.ascii(6).uppercase() !in endMarks) refuse("featured slice has no end mark")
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

    private fun refuse(
        message: String,
        cause: Throwable? = null,
    ): Nothing = throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.INVALID_FORMAT, "YACB database: $message", cause)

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

    /**
     * Up to [cap] numbers and their values, in the order first seen. Past the
     * cap a [preferred] number takes the place of the oldest other one, and
     * every number that still can't be kept is counted in [leftOut].
     */
    private class Kept<V>(
        private val cap: Int,
        private val preferred: (Long) -> Boolean,
    ) {
        private val mine = LinkedHashMap<Long, V>()
        private val rest = LinkedHashMap<Long, V>()
        var leftOut = 0
            private set

        operator fun get(number: Long): V? = mine[number] ?: rest[number]

        fun put(
            number: Long,
            value: V,
        ) {
            val target = if (preferred(number)) mine else rest
            when {
                number in target || mine.size + rest.size < cap -> {
                    target[number] = value
                }

                target === mine && rest.isNotEmpty() -> {
                    rest.remove(rest.keys.first())
                    leftOut++
                    mine[number] = value
                }

                else -> {
                    leftOut++
                }
            }
        }

        fun remove(number: Long) {
            mine.remove(number) ?: rest.remove(number)
        }

        fun forEach(action: (Long, V) -> Unit) {
            for ((number, value) in mine) action(number, value)
            for ((number, value) in rest) action(number, value)
        }
    }

    /** Lets a slice reader close its stream without closing the zip. */
    private class NonClosing(
        input: InputStream,
    ) : FilterInputStream(input) {
        override fun close() = Unit
    }
}
