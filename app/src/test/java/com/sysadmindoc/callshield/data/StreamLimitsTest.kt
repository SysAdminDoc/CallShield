package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class StreamLimitsTest {
    @Test
    fun `reads content within the byte cap`() {
        val text = "hello world"
        val result = ByteArrayInputStream(text.toByteArray()).readTextBounded(maxBytes = 1024)
        assertEquals(text, result)
    }

    @Test
    fun `returns null when input exceeds the byte cap`() {
        val big = "x".repeat(2048)
        val result = ByteArrayInputStream(big.toByteArray()).readTextBounded(maxBytes = 1024)
        assertNull(result)
    }

    @Test
    fun `returns content exactly at the cap`() {
        val exact = "y".repeat(1024)
        val result = ByteArrayInputStream(exact.toByteArray()).readTextBounded(maxBytes = 1024)
        assertEquals(exact, result)
    }

    @Test
    fun `bounded byte reader preserves binary content`() {
        val bytes = byteArrayOf(0, 1, 2, 0x7f, 0xff.toByte())

        val result = ByteArrayInputStream(bytes).readBytesBounded(maxBytes = bytes.size.toLong())

        assertTrue(bytes.contentEquals(requireNotNull(result)))
    }

    @Test
    fun `closes the stream on success and on rejection`() {
        var closedOk = false
        val ok =
            object : ByteArrayInputStream("small".toByteArray()) {
                override fun close() {
                    closedOk = true
                    super.close()
                }
            }
        ok.readTextBounded(maxBytes = 64)
        assertTrue(closedOk)

        var closedBig = false
        val big =
            object : ByteArrayInputStream("z".repeat(200).toByteArray()) {
                override fun close() {
                    closedBig = true
                    super.close()
                }
            }
        big.readTextBounded(maxBytes = 64)
        assertTrue(closedBig)
    }

    @Test
    fun `a file copy reads a buffer at a time and holds nothing past it`() {
        val total = 3L * 1024L * 1024L + 7L
        val source = GeneratedStream(total)
        val target = File.createTempFile("stream-limits-", ".bin")
        try {
            source.copyToFileBounded(target, maxBytes = total)

            assertEquals(total, target.length())
            assertTrue("largest read ${source.largestRead}", source.largestRead <= 64 * 1024)
            assertTrue(source.closed)
        } finally {
            target.delete()
        }
    }

    @Test
    fun `a file copy past the cap is refused as oversize, whatever length was declared`() {
        val target = File.createTempFile("stream-limits-", ".bin")
        try {
            val counted = assertThrows(ExternalBlocklistValidationException::class.java) { GeneratedStream(10_000).copyToFileBounded(target, maxBytes = 4_096) }
            val declared = assertThrows(ExternalBlocklistValidationException::class.java) { GeneratedStream(10).copyToFileBounded(target, 4_096, declaredLength = 5_000) }

            assertEquals(ExternalBlocklistFailureReason.OVERSIZE, counted.reason)
            assertEquals(ExternalBlocklistFailureReason.OVERSIZE, declared.reason)
        } finally {
            target.delete()
        }
    }

    @Test
    fun `a file the disk has no room for is refused before any of it is written`() {
        val target = File.createTempFile("stream-limits-", ".bin")
        try {
            assertThrows(ListStorageFullException::class.java) {
                GeneratedStream(10).copyToFileBounded(target, maxBytes = Long.MAX_VALUE, declaredLength = Long.MAX_VALUE / 4)
            }
            assertEquals(0L, target.length())
        } finally {
            target.delete()
        }
    }

    /** [size] bytes made up as they're read, recording the biggest read asked for. */
    private class GeneratedStream(
        private val size: Long,
    ) : InputStream() {
        private var position = 0L
        var largestRead = 0
        var closed = false

        override fun read(): Int = if (position < size) (position++ and 0xffL).toInt() else -1

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            largestRead = maxOf(largestRead, len)
            if (position >= size) return -1
            val count = minOf(len.toLong(), size - position).toInt()
            for (i in 0 until count) b[off + i] = ((position + i) and 0xffL).toByte()
            position += count
            return count
        }

        override fun close() {
            closed = true
        }
    }
}
