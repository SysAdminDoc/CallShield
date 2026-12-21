package com.sysadmindoc.callshield.data.remote

import com.sysadmindoc.callshield.data.SmsContentAnalyzer
import com.sysadmindoc.callshield.data.SmsTextNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Background URL safety checker with local domain matching and opt-in threat
 * adapters. URL lookups run after the real-time blocking decision so a remote
 * service can never add latency to call or SMS interception.
 */
object UrlSafetyChecker {
    /** The threat a link on the downloaded spam-domain list carries. */
    internal const val KNOWN_SPAM_DOMAIN_THREAT = "known_spam_domain"

    data class UrlCheckResult(
        val url: String,
        val isMalicious: Boolean,
        val threat: String = "",
        val tags: List<String> = emptyList(),
        val source: UrlThreatSource = UrlThreatSource.NONE,
        val sourceVersion: String = UrlThreatSource.NONE.defaultVersion,
        val category: UrlThreatCategory = UrlThreatCategory.UNKNOWN,
        val verdict: UrlThreatVerdict = if (isMalicious) UrlThreatVerdict.MALICIOUS else UrlThreatVerdict.CLEAN,
        val expiresAtMillis: Long = 0L,
    )

    private val urlPattern =
        Regex(
            """https?://[^\s<>\"]+|www\.[^\s<>\"]+""",
            RegexOption.IGNORE_CASE,
        )

    /** Cache keys include source and version; no URL evidence is persisted. */
    private val threatCache = UrlThreatCache()

    private val defaultAdaptersDelegate = lazy { UrlThreatAdapterCatalog.enabled() }

    @Volatile
    private var overrideAdapters: List<UrlThreatAdapter>? = null

    /**
     * Keyed adapters stay disabled until their key is supplied. PhishTank's
     * low-rate endpoint and the OpenPhish public feed are available for the
     * explicit remote-lookup setting without embedding credentials. Tests
     * replace the list to see which adapters a check reaches.
     */
    internal var enabledAdapters: List<UrlThreatAdapter>
        get() = overrideAdapters ?: defaultAdaptersDelegate.value
        set(value) {
            overrideAdapters = value
        }

    /**
     * Extract URLs from an SMS body and return only malicious evidence.
     * Local spam-domain evidence is checked first and does not require network
     * access. Remote adapters receive only a canonical registrable-domain
     * origin, never the raw message or URL path/query. [onDeviceOnly] keeps
     * even that on the phone: only lists downloaded to it are matched.
     */
    suspend fun checkSmsBody(
        body: String,
        stripQuery: Boolean = true,
        allowRemoteLookup: Boolean = false,
        onDeviceOnly: Boolean = false,
    ): List<UrlCheckResult> {
        val urls = extractCandidateUrls(body)
        if (urls.isEmpty()) return emptyList()

        return urls.mapNotNull { url ->
            localSpamDomainResult(url, stripQuery)
                ?: if (allowRemoteLookup) {
                    checkUrlMatches(url, onDeviceOnly).firstOrNull()
                } else {
                    null
                }
        }
    }

    /**
     * Check one URL and return its first adapter's evidence. Consumers should
     * use [checkSmsBody] for notification decisions, which only returns
     * malicious matches and never treats a remote unknown as malicious.
     */
    suspend fun checkUrl(url: String): UrlCheckResult =
        withContext(Dispatchers.IO) {
            val lookupUrl = normalizeRemoteLookupUrl(url)
            val onDeviceUrl = normalizeOnDeviceLookupUrl(url)
            if (lookupUrl.isBlank() && onDeviceUrl.isBlank()) {
                return@withContext UrlCheckResult(
                    url = "",
                    isMalicious = false,
                    verdict = UrlThreatVerdict.UNKNOWN,
                )
            }
            val evidence = lookupUrlEvidence(lookupUrl, onDeviceUrl)
            evidence.firstOrNull(UrlThreatResult::isMalicious)?.let(::toCheckResult)
                ?: evidence.firstOrNull()?.let(::toCheckResult)
                ?: UrlCheckResult(
                    url = lookupUrl.ifBlank { onDeviceUrl },
                    isMalicious = false,
                    verdict = UrlThreatVerdict.UNKNOWN,
                )
        }

