package com.sysadmindoc.callshield.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UrlThreatAdaptersTest {
    private val canonicalUrl = "https://example.test/"

    @Test
    fun `cache expires entries and keeps source and version isolated`() {
        var nowMillis = 1_000L
        val cache = UrlThreatCache(maxEntries = 4, clock = { nowMillis })
        val openPhishResult =
            UrlThreatResult.malicious(
                source = UrlThreatSource.OPENPHISH,
                sourceVersion = "v1",
                canonicalUrl = canonicalUrl,
                category = UrlThreatCategory.MALWARE,
                nowMillis = nowMillis,
            )
        val otherSourceResult =
            openPhishResult.copy(
                source = UrlThreatSource.PHISHTANK,
                sourceVersion = "v1",
                expiresAtMillis = openPhishResult.expiresAtMillis + 1L,
            )
        cache.put(openPhishResult)
        cache.put(otherSourceResult)

        assertEquals(openPhishResult, cache.get(UrlThreatSource.OPENPHISH, "v1", canonicalUrl))
        assertEquals(otherSourceResult, cache.get(UrlThreatSource.PHISHTANK, "v1", canonicalUrl))
        assertNull(cache.get(UrlThreatSource.OPENPHISH, "v2", canonicalUrl))

        nowMillis = openPhishResult.expiresAtMillis
        assertNull(cache.get(UrlThreatSource.OPENPHISH, "v1", canonicalUrl))
        assertNotNull(cache.get(UrlThreatSource.PHISHTANK, "v1", canonicalUrl))
    }

    @Test
    fun `cache remains bounded with least recently used eviction`() {
        var nowMillis = 1_000L
        val cache = UrlThreatCache(maxEntries = 2, clock = { nowMillis })

        fun clean(
            source: UrlThreatSource,
            url: String,
        ) = UrlThreatResult.clean(
            source = source,
            sourceVersion = source.defaultVersion,
            canonicalUrl = url,
            nowMillis = nowMillis,
        )

        val first = clean(UrlThreatSource.LOCAL_SPAM_DOMAINS, "https://one.test/")
        val second = clean(UrlThreatSource.PHISHTANK, "https://two.test/")
        val third = clean(UrlThreatSource.OPENPHISH, "https://three.test/")
        cache.put(first)
        cache.put(second)
        assertNotNull(cache.get(first.source, first.sourceVersion, first.canonicalUrl))
        cache.put(third)

        assertNotNull(cache.get(first.source, first.sourceVersion, first.canonicalUrl))
        assertNull(cache.get(second.source, second.sourceVersion, second.canonicalUrl))
        assertNotNull(cache.get(third.source, third.sourceVersion, third.canonicalUrl))
        assertEquals(2, cache.sizeForTests())
    }

    @Test
    fun `phishtank requires both verification and validity`() {
        val verified =
            PhishTankThreatAdapter.parsePhishTankResponse(
                """{"in_database":true,"verified":"yes","valid":"yes"}""",
                canonicalUrl,
                1_000L,
            )
        val unverified =
            PhishTankThreatAdapter.parsePhishTankResponse(
                """{"in_database":true,"verified":"no","valid":"yes"}""",
                canonicalUrl,
                1_000L,
            )
        val absent =
            PhishTankThreatAdapter.parsePhishTankResponse(
                """{"in_database":false}""",
                canonicalUrl,
                1_000L,
            )

        assertEquals(UrlThreatVerdict.MALICIOUS, verified.verdict)
        assertEquals(UrlThreatCategory.PHISHING, verified.category)
        assertEquals(UrlThreatVerdict.UNKNOWN, unverified.verdict)
        assertEquals(UrlThreatVerdict.CLEAN, absent.verdict)
    }

    // PhishTank's own answer for a confirmed page on 2026-12-31: bare true and false, never "yes".
    @Test
    fun `phishtank's bare true and false are read as answers`() {
        fun verdict(
            verified: Boolean,
            valid: Boolean,
        ) = PhishTankThreatAdapter
            .parsePhishTankResponse(
                """{"meta":{"status":"success"},"results":{"url":"https:\/\/example.test\/","in_database":true,"phish_id":9582947,""" +
                    """"verified":$verified,"verified_at":"2026-12-31T22:31:41+00:00","valid":$valid}}""",
                canonicalUrl,
                1_000L,
            ).verdict

        assertEquals(UrlThreatVerdict.MALICIOUS, verdict(verified = true, valid = true))
        assertEquals(UrlThreatVerdict.UNKNOWN, verdict(verified = false, valid = true))
        assertEquals(UrlThreatVerdict.UNKNOWN, verdict(verified = true, valid = false))
    }

    // PhishTank's docs require "phishtank/<name>"; any other name got HTTP 403 and a Cloudflare page.
    @Test
    fun `phishtank lookups name themselves the way PhishTank requires`() =
        runBlocking {
            var userAgent: String? = null
            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        userAgent = chain.request().header("User-Agent")
                        Response
                            .Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"results":{"in_database":false}}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }.build()

            assertEquals(UrlThreatVerdict.CLEAN, PhishTankThreatAdapter(client).lookup(canonicalUrl, 1_000L).verdict)
            assertEquals("phishtank/callshield", userAgent)
        }

    @Test
    fun `the catalog lists only keyless sources`() {
        assertEquals(
            listOf(UrlThreatSource.PHISHTANK, UrlThreatSource.OPENPHISH),
            UrlThreatAdapterCatalog.enabled().map { it.source },
        )
    }

    @Test
    fun `source manifest records privacy and access posture for every remote source`() {
        val entries = UrlThreatSourceManifest.entries.associateBy { it.source }

        assertEquals(2, entries.size)
        assertEquals("canonical_origin_only", entries.getValue(UrlThreatSource.PHISHTANK).privacyMode)
        assertEquals("local_feed_match", entries.getValue(UrlThreatSource.OPENPHISH).privacyMode)
    }
}
