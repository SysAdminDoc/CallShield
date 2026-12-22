package com.sysadmindoc.callshield.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeOutcome
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeResult
import com.sysadmindoc.callshield.data.CommunityReport
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.CommunityReportWorker
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.SpamActionReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Report spam on an Indian SIM: it blocks here when asked to and says how to
 * report to the operator, and nothing goes to CallShield's own reports from
 * any of the places that send one. Only the network is faked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OperatorReportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val number = "+919812345678"
    private val second = "+919812345679"
    private val sent = mutableListOf<CommunityReport>()
    private val originalTransport = CommunityContributor.transport
    private val originalRepository = CommunityContributor.repositoryFor
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    private val fakeNetwork: suspend (CommunityReport) -> ContributeResult = { report ->
        synchronized(sent) { sent += report }
        ContributeResult(true, "faked", ContributeOutcome.REPORTED_SPAM)
    }

    @Before
    fun setUp() {
        setSim("in")
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration
                .Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerCoroutineContext(Dispatchers.Unconfined)
                .setWorkerFactory(workerFactory())
                .build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        CommunityContributor.repositoryFor = { fixture.repository }
        CommunityContributor.transport = fakeNetwork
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
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        CommunityContributor.transport = originalTransport
        CommunityContributor.repositoryFor = originalRepository
        SpamRepository.replaceInstanceForTests(null)
        fixture.close()
        setSim("")
    }

    private fun setSim(country: String) {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso(country)
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    private val released = mutableListOf<String>()

    private fun workerFactory() =
        object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ) = CommunityReportWorker(appContext, workerParameters, fakeNetwork) { number, vote -> released += "$number:$vote" }
        }

    private fun blocked(number: String) = runBlocking { fixture.dao.findByNumber(number) }?.isUserBlocked == true

    private fun awaitUntil(
        what: String,
        done: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue(what, done())
    }

    @Test
    fun `the shared report path sends and queues nothing`() {
        val result = runBlocking { CommunityContributor.contribute(context, number, "robocall") }

        assertEquals(ContributeOutcome.OPERATOR_ROUTE, result.outcome)
        assertFalse(result.success)
        assertTrue(sent.isEmpty())
        val queued = WorkManager.getInstance(context).getWorkInfosForUniqueWork(CommunityReportWorker.uniqueName(number, "spam")).get()
        assertTrue("nothing waits to go out later", queued.isEmpty())
    }

    @Test
    fun `Not spam is no complaint, so it still goes out`() {
        runBlocking { CommunityContributor.reportNotSpam(context, number) }

        assertEquals(listOf("not_spam"), sent.map { it.type })
    }

    @Test
    fun `Report on a number's page blocks it, shows the sheet and Undo unblocks it`() {
        viewModel.reportSpam(number, "spam", blockHere = true)
        awaitUntil("the sheet's up") { viewModel.operatorReport.value != null }

        assertEquals(
            1,
            viewModel.operatorReport.value
                ?.blockUndos
                ?.size,
        )
        assertTrue(blocked(number))
        assertNull("no sent message", viewModel.reportOutcome.value)

        viewModel.undoOperatorReportBlock()
        awaitUntil("unblocked") { !blocked(number) }
        assertTrue(sent.isEmpty())

        viewModel.dismissOperatorReport()
        assertNull(viewModel.operatorReport.value)
    }

    @Test
    fun `a report that didn't ask to block doesn't block`() {
        viewModel.reportSpam(number, "spam", blockHere = false)
        awaitUntil("the sheet's up") { viewModel.operatorReport.value != null }

        assertTrue(
            viewModel.operatorReport.value!!
                .blockUndos
                .isEmpty(),
        )
        assertFalse(blocked(number))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `Report on picked calls blocks each one and shows one sheet`() {
        val picked = CoroutineScope(Dispatchers.IO).async { viewModel.reportPickedNumbers(listOf(number, second)) }
        awaitUntil("the batch is done") { picked.isCompleted }

        assertEquals("the sheet says it, so no snackbar does", 0, runBlocking { picked.await() }.done)
        assertEquals(
            2,
            viewModel.operatorReport.value
                ?.blockUndos
                ?.size,
        )
        assertTrue(blocked(number) && blocked(second))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `the after-call Spam button blocks and names where to report`() {
        val work = SpamActionReceiver.spamFeedback(context, number)
        runBlocking { work() }

        assertTrue(blocked(number))
        assertEquals(context.getString(R.string.feedback_blocked_operator), ShadowToast.getTextOfLatestToast())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a report queued before the Indian SIM went in is dropped, a Not spam isn't`() {
        fun run(type: String): ListenableWorker.Result {
            val report = CommunityReport("report-$type", number, type, null)
            val worker =
                TestListenableWorkerBuilder<CommunityReportWorker>(context)
                    .setInputData(CommunityReportWorker.request(report).workSpec.input)
                    .setWorkerFactory(workerFactory())
                    .build()
            return runBlocking { worker.doWork() }
        }

        assertEquals(ListenableWorker.Result.success(), run("spam"))
        assertTrue(sent.isEmpty())
        assertEquals(listOf("$number:spam"), released)

        assertEquals(ListenableWorker.Result.success(), run("not_spam"))
        assertEquals(listOf("not_spam"), sent.map { it.type })
    }

    @Test
    fun `an alert's Report opens the sheet instead of sending`() {
        val report = postedReportAction()

        assertTrue(report.isActivity)
        val intent = shadowOf(report).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        val request = intent.toLaunchRequest(nextId = 1)
        assertTrue(request.operatorReport)
        assertEquals(number, request.deepLinkNumber)
    }

    @Test
    fun `an alert's Report still sends on another country's SIM`() {
        setSim("us")

        val report = postedReportAction()

        assertTrue(report.isBroadcast)
        assertEquals(NotificationHelper.ACTION_REPORT, shadowOf(report).savedIntent.action)
        assertFalse(Intent().putExtra("open_number", number).toLaunchRequest(nextId = 1).operatorReport)
    }

    private fun postedReportAction(): android.app.PendingIntent {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        NotificationHelper.createChannels(context)
        NotificationHelper.resetRateLimitForTest()
        NotificationHelper.notifyBlocked(context, number, "database", isCall = true)
        val label = context.getString(R.string.notif_action_report)
        val action =
            manager.activeNotifications
                .flatMap {
                    it.notification.actions
                        .orEmpty()
                        .toList()
                }.first { it.title == label }
        manager.cancelAll()
        NotificationHelper.clearBlockedSummaryCount()
        NotificationHelper.resetRateLimitForTest()
        return action.actionIntent
    }
}