    /** Return all malicious adapter matches for a canonical URL. */
    internal suspend fun checkUrlMatches(
        url: String,
        onDeviceOnly: Boolean = false,
    ): List<UrlCheckResult> {
        // A link on a shared host such as s3.us-east-1.amazonaws.com has no
        // registrable domain to send anywhere, but a list on the phone can
        // still match it, so only the remote services skip it.
        val lookupUrl = normalizeRemoteLookupUrl(url)
        val onDeviceUrl = normalizeOnDeviceLookupUrl(url)
        if (lookupUrl.isBlank() && onDeviceUrl.isBlank()) return emptyList()
        return lookupUrlEvidence(lookupUrl, onDeviceUrl, adaptersFor(enabledAdapters, onDeviceOnly))
            .filter(UrlThreatResult::isMalicious)
            .map(::toCheckResult)
    }

    /** With [onDeviceOnly], only the adapters that match a list on the phone, so nothing about the link is sent. */
    internal fun adaptersFor(
        adapters: List<UrlThreatAdapter>,
        onDeviceOnly: Boolean,
    ): List<UrlThreatAdapter> = if (onDeviceOnly) adapters.filter { it.matchesOnDevice } else adapters

    private suspend fun lookupUrlEvidence(
        remoteLookupUrl: String,
        onDeviceLookupUrl: String = remoteLookupUrl,
        allAdapters: List<UrlThreatAdapter> = enabledAdapters,
    ): List<UrlThreatResult> {
        // Strict offline mode: only the lists already on the phone are matched, so a link is
        // checked as far as it can be without a request and the rest are left out, not failed.
        val adapters = if (StrictOffline.blocksRequests()) allAdapters.filter { it.matchesOnDevice } else allAdapters
        if (adapters.isEmpty()) return emptyList()
        val nowMillis = System.currentTimeMillis()
        return coroutineScope {
            adapters
                .mapNotNull { adapter ->
                    val lookupUrl = (if (adapter.matchesOnDevice) onDeviceLookupUrl else remoteLookupUrl).ifBlank { return@mapNotNull null }
                    async {
                        val cached = threatCache.get(adapter.source, adapter.sourceVersion, lookupUrl)
                        if (cached != null) {
                            cached
                        } else {
                            val result =
                                try {
                                    adapter.lookup(lookupUrl, nowMillis)
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (_: RuntimeException) {
                                    UrlThreatResult.unknown(
                                        source = adapter.source,
                                        sourceVersion = adapter.sourceVersion,
                                        canonicalUrl = lookupUrl,
                                        nowMillis = nowMillis,
                                        detail = "adapter_error",
                                    )
                                }
                            threatCache.put(result)
                            result
                        }
                    }
                }.awaitAll()
        }
    }

    private fun toCheckResult(result: UrlThreatResult): UrlCheckResult =
        UrlCheckResult(
            url = result.canonicalUrl,
            isMalicious = result.isMalicious,
            threat = result.detail.ifBlank { result.category.name.lowercase() },
            tags = result.tags,
            source = result.source,
            sourceVersion = result.sourceVersion,
            category = result.category,
            verdict = result.verdict,
            expiresAtMillis = result.expiresAtMillis,
        )

    internal fun localSpamDomainResult(
        url: String,
        stripQuery: Boolean = true,
    ): UrlCheckResult? {
        if (!SmsContentAnalyzer.isKnownSpamDomainUrl(url)) return null
        return UrlCheckResult(
            url = normalizeLocalResultUrl(url, stripQuery),
            isMalicious = true,
            threat = KNOWN_SPAM_DOMAIN_THREAT,
            tags = listOf("local_spam_domain"),
            source = UrlThreatSource.LOCAL_SPAM_DOMAINS,
            sourceVersion = UrlThreatSource.LOCAL_SPAM_DOMAINS.defaultVersion,
            category = UrlThreatCategory.UNKNOWN,
            verdict = UrlThreatVerdict.MALICIOUS,
            expiresAtMillis = System.currentTimeMillis() + UrlThreatCache.DEFAULT_TTL_MILLIS,
        )
    }

    /** Links in [body], read without invisible characters so `sc\u200Bam.xyz` is `scam.xyz`. */
    internal fun extractCandidateUrls(
        body: String,
        limit: Int = 5,
    ): List<String> =
        urlPattern
            .findAll(SmsTextNormalizer.normalize(body).visible)
            .map { normalizeCandidateUrl(it.value) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(limit.coerceAtLeast(1))
            .toList()

    internal fun normalizeCandidateUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('.', ',', '!', '?', ';', ':', ')', ']', '}')
        return if (trimmed.startsWith("www.", ignoreCase = true)) {
            "https://$trimmed"
        } else {
            trimmed
        }
    }

    internal fun normalizeRemoteLookupUrl(
        rawUrl: String,
        registrableDomain: (okhttp3.HttpUrl) -> String? = { it.topPrivateDomain() },
    ): String {
        val normalizedUrl = normalizeCandidateUrl(rawUrl)
        val parsedUrl = normalizedUrl.toHttpUrlOrNull() ?: return ""

        // Never disclose an SMS/RCS path, query, fragment, subdomain, or
        // embedded username/password to a threat service.
        val resolvedDomain = runCatching { registrableDomain(parsedUrl) }
        if (resolvedDomain.isFailure) return ""
        val lookupHost =
            resolvedDomain.getOrNull()
                ?: parsedUrl.host.takeIf(::isIpLiteral)
                ?: return ""
        return parsedUrl
            .newBuilder()
            .username("")
            .password("")
            .host(lookupHost)
            .encodedPath("/")
            .query(null)
            .fragment(null)
            .build()
            .toString()
    }

    /**
     * The link's scheme, full host and path for a list matched on the phone,
     * which needs the path for an entry on a shared host. The query, fragment
     * and any user name or password still go.
     */
    internal fun normalizeOnDeviceLookupUrl(rawUrl: String): String {
        val parsedUrl = normalizeCandidateUrl(rawUrl).toHttpUrlOrNull()?.withoutRootDot() ?: return ""
        return parsedUrl
            .newBuilder()
            .username("")
            .password("")
            .query(null)
            .fragment(null)
            .build()
            .toString()
    }

    /** Clears cached URL threat verdicts so background memory trim can reclaim heap. */
    fun clearCache() {
        threatCache.clear()
    }

    internal fun clearThreatCacheForTests() {
        clearCache()
    }

    internal fun putThreatCacheEntryForTests(result: UrlThreatResult) {
        threatCache.put(result)
    }

    internal fun cachedEntryCountForTests(): Int = threatCache.sizeForTests()

    internal fun hasInitializedDefaultAdaptersForTests(): Boolean = defaultAdaptersDelegate.isInitialized()

    private fun isIpLiteral(host: String): Boolean =
        ':' in host ||
            host.split('.').let { labels ->
                labels.size == 4 &&
                    labels.all { label -> label.toIntOrNull()?.let { it in 0..255 } == true }
            }

    internal fun normalizeLocalResultUrl(
        rawUrl: String,
        stripQuery: Boolean = true,
    ): String {
        val normalizedUrl = normalizeCandidateUrl(rawUrl)
        val parsedUrl = normalizedUrl.toHttpUrlOrNull()
        if (parsedUrl == null) {
            val withoutFragment = normalizedUrl.substringBefore('#')
            return if (stripQuery) withoutFragment.substringBefore('?') else withoutFragment
        }

        val builder = parsedUrl.newBuilder().fragment(null)
        if (stripQuery) builder.query(null)
        return builder.build().toString()
    }
}
