package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.AppReleaseNotice
import com.sysadmindoc.callshield.data.model.SpamDatabase
import com.sysadmindoc.callshield.data.model.SpamDatabaseShard
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.SpamShardManifest
import com.sysadmindoc.callshield.data.remote.GitHubDataSource
import com.sysadmindoc.callshield.data.remote.SpamDataSource
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.SyncWorker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * Someone who turns strict offline on before the first sync (or picks Stay
 * offline during setup) still gets the list that came with the app, without
 * a request. A database that already has rows is never replaced by it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class StrictOfflineBundledDatabaseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val remote = OneShardRemote()
    private val fixture = IsolatedRepositoryFixture(context, remote = remote)

    @After
    fun tearDown() {
        StrictOffline.resetForTest()
        fixture.close()
    }

    @Test
    fun `offline with an empty database loads the bundled list without a request`() {
        StrictOffline.set(true)

        val result = runBlocking { fixture.repository.syncFromGitHub(force = true) }

        assertTrue("not a failed sync", result.success)
        assertTrue(result.offline)
        assertEquals("nothing was requested", 0, remote.requests)
        assertTrue("the bundled list is on the phone", runBlocking { fixture.dao.getSpamCount() } > 0)
        assertEquals(SpamRepository.SYNC_SOURCE_BUNDLED, runBlocking { fixture.repository.lastSyncSource.first() })
        assertTrue("says the bundled list was loaded: ${result.message}", result.message.contains("came with the app"))
    }

    /** A new phone restores the settings, the last feed's version among them, but not the database. */
    @Test
    fun `a restored feed version newer than the app's doesn't keep the bundled list out`() {
        runBlocking {
            fixture.settingsStore.edit {
                it[SpamRepository.KEY_DB_VERSION] = 99_999
                it[SpamRepository.KEY_DB_UPDATED] = "2099-01-01"
            }
        }
        StrictOffline.set(true)

        val result = runBlocking { fixture.repository.syncFromGitHub(force = true) }

        assertTrue(result.message, result.success)
        assertTrue("the bundled list is on the phone", runBlocking { fixture.dao.getSpamCount() } > 0)
        assertEquals(0, remote.requests)
    }

    @Test
    fun `offline with rows already on the phone leaves them alone`() {
        val kept = SpamNumber(number = "+12125550188", type = "robocall", reports = 4, source = "github")
        runBlocking { fixture.dao.insertNumbers(listOf(kept)) }
        StrictOffline.set(true)

        val result = runBlocking { fixture.repository.syncFromGitHub(force = true) }

        assertTrue(result.offline)
        assertEquals(0, remote.requests)
        assertEquals(listOf(kept.number), runBlocking { fixture.dao.getNumbersBySource("github") }.map { it.number })
        assertEquals(context.getString(R.string.sync_strict_offline), result.message)
    }

    @Test
    fun `online with an empty database still asks the network first`() {
        StrictOffline.set(false)

        val result = runBlocking { fixture.repository.syncFromGitHub(force = true) }

        assertFalse(result.offline)
        assertTrue("the download was tried", remote.requests > 0)
    }

    @Test
    fun `the six-hour sync fills an empty database offline without a request`() {
        runBlocking { fixture.repository.setOnboardingDone(true) }
        StrictOffline.set(true)
        val worker =
            TestListenableWorkerBuilder<SyncWorker>(context)
                .setWorkerFactory(
                    object : WorkerFactory() {
                        override fun createWorker(
                            appContext: Context,
                            workerClassName: String,
                            workerParameters: WorkerParameters,
                        ) = SyncWorker(
                            appContext,
                            workerParameters,
                            SyncDatabaseUseCase(SpamRepositoryAdapter(fixture.repository)),
                            SpamMLScorer(),
                            fixture.repository,
                        )
                    },
                ).build()

        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })

        assertEquals(0, remote.requests)
        assertTrue(runBlocking { fixture.dao.getSpamCount() } > 0)
    }

    /** Counts every request; parses the bundled files like the real source, one shard of them. */
    internal class OneShardRemote : SpamDataSource {
        private val parser = GitHubDataSource()
        var requests = 0

        private fun <T> refused(): Result<T> {
            requests++
            return Result.failure(IOException("no network in this test"))
        }

        override suspend fun fetchSpamDatabase(
            owner: String,
            repo: String,
        ): Result<SpamDatabase> = refused()

        override suspend fun checkForUpdate(
            owner: String,
            repo: String,
        ): Result<String> = refused()

        override fun parseSpamDatabaseJson(body: String): Result<SpamDatabase> = parser.parseSpamDatabaseJson(body)

        override suspend fun fetchSpamShardManifest(
            owner: String,
            repo: String,
        ): Result<SpamShardManifest> = refused()

        override suspend fun fetchSpamShardJson(
            path: String,
            owner: String,
            repo: String,
        ): Result<String> = refused()

        override suspend fun fetchAppReleaseNotice(
            owner: String,
            repo: String,
        ): Result<AppReleaseNotice> = refused()

        override suspend fun fetchListCatalogJson(
            owner: String,
            repo: String,
        ): Result<String> = refused()

        // The bundled manifest names 256 shards (about 50 MB); one keeps the test quick.
        override fun parseSpamShardManifestJson(body: String): Result<SpamShardManifest> = parser.parseSpamShardManifestJson(body).map { it.copy(shards = it.shards.take(1)) }

        override fun parseSpamShardJson(body: String): Result<SpamDatabaseShard> = parser.parseSpamShardJson(body)
    }
}
