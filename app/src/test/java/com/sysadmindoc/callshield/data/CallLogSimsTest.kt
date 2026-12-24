package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import android.provider.CallLog
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Companion.FIRST_SIM
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Companion.SECOND_SIM
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Companion.SIM_ACCOUNTS
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Row
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.service.PendingBlockedCallLogWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A logged call's SIM comes from the phone's own call log, since screening is never told it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CallLogSimsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a blocked call gets the SIM it came in on`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            phone.rows = listOf(Row("212-555-0111", now - 2_000L, "2"), Row(OTHER, now - 1_000L, "1"))
            log(CALLER, now)
            log(OTHER, now)

            assertEquals(0, fixture.repository.fillCallSims())

            assertEquals(mapOf(CALLER to SECOND_SIM, OTHER to FIRST_SIM), sims())
        }

    @Test
    fun `the nearest call of the same number names the SIM`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            phone.rows =
                listOf(
                    Row(CALLER, now - 9_000L, "1"),
                    Row(CALLER, now - 1_000L, "2"),
                    // The user calling back isn't the call that was blocked.
                    Row(CALLER, now, "1", CallLog.Calls.OUTGOING_TYPE),
                )
            log(CALLER, now)

            fixture.repository.fillCallSims()

            assertEquals(SECOND_SIM, sims()[CALLER])
        }

    @Test
    fun `a call the phone hasn't logged yet is counted and filled later`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            phone.rows = listOf(Row(CALLER, now - 60_000L, "1"))
            log(CALLER, now)

            assertEquals(1, fixture.repository.fillCallSims())
            assertNull(sims()[CALLER])

            phone.rows += Row(CALLER, now - 1_000L, "2")
            assertEquals(0, fixture.repository.fillCallSims())
            assertEquals(SECOND_SIM, sims()[CALLER])
        }

    @Test
    fun `a hidden caller is matched by time`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            phone.rows = listOf(Row(OTHER, now, "1"), Row("", now - 2_000L, "2"))
            log("", now)

            assertEquals(0, fixture.repository.fillCallSims())

            assertEquals(SECOND_SIM, sims()[""])
        }

    @Test
    fun `older calls and texts are left alone`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            phone.rows = listOf(Row(CALLER, now - 120_000L, "1"), Row(OTHER, now, "2"))
            log(CALLER, now - 120_000L)
            fixture.dao.insertBlockedCall(BlockedCall(number = OTHER, timestamp = now, isCall = false, smsBody = "Hi"))

            assertEquals(0, fixture.repository.fillCallSims(since = now - 60_000L))

            assertEquals(mapOf(CALLER to null, OTHER to null), sims())
        }

    @Test
    fun `a phone with one SIM never reads its call log`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context, sims = 1)
            phone.rows = listOf(Row(CALLER, now, "1"))
            log(CALLER, now)

            assertEquals(0, fixture.repository.fillCallSims())

            assertNull(sims()[CALLER])
            assertEquals(0, phone.queries)
        }

    @Test
    @Config(sdk = [30])
    fun `Android 11 names the SIM by its account`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            shadowOf(context.getSystemService(TelephonyManager::class.java)).apply {
                setPhoneAccountHandleSubscriptionId(PhoneAccountHandle(SIM_ACCOUNTS, SERIAL), 2)
                // A SIM that has since been taken out.
                setPhoneAccountHandleSubscriptionId(PhoneAccountHandle(SIM_ACCOUNTS, OLD_SERIAL), SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            }
            phone.rows = listOf(Row(CALLER, now, SERIAL), Row(OTHER, now, OLD_SERIAL))
            log(CALLER, now)
            log(OTHER, now)

            assertEquals(1, fixture.repository.fillCallSims())

            assertEquals(mapOf(CALLER to SECOND_SIM, OTHER to null), sims())
        }

    @Test
    @Config(sdk = [29])
    fun `Android 10 names the SIM by its account's name`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            context
                .getSystemService(TelecomManager::class.java)
                .registerPhoneAccount(PhoneAccount.builder(PhoneAccountHandle(SIM_ACCOUNTS, SERIAL), "Verizon").build())
            phone.rows = listOf(Row(CALLER, now, SERIAL))
            log(CALLER, now)

            assertEquals(0, fixture.repository.fillCallSims())

            assertEquals(SECOND_SIM, sims()[CALLER])
        }

    @Test
    fun `a row logged late keeps its SIM`() =
        runBlocking {
            fixture.repository.enqueuePendingBlockedCallLog(
                idempotencyKey = "call:1",
                number = CALLER,
                matchReason = "user_blocklist",
                timestamp = now,
                simLabel = SECOND_SIM,
            )

            assertEquals(1, fixture.repository.flushPendingBlockedCallLogs())

            assertEquals(SECOND_SIM, sims()[CALLER])
        }

    @Test
    fun `the worker that logs a late row reads its SIM too`() =
        runBlocking {
            val phone = PhoneCallLogWithSims.install(context)
            phone.rows = listOf(Row(CALLER, now, "2"))
            fixture.repository.enqueuePendingBlockedCallLog(
                idempotencyKey = "call:1",
                number = CALLER,
                matchReason = "user_blocklist",
                timestamp = now,
            )

            assertEquals(ListenableWorker.Result.success(), lateLogWorker().doWork())

            assertEquals(SECOND_SIM, sims()[CALLER])
        }

    private fun lateLogWorker(): PendingBlockedCallLogWorker =
        TestListenableWorkerBuilder<PendingBlockedCallLogWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker = PendingBlockedCallLogWorker(appContext, workerParameters, fixture.repository)
                },
            ).build()

    @Test
    fun `a row logged at once and an undone delete keep their SIM`() =
        runBlocking {
            fixture.repository.logBlockedCall(number = CALLER, matchReason = "user_blocklist", timestamp = now, simLabel = SECOND_SIM)
            val row = fixture.dao.getAllCallLogOnce().single()
            assertEquals(SECOND_SIM, row.simLabel)

            fixture.dao.deleteBlockedCall(row)
            fixture.repository.insertBlockedCall(row)

            assertEquals(SECOND_SIM, sims()[CALLER])
        }

    private suspend fun log(
        number: String,
        at: Long,
    ) {
        fixture.dao.insertBlockedCall(BlockedCall(number = number, timestamp = at, matchReason = "user_blocklist", logKey = "$number:$at"))
    }

    private suspend fun sims(): Map<String, String?> = fixture.dao.getAllCallLogOnce().associate { it.number to it.simLabel }

    private companion object {
        const val CALLER = "+12125550111"
        const val OTHER = "+12125550122"

        /** Android 10 and 11 name a SIM account by the card's serial number. */
        const val SERIAL = "89148000001234567890"
        const val OLD_SERIAL = "8901260999999999999"
    }
}
