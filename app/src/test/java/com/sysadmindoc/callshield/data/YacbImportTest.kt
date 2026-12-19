package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.model.ExternalBlocklistImportResult
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.remote.ExternalBlocklistDataSource
import com.sysadmindoc.callshield.data.remote.ExternalBlocklistHttpException
import com.sysadmindoc.callshield.data.remote.validatedExternalBlocklistRedirect
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * A YACB database (sia.zip) goes in from a picked file or a link whatever its
 * size up to the archive cap, and every way that can fail says which (#53).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class YacbImportTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val feed = ScriptedFeed()
    private val fixture = IsolatedRepositoryFixture(context, externalBlocklistDataSource = feed)
    private val repository = fixture.repository

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a picked database bigger than the old 48 MB cap is read from a copy that's deleted after`() {
        val archive = folder.newFile("sia.zip")
        writePaddedArchive(archive, paddingBytes = 50L * 1024L * 1024L)
        assertTrue(archive.length() > 48L * 1024L * 1024L)

        val imported = runBlocking { CallerLabelFiles.importFromUri(context, repository, Uri.fromFile(archive)) }

        assertTrue(imported.message, imported.success)
        assertEquals("scam", runBlocking { fixture.dao.findByNumber("+12125550102") }?.type)
        assertNotNull(runBlocking { repository.callerLabelFor("+12125550101") })
        assertEquals(
            emptyList<String>(),
            context.cacheDir
                .list()
                .orEmpty()
                .filter { it.contains("label-list") },
        )
    }

    @Test
    fun `a database with more spam numbers than a label list holds says how many were left out`() {
        val numbers = (0 until CallerLabelListParser.MAX_LABEL_LIST_ROWS + 2).map { 12125550000L + it }
        feed.bytes = YacbArchives.zip("data_slice_0.dat" to community(numbers))

        val preview = preview()

        assertTrue(preview.message, preview.success)
        assertEquals(CallerLabelListParser.MAX_LABEL_LIST_ROWS, preview.preview?.labelCount)
        assertTrue(
            preview.message,
            preview.message.endsWith(
                " 2 more numbers in the database didn't fit under the 100,000-row limit, so they weren't added. " +
                    "Spam numbers went in first, your country's ahead of the rest.",
            ),
        )
    }

    @Test
    fun `a server's error status is named`() {
        feed.failure = ExternalBlocklistHttpException(404)

        assertFailure("The list's server answered HTTP 404. Check the link, or try again later.")
    }

    @Test
    fun `a server that's too slow is named`() {
        feed.failure = SocketTimeoutException("timeout")

        assertFailure("The server took too long to answer. Try again later, or on Wi-Fi for a big file.")
    }

    @Test
    fun `a redirect to another site is named`() {
        val original = YACB_URL.toHttpUrl()
        feed.failure = runCatching { validatedExternalBlocklistRedirect(original, original, "https://cdn.example.test/sia.zip", 0) }.exceptionOrNull()

        assertFailure("The server sent the download to another site or to a plain http:// address. Use the file's direct https:// link.")
    }

    @Test
    fun `a certificate that can't be verified and a failed secure connection are told apart`() {
        feed.failure = SSLPeerUnverifiedException("Certificate pinning failure")
        assertFailure("The server's certificate couldn't be verified, so nothing was downloaded. Check the link, or try again on another network.")

        feed.failure = SSLHandshakeException("Handshake failed")
        assertFailure("A secure connection to the server couldn't be made. Try again later or on another network.")
    }

    @Test
    fun `a server that can't be found is named`() {
        feed.failure = UnknownHostException("lists.example.test")

        assertFailure("CallShield couldn't find that server. Check the link and your connection.")
    }

    @Test
    fun `a download past the cap names the limits`() {
        feed.failure = ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "too big")

        assertFailure("That list is too big. A CSV or JSON label list can be up to 8 MB, and a YACB database up to 256 MB.")
    }

    @Test
    fun `a zip that isn't a YACB database is named`() {
        feed.bytes = YacbArchives.zip("readme.txt" to "hello".toByteArray())

        assertFailure(
            "That link didn't lead to a label list CallShield can read. It needs CSV or JSON rows with a number and a label, " +
                "or a YACB database (sia.zip).",
        )
    }

    @Test
    fun `a link that isn't https is named`() {
        val result = runBlocking { repository.previewExternalBlocklistSubscription("http://lists.example.test/sia.zip", "YACB", ExternalBlocklistSubscription.KIND_LABELS) }

        assertFalse(result.success)
        assertEquals("That link can't be used. It has to start with https:// and can't have a user name or password in it.", result.message)
    }

    private fun preview(): ExternalBlocklistImportResult = runBlocking { repository.previewExternalBlocklistSubscription(YACB_URL, "YACB", ExternalBlocklistSubscription.KIND_LABELS) }

    private fun assertFailure(expected: String) {
        val result = preview()
        assertFalse(result.success)
        assertEquals(expected, result.message)
    }

    /** A community slice where every number is voted down as a scam. */
    private fun community(numbers: List<Long>): ByteArray {
        val buffer = ByteBuffer.allocate(4 + 1 + 4 + 2 + 4 + 4 + numbers.size * 13 + 2 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN)
        buffer
            .put("YABF".toByteArray())
            .put(1.toByte())
            .putInt(1)
            .put("ww".toByteArray())
            .putInt(0)
            .putInt(numbers.size)
        numbers.forEach { number ->
            buffer.putLong(number)
            listOf(0, 9, 0, 0, 10).forEach { buffer.put(it.toByte()) }
        }
        buffer.put("CP".toByteArray()).putInt(0).put("YABEND".toByteArray())
        return buffer.array()
    }

    /**
     * A real slice and a featured name, then [paddingBytes] of random bytes
     * stored uncompressed, written straight to [file] so the test never holds
     * the archive in memory either.
     */
    private fun writePaddedArchive(
        file: File,
        paddingBytes: Long,
    ) {
        val chunk = ByteArray(1024 * 1024)
        val crc = CRC32()
        Random(PADDING_SEED).let { random ->
            var left = paddingBytes
            while (left > 0) {
                random.nextBytes(chunk)
                val size = minOf(left, chunk.size.toLong()).toInt()
                crc.update(chunk, 0, size)
                left -= size
            }
        }
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("data_slice_0.dat"))
            zip.write(YacbArchives.community(YacbArchives.Item(12125550102, 0, 9, 0, 0, 10)))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("featured_slice_0.dat"))
            zip.write(YacbArchives.featured(12125550101 to "Acme Pharmacy"))
            zip.closeEntry()
            val padding =
                ZipEntry("padding.bin").apply {
                    method = ZipEntry.STORED
                    size = paddingBytes
                    compressedSize = paddingBytes
                    this.crc = crc.value
                }
            zip.putNextEntry(padding)
            val random = Random(PADDING_SEED)
            var left = paddingBytes
            while (left > 0) {
                random.nextBytes(chunk)
                val size = minOf(left, chunk.size.toLong()).toInt()
                zip.write(chunk, 0, size)
                left -= size
            }
            zip.closeEntry()
        }
    }

    /** Serves [bytes], or fails with [failure] the way a download would. */
    private class ScriptedFeed : ExternalBlocklistDataSource {
        var bytes: ByteArray = ByteArray(0)
        var failure: Throwable? = null

        override suspend fun fetchText(url: String): Result<String> = fetchBytes(url, Long.MAX_VALUE).map { it.toString(Charsets.UTF_8) }

        override suspend fun fetchBytes(
            url: String,
            maxBytes: Long,
        ): Result<ByteArray> = failure?.let { Result.failure(it) } ?: Result.success(bytes)
    }

    private companion object {
        const val YACB_URL = "https://lists.example.test/sia.zip"
        const val PADDING_SEED = 53L
    }
}
