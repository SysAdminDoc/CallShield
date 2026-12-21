package com.sysadmindoc.callshield.data.remote

import com.sysadmindoc.callshield.data.ExternalBlocklistFailureReason
import com.sysadmindoc.callshield.data.ExternalBlocklistParser
import com.sysadmindoc.callshield.data.ExternalBlocklistValidationException
import com.sysadmindoc.callshield.data.copyToFileBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

interface ExternalBlocklistDataSource {
    suspend fun fetchText(url: String): Result<String>

    /**
     * The list's raw bytes, at most [maxBytes], for a caller label list that
     * may be an archive rather than text. A source that only has text hands
     * back its UTF-8 bytes.
     */
    suspend fun fetchBytes(
        url: String,
        maxBytes: Long,
    ): Result<ByteArray> = fetchText(url).map { it.toByteArray(Charsets.UTF_8) }

    /**
     * Saves the list to [target], at most [maxBytes], for a caller label list
     * too big to hold in memory (a YACB database). A source that only hands
     * back bytes writes those.
     */
    suspend fun fetchToFile(
        url: String,
        target: File,
        maxBytes: Long,
    ): Result<Unit> = fetchBytes(url, maxBytes).map { bytes -> withContext(Dispatchers.IO) { target.writeBytes(bytes) } }
}

class OkHttpExternalBlocklistDataSource : ExternalBlocklistDataSource {
    private val client =
        HttpClient.shared
            .newBuilder()
            .connectTimeout(EXTERNAL_BLOCKLIST_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(EXTERNAL_BLOCKLIST_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

    override suspend fun fetchText(url: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                fetchValidated(ExternalBlocklistParser.validateHttpUrl(url)) { body ->
                    externalBlocklistBodyText(body.readUtf8Bounded(ExternalBlocklistParser.MAX_SUBSCRIPTION_BYTES))
                }
            }
        }

    override suspend fun fetchBytes(
        url: String,
        maxBytes: Long,
    ): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                fetchValidated(ExternalBlocklistParser.validateHttpUrl(url)) { body -> externalBlocklistBodyBytes(body, maxBytes) }
            }
        }

    override suspend fun fetchToFile(
        url: String,
        target: File,
        maxBytes: Long,
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                fetchValidated(ExternalBlocklistParser.validateHttpUrl(url)) { body -> externalBlocklistBodyToFile(body, target, maxBytes) }
            }
        }

    private fun <T : Any> fetchValidated(
        safeUrl: String,
        read: (ResponseBody) -> T,
    ): T {
        val originalUrl = safeUrl.toHttpUrl()
        var currentUrl = originalUrl
        var redirectCount = 0
        while (true) {
            val request =
                Request
                    .Builder()
                    .url(currentUrl)
                    .header("User-Agent", "CallShield/1.0")
                    .build()
            val body =
                client.newCall(request).execute().use { response ->
                    if (response.code in EXTERNAL_BLOCKLIST_REDIRECT_CODES) {
                        currentUrl =
                            validatedExternalBlocklistRedirect(
                                originalUrl = originalUrl,
                                currentUrl = currentUrl,
                                location = response.header("Location"),
                                redirectCount = redirectCount,
                            )
                        redirectCount += 1
                        return@use null
                    }
                    if (!response.isSuccessful) {
                        throw ExternalBlocklistHttpException(response.code)
                    }
                    read(response.body)
                }
            if (body != null) return body
        }
    }
}

/** The list server answered with an error status; kept apart so the row can say which. */
internal class ExternalBlocklistHttpException(
    val code: Int,
) : IOException("HTTP $code")

/**
 * A body that arrived but holds nothing is an empty list, the same answer the
 * parser gives for a list with no numbers, so a background refresh holds the
 * last good copy instead of recording a failure.
 */
internal fun externalBlocklistBodyText(body: BoundedResponseBody): String =
    when (body) {
        is BoundedResponseBody.Text -> {
            body.value
        }

        BoundedResponseBody.Empty -> {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.EMPTY,
                "External blocklist returned an empty body",
            )
        }

        is BoundedResponseBody.Oversized -> {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.OVERSIZE,
                "External blocklist exceeded ${body.maxBytes} byte cap",
            )
        }

        BoundedResponseBody.Unreadable -> {
            throw IOException("External blocklist response could not be read")
        }
    }

/**
 * Reads [body] whole, refusing it past [maxBytes] whatever length it
 * declares, and refusing an empty one the way [externalBlocklistBodyText] does.
 */
internal fun externalBlocklistBodyBytes(
    body: ResponseBody,
    maxBytes: Long,
): ByteArray {
    if (body.contentLength() > maxBytes) refuseOversizeList(maxBytes)
    val buffer = Buffer()
    val source = body.source()
    while (source.read(buffer, BODY_READ_CHUNK_BYTES) != -1L) {
        if (buffer.size > maxBytes) refuseOversizeList(maxBytes)
    }
    if (buffer.size == 0L) {
        throw ExternalBlocklistValidationException(
            ExternalBlocklistFailureReason.EMPTY,
            "External list returned an empty body",
        )
    }
    return buffer.readByteArray()
}

/**
 * Streams [body] into [target], refusing it past [maxBytes] whatever length
 * it declares, and an empty one the way [externalBlocklistBodyBytes] does.
 */
internal fun externalBlocklistBodyToFile(
    body: ResponseBody,
    target: File,
    maxBytes: Long,
) {
    body.byteStream().copyToFileBounded(target, maxBytes, body.contentLength())
    if (target.length() == 0L) {
        throw ExternalBlocklistValidationException(
            ExternalBlocklistFailureReason.EMPTY,
            "External list returned an empty body",
        )
    }
}

private fun refuseOversizeList(maxBytes: Long): Nothing =
    throw ExternalBlocklistValidationException(
        ExternalBlocklistFailureReason.OVERSIZE,
        "External list exceeded $maxBytes byte cap",
    )

/** The list's server sent the download somewhere CallShield won't follow. */
internal class ExternalBlocklistRedirectException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

internal fun validatedExternalBlocklistRedirect(
    originalUrl: HttpUrl,
    currentUrl: HttpUrl,
    location: String?,
    redirectCount: Int,
): HttpUrl {
    if (redirectCount >= EXTERNAL_BLOCKLIST_MAX_REDIRECTS) {
        failRedirect("External blocklist exceeded redirect limit")
    }
    val resolved =
        location
            ?.takeIf(String::isNotBlank)
            ?.let(currentUrl::resolve)
            ?: failRedirect("External blocklist redirect omitted a valid Location")
    val validated =
        try {
            ExternalBlocklistParser.validateHttpUrl(resolved.toString()).toHttpUrl()
        } catch (e: ExternalBlocklistValidationException) {
            failRedirect("External blocklist redirect left HTTPS", e)
        }
    if (validated.host != originalUrl.host) {
        failRedirect("External blocklist redirect changed host")
    }
    return validated
}

private fun failRedirect(
    message: String,
    cause: Throwable? = null,
): Nothing = throw ExternalBlocklistRedirectException(message, cause)

private const val BODY_READ_CHUNK_BYTES = 8_192L
private const val EXTERNAL_BLOCKLIST_CONNECT_TIMEOUT_SECONDS = 15L
private const val EXTERNAL_BLOCKLIST_READ_TIMEOUT_SECONDS = 20L
internal const val EXTERNAL_BLOCKLIST_MAX_REDIRECTS = 5
private val EXTERNAL_BLOCKLIST_REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
