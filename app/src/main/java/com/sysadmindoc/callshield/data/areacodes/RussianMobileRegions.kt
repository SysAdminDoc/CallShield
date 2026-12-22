package com.sysadmindoc.callshield.data.areacodes

import android.content.Context
import android.util.Log
import com.sysadmindoc.callshield.util.filterAsciiDigits
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.InflaterInputStream

/**
 * The region of a Russian mobile number (+7 9xx) from the Russian numbering
 * plan register (assets/ru_mobile_regions.bin, written by
 * scripts/generate_russian_mobile_regions.py). libphonenumber's geocoder
 * names only the country for these ranges. The register names regions in
 * Russian only, so the name is Russian whatever the app's language.
 *
 * The table is read on the first lookup. That reads the disk: never call it
 * on the main thread or the call screening path. Safe from any other thread.
 */
class RussianMobileRegions internal constructor(
    private val openAsset: () -> InputStream,
) {
    private class Table(
        val names: Array<String>,
        val firsts: IntArray,
        val lasts: IntArray,
        val regions: IntArray,
    ) {
        fun find(number: Int): String? {
            var low = 0
            var high = firsts.size - 1
            while (low <= high) {
                val middle = (low + high) ushr 1
                when {
                    lasts[middle] < number -> low = middle + 1
                    firsts[middle] > number -> high = middle - 1
                    else -> return names[regions[middle]]
                }
            }
            return null
        }
    }

    private var table: Table? = null

    /**
     * The region of [e164] (a number with its `+`), or null for anything but
     * a +7 9xx mobile number, a range the register doesn't list, or one it
     * files under the whole country.
     */
    fun region(e164: String): String? {
        if (!e164.trimStart().startsWith("+")) return null
        val digits = filterAsciiDigits(e164)
        if (digits.length != MOBILE_DIGITS || !digits.startsWith(MOBILE_PREFIX)) return null
        val number = (digits.substring(1).toLong() - FIRST_MOBILE).toInt()
        return try {
            synchronized(this) {
                val loaded = table ?: openAsset().use(::read).also { table = it }
                loaded.find(number)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Russian mobile region data couldn't be read", e)
            null
        }
    }

    private fun read(stream: InputStream): Table {
        val input = DataInputStream(stream.buffered())
        val magic = ByteArray(MAGIC.size).also(input::readFully)
        if (!magic.contentEquals(MAGIC) || input.readUnsignedByte() != FORMAT_VERSION) throw IOException("Not a Russian mobile region file")
        // Where the data came from: project, commit and register date.
        input.readFully(ByteArray(input.readUnsignedByte()))
        val reader = Reader(InflaterInputStream(input).use { it.readBytes() })
        val names = Array(reader.count()) { reader.utf8(reader.varint()) }
        val count = reader.count()
        val firsts = IntArray(count)
        val lasts = IntArray(count)
        val regions = IntArray(count)
        var previous = -1L
        for (at in 0 until count) {
            val first = previous + 1 + reader.varint()
            val last = first + reader.varint()
            val region = reader.varint()
            if (last > LAST_OFFSET) throw IOException("Russian mobile range out of range")
            if (region >= names.size) throw IOException("Russian mobile region out of range")
            firsts[at] = first.toInt()
            lasts[at] = last.toInt()
            regions[at] = region
            previous = last
        }
        if (!reader.atEnd()) throw IOException("Russian mobile region file has trailing bytes")
        return Table(names, firsts, lasts, regions)
    }

    private class Reader(
        private val data: ByteArray,
    ) {
        private var position = 0

        fun atEnd(): Boolean = position == data.size

        fun varint(): Int {
            var value = 0L
            var shift = 0
            while (true) {
                if (position >= data.size) throw IOException("Russian mobile region file ends early")
                val byte = data[position++].toInt() and BYTE_MASK
                value = value or ((byte and VARINT_PAYLOAD).toLong() shl shift)
                if (byte < VARINT_CONTINUES) break
                shift += VARINT_SHIFT
                if (shift > MAX_VARINT_SHIFT) throw IOException("Russian mobile region varint too long")
            }
            if (value > Int.MAX_VALUE) throw IOException("Russian mobile region value out of range")
            return value.toInt()
        }

        // Every name and range takes at least a byte, so a larger count is damage, not a big table.
        fun count(): Int = varint().also { if (it > data.size) throw IOException("Russian mobile region count too large") }

        fun utf8(length: Int): String {
            if (length > data.size - position) throw IOException("Russian mobile region file ends early")
            return String(data, position, length, Charsets.UTF_8).also { position += length }
        }
    }

    companion object {
        internal const val ASSET_NAME = "ru_mobile_regions.bin"
        private const val TAG = "RussianMobileRegions"
        private const val FORMAT_VERSION = 1
        private const val MOBILE_PREFIX = "79"
        private const val MOBILE_DIGITS = 11
        private const val FIRST_MOBILE = 9_000_000_000L
        private const val LAST_OFFSET = 999_999_999L
        private const val BYTE_MASK = 0xFF
        private const val VARINT_PAYLOAD = 0x7F
        private const val VARINT_CONTINUES = 0x80
        private const val VARINT_SHIFT = 7
        private const val MAX_VARINT_SHIFT = 28
        private val MAGIC = "CSRM".toByteArray(Charsets.US_ASCII)

        @Volatile private var shared: Pair<Context, RussianMobileRegions>? = null

        /** The app's copy, reading the bundled asset. */
        fun get(context: Context): RussianMobileRegions {
            val application = context.applicationContext
            shared?.let { (owner, regions) -> if (owner === application) return regions }
            return synchronized(this) {
                // Keyed by the application so a test that starts a new one never reads through the last one's assets.
                shared?.takeIf { it.first === application }?.second
                    ?: RussianMobileRegions { application.assets.open(ASSET_NAME) }.also { shared = application to it }
            }
        }
    }
}
