package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.os.UserManager
import android.provider.CalendarContract
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.Connection
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.CalendarMeetings
import com.sysadmindoc.callshield.data.CallCategory
import com.sysadmindoc.callshield.data.CampaignDetector
import com.sysadmindoc.callshield.data.CategoryCallAction
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.data.FakeCalendar
import com.sysadmindoc.callshield.data.HardBlockStyle
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.OutgoingRiskPolicy
import com.sysadmindoc.callshield.data.OutgoingRiskWarning
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamMLScorer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.remote.CommunityWatchNumber
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.repository.SpamCheckRepository
import com.sysadmindoc.callshield.domain.usecase.CheckSpamUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCallScreeningService
import org.robolectric.shadows.ShadowRoleManager
import org.robolectric.shadows.ShadowSubscriptionManager
import org.robolectric.shadows.ShadowUserManager
import org.robolectric.util.ReflectionHelpers
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class CallShieldScreeningServiceRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var repository: SpamRepository
    private lateinit var service: CallShieldScreeningService
    private lateinit var shadowService: ShadowCallScreeningService
    private val outgoingWarnings = mutableListOf<OutgoingRiskWarning>()
    private val incomingOverlays = mutableListOf<Triple<String, Int, String>>()
    private val overlayLiveLookups = mutableListOf<Boolean>()
    private val overlayIdentities = mutableListOf<CallerOverlayIdentity>()
    private val overlayHideBlocks = mutableListOf<Boolean>()
    private val withdrawnOverlays = mutableListOf<String>()

    // Its own ranges and watch list: CallShieldApp's startup writes the bundled
    // ones into SpamHeuristics.shared from a background scope, which can land
    // after a test sets its own there.
    private val heuristics = SpamHeuristics()
    private val campaigns = CampaignDetector()

    @Before
    fun setUp() {
        // Robolectric keeps the shadow user manager across tests; start every
        // ordinary screening case unlocked so direct-boot state from a prior
        // test cannot divert this class into the device-encrypted mirror.
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        UnknownCallWindow.shared.clear()
        // Every call here has the same creation time, so an answer kept from the last test would be reused.
        CallShieldScreeningService.repeats = RepeatedScreening()
        // It reads its switch from the app's own repository, not the fixture.
        RemoteControlAppWarning.readEnabled = { false }
        fixture =
            IsolatedRepositoryFixture(
                context,
                checkerDependencies = CheckerDependencies(spamHeuristics = heuristics, spamMLScorer = SpamMLScorer(), campaignDetector = campaigns),
            )
        repository = fixture.repository
        runBlocking {
            repository.setBlockCalls(true)
            repository.setBlockUnknown(false)
            repository.setSilentVoicemail(false)
            repository.setAutoMuteLowConfidence(false)
            repository.setContactWhitelist(false)
            repository.setContactsOnly(false)
            repository.setOutgoingRiskWarning(false)
            repository.setStirShaken(false)
            repository.setNeighborSpoof(false)
            repository.setRegionBlock(false)
            repository.setHeuristics(false)
            repository.setMlScorer(false)
            repository.setAggressiveMode(false)
            repository.setTimeBlock(false)
            repository.setFreqEscalation(false)
        }

        service = Robolectric.setupService(CallShieldScreeningService::class.java)
        service.repo = repository
        service.checkSpam = CheckSpamUseCase(SpamRepositoryAdapter(repository))
        service.spamHeuristics = heuristics
        service.applicationScope = scope
        outgoingWarnings.clear()
        incomingOverlays.clear()
        overlayLiveLookups.clear()
        overlayIdentities.clear()
        overlayHideBlocks.clear()
        OutgoingRiskPolicy.resetForTests()
        service.outgoingWarningLauncher = { _, warning -> outgoingWarnings += warning }
        service.incomingOverlayLauncher = { _, number, confidence, reason, liveEnrichment, identity, hideBlock ->
            incomingOverlays += Triple(number, confidence, reason)
            overlayLiveLookups += liveEnrichment
            overlayIdentities += identity
            overlayHideBlocks += hideBlock
        }
        withdrawnOverlays.clear()
        service.incomingOverlayWithdrawer = { _, number -> withdrawnOverlays += number }
        shadowService = Shadow.extract(service)
    }

    @After
    fun tearDown() {
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        DirectBootScreeningStore.clearForTest(context)
        UnknownCallWindow.shared.clear()
        CalendarMeetings.shared.forget()
        scope.cancel()
        runBlocking { RemoteControlAppWarning.resetForTests(context) }
        fixture.close()
    }

    @Test
    fun `direct boot rejects an explicitly blocked mirrored number without credential storage`() {
        val number = "+12125550179"
        runBlocking {
            DirectBootScreeningStore.write(
                context = context,
                blockedNumbers = listOf(SpamNumber(number = number, type = "test", isUserBlocked = true)),
                blockCallsEnabled = true,
                blockUnknownEnabled = false,
                silentVoicemailEnabled = false,
            )
        }
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `a call blocked before the first unlock is in the log after it, once`() {
        val number = "+12125550194"
        LockedCallLog.prepareKeys(context)
        runBlocking {
            DirectBootScreeningStore.write(
                context = context,
                blockedNumbers = listOf(SpamNumber(number = number, type = "test", isUserBlocked = true)),
                blockCallsEnabled = true,
                blockUnknownEnabled = false,
                silentVoicemailEnabled = false,
            )
        }
        val users = Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java))
        users.setUserUnlocked(false)
        val before = System.currentTimeMillis()
        service.onScreenCall(callDetails(number))
        assertTrue(awaitResponse().rejectCall)
        awaitScopeIdle()
        val after = System.currentTimeMillis()
        assertTrue(runBlocking { fixture.dao.getAllCallLogOnce() }.isEmpty())

        users.setUserUnlocked(true)
        runBlocking { repeat(2) { LockedCallLog.moveIntoLog(context, repository) } }

        val logged = runBlocking { fixture.dao.getAllCallLogOnce() }.single()
        assertEquals(number to "user_blocklist", logged.number to logged.matchReason)
        assertTrue(logged.timestamp in before..after)
        assertTrue(LockedCallLog.savedFiles(context).isEmpty())
    }

    @Test
    fun `direct boot lets a hidden caller ring during an expecting-a-call window`() {
        runBlocking {
            DirectBootScreeningStore.write(
                context = context,
                blockedNumbers = emptyList(),
                blockCallsEnabled = true,
                blockUnknownEnabled = true,
                silentVoicemailEnabled = false,
                expectingCallUntil = System.currentTimeMillis() + 60L * 60L * 1_000L,
            )
        }
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)

        service.onScreenCall(callDetails(""))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
    }

    /** 911 called from the lock screen of a phone that just restarted. */
    @Test
    fun `direct boot lets a hidden caller ring after an emergency call`() {
        assertFalse(hiddenCallAfterEmergencyRejected(callbackMinutes = 240))
    }

    @Test
    fun `direct boot rejects a hidden caller after an emergency call with the call-back window off`() {
        assertTrue(hiddenCallAfterEmergencyRejected(callbackMinutes = 0))
    }

    private fun hiddenCallAfterEmergencyRejected(callbackMinutes: Int): Boolean {
        runBlocking {
            DirectBootScreeningStore.write(
                context = context,
                blockedNumbers = emptyList(),
                blockCallsEnabled = true,
                blockUnknownEnabled = true,
                silentVoicemailEnabled = false,
                emergencyCallbackMinutes = callbackMinutes,
            )
        }
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)
        EmergencyCallMemory.clear(context)
        try {
            EmergencyCallReceiver().onReceive(
                context,
                Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
                    .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_OFFHOOK)
                    .putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, "911"),
            )
            service.onScreenCall(callDetails(""))
            return awaitResponse().rejectCall
        } finally {
            EmergencyCallMemory.clear(context)
        }
    }

    @Test
    fun `direct boot rejects a hidden caller once the window has ended`() {
        runBlocking {
            DirectBootScreeningStore.write(
                context = context,
                blockedNumbers = emptyList(),
                blockCallsEnabled = true,
                blockUnknownEnabled = true,
                silentVoicemailEnabled = false,
                expectingCallUntil = System.currentTimeMillis() - 1_000L,
            )
        }
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)

        service.onScreenCall(callDetails(""))

        val response = awaitResponse()
        assertTrue(response.rejectCall)
    }

    @Test
    fun `direct boot fails open when no mirror has been initialized`() {
        DirectBootScreeningStore.clearForTest(context)
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)

        service.onScreenCall(callDetails("+12125550178"))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `onScreenCall allows when call blocking is disabled`() {
        runBlocking { repository.setBlockCalls(false) }

        service.onScreenCall(callDetails("+12125550181"))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `a number other users reported gets the popup even with no area code to name`() {
        val watched = "+33412345678"
        heuristics.updateCommunityWatch(listOf(CommunityWatchNumber(watched, 2)))
        service.onScreenCall(callDetails(watched))

        assertFalse(awaitResponse().disallowCall)
        assertEquals(listOf(Triple(watched, 0, "")), incomingOverlays)
    }

    @Test
    fun `a trusted caller with a private name gets the popup with that name, even with no area code`() {
        val trusted = "+33412345670"
        runBlocking { repository.addToWhitelist(trusted, name = "Mom's caregiver") }

        service.onScreenCall(callDetails(trusted))

        assertFalse(awaitResponse().disallowCall)
        assertEquals(listOf(Triple(trusted, 0, "")), incomingOverlays)
        assertEquals(listOf(CallerOverlayIdentity(name = "Mom's caregiver")), overlayIdentities)
        assertEquals(listOf(false), overlayHideBlocks)
    }

    @Test
    fun `senior care's Hide block buttons reaches the popup for a trusted caller`() {
        val trusted = "+33412345673"
        runBlocking {
            repository.setSeniorCareEnabled(true)
            repository.updateSeniorCare { it.copy(hideBlockButtons = true) }
            repository.addToWhitelist(trusted, name = "Mom's caregiver")
        }

        service.onScreenCall(callDetails(trusted))

        assertFalse(awaitResponse().disallowCall)
        assertEquals(listOf(Triple(trusted, 0, "")), incomingOverlays)
        assertEquals(listOf(true), overlayHideBlocks)
    }

    @Test
    fun `senior care's Hide block buttons reaches the Possible spam popup`() {
        val number = "+12125550196"
        midBandSuspicion()
        runBlocking {
            repository.setSeniorCareEnabled(true)
            repository.updateSeniorCare { it.copy(hideBlockButtons = true) }
        }

        service.onScreenCall(callDetails(number))

        assertFalse(awaitResponse().disallowCall)
        assertEquals(listOf(Triple(number, 35, "hot_campaign_range")), incomingOverlays)
        assertEquals(listOf(true), overlayHideBlocks)
    }

    @Test
    fun `a saved contact's name wins, so a private name never reaches the popup`() {
        val trusted = "+33412345671"
        runBlocking {
            repository.setContactWhitelist(false)
            repository.addToWhitelist(trusted, name = "Plumber")
        }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails(trusted))

        assertFalse(awaitResponse().disallowCall)
        assertTrue(overlayIdentities.none { it.isNotEmpty() })
    }

    @Test
    fun `a number a caller label list names gets the popup with the label and the list, even with no area code`() {
        val labeled = "+33412345672"
        val imported =
            runBlocking {
                repository.importCallerLabelFile("Clinic numbers.csv", "number,label,category\n$labeled,Dental office,business\n".toByteArray())
            }
        assertTrue(imported.message, imported.success)

        service.onScreenCall(callDetails(labeled))

        assertFalse(awaitResponse().disallowCall)
        assertEquals(listOf(Triple(labeled, 0, "")), incomingOverlays)
        assertEquals(listOf(CallerOverlayIdentity(label = "Dental office", listName = "Clinic numbers")), overlayIdentities)
    }

    @Test
    fun `a number from outside North America nobody reported gets no popup`() {
        service.onScreenCall(callDetails("+33412345679"))

        assertFalse(awaitResponse().disallowCall)
        assertTrue(incomingOverlays.isEmpty())
    }

    @Test
    fun `onScreenCall fails open when lazy repository creation throws`() {
        val failingService =
            Robolectric.setupService(CallShieldScreeningService::class.java).also {
                it.applicationScope = scope
                it.repoProvider =
                    object : Provider<SpamRepository> {
                        override fun get(): SpamRepository = error("repository initialization failed")
                    }
            }
        shadowService = Shadow.extract(failingService)

        failingService.onScreenCall(callDetails("+12125550180"))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `onScreenCall fails open when database startup is locked`() {
        val lockedService =
            Robolectric.setupService(CallShieldScreeningService::class.java).also {
                it.applicationScope = scope
                it.repoProvider =
                    object : Provider<SpamRepository> {
                        override fun get(): SpamRepository = error("database is locked")
                    }
            }
        shadowService = Shadow.extract(lockedService)

        lockedService.onScreenCall(callDetails("+12125550180"))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `contact fast path allows without invoking the checker`() {
        var checkerCalled = false
        runBlocking { repository.setContactWhitelist(true) }
        service.contactLookup = { _, _, _ -> true }
        service.checkSpam =
            CheckSpamUseCase(
                object : SpamCheckRepository {
                    override suspend fun checkSpam(
                        number: String,
                        smsBody: String?,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        callerIdentity: CallerIdentity?,
                    ): SpamCheckResult {
                        checkerCalled = true
                        return SpamCheckResult(isSpam = true, matchSource = "test")
                    }

                    override suspend fun checkSpamSms(
                        number: String,
                        body: String,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        subscriptionId: Int?,
                    ): SpamCheckResult = SpamCheckResult(isSpam = false)
                },
            )

        service.onScreenCall(callDetails("+12125550182"))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
        assertFalse(checkerCalled)
    }

    @Test
    fun `cancellation during screening still receives one explicit allow`() {
        service.checkSpam =
            CheckSpamUseCase(
                object : SpamCheckRepository {
                    override suspend fun checkSpam(
                        number: String,
                        smsBody: String?,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        callerIdentity: CallerIdentity?,
                    ): SpamCheckResult = throw CancellationException("screening cancelled")

                    override suspend fun checkSpamSms(
                        number: String,
                        body: String,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        subscriptionId: Int?,
                    ): SpamCheckResult = SpamCheckResult(isSpam = false)
                },
            )

        service.onScreenCall(callDetails("+12125550183"))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `checker that exceeds the budget fails open before telecom timeout`() {
        service.checkSpam =
            CheckSpamUseCase(
                object : SpamCheckRepository {
                    override suspend fun checkSpam(
                        number: String,
                        smsBody: String?,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        callerIdentity: CallerIdentity?,
                    ): SpamCheckResult {
                        delay(10_000L)
                        return SpamCheckResult(isSpam = true, matchSource = "too_slow")
                    }

                    override suspend fun checkSpamSms(
                        number: String,
                        body: String,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        subscriptionId: Int?,
                    ): SpamCheckResult = SpamCheckResult(isSpam = false)
                },
            )
        val startedAt = System.nanoTime()
        UncheckedCalls.resetForTests(context)
        UncheckedCalls.isContact = { _, _ -> false }

        service.onScreenCall(callDetails("+12125550184"))

        val response = awaitResponse()
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L
        assertTrue("response took ${elapsedMillis}ms", elapsedMillis < 5_000L)
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
        // Home counts it, and its own ring afterwards doesn't count it again.
        val noted =
            runBlocking {
                withTimeout(5_000L) {
                    while (UncheckedCalls.recent(context).isEmpty()) delay(20)
                    UncheckedCalls.recent(context)
                }
            }
        assertEquals(listOf(UncheckedCalls.Reason.TIMED_OUT), noted.map { it.reason })
        UncheckedCalls.resetForTests(context)
    }

    @Test
    fun `a busy database delays the block log, not the block`() {
        val number = "+12125550186"
        val writeHeld = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // Another write, such as a sync replacing the feed rows, holds the
        // database once the checker has decided.
        service.checkSpam =
            CheckSpamUseCase(
                object : SpamCheckRepository {
                    override suspend fun checkSpam(
                        number: String,
                        smsBody: String?,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        callerIdentity: CallerIdentity?,
                    ): SpamCheckResult {
                        scope.launch {
                            repository.runInTransaction {
                                writeHeld.complete(Unit)
                                release.await()
                            }
                        }
                        writeHeld.await()
                        return SpamCheckResult(isSpam = true, matchSource = "user_blocklist", confidence = 100)
                    }

                    override suspend fun checkSpamSms(
                        number: String,
                        body: String,
                        realtimeCall: Boolean,
                        prefsSnapshot: androidx.datastore.preferences.core.Preferences?,
                        subscriptionId: Int?,
                    ): SpamCheckResult = SpamCheckResult(isSpam = false)
                },
            )
        val startedAt = System.nanoTime()

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L
        release.complete(Unit)
        assertTrue("response took ${elapsedMillis}ms", elapsedMillis < 2_000L)
        assertTrue(response.disallowCall)
        awaitScopeIdle()
        assertEquals(listOf(number), runBlocking { fixture.dao.getAllCallLogOnce() }.map { it.number })
    }

    @Test
    fun `onScreenCall silences an explicitly blocked number in voicemail mode`() {
        val number = "+12125550182"
        runBlocking {
            repository.blockNumber(number, type = "test")
            repository.setSilentVoicemail(true)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.silenceCall)
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        awaitScopeIdle()
    }

    @Test
    fun `onScreenCall rejects an explicitly blocked number by default`() {
        val number = "+12125550183"
        runBlocking { repository.blockNumber(number, type = "test") }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.silenceCall)
        awaitScopeIdle()
    }

    @Test
    fun `a rejected call keeps its log entry and missed-call alert by default`() {
        val response = CallShieldScreeningService.rejectResponse(HardBlockStyle.REJECT)

        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.skipCallLog)
        assertFalse(response.skipNotification)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `a quiet reject drops the missed-call alert but keeps the call log entry`() {
        val response = CallShieldScreeningService.rejectResponse(HardBlockStyle.QUIET)

        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.skipCallLog)
        assertTrue(response.skipNotification)
    }

    @Test
    fun `missed falls back to a plain reject below Android 37_2`() {
        assertFalse(CallShieldScreeningService.canRejectAsMissed())

        val response = CallShieldScreeningService.rejectResponse(HardBlockStyle.MISSED)

        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.skipCallLog)
        assertFalse(response.skipNotification)
    }

    @Test
    fun `a blocked call follows the quiet setting`() {
        val number = "+12125550191"
        runBlocking {
            repository.blockNumber(number, type = "test")
            repository.setHardBlockStyle(HardBlockStyle.QUIET)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.rejectCall)
        assertTrue(response.skipNotification)
        assertFalse(response.skipCallLog)
        awaitScopeIdle()
    }

    @Test
    fun `silent voicemail ignores the quiet setting, since the call still rings through`() {
        val number = "+12125550192"
        runBlocking {
            repository.blockNumber(number, type = "test")
            repository.setSilentVoicemail(true)
            repository.setHardBlockStyle(HardBlockStyle.QUIET)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.silenceCall)
        assertFalse(response.skipNotification)
        awaitScopeIdle()
    }

    @Test
    fun `direct boot keeps a quiet reject quiet`() {
        val number = "+12125550193"
        runBlocking {
            DirectBootScreeningStore.write(
                context = context,
                blockedNumbers = listOf(SpamNumber(number = number, type = "test", isUserBlocked = true)),
                blockCallsEnabled = true,
                blockUnknownEnabled = false,
                silentVoicemailEnabled = false,
                hardBlockStyle = HardBlockStyle.QUIET,
            )
        }
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.rejectCall)
        assertTrue(response.skipNotification)
        assertFalse(response.skipCallLog)
    }

    @Test
    fun `a number marked as never calling is rejected even when it's a saved contact`() {
        val number = "+12125550187"
        runBlocking {
            repository.setContactWhitelist(true)
            repository.markInboundOnly("212-555-0187", "card line")
        }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        awaitScopeIdle()
        assertEquals(
            listOf(number to "inbound_only"),
            runBlocking { fixture.dao.getAllCallLogOnce() }.map { it.number to it.matchReason },
        )
    }

    @Test
    fun `a saved contact nobody marked still rings`() {
        runBlocking {
            repository.setContactWhitelist(true)
            repository.markInboundOnly("+12125550188")
        }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails("+12125550189"))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `a saved contact the user blocked themselves is rejected as their block`() {
        val number = "+12125550191"
        runBlocking {
            repository.setContactWhitelist(true)
            repository.blockNumber("212-555-0191")
        }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        awaitScopeIdle()
        assertEquals(
            listOf(number to "user_blocklist"),
            runBlocking { fixture.dao.getAllCallLogOnce() }.map { it.number to it.matchReason },
        )
    }

    @Test
    fun `a saved contact rings again once the user unblocks it`() {
        val number = "+12125550192"
        runBlocking {
            repository.setContactWhitelist(true)
            repository.blockNumber(number)
            // Screened while blocked, so the in-memory copy of the blocks holds it.
            repository.isSpam(number)
            repository.unblockByNumber(number)
        }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `a saved contact that's only in the downloaded database still rings`() {
        val number = "+12125550193"
        runBlocking {
            repository.setContactWhitelist(true)
            fixture.dao.insertNumber(SpamNumber(number = number, type = "robocall", source = "github"))
        }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `direct boot rejects a mirrored number marked as never calling`() {
        val number = "+12125550190"
        runBlocking {
            DirectBootScreeningStore.write(
                context = context,
                blockedNumbers = emptyList(),
                blockCallsEnabled = true,
                blockUnknownEnabled = false,
                silentVoicemailEnabled = false,
                inboundOnlyNumbers = listOf(InboundOnlyNumber(number)),
            )
        }
        Shadow.extract<ShadowUserManager>(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
    }

    @Test
    fun `answer and hang up takes a blocked call when no SIM roams`() {
        val (response, phase) = answerHangUpResponse(roamingSim = null)
        assertTrue(response.silenceCall)
        assertFalse(response.rejectCall)
        assertTrue(phase != AnswerHangUpController.Phase.NONE)
    }

    @Test
    fun `answer and hang up rejects instead while the second SIM roams`() {
        // Screening gets no account handle, so the call may be on either SIM.
        val (response, phase) = answerHangUpResponse(roamingSim = 2)
        assertTrue(response.rejectCall)
        assertEquals(AnswerHangUpController.Phase.NONE, phase)
    }

    @Test
    fun `answer and hang up rejects instead while the first SIM roams`() {
        // Either SIM counts, not only the last one listed.
        val (response, phase) = answerHangUpResponse(roamingSim = 1)
        assertTrue(response.rejectCall)
        assertEquals(AnswerHangUpController.Phase.NONE, phase)
    }

    @Test
    fun `a stranger's call that rings opens the one-time code window`() {
        val number = "+12125550184"

        service.onScreenCall(callDetails(number))

        assertFalse(awaitResponse().disallowCall)
        runBlocking {
            withTimeout(5_000L) {
                while (UnknownCallWindow.shared.openCaller() != number) delay(10L)
            }
        }
    }

    @Test
    fun `a contact's call never opens the one-time code window`() {
        runBlocking { repository.setContactWhitelist(true) }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails("+12125550186"))

        assertFalse(awaitResponse().disallowCall)
        awaitScopeIdle()
        assertNull(UnknownCallWindow.shared.openCaller())
    }

    @Test
    fun `with call blocking off a stranger's call still opens the one-time code window`() {
        val number = "+12125550189"
        runBlocking { repository.setBlockCalls(false) }

        service.onScreenCall(callDetails(number))

        assertFalse(awaitResponse().disallowCall)
        awaitOpenCaller(number)
    }

    @Test
    fun `with call blocking off an allow-listed number never opens the window`() {
        val number = "+12125550190"
        runBlocking {
            repository.setBlockCalls(false)
            repository.addToWhitelist(number)
        }

        service.onScreenCall(callDetails(number))

        assertFalse(awaitResponse().disallowCall)
        awaitScopeIdle()
        assertNull(UnknownCallWindow.shared.openCaller())
    }

    @Test
    fun `a silenced call can still be answered, so it opens the window`() {
        val number = "+12125550191"
        runBlocking {
            repository.blockNumber(number, type = "test")
            repository.setSilentVoicemail(true)
        }

        service.onScreenCall(callDetails(number))

        assertTrue(awaitResponse().silenceCall)
        awaitOpenCaller(number)
    }

    @Test
    fun `a rejected call never opens the window`() {
        val number = "+12125550192"
        runBlocking { repository.blockNumber(number, type = "test") }

        service.onScreenCall(callDetails(number))

        assertTrue(awaitResponse().rejectCall)
        awaitScopeIdle()
        assertNull(UnknownCallWindow.shared.openCaller())
    }

    @Test
    fun `a rejected call takes back any overlay screening opened for it`() {
        val number = "+12125550195"
        runBlocking { repository.blockNumber(number, type = "test") }

        service.onScreenCall(callDetails(number))

        assertTrue(awaitResponse().rejectCall)
        awaitScopeIdle()
        assertEquals(listOf(number), withdrawnOverlays)
    }

    @Test
    fun `a silenced call keeps its overlay, since it still rings`() {
        val number = "+12125550196"
        runBlocking {
            repository.blockNumber(number, type = "test")
            repository.setSilentVoicemail(true)
        }

        service.onScreenCall(callDetails(number))

        assertTrue(awaitResponse().silenceCall)
        awaitScopeIdle()
        assertTrue(withdrawnOverlays.isEmpty())
    }

    /** A contact takes the fast path, past the checks, and the notice has to come from there. */
    @Test
    fun `a contact whose caller ID failed the carrier's check rings with a warning`() {
        val notices = context.getSystemService(NotificationManager::class.java)
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        runBlocking { repository.setContactWhitelist(true) }
        service.contactLookup = { _, _, _ -> true }

        service.onScreenCall(callDetails("+12125550171", verification = Connection.VERIFICATION_STATUS_PASSED))
        assertFalse(awaitResponse().disallowCall)
        awaitScopeIdle()
        assertEquals(0, shadowOf(notices).size())

        service.onScreenCall(callDetails("+12125550172", verification = Connection.VERIFICATION_STATUS_FAILED))
        awaitUntil { shadowOf(notices).size() == 1 }
        awaitScopeIdle()
        val notice = shadowOf(notices).allNotifications.single()
        assertEquals(context.getString(R.string.notif_contact_unverified_title), notice.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun `a suspicious call that rings shows Possible spam with its score`() {
        val number = "+12125550197"
        midBandSuspicion()
        runBlocking { repository.setLiveCallerEnrichment(true) }

        service.onScreenCall(callDetails(number))

        assertFalse(awaitResponse().disallowCall)
        assertEquals(listOf(Triple(number, 35, "hot_campaign_range")), incomingOverlays)
        assertEquals(listOf(true), overlayLiveLookups)
        assertTrue(startedOverlayServices().isEmpty())
    }

    @Test
    fun `a suspicious call a later check rejects never opens the overlay`() {
        val number = "+12125550198"
        midBandSuspicion()
        neighborsCalling()

        service.onScreenCall(callDetails(number))

        assertTrue(awaitResponse().rejectCall)
        awaitUntil { withdrawnOverlays.isNotEmpty() }
        assertTrue(incomingOverlays.isEmpty())
        assertTrue(startedOverlayServices().isEmpty())
    }

    @Test
    fun `a suspicious call a later check silences still shows Possible spam`() {
        val number = "+12125550199"
        midBandSuspicion()
        neighborsCalling()
        runBlocking { repository.setSilentVoicemail(true) }

        service.onScreenCall(callDetails(number))

        assertTrue(awaitResponse().silenceCall)
        awaitUntil { incomingOverlays.isNotEmpty() }
        assertEquals(listOf(Triple(number, 35, "hot_campaign_range")), incomingOverlays)
        assertTrue(withdrawnOverlays.isEmpty())
    }

    @Test
    fun `category allow lets a categorized database hit ring`() {
        val number = "+12125550190"
        runBlocking {
            fixture.dao.insertNumber(SpamNumber(number = number, type = "scam"))
            repository.setCategoryCallAction(CallCategory.Scam, CategoryCallAction.ALLOW)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `category voicemail silences a categorized database hit`() {
        val number = "+12125550191"
        runBlocking {
            fixture.dao.insertNumber(SpamNumber(number = number, type = "telemarketer"))
            repository.setCategoryCallAction(CallCategory.Telemarketer, CategoryCallAction.SILENCE)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.silenceCall)
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        awaitScopeIdle()
    }

    @Test
    fun `category block overrides global silent voicemail`() {
        val number = "+12125550192"
        runBlocking {
            fixture.dao.insertNumber(SpamNumber(number = number, type = "political"))
            repository.setCategoryCallAction(CallCategory.Political, CategoryCallAction.BLOCK)
            repository.setSilentVoicemail(true)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.silenceCall)
        awaitScopeIdle()
    }

    @Test
    fun `category allow never overrides an explicit personal block`() {
        val number = "+12125550193"
        runBlocking {
            repository.blockNumber(number, type = "scam")
            repository.setCategoryCallAction(CallCategory.Scam, CategoryCallAction.ALLOW)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.silenceCall)
        awaitScopeIdle()
    }

    @Test
    fun `category block never overrides a manual emergency whitelist`() {
        val number = "+12125550194"
        runBlocking {
            fixture.dao.insertNumber(SpamNumber(number = number, type = "robocall"))
            repository.addToWhitelist(number, description = "Family", isEmergency = true)
            repository.setCategoryCallAction(CallCategory.Robocall, CategoryCallAction.BLOCK)
        }

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `onScreenCall treats malformed nonempty caller IDs as unknown`() {
        runBlocking { repository.setBlockUnknown(true) }

        service.onScreenCall(callDetails("PRIVATE"))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.silenceCall)
        awaitScopeIdle()
    }

    @Test
    fun `onScreenCall applies the unknown-caller policy when no number is present`() {
        runBlocking { repository.setBlockUnknown(true) }

        service.onScreenCall(callDetails(""))

        val response = awaitResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `a hidden caller rings during an expecting-a-call window under the Contacts only profile`() {
        runBlocking {
            val profile = BlockingProfiles.Profile.CONTACTS_ONLY
            repository.replaceBlockingSettings(profile.settings, profile.name)
            repository.setExpectingCallUntil(System.currentTimeMillis() + 60L * 60L * 1_000L)
        }

        service.onScreenCall(callDetails(""))

        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
    }

    @Test
    fun `a hidden caller is silenced during a calendar event`() {
        val now = System.currentTimeMillis()
        Robolectric
            .setupContentProvider(FakeCalendar::class.java, CalendarContract.AUTHORITY)
            .events += FakeCalendar.Event(now - 60_000L, now + 3_600_000L)
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CALENDAR)
        runBlocking {
            repository.setMeetingMode(true)
            repository.setMeetingModeCalendar(true)
        }

        service.onScreenCall(callDetails(""))

        val response = awaitResponse()
        assertTrue(response.silenceCall)
        assertFalse(response.rejectCall)
    }

    @Test
    fun `a screened call clears an ended window and hidden callers are rejected again`() {
        runBlocking {
            repository.setBlockUnknown(true)
            repository.setExpectingCallUntil(System.currentTimeMillis() - 1_000L)
        }

        service.onScreenCall(callDetails(""))

        val response = awaitResponse()
        assertTrue(response.rejectCall)
        awaitScopeIdle()
        assertEquals(0L, runBlocking { repository.expectingCallUntil.first() })
    }

    @Test
    fun `onScreenCall ignores outgoing calls without responding`() {
        val number = "+12125550184"
        runBlocking { repository.blockNumber(number, type = "test") }

        service.onScreenCall(callDetails(number, Call.Details.DIRECTION_OUTGOING))

        awaitScopeIdle()
        assertTrue(shadowService.lastRespondToCallInput.isEmpty)
        assertTrue(outgoingWarnings.isEmpty())
        assertTrue(
            runBlocking {
                fixture.dao
                    .getBlockedCalls()
                    .first()
                    .isEmpty()
            },
        )
    }

    @Test
    fun `outgoing warning shows once for an exact known risk without call side effects`() {
        val number = "+12125550185"
        runBlocking {
            fixture.dao.insertNumber(
                SpamNumber(
                    number = number,
                    type = "scam",
                    reports = 12,
                    description = "Impersonation scam",
                ),
            )
            repository.setOutgoingRiskWarning(true)
        }

        service.onScreenCall(callDetails(number, Call.Details.DIRECTION_OUTGOING))
        awaitScopeIdle()
        service.onScreenCall(callDetails(number, Call.Details.DIRECTION_OUTGOING))
        awaitScopeIdle()

        assertTrue(shadowService.lastRespondToCallInput.isEmpty)
        assertEquals(
            listOf(OutgoingRiskWarning(number, "Impersonation scam", 90)),
            outgoingWarnings,
        )
        assertTrue(
            runBlocking {
                fixture.dao
                    .getBlockedCalls()
                    .first()
                    .isEmpty()
            },
        )
    }

    @Test
    fun `onScreenCall fails open with an explicit allow for unknown direction`() {
        val number = "+12125550188"
        runBlocking { repository.blockNumber(number, type = "test") }

        service.onScreenCall(callDetails(number, Call.Details.DIRECTION_UNKNOWN))

        // Unknown-direction calls must get an explicit non-blocking response;
        // staying silent would make Android hold the call until its timeout.
        val response = awaitResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
        awaitScopeIdle()
    }

    @Test
    fun `outgoing warning suppressed for a whitelisted known risk`() {
        val number = "+12125550189"
        runBlocking {
            fixture.dao.insertNumber(
                SpamNumber(
                    number = number,
                    type = "scam",
                    reports = 12,
                    description = "Impersonation scam",
                ),
            )
            repository.addToWhitelist(number, "Verified business")
            repository.setOutgoingRiskWarning(true)
        }

        service.onScreenCall(callDetails(number, Call.Details.DIRECTION_OUTGOING))
        awaitScopeIdle()

        assertTrue(shadowService.lastRespondToCallInput.isEmpty)
        assertTrue(outgoingWarnings.isEmpty())
    }

    @Test
    fun `outgoing warning ignores an unknown number`() {
        runBlocking { repository.setOutgoingRiskWarning(true) }

        service.onScreenCall(callDetails("+12125550186", Call.Details.DIRECTION_OUTGOING))
        awaitScopeIdle()

        assertTrue(shadowService.lastRespondToCallInput.isEmpty)
        assertTrue(outgoingWarnings.isEmpty())
        assertTrue(
            runBlocking {
                fixture.dao
                    .getBlockedCalls()
                    .first()
                    .isEmpty()
            },
        )
    }

    @Test
    fun `outgoing overlay stands down while the call hold is active`() {
        val withoutRole = "+12125550191"
        val withRole = "+12125550192"
        runBlocking {
            listOf(withoutRole, withRole).forEach { number ->
                fixture.dao.insertNumber(
                    SpamNumber(number = number, type = "scam", reports = 12, description = "Impersonation scam"),
                )
            }
            repository.setOutgoingRiskWarning(true)
            repository.setOutgoingCallHold(true)
        }
        // The hold is switched on, but without the role nothing stopped the call,
        // so the after-the-fact warning is still the only one.
        service.onScreenCall(callDetails(withoutRole, Call.Details.DIRECTION_OUTGOING))
        awaitScopeIdle()
        ShadowRoleManager.addRoleHolder(RoleManager.ROLE_CALL_REDIRECTION, context.packageName, Process.myUserHandle())
        try {
            service.onScreenCall(callDetails(withRole, Call.Details.DIRECTION_OUTGOING))
            awaitScopeIdle()
        } finally {
            ShadowRoleManager.removeRoleHolder(RoleManager.ROLE_CALL_REDIRECTION, context.packageName, Process.myUserHandle())
        }

        assertEquals(listOf(withoutRole), outgoingWarnings.map { it.number })
    }

    @Test
    fun `outgoing warning intent is explicitly warning only`() {
        val warning = OutgoingRiskWarning("+12125550187", "Known scam", 75)

        val intent = CallerIdOverlayService.outgoingRiskIntent(context, warning)

        assertEquals("+12125550187", intent.getStringExtra("number"))
        assertEquals("Known scam", intent.getStringExtra("reason"))
        assertEquals(75, intent.getIntExtra("confidence", 0))
        assertTrue(intent.getBooleanExtra(CallerIdOverlayService.EXTRA_OUTGOING_RISK_WARNING, false))
    }

    private fun callDetails(
        number: String,
        direction: Int = Call.Details.DIRECTION_INCOMING,
        verification: Int? = null,
    ): Call.Details =
        ReflectionHelpers.callConstructor(Call.Details::class.java).also { details ->
            ReflectionHelpers.setField(details, "mHandle", Uri.parse("tel:$number"))
            ReflectionHelpers.setField(details, "mCreationTimeMillis", 1_753_094_800_000L)
            ReflectionHelpers.setField(details, "mCallDirection", direction)
            verification?.let { ReflectionHelpers.setField(details, "mCallerNumberVerificationStatus", it) }
        }

    private fun answerHangUpResponse(roamingSim: Int?): Pair<CallScreeningService.CallResponse, AnswerHangUpController.Phase> {
        val number = "+12125550185"
        runBlocking {
            repository.blockNumber(number, type = "test")
            repository.setAnswerHangUpEnabled(true)
        }
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
        )
        val phone = context.getSystemService(TelephonyManager::class.java)
        (1..2).forEach { id ->
            val sim: TelephonyManager = Shadow.newInstanceOf(TelephonyManager::class.java)
            shadowOf(sim).setIsNetworkRoaming(id == roamingSim)
            shadowOf(phone).setTelephonyManagerForSubscriptionId(id, sim)
        }
        val sims =
            (1..2).map {
                ShadowSubscriptionManager.SubscriptionInfoBuilder
                    .newBuilder()
                    .setId(it)
                    .setSimSlotIndex(it - 1)
                    .buildSubscriptionInfo()
            }
        shadowOf(context.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(*sims.toTypedArray())

        service.onScreenCall(callDetails(number))

        val response = awaitResponse()
        awaitScopeIdle()
        val phase = AnswerHangUpController.phaseForTest()
        AnswerHangUpController.resetForTest()
        return response to phase
    }

    // Heuristics on and the caller's exchange in the hot campaign list: a
    // score of 35, suspicious but under the block threshold of 60.
    private fun midBandSuspicion() {
        runBlocking { repository.setHeuristics(true) }
        heuristics.updateHotRanges(listOf("212555"))
    }

    // Enough numbers from the same exchange for the campaign check, which runs after the heuristics.
    private fun neighborsCalling() = (1..CampaignDetector.MIN_DISTINCT_NUMBERS).forEach { campaigns.recordCall("+1212555010$it") }

    private fun startedOverlayServices(): List<Intent> =
        generateSequence { shadowOf(context as Application).nextStartedService }
            .filter { it.component?.className == CallerIdOverlayService::class.java.name }
            .toList()

    private fun awaitUntil(condition: () -> Boolean) {
        runBlocking {
            withTimeout(5_000L) {
                while (!condition()) delay(10L)
            }
        }
    }

    private fun awaitResponse(): CallScreeningService.CallResponse =
        runBlocking {
            withTimeout(5_000L) {
                while (shadowService.lastRespondToCallInput.isEmpty) delay(10L)
                shadowService.lastRespondToCallInput.get().callResponse
            }
        }

    private fun awaitOpenCaller(number: String) {
        runBlocking {
            withTimeout(5_000L) {
                while (UnknownCallWindow.shared.openCaller() != number) delay(10L)
            }
        }
    }

    private fun awaitScopeIdle() {
        runBlocking {
            withTimeout(5_000L) {
                val rootJob = scope.coroutineContext[Job] ?: return@withTimeout
                while (rootJob.children.any()) delay(10L)
            }
        }
    }
}
