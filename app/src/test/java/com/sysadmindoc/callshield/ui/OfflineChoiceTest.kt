package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.StrictOfflineBundledDatabaseTest
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Setup's Stay offline choice is saved and followed before the first sync,
 * and Settings' Update lists once goes online for that one sync only (#62).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OfflineChoiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val remote = StrictOfflineBundledDatabaseTest.OneShardRemote()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context, remote = remote)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        val adapter = SpamRepositoryAdapter(fixture.repository)
        viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        StrictOffline.resetForTest()
        SpamRepository.replaceInstanceForTests(null)
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `Stay offline is saved before the first sync, which asks nothing and loads the bundled list`() {
        viewModel.completeOnboarding(stayOffline = true)
        waitForSync()

        assertTrue("setup is finished", await { fixture.repository.onboardingDone.first() })
        assertTrue("the switch is saved", await { fixture.repository.isStrictOffline() })
        assertTrue("and followed", StrictOffline.blocksRequests())
        assertEquals("nothing was requested", 0, remote.requests)
        assertTrue("the bundled list is on the phone", await { fixture.dao.getSpamCount() } > 0)
    }

    @Test
    fun `setup finished with calls only leaves text checks off and calls on`() {
        viewModel.completeOnboarding(stayOffline = true, callsOnly = true)
        waitForSync()

        assertTrue(await { fixture.repository.onboardingDone.first() })
        assertFalse(await { fixture.repository.blockSmsEnabled.first() })
        assertTrue(await { fixture.repository.blockCallsEnabled.first() })
    }

    @Test
    fun `finishing setup without it keeps today's default and syncs online`() {
        viewModel.completeOnboarding()
        waitForSync()

        assertFalse(await { fixture.repository.isStrictOffline() })
        assertFalse(StrictOffline.blocksRequests())
        assertTrue("the first sync went online", remote.requests > 0)
    }

    @Test
    fun `Update lists once goes online one time and leaves offline mode on`() {
        await { fixture.repository.setStrictOffline(true) }
        StrictOffline.set(true)
        await { fixture.dao.insertNumbers(listOf(SpamNumber(number = "+12125550166", type = "robocall", source = "github"))) }

        viewModel.updateListsOnce()
        waitForSync()

        val asked = remote.requests
        assertTrue("the update went online", asked > 0)
        assertTrue("offline mode is still saved", await { fixture.repository.isStrictOffline() })
        assertTrue("and still followed", StrictOffline.blocksRequests())
        await { fixture.repository.syncFromGitHub(force = true) }
        assertEquals("the next sync asked nothing", asked, remote.requests)
    }

    /** Until the launched sync reports back, with the main looper and IO both moving. */
    private fun waitForSync() {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (viewModel.syncState.value.let { it is SyncState.Idle || it is SyncState.Syncing }) {
            check(System.currentTimeMillis() < deadline) { "The sync didn't finish" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Runs [block] on IO while the main looper keeps moving (DataStore waits on Main collectors). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The call didn't finish")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
