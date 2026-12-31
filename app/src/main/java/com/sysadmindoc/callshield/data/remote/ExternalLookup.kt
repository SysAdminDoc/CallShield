package com.sysadmindoc.callshield.data.remote

import com.sysadmindoc.callshield.util.filterAsciiDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request.Builder
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * External spam lookup through free services that need no key.
 *
 * SkipCalls is always asked. PhoneBlock's number lookup, which needs no
 * account, is asked too when its own switch is on (#77); its hash endpoints
 * and OpenCNAM require accounts, which CallShield never takes, and
 * WhoCalledMe's domain is parked, so those were removed on 2026-09-21.
 * `scripts/probe_live_sources.py` checks what remains.
 */
object ExternalLookup {
    enum class SpamLookupSource {
        SKIP_CALLS,

        /** German-centred community reports; needs the number with its country code. */
        PHONE_BLOCK,
    }

    data class MultiLookupResult(
        val isSpam: Boolean = false,
        val totalReports: Int = 0,
        val sources: List<SourceResult> = emptyList(),
    ) {
        /** How many sources [totalReports] came from: one that found nothing isn't counted. */
        val reportingSources: Int get() = sources.count { it.reports > 0 }
    }

    data class SourceResult(
        val source: String,
        val isSpam: Boolean,
        val reports: Int = 0,
        /** What the source flagged the number as, when it gave a category. */
        val category: SpamLookupCategory? = null,
        val status: RemoteLookupStatus = RemoteLookupStatus.CLEAN,
    )

    private const val JSON_RESPONSE_LIMIT_BYTES = 64L * 1024L
    internal const val PHONEBLOCK = "PhoneBlock"

    // GET /num/{num} in PhoneBlock's API 1.7.0, where authentication is optional.
    private const val PHONEBLOCK_NUMBER_URL = "https://phoneblock.net/phoneblock/api/num/"
    private val E164_DIGITS = 8..15

    private val client =
        HttpClient.shared
            .newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()

    /** The sources an online check asks: PhoneBlock only when its switch is on. */
    fun spamLookupSources(phoneBlock: Boolean = false): List<SpamLookupSource> = SpamLookupSource.entries.filter { it != SpamLookupSource.PHONE_BLOCK || phoneBlock }

    /** [international] is the number as `+` and its country code, when the phone could tell; PhoneBlock is skipped without it. */
    suspend fun lookupAll(
        number: String,
        phoneBlock: Boolean = false,
        international: String? = null,
    ): MultiLookupResult =
        coroutineScope {
            val digits = filterAsciiDigits(number)
            if (digits.length < 7) return@coroutineScope MultiLookupResult()

            combine(
                spamLookupSources(phoneBlock)
                    .map { source -> async { lookupSpamSource(number, source, international) } }
                    .awaitAll()
                    .filterNotNull(),
            )
        }

    internal fun combine(spamResults: List<SourceResult>): MultiLookupResult {
        val totalReports = spamResults.sumOf { result -> result.reports }
        val isSpam = spamResults.any { result -> result.isSpam } || totalReports >= 3
        return MultiLookupResult(
            isSpam = isSpam,
            totalReports = totalReports,
            sources = spamResults,
        )
    }

    suspend fun lookupSpamSource(
        numberOrDigits: String,
        source: SpamLookupSource,
        international: String? = null,
    ): SourceResult? {
        val digits = filterAsciiDigits(numberOrDigits)
        if (digits.length < 7) return null
        return when (source) {
            SpamLookupSource.SKIP_CALLS -> checkSkipCalls(digits)
            SpamLookupSource.PHONE_BLOCK -> phoneBlockNumber(international ?: numberOrDigits)?.let { checkPhoneBlock(it) }
        }
    }

    /**
     * Whether a lookup of [number] asks PhoneBlock too: the switch is on and
     * the number carries its country code, itself or as [international].
     * When it doesn't, only SkipCalls is asked, and the status says so.
     */
    fun asksPhoneBlock(
        phoneBlock: Boolean,
        number: String,
        international: String?,
    ): Boolean = phoneBlock && phoneBlockNumber(international ?: number) != null

    /**
     * The number as PhoneBlock reads it, `+` and the country code, or null.
     * PhoneBlock takes a number without one as German, so a national number
     * from anywhere else would be looked up as the wrong line.
     */
    internal fun phoneBlockNumber(number: String): String? {
        val digits = filterAsciiDigits(number)
        return "+$digits".takeIf { number.trimStart().startsWith("+") && digits.length in E164_DIGITS }
    }

    private suspend fun checkPhoneBlock(international: String): SourceResult? =
        withContext(Dispatchers.IO) {
            try {
                val request =
                    Builder()
                        .url(PHONEBLOCK_NUMBER_URL + URLEncoder.encode(international, Charsets.UTF_8.name()))
                        .header("User-Agent", "CallShield/1.0")
                        .header("Accept", "application/json")
                        .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext sourceFallback(PHONEBLOCK, RemoteLookupStatus.fromHttpCode(response.code))
                    }
                    when (val body = response.body.readUtf8Bounded(JSON_RESPONSE_LIMIT_BYTES)) {
                        is BoundedResponseBody.Text -> parsePhoneBlockBody(body.value)
                        else -> sourceFallback(PHONEBLOCK, body.status())
                    }
                }
            } catch (exception: IOException) {
                sourceFallback(PHONEBLOCK, exception.toRemoteLookupStatus())
            }
        }

    private suspend fun checkSkipCalls(digits: String): SourceResult? =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://spam.skipcalls.app/check/$digits"
                val request =
                    Builder()
                        .url(url)
                        .header("User-Agent", "CallShield/1.0")
                        .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext sourceFallback(
                            "SkipCalls",
                            RemoteLookupStatus.fromHttpCode(response.code),
                        )
                    }
                    when (val body = response.body.readUtf8Bounded(JSON_RESPONSE_LIMIT_BYTES)) {
                        is BoundedResponseBody.Text -> parseSkipCallsBody(body.value)
                        else -> sourceFallback("SkipCalls", body.status())
                    }
                }
            } catch (exception: IOException) {
                sourceFallback("SkipCalls", exception.toRemoteLookupStatus())
            }
        }

    private fun sourceFallback(
        source: String,
        status: RemoteLookupStatus,
    ): SourceResult = SourceResult(source = source, isSpam = false, status = status)
}
