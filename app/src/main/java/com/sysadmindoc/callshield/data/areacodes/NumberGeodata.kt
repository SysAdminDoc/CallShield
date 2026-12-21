package com.sysadmindoc.callshield.data.areacodes

import android.content.Context
import android.util.Log
import com.sysadmindoc.callshield.util.filterAsciiDigits
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.InflaterInputStream

/** Where a number's range is and the carrier it was first given to. */
data class NumberPlace(
    /** A city, region or province, or null when the data names none. */
    val place: String?,
    /** The carrier the number's range was given to. A number moved to another carrier still shows this one. */
    val carrier: String?,
    /** How many digits after the calling code named [place], so a broader name can give way to a finer one. */
    val placeDigits: Int = 0,
)

/**
 * The bundled offline place and carrier data (assets/number_geodata.bin,
 * written by scripts/generate_number_geodata.py from libphonenumber's
 * geocoder and carrier tables). The file holds one compressed chunk per
 * calling code behind an index, so a lookup reads only its own country, and
 * the last few countries stay decoded. It reads the disk: never call it on
 * the main thread or the call screening path. Safe from any other thread.
 */
class NumberGeodata internal constructor(
    private val openAsset: () -> InputStream,
) {
    private class Header(
        val languages: List<String>,
        val chunks: Map<String, IntArray>,
    )

    /** One table's prefixes, grouped by length, longest first. */
    private class Table(
        val lengths: IntArray,
        val values: Array<IntArray>,
        // [group][language][entry]: string index + 1, or 0 when that language has no name.
        val names: Array<Array<IntArray>>,
    )

    private class Chunk(
        val strings: Array<String>,
        val places: Table,
        val carriers: Table,
    )

    private class Match(
        val name: String,
        val digits: Int,
    )

    private var header: Header? = null
    private val chunks =
        object : LinkedHashMap<String, Chunk>(MAX_CACHED_CHUNKS * 2, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Chunk>?): Boolean = size > MAX_CACHED_CHUNKS
        }

    /**
     * The place and original carrier of [e164] (a number with its `+`), with
     * names in [language] where the data has them and English otherwise, or
     * null when the data knows nothing about it. Like libphonenumber's
     * geocoder, the longest prefix with a name wins.
     */
    fun lookup(
        e164: String,
        language: String,
    ): NumberPlace? {
        if (!e164.trimStart().startsWith("+")) return null
        val digits = filterAsciiDigits(e164).takeIf { it.length in E164_DIGITS } ?: return null
        return try {
            synchronized(this) { lookupLocked(digits, language) }
        } catch (e: IOException) {
            Log.w(TAG, "Number place data couldn't be read", e)
            null
        }
    }

    private fun lookupLocked(
        digits: String,
        language: String,
    ): NumberPlace? {
        val index = header ?: openAsset().use(::readHeader).also { header = it }
        // Calling codes are prefix-free, so at most one listed code fits.
        val code = (1..MAX_CALLING_CODE_DIGITS).map { digits.take(it) }.firstOrNull { it in index.chunks } ?: return null
        val chunk = chunks[code] ?: readChunk(index, index.chunks.getValue(code)).also { chunks[code] = it }
        val national = digits.substring(code.length)
        val english = index.languages.indexOf(ENGLISH)
        val wanted = index.languages.indexOf(language.lowercase(Locale.ROOT)).takeIf { it >= 0 }
        val place = find(chunk, chunk.places, national, wanted, english)
        val carrier = find(chunk, chunk.carriers, national, wanted, english)
        if (place == null && carrier == null) return null
        return NumberPlace(place?.name, carrier?.name, place?.digits ?: 0)
    }

    /** Drops decoded country chunks so background processes stay under Android's memory limits. */
    fun clearCache() {
        synchronized(this) {
            chunks.clear()
        }
    }

    internal fun cachedChunkCountForTests(): Int = synchronized(this) { chunks.size }

    private fun find(
        chunk: Chunk,
        table: Table,
        national: String,
        wanted: Int?,
        english: Int,
    ): Match? {
        for (group in table.lengths.indices) {
            val length = table.lengths[group]
            if (length > national.length) continue
            val at = table.values[group].binarySearch(national.substring(0, length).toInt())
            if (at < 0) continue
            val names = table.names[group]
            val reference = wanted?.let { names[it][at] }?.takeIf { it != 0 } ?: names[english][at]
            if (reference != 0) return Match(chunk.strings[reference - 1], length)
        }
        return null
    }

    private fun readHeader(stream: InputStream): Header {
        val input = DataInputStream(stream.buffered())
        val magic = ByteArray(MAGIC.size).also(input::readFully)
        if (!magic.contentEquals(MAGIC) || input.readUnsignedByte() != FORMAT_VERSION) throw IOException("Not a number place file")
        input.readShortString() // The phonenumbers version it came from.
        val languages = List(input.readUnsignedByte()) { input.readShortString() }
        val chunks = HashMap<String, IntArray>()
        repeat(input.readUnsignedShort()) {
            val code = input.readUnsignedShort().toString()
            chunks[code] = intArrayOf(input.readInt(), input.readInt())
        }
        if (ENGLISH !in languages) throw IOException("Number place file has no English")
        return Header(languages, chunks)
    }

    private fun readChunk(
        index: Header,
        location: IntArray,
    ): Chunk {
        val (offset, length) = location[0] to location[1]
        if (offset < 0 || length < 0) throw IOException("Number place index is damaged")
        val compressed = ByteArray(length)
        openAsset().use { stream ->
            stream.skipExactly(offset.toLong())
            DataInputStream(stream).readFully(compressed)
        }
        val data = InflaterInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        val reader = VarintReader(data)
        val strings = Array(reader.varint()) { reader.utf8(reader.varint()) }
        val languageCount = index.languages.size
        val places = reader.table(languageCount, strings.size)
        val carriers = reader.table(languageCount, strings.size)
        if (!reader.atEnd()) throw IOException("Number place chunk has trailing bytes")
        return Chunk(strings, places, carriers)
    }

    private class VarintReader(
        private val data: ByteArray,
    ) {
        private var position = 0

        fun atEnd(): Boolean = position == data.size

        fun byte(): Int {
            if (position >= data.size) throw IOException("Number place chunk ends early")
            return data[position++].toInt() and BYTE_MASK
        }

        fun varint(): Int {
            var value = 0L
            var shift = 0
            while (true) {
                val byte = byte()
                value = value or ((byte and VARINT_PAYLOAD).toLong() shl shift)
                if (byte < VARINT_CONTINUES) break
                shift += VARINT_SHIFT
                if (shift > MAX_VARINT_SHIFT) throw IOException("Number place varint too long")
            }
            if (value > Int.MAX_VALUE) throw IOException("Number place value out of range")
            return value.toInt()
        }

        fun utf8(length: Int): String {
            if (position + length > data.size) throw IOException("Number place chunk ends early")
            return String(data, position, length, Charsets.UTF_8).also { position += length }
        }

        private fun stringReference(stringCount: Int): Int = varint().also { if (it > stringCount) throw IOException("Number place name out of range") }

        fun table(
            languageCount: Int,
            stringCount: Int,
        ): Table {
            val groups = varint()
            val lengths = IntArray(groups)
            val values = arrayOfNulls<IntArray>(groups)
            val names = arrayOfNulls<Array<IntArray>>(groups)
            for (group in 0 until groups) {
                lengths[group] = byte()
                // Prefixes are read as Ints, so nine digits at most.
                if (lengths[group] !in 1..MAX_PREFIX_DIGITS) throw IOException("Number place prefix length out of range")
                val count = varint()
                if (count > data.size) throw IOException("Number place group too large")
                var value = 0
                values[group] = IntArray(count) { (value + varint()).also { value = it } }
                names[group] = Array(languageCount) { IntArray(count) { stringReference(stringCount) } }
            }
            // Written shortest first; a lookup wants the longest first.
            val order = lengths.indices.sortedByDescending { lengths[it] }
            return Table(
                lengths = IntArray(groups) { lengths[order[it]] },
                values = Array(groups) { values[order[it]]!! },
                names = Array(groups) { names[order[it]]!! },
            )
        }
    }

    companion object {
        internal const val ASSET_NAME = "number_geodata.bin"
        private const val TAG = "NumberGeodata"
        private const val FORMAT_VERSION = 1
        private const val ENGLISH = "en"
        private const val MAX_CALLING_CODE_DIGITS = 3
        private const val MAX_CACHED_CHUNKS = 4
        private const val MAX_PREFIX_DIGITS = 9
        private const val LOAD_FACTOR = 0.75f
        private const val BYTE_MASK = 0xFF
        private const val VARINT_PAYLOAD = 0x7F
        private const val VARINT_CONTINUES = 0x80
        private const val VARINT_SHIFT = 7
        private const val MAX_VARINT_SHIFT = 28
        private val MAGIC = "CSGD".toByteArray(Charsets.US_ASCII)
        private val E164_DIGITS = 4..15

        @Volatile private var shared: Pair<Context, NumberGeodata>? = null

        /** The app's copy, reading the bundled asset. */
        fun get(context: Context): NumberGeodata {
            val application = context.applicationContext
            shared?.let { (owner, geodata) -> if (owner === application) return geodata }
            return synchronized(this) {
                // Keyed by the application so a test that starts a new one never reads through the last one's assets.
                shared?.takeIf { it.first === application }?.second
                    ?: NumberGeodata { application.assets.open(ASSET_NAME) }.also { shared = application to it }
            }
        }

        /** Clears decoded country chunks on the shared instance if it has already been initialized. */
        fun trimSharedCache() {
            shared?.second?.clearCache()
        }

        internal fun hasSharedInstanceForTests(): Boolean = shared != null

        internal fun resetSharedForTests() {
            synchronized(this) {
                shared = null
            }
        }

        private fun DataInputStream.readShortString(): String = String(ByteArray(readUnsignedByte()).also(this::readFully), Charsets.US_ASCII)

        // InputStream.skip may stop short, so it loops until a step makes no progress.
        private fun InputStream.skipExactly(count: Long) {
            var skipped = 0L
            while (skipped < count) {
                val step = skip(count - skipped)
                if (step <= 0) throw IOException("Number place file ends early")
                skipped += step
            }
        }
    }
}
