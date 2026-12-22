package com.sysadmindoc.callshield.service

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamMLScorer
import com.sysadmindoc.callshield.data.StrictOfflineBundledDatabaseTest
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.remote.HotFeedDataSource
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

/**
 * Nothing goes over the network before setup is finished, since its last step
 * is where someone can choose to stay offline (#62). Both workers are
 * scheduled at app start, so each one waits for setup itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class FirstRunNetworkTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val remote = StrictOfflineBundledDatabaseTest.OneShardRemote()
    private val fixture = IsolatedRepositoryFixture(context, remote = remote)
    private val feedCalls = AtomicInteger()

    /** Counts every feed call, however the interface changes, and fails it. */
    private val countingFeeds =
        Proxy.newProxyInstance(
            HotFeedDataSource::class.java.classLoader,
            arrayOf(HotFeedDataSource::class.java),
        ) { _, _, _ ->
            feedCalls.incrementAndGet()
            throw IllegalStateException("feeds unreachable")
        } as HotFeedDataSource

    @After
    fun tearDown() {
        StrictOffline.resetForTest()
        fixture.close()
    }

    @Test
    fun `the database sync asks nothing before setup is finished`() {
        assertEquals(ListenableWorker.Result.success(), run { params -> syncWorker(params) })

        assertEquals(0, remote.requests)
        assertEquals("nothing was loaded yet either", 0, runBlocking { fixture.dao.getSpamCount() })
    }

    @Test
    fun `the trending list asks nothing before setup is finished`() {
        assertEquals(ListenableWorker.Result.success(), run { params -> hotListWorker(params) })

        assertEquals(0, feedCalls.get())
    }

    @Test
    fun `once setup is finished both go online as before`() {
        runBlocking { fixture.repository.setOnboardingDone(true) }

        run { params -> syncWorker(params) }
        run { params -> hotListWorker(params) }

        assertTrue("the database sync asked", remote.requests > 0)
        assertTrue("the trending list asked", feedCalls.get() > 0)
    }

    private fun syncWorker(params: WorkerParameters) = SyncWorker(context, params, SyncDatabaseUseCase(SpamRepositoryAdapter(fixture.repository)), SpamMLScorer(), fixture.repository)

    private fun hotListWorker(params: WorkerParameters) = HotListSyncWorker(context, params, fixture.repository, fixture.dao, countingFeeds, CheckerDependencies())

    private fun run(create: (WorkerParameters) -> CoroutineWorker): ListenableWorker.Result {
        val worker =
            TestListenableWorkerBuilder<CoroutineWorker>(context)
                .setWorkerFactory(
                    object : WorkerFactory() {
                        override fun createWorker(
                            appContext: Context,
                            workerClassName: String,
                            workerParameters: WorkerParameters,
                        ) = create(workerParameters)
                    },
                ).build()
        return runBlocking { worker.doWork() }
    }
}
