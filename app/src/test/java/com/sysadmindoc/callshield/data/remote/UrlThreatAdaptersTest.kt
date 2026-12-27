package com.sysadmindoc.callshield.data.remote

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
