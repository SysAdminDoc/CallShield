package com.sysadmindoc.callshield.service

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.model.HotNumber
import com.sysadmindoc.callshield.data.remote.CommunityWatchNumber
import com.sysadmindoc.callshield.data.remote.HotFeedDataSource
import com.sysadmindoc.callshield.data.remote.HotFeedSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A signature proves who made a feed, not that it's the latest. Whoever can
 * serve files (a mirror, or anyone once pinning fails) could hand back a
 * genuine older copy, such as a past `cleared: true`, and wipe the phone's
 * trending rows. The real refresh path, over a real repository.
 *
 * A plain Application, since CallShieldApp primes the real build-time feeds in
 * the background at start, and once the published watch list isn't empty that
 * races the tests' own copies.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class HotDataSyncReplayTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val feeds = ScriptedHotFeeds()

    @After
    fun tearDown() {
        SpamHeuristics.updateCommunityWatch(emptyList())
        SpamHeuristics.updateHotRanges(emptyList())
        PersistedHotFeeds(context).clear()
        fixture.close()
    }

    @Test
    fun `an older signed copy replayed after a newer one can't wipe the trending rows`() {
        feeds.hotList =
            HotFeedSnapshot(
                listOf(HotNumber(number = "+12125550101", type = "robocall", description = "")),
                generatedAt = "2026-09-21T10:00:00+00:00",
            )
        refresh()
        assertEquals(setOf("+12125550101"), hotRows())

        feeds.hotList = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-05T12:00:00+00:00")
        refresh()

        assertEquals(setOf("+12125550101"), hotRows())
        val health = runBlocking { fixture.repository.readHotDataHealth() }
        assertTrue(health.refusedFeeds.toString(), HotDataSync.HOT_LIST_FEED in health.refusedFeeds)
        assertEquals("2026-09-21T10:00:00+00:00", health.feedGeneratedAt[HotDataSync.HOT_LIST_FEED])
    }

    @Test
    fun `a newer clear still applies`() {
        feeds.hotList =
            HotFeedSnapshot(
                listOf(HotNumber(number = "+12125550101", type = "robocall", description = "")),
                generatedAt = "2026-09-21T10:00:00+00:00",
            )
        refresh()

        feeds.hotList = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-21T11:00:00+00:00")
        refresh()

        assertEquals(emptySet<String>(), hotRows())
    }

    @Test
    fun `community watch entries apply and a replayed clear cannot remove them`() {
        val entry = CommunityWatchNumber("+33412345678", 2)
        feeds.communityWatch = HotFeedSnapshot(listOf(entry), generatedAt = "2026-09-21T10:00:00+00:00")
        refresh()
        assertEquals(2, SpamHeuristics.communityWatchReporterCount(context, entry.number))
        val score = SpamHeuristics.shared.analyze(context, entry.number, enableNeighborSpoof = false).score
        assertEquals(15, score)
        assertTrue("watch score $score must stay below aggressive threshold 30", score < 30)

        feeds.communityWatch = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-05T12:00:00+00:00")
        refresh()

        assertEquals(2, SpamHeuristics.communityWatchReporterCount(context, entry.number))
        val health = runBlocking { fixture.repository.readHotDataHealth() }
        assertTrue(HotDataSync.COMMUNITY_WATCH_FEED in health.refusedFeeds)
        assertEquals("2026-09-21T10:00:00+00:00", health.feedGeneratedAt[HotDataSync.COMMUNITY_WATCH_FEED])
    }

    @Test
    fun `a newer community watch clear removes the advisory entries`() {
        val entry = CommunityWatchNumber("+33412345678", 2)
        feeds.communityWatch = HotFeedSnapshot(listOf(entry), generatedAt = "2026-09-21T10:00:00+00:00")
        refresh()
        feeds.communityWatch = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-21T11:00:00+00:00")
        refresh()

        assertEquals(0, SpamHeuristics.communityWatchReporterCount(context, entry.number))
    }

    @Test
    fun `a cleared watch number doesn't come back from the build-time copy after a restart`() {
        val entry = CommunityWatchNumber("+33412345678", 2)
        feeds.bundledWatch = HotFeedSnapshot(listOf(entry))
        feeds.communityWatch = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-21T11:00:00+00:00")
        refresh()

        // A restart empties the list in memory, and then the fetch fails.
        SpamHeuristics.updateCommunityWatch(emptyList())
        runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }
        feeds.watchOffline = true
        refresh()

        assertEquals(0, SpamHeuristics.communityWatchReporterCount(context, entry.number))
    }

    @Test
    fun `a phone that never read the watch list starts from the build-time copy`() {
        val entry = CommunityWatchNumber("+33412345678", 2)
        feeds.bundledWatch = HotFeedSnapshot(listOf(entry))

        runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertEquals(2, SpamHeuristics.communityWatchReporterCount(context, entry.number))
    }

    @Test
    fun `a restart starts from the hot ranges kept at the last refresh, not the build-time copy`() {
        refresh()
        assertTrue(SpamHeuristics.hasHotRanges())
        feeds.bundledRanges = listOf("303555")

        // A new process starts with nothing in memory.
        SpamHeuristics.updateHotRanges(emptyList())
        val wantsRefresh = runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertFalse("the kept copy is as good as the last refresh", wantsRefresh)
        assertTrue(SpamHeuristics.isHotCampaignRange("+12125550100"))
        assertFalse(SpamHeuristics.isHotCampaignRange("+13035550100"))
    }

    @Test
    fun `a phone updated from a build that kept no copy asks for a refresh instead of the build-time copy`() {
        refresh()
        PersistedHotFeeds(context).clear()
        feeds.bundledRanges = listOf("303555")

        SpamHeuristics.updateHotRanges(emptyList())
        val wantsRefresh = runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertTrue("the app should ask for a refresh now", wantsRefresh)
        assertFalse(SpamHeuristics.hasHotRanges())
    }

    @Test
    fun `a restart with no connection keeps the watch list's labels, and a newer clear still removes them`() {
        val entry = CommunityWatchNumber("+33412345678", 2)
        feeds.communityWatch = HotFeedSnapshot(listOf(entry), generatedAt = "2026-09-21T10:00:00+00:00")
        refresh()

        SpamHeuristics.updateCommunityWatch(emptyList())
        feeds.watchOffline = true
        val wantsRefresh = runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }
        refresh()

        assertFalse(wantsRefresh)
        assertEquals(2, SpamHeuristics.communityWatchReporterCount(context, entry.number))

        feeds.watchOffline = false
        feeds.communityWatch = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-21T11:00:00+00:00")
        refresh()
        SpamHeuristics.updateCommunityWatch(emptyList())
        runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertEquals(0, SpamHeuristics.communityWatchReporterCount(context, entry.number))
    }

    @Test
    fun `a phone that never read hot ranges starts from the build-time copy`() {
        feeds.bundledRanges = listOf("303555")

        val wantsRefresh = runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertFalse(wantsRefresh)
        assertTrue(SpamHeuristics.hasHotRanges())
    }

    @Test
    fun `a refresh that lands while the build-time copies are read keeps its data`() {
        val fresh = CommunityWatchNumber("+33412345678", 3)
        val stale = CommunityWatchNumber("+33498765432", 2)
        feeds.bundledRanges = listOf("303555")
        feeds.bundledWatch = HotFeedSnapshot(listOf(stale))
        // The worker's refresh finishes while each build-time file is being read.
        feeds.whileReadingRanges = { SpamHeuristics.updateHotRanges(listOf("212555")) }
        feeds.whileReadingWatch = { SpamHeuristics.updateCommunityWatch(listOf(fresh)) }

        runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertTrue(SpamHeuristics.isHotCampaignRange("+12125551234"))
        assertFalse(SpamHeuristics.isHotCampaignRange("+13035551234"))
        assertEquals(3, SpamHeuristics.communityWatchReporterCount(context, fresh.number))
        assertEquals(0, SpamHeuristics.communityWatchReporterCount(context, stale.number))
    }

    @Test
    fun `a feed the publisher cleared doesn't ask for a refresh at every start`() {
        feeds.communityWatch = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-21T11:00:00+00:00")
        refresh()

        // Ranges and domains were read with data and are still in memory.
        val wantsRefresh = runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertFalse(wantsRefresh)
    }

    @Test
    fun `a cleared feed stays cleared through an offline refresh, so starts don't keep asking`() {
        feeds.communityWatch = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-21T11:00:00+00:00")
        refresh()
        feeds.watchOffline = true
        refresh()

        val wantsRefresh = runBlocking { HotDataSync.primeBundled(context, feeds, fixture.repository, fixture.dao) }

        assertFalse(wantsRefresh)
        val health = runBlocking { fixture.repository.readHotDataHealth() }
        assertTrue(health.clearedFeeds.toString(), HotDataSync.COMMUNITY_WATCH_FEED in health.clearedFeeds)
    }

    @Test
    fun `a read without a stamp can't reset the replay check`() {
        feeds.hotList = HotFeedSnapshot(listOf(hot("+12125550101")), generatedAt = "2026-09-21T10:00:00+00:00")
        refresh()
        feeds.hotList = HotFeedSnapshot(listOf(hot("+12125550101")))
        refresh()

        feeds.hotList = HotFeedSnapshot(emptyList(), explicitlyCleared = true, generatedAt = "2026-09-05T12:00:00+00:00")
        refresh()

        assertEquals(setOf("+12125550101"), hotRows())
    }

    @Test
    fun `a feed stamped in the future doesn't lock out the genuine ones after it`() {
        feeds.hotList = HotFeedSnapshot(listOf(hot("+12125550101")), generatedAt = "2099-01-01T00:00:00+00:00")
        refresh()

        feeds.hotList =
            HotFeedSnapshot(
                listOf(hot("+12125550102")),
                generatedAt =
                    java.time.Instant
                        .now()
                        .plusSeconds(60)
                        .toString(),
            )
        refresh()

        assertEquals(setOf("+12125550102"), hotRows())
    }

    @Test
    fun `an unchanged hot list answered 304 keeps its trending rows`() {
        feeds.hotListEtag = "\"hot-v1\""
        feeds.hotList = HotFeedSnapshot(listOf(hot("+12125550101")), generatedAt = "2026-09-21T10:00:00+00:00")
        refresh()

        refresh()

        assertEquals("\"hot-v1\"", feeds.lastHotListIfNoneMatch)
        assertEquals(setOf("+12125550101"), hotRows())
        val health = runBlocking { fixture.repository.readHotDataHealth() }
        assertFalse(health.refusedFeeds.toString(), HotDataSync.HOT_LIST_FEED in health.refusedFeeds)
        assertEquals("2026-09-21T10:00:00+00:00", health.feedGeneratedAt[HotDataSync.HOT_LIST_FEED])
    }

    @Test
    fun `trending rows lost from the database are downloaded again, not revalidated by the old ETag`() {
        feeds.hotListEtag = "\"hot-v1\""
        feeds.hotList = HotFeedSnapshot(listOf(hot("+12125550101")), generatedAt = "2026-09-21T10:00:00+00:00")
        refresh()
        // A rebuilt database keeps the settings (the trending stamp) but not the rows.
        runBlocking { fixture.dao.deleteBySource("hot_list") }

        refresh()

        assertEquals(null, feeds.lastHotListIfNoneMatch)
        assertEquals(setOf("+12125550101"), hotRows())
    }

    /** Rows used to live a week from each download, so a stalled publisher's list never ran out. */
    @Test
    fun `a hot list made eight days ago adds no rows, and a day-old one keeps its own end date`() {
        val now = at("2026-09-21T12:00:00Z")
        feeds.hotList = HotFeedSnapshot(listOf(hot("+12125550101")), generatedAt = "2026-09-13T12:00:00+00:00")
        refresh()
        assertEquals(emptySet<String>(), hotRows())
        val health = runBlocking { fixture.repository.readHotDataHealth() }
        assertEquals("2026-09-13T12:00:00+00:00", health.feedGeneratedAt[HotDataSync.HOT_LIST_FEED])

        feeds.hotList = HotFeedSnapshot(listOf(hot("+12125550102")), generatedAt = "2026-09-20T12:00:00+00:00")
        refresh()
        val row = runBlocking { fixture.dao.getNumbersBySource("hot_list") }.single()
        assertEquals("+12125550102", row.number)
        assertEquals(now + 6 * 24 * 3_600_000L, row.evidenceExpiresAt)
    }

    private fun hot(number: String) = HotNumber(number = number, type = "robocall", description = "")

    private fun at(instant: String) =
        java.time.Instant
            .parse(instant)
            .toEpochMilli()

    /** The scripted lists are dated 2026-09-21, so the phone's clock reads that day too. */
    private fun refresh(now: Long = at("2026-09-21T12:00:00Z")) =
        runBlocking {
            HotDataSync.refresh(context, feeds, fixture.repository, fixture.dao, now = now)
        }

    private fun hotRows(): Set<String> =
        runBlocking {
            fixture.dao
                .getNumbersBySource("hot_list")
                .map { it.number }
                .toSet()
        }

    private class ScriptedHotFeeds : HotFeedDataSource {
        var hotList = HotFeedSnapshot(emptyList<HotNumber>())
        var communityWatch = HotFeedSnapshot(emptyList<CommunityWatchNumber>())

        var bundledRanges: List<String> = emptyList()

        /** What the build-time asset parses to; the network copy when null. */
        var bundledWatch: HotFeedSnapshot<List<CommunityWatchNumber>>? = null
        var watchOffline = false

        /** Runs as the build-time file is parsed, standing in for a refresh landing mid-read. */
        var whileReadingRanges: () -> Unit = {}
        var whileReadingWatch: () -> Unit = {}
        private val quiet = HotFeedSnapshot(listOf("212555"), generatedAt = "2026-09-21T10:00:00+00:00")

        override suspend fun fetchHotList(
            owner: String,
            repo: String,
        ) = Result.success(hotList.data)

        override suspend fun fetchHotRanges(
            owner: String,
            repo: String,
        ) = Result.success(quiet.data)

        override suspend fun fetchSpamDomains(
            owner: String,
            repo: String,
        ) = Result.success(listOf("bad.example"))

        override suspend fun fetchHotListSnapshot(
            owner: String,
            repo: String,
        ) = Result.success(hotList)

        /** The ETag the hot list is served with; null serves it without one. */
        var hotListEtag: String? = null
        var lastHotListIfNoneMatch: String? = null

        override suspend fun fetchHotListSnapshotIfChanged(
            ifNoneMatch: String?,
            owner: String,
            repo: String,
        ): Result<HotFeedSnapshot<List<HotNumber>>> {
            lastHotListIfNoneMatch = ifNoneMatch
            val etag = hotListEtag
            return if (etag != null && ifNoneMatch == etag) {
                Result.success(HotFeedSnapshot(emptyList(), etag = etag, notModified = true))
            } else {
                Result.success(hotList.copy(etag = etag))
            }
        }

        override suspend fun fetchHotRangesSnapshot(
            owner: String,
            repo: String,
        ) = Result.success(quiet)

        override suspend fun fetchSpamDomainsSnapshot(
            owner: String,
            repo: String,
        ) = Result.success(HotFeedSnapshot(listOf("bad.example"), generatedAt = "2026-09-21T10:00:00+00:00"))

        override suspend fun fetchCommunityWatchSnapshot(
            owner: String,
            repo: String,
        ): Result<HotFeedSnapshot<List<CommunityWatchNumber>>> = if (watchOffline) Result.failure(java.io.IOException("offline")) else Result.success(communityWatch)

        override fun parseHotListJson(body: String): List<HotNumber> = emptyList()

        override fun parseHotRangesJson(body: String): List<String> = bundledRanges.also { whileReadingRanges() }

        override fun parseSpamDomainsJson(body: String): List<String> = emptyList()

        override fun parseCommunityWatchSnapshotJson(body: String): HotFeedSnapshot<List<CommunityWatchNumber>> = (bundledWatch ?: communityWatch).also { whileReadingWatch() }
    }
}
