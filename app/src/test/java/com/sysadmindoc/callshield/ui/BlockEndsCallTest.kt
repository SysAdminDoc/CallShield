package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import android.telecom.Call
import android.telephony.TelephonyManager
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.CallTimeLimit
import com.sysadmindoc.callshield.service.LiveCalls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #59: blocking a number while its call rings ends that call. Only that
 * number's call: with no in-call access the app can't tell which of two calls
 * the phone would end, so it ends nothing then.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class BlockEndsCallTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val phone = FakePhone()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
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
        CallTimeLimit.callControl = phone
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_IDLE, null)
        CallTimeLimit.resetForTests()
        LiveCalls.resetForTests()
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        SpamRepository.replaceInstanceForTests(null)
        fixture.close()
    }

    @Test
    fun `blocking a number while its call rings ends that call`() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, "2125550147")

        viewModel.blockNumber("+12125550147", "spam")
        waitForBlock("+12125550147")
        settle { phone.endCalls > 0 }

        assertEquals(1, phone.endCalls)
    }

    @Test
    fun `a swipe block while the call rings ends that call`() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, "+12125550148")

        assertNotNull(await { viewModel.blockNumberUndoable("+12125550148", "spam", "swiped").getOrThrow() })
        settle { phone.endCalls > 0 }

        assertEquals(1, phone.endCalls)
    }

    @Test
    fun `blocking a number never ends a call from someone else`() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, "+12125550149")

        viewModel.blockNumber("+12125550150", "spam")
        waitForBlock("+12125550150")
        settle { phone.endCalls > 0 }

        assertEquals(0, phone.endCalls)
    }

    @Test
    fun `a call waiting from the blocked number is left alone while another call is up`() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, "+12125550151")
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, "+12125550152")

        viewModel.blockNumber("+12125550152", "spam")
        waitForBlock("+12125550152")
        settle { phone.endCalls > 0 }

        assertEquals(0, phone.endCalls)
    }

    @Test
    fun `with call access blocking hangs up that number's answered call and only that one`() {
        LiveCalls.connected(true)
        val blocked = Line("+12125550153", Call.STATE_ACTIVE)
        val other = Line("+12125550154", Call.STATE_HOLDING)
        LiveCalls.added(context, blocked)
        LiveCalls.added(context, other)
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, "+12125550154")

        viewModel.blockNumber("2125550153", "spam")
        waitForBlock("2125550153")
        settle { blocked.disconnects > 0 }

        assertEquals(1, blocked.disconnects)
        assertEquals(0, other.disconnects)
        assertEquals("the phone-wide hang-up isn't used", 0, phone.endCalls)
    }

    private fun waitForBlock(number: String) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (await { fixture.repository.isSpam(number).matchSource } != "user_blocklist") {
            check(System.currentTimeMillis() < deadline) { "$number was never blocked" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** Keeps the main looper moving for a moment, or until [done]. */
    private fun settle(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + SETTLE_MS
        while (!done() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("didn't finish")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private class Line(
        override val number: String,
        override val state: Int,
    ) : LiveCalls.Line {
        override val outgoing = false
        override val emergency = false
        var disconnects = 0

        override fun reject() {
            error("only a ringing call is rejected")
        }

        override fun disconnect() {
            disconnects++
        }
    }

    private class FakePhone : CallTimeLimit.CallControl {
        var state: Int = TelephonyManager.CALL_STATE_RINGING
        var endCalls = 0

        override fun callState(context: Context): Int = state

        override fun endCall(context: Context): Boolean {
            endCalls++
            return true
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val SETTLE_MS = 2_000L
    }
}
