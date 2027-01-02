package com.sysadmindoc.callshield.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.SpamDatabase
import com.sysadmindoc.callshield.data.model.SpamDatabaseShard
import com.sysadmindoc.callshield.data.model.SpamShardDescriptor
import com.sysadmindoc.callshield.data.model.SpamShardManifest
import com.sysadmindoc.callshield.data.remote.GitHubDataSource
import com.sysadmindoc.callshield.data.remote.SpamDataSource
import com.sysadmindoc.callshield.data.remote.sha256Hex
import com.sysadmindoc.callshield.data.remote.spamShardIdFor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * The shard hashes and commit id live in settings, which a cloud backup
 * restores, while the database doesn't come back, and a database rebuilt
 * after corruption starts empty too. Either way the stored hashes describe
 * rows that aren't there, so the next sync has to fetch them again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmptiedDatabaseResyncTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val remote = ShardedRemote()
    private val fixture = IsolatedRepositoryFixture(context, remote = remote)

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `an emptied database fetches every shard at the next sync, even at the same commit`() {
        sync()
        assertEquals(SHARD_PATHS, remote.fetched.toSet())
        remote.fetched.clear()
        runBlocking { fixture.dao.replaceGithubData(emptyList(), emptyList()) }

        assertTrue(sync().success)

        assertEquals(SHARD_PATHS, remote.fetched.toSet())
        assertEquals(NUMBERS.toSet(), storedNumbers())
    }

    @Test
    fun `a database that still holds its rows fetches nothing again`() {
        sync()
        remote.fetched.clear()

        sync()
        remote.headCommit = "c2"
        sync()

        assertTrue(remote.fetched.isEmpty())
        assertEquals(NUMBERS.toSet(), storedNumbers())
    }

    /** It used to ask for the full file next, which is over the size limit, and call the download damaged. */
    @Test
    fun `a shard that times out is reported as the connection`() {
        sync()
        remote.headCommit = "c2"
        remote.duringFetch = { throw SocketTimeoutException("timeout") }

        val result = runBlocking { fixture.repository.syncFromGitHub(force = true) }

        assertEquals(
            context.getString(R.string.sync_remote_unavailable_existing, context.getString(R.string.sync_failure_offline)),
            result.message,
        )
        assertTrue(result.warning)
        assertEquals(NUMBERS.toSet(), storedNumbers())
    }

    /** Home shows when the phone last checked, so a check that finds the same data counts. */
    @Test
    fun `a check that finds nothing new is recorded as a check`() {
        sync()
        runBlocking { fixture.settingsStore.edit { it[SpamRepository.KEY_LAST_SYNC] = 1_000L } }
        remote.fetched.clear()

        sync()

        assertTrue(remote.fetched.isEmpty())
        assertTrue(runBlocking { fixture.repository.lastSyncTimestamp.first() } > 1_000L)
    }

    @Test
    fun `a shard that lost its rows is fetched again on its own`() {
        sync()
        remote.fetched.clear()
        val (lostShard, lostNumbers) = SHARDS.entries.first()
        val kept = runBlocking { fixture.dao.getNumbersBySource("github") }.filter { it.number !in lostNumbers }
        runBlocking { fixture.dao.replaceGithubData(kept, emptyList()) }
        remote.headCommit = "c2"

        sync()

        assertEquals(listOf(pathOf(lostShard)), remote.fetched)
        assertEquals(NUMBERS.toSet(), storedNumbers())
    }

    @Test
    fun `a block made while shards download survives on a row the sync keeps`() {
        sync()
        remote.fetched.clear()
        val (lostShard, lostNumbers) = SHARDS.entries.first()
        val kept = runBlocking { fixture.dao.getNumbersBySource("github") }.filter { it.number !in lostNumbers }
        assertTrue("the test needs two rows outside the refetched shard", kept.size >= 2)
        runBlocking { fixture.dao.replaceGithubData(kept, emptyList()) }
        val blocked = kept.first().number
        val unblocked = kept.last().number
        runBlocking { fixture.repository.blockNumber(unblocked) }
        remote.headCommit = "c2"
        remote.duringFetch = {
            fixture.repository.blockNumber(blocked)
            fixture.repository.unblockByNumber(unblocked)
        }

        sync()

        assertEquals(listOf(pathOf(lostShard)), remote.fetched)
        val rows = runBlocking { fixture.dao.getNumbersBySource("github") }.associateBy { it.number }
        assertTrue(rows.getValue(blocked).isUserBlocked)
        assertEquals(false, rows.getValue(unblocked).isUserBlocked)
    }

    /** The kept rows used to come from a read before the downloads, so an edit made meanwhile was written back stale. */
    @Test
    fun `an edit made while shards download survives on a row the sync keeps`() {
        sync()
        remote.fetched.clear()
        val (lostShard, lostNumbers) = SHARDS.entries.first()
        val kept = runBlocking { fixture.dao.getNumbersBySource("github") }.filter { it.number !in lostNumbers }
        runBlocking { fixture.dao.replaceGithubData(kept, emptyList()) }
        val edited = kept.first()
        remote.headCommit = "c2"
        remote.duringFetch = {
            fixture.dao.insertNumbers(listOf(edited.copy(type = "scam", description = "Edited while syncing")))
        }

        sync()

        assertEquals(listOf(pathOf(lostShard)), remote.fetched)
        val row = runBlocking { fixture.dao.getNumbersBySource("github") }.single { it.number == edited.number }
        assertEquals("scam" to "Edited while syncing", row.type to row.description)
    }

    /** Rules > Blocked sorts newest first by block time, so the rows a sync rebuilds keep it. */
    @Test
    fun `a block keeps its time through a sync, on kept and refetched rows`() {
        sync()
        val (_, lostNumbers) = SHARDS.entries.first()
        val blocked = NUMBERS.filter { it !in lostNumbers }.take(2)
        runBlocking { blocked.forEach { fixture.repository.blockNumber(it) } }
        val times = blockTimes()
        assertEquals(blocked.toSet(), times.keys)
        assertTrue(times.values.all { it != null })

        // One shard lost its rows, so it's fetched again while the blocked rows are kept.
        val kept = runBlocking { fixture.dao.getNumbersBySource("github") }.filter { it.number !in lostNumbers }
        runBlocking { fixture.dao.replaceGithubData(kept, emptyList()) }
        remote.headCommit = "c2"
        sync()
        assertEquals(times, blockTimes())

        // A forced sync fetches every shard, so the blocked rows are rebuilt from the download.
        remote.fetched.clear()
        remote.headCommit = "c3"
        runBlocking { fixture.repository.syncFromGitHub(force = true) }
        assertEquals(SHARD_PATHS, remote.fetched.toSet())
        assertEquals(times, blockTimes())
    }

    /** One missing shard of 256 used to throw the other 255 away. */
    @Test
    fun `a sync that misses one shard downloads only that one next time, and applies them together`() {
        val missing = pathOf(SHARDS.keys.first())
        remote.failing = missing

        sync()

        assertEquals(SHARD_PATHS - missing, remote.fetched.toSet())
        assertTrue("nothing applies until the set is whole", storedNumbers().none { it in NUMBERS })

        remote.fetched.clear()
        remote.failing = null
        assertTrue(sync().success)

        assertEquals(listOf(missing), remote.fetched)
        assertEquals(NUMBERS.toSet(), storedNumbers().intersect(NUMBERS.toSet()))
    }

    /** A signature proves who made a database, not that it's the latest. */
    @Test
    fun `a first sync refuses a database older than the one inside the app`() {
        remote.readsBundledManifest = true

        val result = sync()

        assertTrue(result.message, result.warning || !result.success)
        assertTrue(remote.fetched.isEmpty())
        assertTrue(storedNumbers().none { it in NUMBERS })
    }

    private fun sync() = runBlocking { fixture.repository.syncFromGitHub(force = false) }

    private fun blockTimes() =
        runBlocking { fixture.dao.getNumbersBySource("github") }
            .filter { it.isUserBlocked }
            .associate { it.number to it.blockedAt }

    private fun storedNumbers() = runBlocking { fixture.dao.getNumbersBySource("github") }.mapTo(HashSet()) { it.number }

    private class ShardedRemote : SpamDataSource {
        var headCommit = "c1"
        val fetched = mutableListOf<String>()
        var duringFetch: (suspend () -> Unit)? = null

        /** A shard the server can't serve. */
        var failing: String? = null

        /** Reads the database inside the app, which is newer than [MANIFEST]. */
        var readsBundledManifest = false
        private val parser = GitHubDataSource()

        override suspend fun checkForUpdate(
            owner: String,
            repo: String,
        ): Result<String> = Result.success(headCommit)

        override suspend fun fetchSpamShardManifest(
            owner: String,
            repo: String,
        ): Result<SpamShardManifest> = Result.success(MANIFEST)

        override suspend fun fetchSpamShardJson(
            path: String,
            owner: String,
            repo: String,
        ): Result<String> {
            duringFetch?.invoke()
            if (path == failing) return Result.failure(IOException("no answer for $path"))
            return BODIES[path]?.let {
                fetched += path
                Result.success(it)
            } ?: Result.failure(IOException("no shard at $path"))
        }

        override fun parseSpamShardManifestJson(body: String): Result<SpamShardManifest> =
            if (readsBundledManifest) parser.parseSpamShardManifestJson(body) else super.parseSpamShardManifestJson(body)

        override fun parseSpamShardJson(body: String): Result<SpamDatabaseShard> = parser.parseSpamShardJson(body)

        override fun parseSpamDatabaseJson(body: String): Result<SpamDatabase> = Result.failure(UnsupportedOperationException())
    }

    private companion object {
        val NUMBERS = listOf("+12125550101", "+13105550102", "+14155550103", "+17185550104", "+19175550105")
        val SHARDS: Map<String, List<String>> = NUMBERS.groupBy(::spamShardIdFor)

        fun pathOf(shard: String) = "data/spam_number_shards/$shard.json"

        val BODIES: Map<String, String> =
            SHARDS.entries.associate { (shard, numbers) ->
                val rows = numbers.joinToString(",") { """{"number":"$it","type":"robocall","reports":5}""" }
                pathOf(shard) to """{"shard_id":"$shard","numbers":[$rows],"prefixes":[]}"""
            }
        val SHARD_PATHS = BODIES.keys

        val MANIFEST =
            SpamShardManifest(
                formatVersion = 1,
                version = 2,
                updated = "2026-09-21",
                legacyPath = GitHubDataSource.DATA_PATH,
                shardDirectory = "data/spam_number_shards",
                shardCount = 256,
                shards =
                    SHARDS.map { (shard, numbers) ->
                        val bytes = BODIES.getValue(pathOf(shard)).toByteArray(Charsets.UTF_8)
                        SpamShardDescriptor(shard, pathOf(shard), sha256Hex(bytes), bytes.size.toLong(), numbers.size, 0)
                    },
            )

        init {
            check(SHARDS.size >= 2) { "the test needs numbers in at least two shards" }
        }
    }
}
