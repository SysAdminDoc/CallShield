package com.sysadmindoc.callshield.service

import android.content.Context
import android.net.Uri
import android.os.UserManager
import android.telecom.Call
import android.telecom.CallScreeningService
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.CampaignDetector
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamMLScorer
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.repository.SpamCheckRepository
import com.sysadmindoc.callshield.domain.usecase.CheckSpamUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCallScreeningService
import org.robolectric.shadows.ShadowUserManager
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.atomic.AtomicInteger

/** What screening a call leaves behind: one campaign count and one log row for each call, however often Android asks, with its SIM. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreeningCallRecordTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val heuristics = SpamHeuristics()
    private val campaigns = CampaignDetector()
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        CallShieldScreeningService.repeats = RepeatedScreening()
        fixture =
            IsolatedRepositoryFixture(
                context,
                checkerDependencies = CheckerDependencies(spamHeuristics = heuristics, spamMLScorer = SpamMLScorer(), campaignDetector = campaigns),
            )
        runBlocking {
            with(fixture.repository) {
                setBlockCalls(true)
                setContactWhitelist(false)
                setStirShaken(false)
                setNeighborSpoof(false)
                setHeuristics(false)
                setMlScorer(false)
                setFreqEscalation(false)
                // Quiet hours that last all day: a block that comes after the campaign count.
                setTimeBlockStart(0)
                setTimeBlockEnd(0)
                setTimeBlock(true)
            }
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        fixture.close()
    }

    @Test
    fun `a call Android asks about twice is counted and logged once`() {
        val first = answer(ask())
        awaitScopeIdle()
        val second = answer(ask())
        awaitScopeIdle()

        assertTrue(first.disallowCall)
        assertSameResponse(first, second)
        assertEquals(1, campaignCalls())
        assertEquals(listOf(NUMBER), rows().map { it.number })
    }

    @Test
    fun `a second ask during the check waits for its answer`() {
        val verdict = CompletableDeferred<SpamCheckResult>()
        val checks = AtomicInteger()
        val checker =
            CheckSpamUseCase(
                object : SpamCheckRepository {
                    override suspend fun checkSpam(
                        number: String,
                        smsBody: String?,
                        realtimeCall: Boolean,
                        prefsSnapshot: Preferences?,
                        callerIdentity: CallerIdentity?,
                    ): SpamCheckResult {
                        checks.incrementAndGet()
                        return verdict.await()
                    }

                    override suspend fun checkSpamSms(
                        number: String,
                        body: String,
                        realtimeCall: Boolean,
                        prefsSnapshot: Preferences?,
                        subscriptionId: Int?,
                    ): SpamCheckResult = SpamCheckResult(isSpam = false)
                },
            )
        val firstAsk = ask(checker = checker)
        val secondAsk = ask(checker = checker)
        assertTrue(firstAsk.lastRespondToCallInput.isEmpty)
        assertTrue(secondAsk.lastRespondToCallInput.isEmpty)

        verdict.complete(SpamCheckResult(isSpam = true, matchSource = "user_blocklist", confidence = 100))

        val first = answer(firstAsk)
        assertTrue(first.disallowCall)
        assertSameResponse(first, answer(secondAsk))
        awaitScopeIdle()
        assertEquals(1, checks.get())
        assertEquals(1, rows().size)
    }

    @Test
    fun `calls from one number a minute apart each count`() {
        answer(ask())
        awaitScopeIdle()
        val second = answer(ask(createdAt = CREATED_AT + 60_000L))
        awaitScopeIdle()

        assertTrue(second.disallowCall)
        assertEquals(2, campaignCalls())
        assertEquals(2, rows().size)
    }

    @Test
    fun `a blocked call is logged with the SIM it came in on`() {
        val phone = PhoneCallLogWithSims.install(context)

        // Android logs the call a moment after the answer.
        answer(ask(simLookupWaits = listOf(300L, 10_000L)))
        phone.rows = listOf(PhoneCallLogWithSims.Row(NUMBER, System.currentTimeMillis(), "2"))
        awaitScopeIdle()

        assertEquals(listOf(PhoneCallLogWithSims.SECOND_SIM), rows().map { it.simLabel })
    }

    /** Asks a new service about a call, as Android does when it binds the app again. */
    private fun ask(
        createdAt: Long = CREATED_AT,
        checker: CheckSpamUseCase = CheckSpamUseCase(SpamRepositoryAdapter(fixture.repository)),
        simLookupWaits: List<Long> = emptyList(),
    ): ShadowCallScreeningService {
        val service =
            Robolectric.setupService(CallShieldScreeningService::class.java).also {
                it.repo = fixture.repository
                it.checkSpam = checker
                it.spamHeuristics = heuristics
                it.applicationScope = scope
                it.incomingOverlayLauncher = { _, _, _, _, _, _, _ -> }
                it.incomingOverlayWithdrawer = { _, _ -> }
                it.simLookupWaits = simLookupWaits
            }
        service.onScreenCall(
            ReflectionHelpers.callConstructor(Call.Details::class.java).also { details ->
                ReflectionHelpers.setField(details, "mHandle", Uri.parse("tel:$NUMBER"))
                ReflectionHelpers.setField(details, "mCreationTimeMillis", createdAt)
                ReflectionHelpers.setField(details, "mCallDirection", Call.Details.DIRECTION_INCOMING)
            },
        )
        return Shadow.extract(service)
    }

    private fun answer(service: ShadowCallScreeningService): CallScreeningService.CallResponse =
        runBlocking {
            withTimeout(5_000L) {
                while (service.lastRespondToCallInput.isEmpty) delay(10L)
                service.lastRespondToCallInput.get().callResponse
            }
        }

    private fun assertSameResponse(
        first: CallScreeningService.CallResponse,
        second: CallScreeningService.CallResponse,
    ) = assertEquals(
        listOf(first.disallowCall, first.rejectCall, first.silenceCall, first.skipCallLog, first.skipNotification),
        listOf(second.disallowCall, second.rejectCall, second.silenceCall, second.skipCallLog, second.skipNotification),
    )

    private fun campaignCalls() = runBlocking { campaigns.getCampaignEvidence(NUMBER)?.observationCount }

    private fun rows() = runBlocking { fixture.dao.getAllCallLogOnce() }

    private fun awaitScopeIdle() =
        runBlocking {
            withTimeout(5_000L) {
                val job = requireNotNull(scope.coroutineContext[Job])
                while (job.children.any()) delay(10L)
            }
        }

    private companion object {
        const val NUMBER = "+12125550197"
        const val CREATED_AT = 1_753_094_800_000L
    }
}
