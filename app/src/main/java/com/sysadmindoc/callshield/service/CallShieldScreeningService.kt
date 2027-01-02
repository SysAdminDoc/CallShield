package com.sysadmindoc.callshield.service

import android.app.role.RoleManager
import android.os.Build
import android.os.UserManager
import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.CallerLabelText
import com.sysadmindoc.callshield.data.CategoryCallAction
import com.sysadmindoc.callshield.data.CategoryCallPolicy
import com.sysadmindoc.callshield.data.ContactGroupCatalog
import com.sysadmindoc.callshield.data.CorruptionRescue
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.HardBlockStyle
import com.sysadmindoc.callshield.data.OutgoingRiskPolicy
import com.sysadmindoc.callshield.data.OutgoingRiskWarning
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.PhoneSubscriptionHelper
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.StirShakenParser
import com.sysadmindoc.callshield.data.areacodes.AreaCodeLookup
import com.sysadmindoc.callshield.data.checker.MeetingModeChecker
import com.sysadmindoc.callshield.data.local.AppDatabase
import com.sysadmindoc.callshield.data.model.CallerLabelMatch
import com.sysadmindoc.callshield.di.ApplicationScope
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.CallSuspicion
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.usecase.CheckSpamUseCase
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.senior.SeniorCare
import com.sysadmindoc.callshield.service.senior.SeniorCareCallNotes
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import javax.inject.Inject
import javax.inject.Provider

@AndroidEntryPoint
class CallShieldScreeningService : CallScreeningService() {
    // Tests can assign these overrides directly. Production resolves the Hilt
    // providers only after unlock so Room/DataStore are never constructed from
    // a direct-boot callback.
    lateinit var repo: SpamRepository

    lateinit var checkSpam: CheckSpamUseCase

    lateinit var spamHeuristics: SpamHeuristics

    /** Narrow seam for fault-injecting the contact fast path without a contacts provider. */
    internal var contactLookup: ((android.content.Context, String, Set<String>?) -> Boolean)? = null

    @Inject
    lateinit var repoProvider: Provider<SpamRepository>

    @Inject
    lateinit var checkSpamProvider: Provider<CheckSpamUseCase>

    @Inject
    lateinit var spamHeuristicsProvider: Provider<SpamHeuristics>

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    internal var outgoingWarningLauncher: (android.content.Context, OutgoingRiskWarning) -> Unit =
        { context, warning ->
            context.startService(CallerIdOverlayService.outgoingRiskIntent(context, warning))
        }

    /** Injectable, so tests can see whether an overlay would open. */
    internal var incomingOverlayLauncher: (android.content.Context, String, Int, String, Boolean, CallerOverlayIdentity, Boolean) -> Unit =
        { context, number, confidence, reason, liveEnrichment, identity, hideBlock ->
            CallerIdOverlayService.startIncoming(context, number, confidence, reason, liveEnrichment, identity, hideBlock)
        }

    /** Kept injectable so a test can see which calls take their overlay back. */
    internal var incomingOverlayWithdrawer: (android.content.Context, String) -> Unit =
        { context, number -> CallerIdOverlayService.withdrawIncoming(context, number) }

    /** How long to wait before each new look for the SIM a blocked call came in on. */
    internal var simLookupWaits = SpamRepository.SIM_LOOKUP_WAITS

    override fun onScreenCall(callDetails: Call.Details) {
        // Android can ask about one call more than once. A repeat gets the first ask's
        // answer and stops here, so the call is counted, logged and warned about once.
        val call = repeatKey(callDetails)
        if (repeats.joins(call) { response -> respondToCall(callDetails, response) }) return

        val responseGate =
            ScreeningResponseGate<CallResponse> { response ->
                try {
                    respondToCall(callDetails, response)
                } finally {
                    repeats.answered(call, response)
                }
            }

        // Before any early return: a second call of any kind reaching screening
        // while a spam call is answered and waiting out its hang-up delay has to
        // end that call now, before the second one rings.
        if (callDetails.callDirection != Call.Details.DIRECTION_OUTGOING) {
            AnswerHangUpController.onIncomingScreeningStarted()
        }
        // A call without a direction isn't checked, so it isn't noted as one that was.
        if (callDetails.callDirection == Call.Details.DIRECTION_INCOMING) {
            UncheckedCalls.asked(callDetails.handle?.schemeSpecificPart)
        }

        val userManager = getSystemService(UserManager::class.java)
        if (userManager?.isUserUnlocked == false) {
            handleDirectBootCall(callDetails, responseGate)
            return
        }

        // Android dispatches both incoming and outgoing calls to the active
        // screening service. Outgoing warnings use a separate, local-only
        // lookup so the inbound blocker can never log, analyze contacts, send
        // feedback, or respond to an outgoing call.
        when (callDetails.callDirection) {
            Call.Details.DIRECTION_OUTGOING -> {
                AnswerHangUpController.onOutgoingCallStarted()
                handleOutgoingCall(callDetails)
                return
            }

            Call.Details.DIRECTION_INCOMING -> {
                Unit
            }

            else -> {
                // DIRECTION_UNKNOWN: some OEM stacks deliver screened incoming
                // calls without a direction. Fail open with an explicit allow —
                // returning without responding would make Android hold the
                // screening slot until its timeout and delay ringing.
                allowUnscreened(responseGate, callDetails)
                return
            }
        }

        // Run on the process-wide appScope instead of a service-scoped one.
        // CallScreeningService is frequently unbound moments after we reply,
        // and a service-scoped coroutine could be cancelled mid-decision —
        // leaving Android to auto-allow the call once the 5-second window
        // elapses. appScope survives the unbind so the response and the
        // subsequent logging/notification always run to completion.
        applicationScope.launch {
            val appContext = applicationContext
            // The checker pipeline has its own budget accounting, but provider
            // creation, Room startup, and an individual DAO call can still
            // stall before a checker gets a chance to observe that budget.
            // Keep a 500 ms response buffer for Telecom's five-second window.
            try {
                withTimeoutOrNull(SCREENING_TIMEOUT_MS) {
                    try {
                        // Resolve injected providers inside the fail-open boundary. Room,
                        // DataStore, or a Hilt component can fail during lazy creation;
                        // resolving them before this try block would crash the coroutine
                        // without ever sending telecom an explicit response.
                        val repository = repository()
                        val heuristics = heuristics()

                        // One snapshot of all prefs — the 5-second deadline is tight
                        // and individual Flow.first() calls each spin up a collector.
                        val prefs = repository.readPrefsSnapshot()
                        val now = System.currentTimeMillis()
                        if (ExpectingCall.hasEnded(prefs, now)) {
                            applicationScope.launch {
                                try {
                                    repository.clearEndedExpectingCall(now)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Couldn't clear an ended expecting-a-call window", e)
                                }
                            }
                        }

                        if (!(prefs[SpamRepository.KEY_BLOCK_CALLS] ?: true)) {
                            allowUnscreened(responseGate, callDetails)
                            return@withTimeoutOrNull
                        }

                        val handle = callDetails.handle
                        val number = repository.normalizeNumber(handle?.schemeSpecificPart.orEmpty())

                        if (number.isEmpty()) {
                            // A withheld number never reaches the checkers, so the
                            // expecting-a-call window, the time after an emergency call,
                            // "block unknown" and meeting mode are applied here.
                            val source =
                                ExpectingCall.withheldCallBlockSource(
                                    prefs,
                                    now,
                                    MeetingModeChecker.meetingNow(appContext, prefs),
                                    afterEmergencyCall = CallbackDetector.inEmergencyGrace(appContext, prefs),
                                )
                            if (source == null) {
                                respondAllow(responseGate)
                                CodeDuringCallWarning.onCallAllowed(applicationScope, appContext, number, matchSource = "")
                            } else {
                                respondBlock(callDetails, responseGate, number, source, prefs = prefs)
                            }
                            return@withTimeoutOrNull
                        }

                        // A number the user marked as never calling them (a bank's published
                        // line) is spoofed when it rings, so it's turned away ahead of the
                        // contact fast path: that number is often a saved contact.
                        if (repository.findInboundOnly(number) != null) {
                            respondBlock(callDetails, responseGate, number, BlockReasonCode.INBOUND_ONLY.wireValue, prefs = prefs)
                            return@withTimeoutOrNull
                        }

                        // Contact whitelist — cached inside SpamHeuristics so this stays cheap.
                        // Fast-path shortcut before we run the pipeline: a contact never
                        // needs any of the 13 downstream checks, and skipping them saves
                        // tens of milliseconds against the 5 s deadline. A contact the user
                        // blocked themselves goes through the pipeline, which blocks it; that
                        // check reads the in-memory list of their blocks, not the database.
                        if (!repository.hasOwnBlock(number) && isKnownContact(appContext, number, prefs, heuristics)) {
                            respondAllow(responseGate)
                            warnIfContactUnverified(appContext, number, prefs, verificationStatusOf(callDetails))
                            showContactReminder(appContext, repository, number, prefs)
                            return@withTimeoutOrNull
                        }

                        val callerIdentity = callerIdentityOf(callDetails)

                        // Full spam check — reuses the snapshot so we don't re-read DataStore.
                        val result =
                            spamChecker()(
                                number = number,
                                prefsSnapshot = prefs,
                                callerIdentity = callerIdentity,
                            )
                        if (result.isSpam) {
                            val categoryAction =
                                CategoryCallPolicy.parseMatchSource(result.matchSource)?.action
                                    ?: CategoryCallAction.INHERIT
                            if (categoryAction == CategoryCallAction.ALLOW) {
                                // Spam the user lets ring: senior care can still say "Possible spam".
                                SeniorCareCallNotes.flagged(number)
                                result.suspicion?.let { showSuspicion(number, it, prefs) }
                                respondAllow(responseGate)
                                CodeDuringCallWarning.onCallAllowed(applicationScope, appContext, number, result.matchSource)
                                logPipelineDiagnostic(repository, number, result.screeningDiagnostics?.toWireValue())
                            } else {
                                respondBlock(
                                    callDetails = callDetails,
                                    responseGate = responseGate,
                                    number = number,
                                    reason = result.matchSource,
                                    confidence = result.confidence,
                                    ruleId = result.ruleId,
                                    pipelineDiagnostic = result.screeningDiagnostics?.toWireValue(),
                                    prefs = prefs,
                                    callerIdentity = callerIdentity,
                                    suspicion = result.suspicion,
                                )
                            }
                        } else {
                            handleAllowedResult(responseGate, appContext, repository, heuristics, number, result, prefs)
                        }
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (e: Exception) {
                        // Guarantee a response even on error — fail-open (allow call through).
                        try {
                            allowUnscreened(responseGate, callDetails, UncheckedCalls.Reason.FAILED)
                        } catch (_: Exception) {
                        }
                        // SQLite has already swapped a damaged database for an empty
                        // one by the time its error gets here. Make sure the user's
                        // own rows and the spam data come back, so the next call is
                        // screened against them.
                        if (AppDatabase.isCorruptionException(e)) {
                            CorruptionRescue.afterRebuild(appContext)
                        }
                    }
                }
                    ?: allowUnscreened(responseGate, callDetails, UncheckedCalls.Reason.TIMED_OUT)
            } catch (_: CancellationException) {
                // Even a service-scope cancellation must leave Telecom with an
                // explicit response; otherwise it waits until its hard timeout.
                withContext(NonCancellable) {
                    allowUnscreened(responseGate, callDetails)
                }
            }
        }
    }

    /**
     * A saved contact, when the contact whitelist is on. Cached inside
     * SpamHeuristics, so this stays cheap on the 5 s deadline.
     */
    private fun isKnownContact(
        appContext: android.content.Context,
        number: String,
        prefs: androidx.datastore.preferences.core.Preferences,
        heuristics: SpamHeuristics,
    ): Boolean {
        if (!(prefs[SpamRepository.KEY_CONTACT_WHITELIST] ?: true)) return false
        val selectedContactGroups =
            prefs[SpamRepository.KEY_SELECTED_CONTACT_GROUPS]
                ?.let(ContactGroupCatalog::preserveScope)
        return contactLookup?.invoke(appContext, number, selectedContactGroups)
            ?: heuristics.isInContacts(appContext, number, selectedContactGroups)
    }

    /**
     * What the network says about the caller. STIR/SHAKEN lives in the
     * pipeline as StirShakenChecker, so a MANUAL_WHITELIST or CONTACT_WHITELIST
     * entry can override it. This only forwards the verification status.
     */
    private fun callerIdentityOf(callDetails: Call.Details): CallerIdentity {
        val carrierExtras = StirShakenParser.readExtras(callDetails.extras)
        return CallerIdentity(
            verificationStatus = verificationStatusOf(callDetails),
            passport = carrierExtras.passport,
            dnoStatus = carrierExtras.dnoStatus,
            lineType = carrierExtras.lineType,
        )
    }

    private fun verificationStatusOf(callDetails: Call.Details): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return callDetails.callerNumberVerificationStatus
    }

    /** A contact rang whose caller ID failed the carrier's check: say it may not be them, after the call is let through. */
    private fun warnIfContactUnverified(
        appContext: android.content.Context,
        number: String,
        prefs: androidx.datastore.preferences.core.Preferences,
        verificationStatus: Int?,
    ) {
        val enabled = prefs[SpamRepository.KEY_CONTACT_VERIFY_WARNING] ?: true
        if (ContactVerificationWarning.shouldWarn(verificationStatus, enabled)) {
            applicationScope.launch(Dispatchers.IO) { ContactVerificationWarning.warn(appContext, number) }
        }
    }

    /** A call the checks let ring: its overlay, the response, then after-call feedback. */
    private suspend fun handleAllowedResult(
        responseGate: ScreeningResponseGate<CallResponse>,
        appContext: android.content.Context,
        repository: SpamRepository,
        heuristics: SpamHeuristics,
        number: String,
        result: SpamCheckResult,
        prefs: androidx.datastore.preferences.core.Preferences,
    ) {
        val repeatedUrgentAllow = result.matchSource == "repeated_urgent"
        val suppressFeedback = shouldSuppressAfterCallFeedback(result.matchSource)
        val suspicion = result.suspicion
        val identity = overlayIdentity(appContext, repository, heuristics, number, result)
        if (suspicion != null) {
            showSuspicion(number, suspicion, prefs, identity)
        } else {
            // Unknown non-contact caller — area-code-only caller ID overlay.
            // A number other users reported gets it even with no area code
            // to name, since the popup is where its label shows, and so does
            // a trusted caller the user gave a private name or a number a
            // caller label list names.
            val location =
                AreaCodeLookup.lookup(number, PhoneIdentityCanonicalizer.cachedFromContext(appContext).homeRegionIso)
                    ?: "".takeIf { heuristics().communityWatchReporterCount(appContext, number) >= SpamHeuristics.COMMUNITY_WATCH_MIN_REPORTERS }
            if (location != null || identity.isNotEmpty()) {
                try {
                    incomingOverlayLauncher(appContext, number, 0, location.orEmpty(), false, identity, hidesBlockButtons(prefs))
                } catch (_: Exception) {
                }
            }
        }
        // Before the response: the phone app can show the caller's name as soon as the call rings.
        CallerNameBlock.onCallLetThrough(number, result.matchSource, prefs)
        respondAllow(responseGate)
        CodeDuringCallWarning.onCallAllowed(applicationScope, appContext, number, result.matchSource)
        logPipelineDiagnostic(repository, number, result.screeningDiagnostics?.toWireValue())

        if (repeatedUrgentAllow) {
            // From the call's prefs snapshot: no store read on the way.
            NotificationHelper.notifyRepeatedUrgentAllowed(appContext, number, hideBlock = SeniorCareSettings.from(prefs).hidesBlockButtons)
        } else if (!suppressFeedback) {
            // After-call feedback notification, deferred. Must run on
            // appScope since the service is typically unbound by the
            // time 10 s has passed. Contact and allow-list status are
            // re-checked at post-time in case the user just added the caller.
            applicationScope.launch {
                try {
                    if (waitForFeedbackWindow(appContext) &&
                        !CallerNameBlock.hungUpOn(number) &&
                        !heuristics.isInContacts(
                            appContext,
                            number,
                            prefs[SpamRepository.KEY_SELECTED_CONTACT_GROUPS]
                                ?.let(ContactGroupCatalog::preserveScope),
                        ) &&
                        !isOnAllowList(repository, number)
                    ) {
                        NotificationHelper.notifyAfterCall(
                            appContext,
                            number,
                            repository.privateNameFor(number),
                            hideBlock = repository.seniorCare.first().hidesBlockButtons,
                        )
                    }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    Log.w(TAG, "After-call feedback failed", failure)
                }
            }
        }
    }

    /**
     * A saved contact rings through the fast path with no popup, since the
     * dialer names them. When the user also trusted that number and gave it a
     * question to ask (#53) or a photo (#60), the popup still shows those.
     * It runs after the response, so the call never waits on the lookup.
     */
    private fun showContactReminder(
        appContext: android.content.Context,
        repository: SpamRepository,
        number: String,
        prefs: androidx.datastore.preferences.core.Preferences,
    ) {
        applicationScope.launch {
            try {
                val entry = repository.trustedEntryFor(number) ?: return@launch
                val identity = CallerOverlayIdentity(reminder = entry.reminder, photo = entry.photoFile)
                if (identity.isNotEmpty()) {
                    incomingOverlayLauncher(appContext, number, 0, "", false, identity, hidesBlockButtons(prefs))
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.w(TAG, "Contact reminder lookup failed", failure)
            }
        }
    }

    /** Whether [number] is on the user's allow list now, in any spelling. */
    private suspend fun isOnAllowList(
        repository: SpamRepository,
        number: String,
    ): Boolean {
        val normalized = repository.normalizeNumber(number)
        return normalized.isNotBlank() && repository.lookupForms(normalized).any { repository.hasActiveWhitelistEntry(it) }
    }

    /**
     * Who the overlay names besides the number. A trusted entry's private name
     * comes with the check's result, so naming the caller costs no query. A
     * saved contact's name wins (see CallerDisplayName): the dialer already
     * shows it, so the private name stays off the overlay for a contact.
     */
    private suspend fun overlayIdentity(
        appContext: android.content.Context,
        repository: SpamRepository,
        heuristics: SpamHeuristics,
        number: String,
        result: SpamCheckResult,
    ): CallerOverlayIdentity {
        val trusted = result.matchSource in TRUSTED_MATCH_SOURCES
        val privateName =
            result.description
                .takeIf { trusted && it.isNotBlank() }
                ?.takeUnless { contactLookup?.invoke(appContext, number, null) ?: heuristics.isInContacts(appContext, number) }
        val label = callerLabelOf(repository, number)
        return CallerOverlayIdentity(
            name = privateName.orEmpty(),
            label = label?.let { CallerLabelText.shown(appContext, it) }.orEmpty(),
            listName = label?.listName.orEmpty(),
            // Sealed like the name; the overlay opens it off this path.
            reminder = result.trustedReminder.takeIf { trusted }.orEmpty(),
            photo = result.trustedPhoto.takeIf { trusted }.orEmpty(),
        )
    }

    /**
     * What an imported label list says about [number]. One indexed query,
     * but the call is waiting on it, so it gets a short budget and a failure
     * only costs the label.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun callerLabelOf(
        repository: SpamRepository,
        number: String,
    ): CallerLabelMatch? =
        try {
            withTimeoutOrNull(CALLER_LABEL_LOOKUP_MS) { repository.callerLabelFor(number) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Log.w(TAG, "Caller label lookup failed", failure)
            null
        }

    private fun handleOutgoingCall(callDetails: Call.Details) {
        applicationScope.launch {
            try {
                val repository = repository()
                val prefs = repository.readPrefsSnapshot()
                if (!(prefs[SpamRepository.KEY_OUTGOING_RISK_WARNING] ?: false)) return@launch
                // With the hold on, CallShieldRedirectionService already stopped this
                // call or let it through on purpose. A second warning would repeat it.
                if (outgoingHoldActive(prefs)) return@launch

                val warning =
                    OutgoingRiskPolicy.evaluate(
                        repository = repository,
                        rawNumber = callDetails.handle?.schemeSpecificPart.orEmpty(),
                    ) ?: return@launch
                outgoingWarningLauncher(applicationContext, warning)
            } catch (_: IOException) {
                // Optional warning only; outgoing calls must never be delayed or altered.
            } catch (_: RuntimeException) {
                // Room and overlay failures are best-effort and never affect the call.
            }
        }
    }

    private fun outgoingHoldActive(prefs: androidx.datastore.preferences.core.Preferences): Boolean =
        prefs[SpamRepository.KEY_OUTGOING_CALL_HOLD] == true &&
            CallShieldPermissions.hasCallRedirectionRole(getSystemService(RoleManager::class.java))

    private suspend fun respondBlock(
        callDetails: Call.Details,
        responseGate: ScreeningResponseGate<CallResponse>,
        number: String,
        reason: String,
        confidence: Int = 100,
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
        prefs: androidx.datastore.preferences.core.Preferences,
        callerIdentity: CallerIdentity? = null,
        suspicion: CallSuspicion? = null,
    ) {
        val repository = repository()
        val logTimestamp = System.currentTimeMillis()
        val logKey = blockedCallLogKey(callDetails, number, reason, confidence, logTimestamp)
        // The queue write waits behind any other database write, such as a sync
        // replacing the feed rows, and Telecom lets the call ring once its five
        // seconds pass. So the response waits only briefly for it, and a slow
        // write finishes after the response instead.
        val pendingLog =
            applicationScope.async {
                try {
                    repository.enqueuePendingBlockedCallLog(
                        idempotencyKey = logKey,
                        number = number,
                        isCall = true,
                        matchReason = reason,
                        confidence = confidence,
                        timestamp = logTimestamp,
                        ruleId = ruleId,
                        pipelineDiagnostic = pipelineDiagnostic,
                        origid = callerIdentity?.passport?.origid,
                        simLabel = simLabelOf(callDetails),
                    )
                    true
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    // The block decision is still more important than logging. If the
                    // queue write failed, the async fallback below makes a best effort.
                    false
                }
            }
        withTimeoutOrNull(PENDING_LOG_WAIT_MS) { pendingLog.await() }

        val categoryAction =
            CategoryCallPolicy.parseMatchSource(reason)?.action
                ?: CategoryCallAction.INHERIT
        val silenceWins = blockSilenceWins(prefs, confidence, categoryAction, reason)
        val answerHangUpEnabled = prefs[SpamRepository.KEY_ANSWER_HANG_UP] ?: false
        val answerAndHangUp =
            if (answerHangUpEnabled && !silenceWins) {
                try {
                    val permissionsGranted = hasAnswerHangUpPermissions()
                    shouldAnswerAndHangUp(
                        enabled = true,
                        silenceWins = false,
                        permissionsGranted = permissionsGranted,
                        busy = !permissionsGranted || isAnswerHangUpBusy(),
                        roaming = isRoaming(callDetails),
                    )
                } catch (_: RuntimeException) {
                    false
                }
            } else {
                false
            }
        val response =
            if (answerAndHangUp) {
                buildBlockResponse(
                    prefs = prefs,
                    confidence = confidence,
                    categoryAction = categoryAction,
                    silenceOnly = true,
                )
            } else {
                // Keep the existing response construction untouched for every setting-off path.
                buildBlockResponse(
                    prefs = prefs,
                    confidence = confidence,
                    categoryAction = categoryAction,
                    silenceOnly = reason == MeetingModeChecker.MATCH_SOURCE,
                )
            }
        if (answerAndHangUp) {
            AnswerHangUpController.configure(applicationContext)
            val armed =
                AnswerHangUpController.tryArm(
                    rawNumber = callDetails.handle?.schemeSpecificPart,
                    delaySeconds =
                        AnswerHangUpController.clampDelaySeconds(
                            prefs[SpamRepository.KEY_HANG_UP_DELAY_SECONDS],
                        ),
                    e164 = number,
                )
            if (armed && responseGate.hasResponded) {
                AnswerHangUpController.disarm()
            } else if (armed) {
                responseGate.respond(response)
            } else {
                respondRinging(
                    responseGate,
                    buildBlockResponse(
                        prefs = prefs,
                        confidence = confidence,
                        categoryAction = categoryAction,
                        silenceOnly = reason == MeetingModeChecker.MATCH_SOURCE,
                    ),
                    number,
                    reason,
                    suspicion,
                    prefs,
                )
            }
        } else {
            respondRinging(responseGate, response, number, reason, suspicion, prefs)
        }

        applicationScope.launch {
            try {
                if (pendingLog.await()) {
                    repository.flushPendingBlockedCallLogs()
                } else {
                    repository.logBlockedCall(
                        number = number,
                        isCall = true,
                        matchReason = reason,
                        confidence = confidence,
                        timestamp = logTimestamp,
                        logKey = logKey,
                        ruleId = ruleId,
                        pipelineDiagnostic = pipelineDiagnostic,
                        origid = callerIdentity?.passport?.origid,
                        simLabel = simLabelOf(callDetails),
                    )
                }
            } catch (_: Exception) {
                // A row that reached the queue survives process death, and a
                // worker retry picks it up. A death before the queue write lands,
                // or a failed fallback write, loses this log row (never the block).
            } finally {
                PendingBlockedCallLogWorker.schedule(applicationContext)
            }
            repository.awaitCallSim(logTimestamp, simLookupWaits)
        }
    }

    /** The SIM [callDetails] came in on, for a phone that says. Android itself leaves it out for screening apps. */
    private fun simLabelOf(callDetails: Call.Details): String? =
        try {
            callDetails.accountHandle?.let { account ->
                val sims = PhoneSubscriptionHelper.multiSimBadges(applicationContext)
                PhoneSubscriptionHelper.badgeForPhoneAccount(applicationContext, account.componentName, account.id, sims)
            }
        } catch (_: RuntimeException) {
            null
        }

    private suspend fun logPipelineDiagnostic(
        repository: SpamRepository,
        number: String,
        pipelineDiagnostic: String?,
    ) {
        if (pipelineDiagnostic.isNullOrBlank()) return
        try {
            repository.logScreeningDiagnostic(
                number = number,
                pipelineDiagnostic = pipelineDiagnostic,
            )
        } catch (_: Exception) {
            // Diagnostic logging must never delay or change the response.
        }
    }

    /**
     * Decision table for how a block is delivered to the telecom stack.
     *
     * Delivery priority, descending:
     *   1. A per-category BLOCK or SILENCE action overrides global delivery.
     *      ALLOW is handled before this response is built. Manual/emergency
     *      whitelists and explicit personal blocks are resolved before the
     *      category policy, so category choices cannot weaken those rules.
     *   2. `KEY_SILENT_VOICEMAIL` on → user asked for every inherited block to be
     *      silenced (no ring, lands in voicemail). Wins outright — the
     *      user preference is unambiguous.
     *   3. `KEY_AUTOMUTE_LOW_CONFIDENCE` on AND confidence < 60 → the
     *      detection layer isn't fully certain (heuristic at the
     *      threshold, ML below 60%, campaign-burst hit), so silence
     *      instead of hard-reject. Lets the user inspect the log entry
     *      later without the interruption. Numbers v1.7.0-onward lifted
     *      from adamff-dev/spam-call-blocker-app's "auto-mute" mode.
     *   4. Default → hard reject with setDisallowCall + setRejectCall.
     *      Both flags set for maximum compatibility across OEMs — some
     *      carriers ignore one but not the other.
     *
     * All three paths keep setSkipCallLog=false + setSkipNotification=false
     * so the block is still visible to the user.
     */
    private fun buildBlockResponse(
        prefs: androidx.datastore.preferences.core.Preferences,
        confidence: Int,
        categoryAction: CategoryCallAction,
        silenceOnly: Boolean,
    ): CallResponse {
        val silentVoicemail = prefs[SpamRepository.KEY_SILENT_VOICEMAIL] ?: false
        val autoMuteLowConf = prefs[SpamRepository.KEY_AUTOMUTE_LOW_CONFIDENCE] ?: false
        return if (shouldSilence(silentVoicemail, autoMuteLowConf, confidence, categoryAction, silenceOnly)) {
            CallResponse
                .Builder()
                .setSilenceCall(true)
                .setSkipCallLog(false)
                .setSkipNotification(false)
                .build()
        } else {
            rejectResponse(HardBlockStyle.fromStorageKey(prefs[SpamRepository.KEY_HARD_BLOCK_STYLE]))
        }
    }

    private fun hasAnswerHangUpPermissions(): Boolean =
        listOf(
            android.Manifest.permission.ANSWER_PHONE_CALLS,
            android.Manifest.permission.READ_PHONE_STATE,
            android.Manifest.permission.READ_CALL_LOG,
        ).all { permission ->
            checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }

    /**
     * Answering a call abroad can be charged, so a roaming line rejects instead.
     * Telecom hands screening apps a null account handle, so the call's own SIM
     * can't be read: on a dual-SIM phone any active SIM that roams counts, and
     * an unreadable state counts as roaming. Needs READ_PHONE_STATE, which
     * [hasAnswerHangUpPermissions] has already checked.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun isRoaming(callDetails: Call.Details): Boolean =
        try {
            val telephony = getSystemService(android.telephony.TelephonyManager::class.java) ?: return true
            val handle = callDetails.accountHandle
            val subscriptions =
                getSystemService(android.telephony.SubscriptionManager::class.java)
                    ?.activeSubscriptionInfoList
                    .orEmpty()
            when {
                handle != null -> (telephony.createForPhoneAccountHandle(handle) ?: telephony).isNetworkRoaming
                subscriptions.size < 2 -> telephony.isNetworkRoaming
                else -> subscriptions.any { telephony.createForSubscriptionId(it.subscriptionId).isNetworkRoaming }
            }
        } catch (_: SecurityException) {
            true
        }

    private fun isAnswerHangUpBusy(): Boolean =
        try {
            @Suppress("DEPRECATION")
            val callState = getSystemService(android.telephony.TelephonyManager::class.java)?.callState
            val audioMode = getSystemService(android.media.AudioManager::class.java)?.mode
            answerHangUpBusy(
                controllerBusy = AnswerHangUpController.isBusy(),
                handingOff = AnswerHangUpController.isHandingOff(),
                telephonyOffhook = callState == android.telephony.TelephonyManager.CALL_STATE_OFFHOOK,
                audioInCall =
                    audioMode == android.media.AudioManager.MODE_IN_CALL ||
                        audioMode == android.media.AudioManager.MODE_IN_COMMUNICATION,
            )
        } catch (_: SecurityException) {
            true
        }

    private fun handleDirectBootCall(
        callDetails: Call.Details,
        responseGate: ScreeningResponseGate<CallResponse>,
    ) {
        when (callDetails.callDirection) {
            Call.Details.DIRECTION_OUTGOING -> {
                return
            }

            Call.Details.DIRECTION_INCOMING -> {
                Unit
            }

            else -> {
                respondAllow(responseGate)
                return
            }
        }
        try {
            val snapshot = DirectBootScreeningStore.read(applicationContext)
            if (!snapshot.ready || !snapshot.blockCallsEnabled) {
                respondAllow(responseGate)
                return
            }

            val number =
                PhoneIdentityCanonicalizer
                    .cachedFromContext(applicationContext)
                    .canonicalizePhone(callDetails.handle?.schemeSpecificPart.orEmpty())
            // After 911 the operator may call back hidden. The user's own blocks still hold.
            val operatorMayCall =
                number.isBlank() &&
                    snapshot.emergencyCallbackMinutes > 0 &&
                    EmergencyCallMemory.isWithin(applicationContext, snapshot.emergencyCallbackMinutes, System.currentTimeMillis())
            val reason = if (operatorMayCall) null else snapshot.blockReason(number)
            if (reason == null) {
                respondAllow(responseGate)
                return
            }

            val response =
                if (snapshot.silentVoicemailEnabled) {
                    CallResponse
                        .Builder()
                        .setSilenceCall(true)
                        .setSkipCallLog(false)
                        .setSkipNotification(false)
                        .build()
                } else {
                    rejectResponse(snapshot.hardBlockStyle)
                }
            responseGate.respond(response)
            // The log is in the database, which opens with the first unlock.
            val blockedAt = System.currentTimeMillis()
            applicationScope.launch { LockedCallLog.save(applicationContext, number, reason.wireValue, blockedAt) }
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Direct-boot screening failed open", exception)
            respondAllow(responseGate)
        }
    }

    private fun repository(): SpamRepository = if (::repo.isInitialized) repo else repoProvider.get()

    private suspend fun waitForFeedbackWindow(context: android.content.Context): Boolean {
        delay(AFTER_CALL_FEEDBACK_DELAY_MS)
        if (context.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        val telecomState =
            try {
                context.getSystemService(android.telephony.TelephonyManager::class.java)
            } catch (_: RuntimeException) {
                null
            } ?: return true

        return withTimeoutOrNull(AFTER_CALL_MAX_WAIT_MS) {
            @Suppress("DEPRECATION")
            while (shouldPostFeedbackForCallState(canReadPhoneState = true, callState = telecomState.callState).not()) {
                delay(AFTER_CALL_STATE_POLL_MS)
            }
            true
        } ?: false
    }

    private fun spamChecker(): CheckSpamUseCase = if (::checkSpam.isInitialized) checkSpam else checkSpamProvider.get()

    private fun heuristics(): SpamHeuristics = if (::spamHeuristics.isInitialized) spamHeuristics else spamHeuristicsProvider.get()

    companion object {
        private const val TAG = "CallShieldScreening"

        /** Shared by every instance, since a second ask can arrive on a new binding. Tests start with a fresh one. */
        internal var repeats = RepeatedScreening<CallScreeningService.CallResponse>()

        /** Allows that come from the user's trusted list, whose result carries the private name. */
        private val TRUSTED_MATCH_SOURCES = setOf("manual_whitelist", "emergency_contact")

        /** How long a ringing call waits for its caller label before the overlay goes up without one. */
        private const val CALLER_LABEL_LOOKUP_MS = 300L
        private const val SCREENING_TIMEOUT_MS = 4_500L

        /** An uncontended queue write takes a few milliseconds. */
        private const val PENDING_LOG_WAIT_MS = 250L
        private const val AFTER_CALL_FEEDBACK_DELAY_MS = 10_000L
        private const val AFTER_CALL_STATE_POLL_MS = 1_000L
        private const val AFTER_CALL_MAX_WAIT_MS = 4L * 60L * 60L * 1000L

        internal fun shouldPostFeedbackForCallState(
            canReadPhoneState: Boolean,
            callState: Int,
        ): Boolean =
            !canReadPhoneState ||
                callState == android.telephony.TelephonyManager.CALL_STATE_IDLE

        // Blocks at or above this confidence are always hard-rejected even
        // with auto-mute on — a database hit, user blocklist, STIR fail, or
        // high-scoring heuristic is certain enough that the user shouldn't
        // have to fish it out of voicemail.
        internal const val AUTO_MUTE_CONFIDENCE_THRESHOLD = 60

        /**
         * Pure decision: should a block arrive as a silent voicemail
         * drop (true) or as a hard reject (false)?
         *
         * - `silenceOnly` (meeting mode) is always a silence: that verdict says
         *   nothing against the caller, it only asks for quiet.
         * - `silentVoicemailEnabled` wins unconditionally when on.
         * - A category SILENCE or BLOCK action overrides the global delivery
         *   mode. Category ALLOW is handled before a block response is built.
         * - Otherwise, `autoMuteLowConfidenceEnabled` silences only blocks
         *   with `confidence < AUTO_MUTE_CONFIDENCE_THRESHOLD`.
         * - Default is hard reject.
         *
         * Kept as a companion function so unit tests can cover every
         * combination without standing up a CallScreeningService (which
         * requires a bound telecom context and an Android runtime).
         */
        internal fun shouldSilence(
            silentVoicemailEnabled: Boolean,
            autoMuteLowConfidenceEnabled: Boolean,
            confidence: Int,
            categoryAction: CategoryCallAction = CategoryCallAction.INHERIT,
            silenceOnly: Boolean = false,
        ): Boolean =
            silenceOnly ||
                when (categoryAction) {
                    CategoryCallAction.SILENCE -> {
                        true
                    }

                    CategoryCallAction.BLOCK -> {
                        false
                    }

                    CategoryCallAction.INHERIT,
                    CategoryCallAction.ALLOW,
                    -> {
                        silentVoicemailEnabled ||
                            (autoMuteLowConfidenceEnabled && confidence < AUTO_MUTE_CONFIDENCE_THRESHOLD)
                    }
                }

        /**
         * Whether a block is delivered as a silence rather than a reject, with
         * the same inputs [buildBlockResponse] uses. A verdict that only ever
         * silences (meeting mode) counts too: that caller may be wanted, so it
         * is never answered and hung up.
         */
        internal fun blockSilenceWins(
            prefs: androidx.datastore.preferences.core.Preferences,
            confidence: Int,
            categoryAction: CategoryCallAction,
            reason: String,
        ): Boolean =
            shouldSilence(
                silentVoicemailEnabled = prefs[SpamRepository.KEY_SILENT_VOICEMAIL] ?: false,
                autoMuteLowConfidenceEnabled = prefs[SpamRepository.KEY_AUTOMUTE_LOW_CONFIDENCE] ?: false,
                confidence = confidence,
                categoryAction = categoryAction,
                silenceOnly = reason == MeetingModeChecker.MATCH_SOURCE,
            )

        /**
         * The reject a hard block sends. Every style keeps the call in the
         * call log. QUIET drops the system's missed-call alert, and MISSED
         * asks Android to log the call as missed where API 37.2 allows it
         * and falls back to a plain reject below that.
         */
        internal fun rejectResponse(style: HardBlockStyle): CallScreeningService.CallResponse {
            val builder =
                CallScreeningService.CallResponse
                    .Builder()
                    .setDisallowCall(true)
                    .setRejectCall(true)
                    .setSkipCallLog(false)
                    .setSkipNotification(style == HardBlockStyle.QUIET)
            // Same check as canRejectAsMissed, written out so lint sees the guard.
            if (style == HardBlockStyle.MISSED &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
                Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2
            ) {
                builder.setRejectedAsMissed(true)
            }
            return builder.build()
        }

        /** `setRejectedAsMissed` arrived in API 37.2, a minor release SDK_INT alone can't tell apart. */
        internal fun canRejectAsMissed(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
                Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2

        internal fun shouldAnswerAndHangUp(
            enabled: Boolean,
            silenceWins: Boolean,
            permissionsGranted: Boolean,
            busy: Boolean,
            roaming: Boolean,
        ): Boolean = enabled && !silenceWins && permissionsGranted && !busy && !roaming

        /**
         * Whether the phone is on a call that answering this one would disturb. Right after
         * answer and hang up ended its own spam call for this one, the phone can still read
         * as on that call while it disconnects, and that call doesn't count.
         */
        internal fun answerHangUpBusy(
            controllerBusy: Boolean,
            handingOff: Boolean,
            telephonyOffhook: Boolean,
            audioInCall: Boolean,
        ): Boolean = controllerBusy || (!handingOff && (telephonyOffhook || audioInCall))

        /**
         * No "Was this call spam?" prompt after a call the user already
         * vouched for: a number on their allow list (permanent, temporary or
         * an emergency contact), or a callback to an emergency number.
         * Unknown callers who got through still get it.
         */
        fun shouldSuppressAfterCallFeedback(matchSource: String): Boolean = matchSource in NO_FEEDBACK_MATCH_SOURCES

        private val NO_FEEDBACK_MATCH_SOURCES = setOf("emergency_callback", "manual_whitelist", "emergency_contact", "temporary_allow")
    }

    /**
     * Names one call across repeated asks: when it was created and who's calling.
     * Null for an outgoing call, which never gets a response, and for a call
     * without a creation time, which can't be told apart from the next one.
     */
    private fun repeatKey(callDetails: Call.Details): String? =
        callDetails.creationTimeMillis
            .takeIf { it > 0 && callDetails.callDirection != Call.Details.DIRECTION_OUTGOING }
            ?.let { "$it|${callDetails.handle}" }

    private fun blockedCallLogKey(
        callDetails: Call.Details,
        number: String,
        reason: String,
        confidence: Int,
        fallbackTimestamp: Long,
    ): String {
        val callTimestamp = callDetails.creationTimeMillis.takeIf { it > 0 } ?: fallbackTimestamp
        val caller = number.ifBlank { "hidden" }
        return "call:$callTimestamp:$caller:$reason:$confidence"
    }

    /**
     * Sends a block [response]. A silenced call still reaches the phone and can
     * be answered, so it's watched for one-time codes like an allowed one, and
     * gets the [suspicion] warning. A rejected call never rings, so it gets no
     * overlay, and one still up for the same caller is taken back.
     */
    private fun respondRinging(
        responseGate: ScreeningResponseGate<CallResponse>,
        response: CallResponse,
        number: String,
        reason: String,
        suspicion: CallSuspicion?,
        prefs: androidx.datastore.preferences.core.Preferences,
    ) {
        val unanswered = !responseGate.hasResponded
        responseGate.respond(response)
        if (unanswered && response.silenceCall) {
            // Senior care stays quiet on a call CallShield silenced.
            SeniorCareCallNotes.silenced(number)
            CodeDuringCallWarning.onCallAllowed(applicationScope, applicationContext, number, reason)
        }
        if (unanswered && response.disallowCall) {
            try {
                incomingOverlayWithdrawer(applicationContext, number)
            } catch (_: Exception) {
            }
        } else if (unanswered && suspicion != null) {
            showSuspicion(number, suspicion, prefs)
        }
    }

    /** Shows the "Possible spam" overlay for a call screening let ring. */
    private fun showSuspicion(
        number: String,
        suspicion: CallSuspicion,
        prefs: androidx.datastore.preferences.core.Preferences,
        identity: CallerOverlayIdentity = CallerOverlayIdentity.NONE,
    ) {
        SeniorCareCallNotes.flagged(number)
        try {
            incomingOverlayLauncher(
                applicationContext,
                number,
                suspicion.score,
                suspicion.reason,
                prefs[SpamRepository.KEY_LIVE_CALLER_ENRICHMENT] ?: false,
                identity,
                hidesBlockButtons(prefs),
            )
        } catch (_: Exception) {
            // The overlay is best effort.
        }
    }

    /** Senior care's Hide block buttons, from the call's prefs snapshot: no store read on the way. */
    private fun hidesBlockButtons(prefs: androidx.datastore.preferences.core.Preferences): Boolean = SeniorCareSettings.from(prefs).hidesBlockButtons

    /**
     * Lets a call ring that the checks never looked at: blocking is off, the
     * direction is unknown, or screening failed or ran out of time. It's
     * watched for one-time codes unless the user trusts the number. With
     * [unchecked], a check was due, so Home counts the call.
     */
    private fun allowUnscreened(
        responseGate: ScreeningResponseGate<CallResponse>,
        callDetails: Call.Details,
        unchecked: UncheckedCalls.Reason? = null,
    ) {
        val unanswered = !responseGate.hasResponded
        respondAllow(responseGate)
        if (!unanswered) return
        if (unchecked != null) {
            val number = callDetails.handle?.schemeSpecificPart.orEmpty()
            applicationScope.launch(Dispatchers.IO) {
                try {
                    UncheckedCalls.note(applicationContext, number, unchecked)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't note an unchecked call", e)
                }
            }
        }
        try {
            val number =
                PhoneIdentityCanonicalizer
                    .cachedFromContext(applicationContext)
                    .canonicalizePhone(callDetails.handle?.schemeSpecificPart.orEmpty())
            CodeDuringCallWarning.onCallAllowed(
                applicationScope,
                applicationContext,
                number,
                CodeDuringCallWarning.UNSCREENED,
                isTrusted = { CodeDuringCallWarning.allowListed(::repository, it) },
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't watch an unscreened call for codes", e)
        }
    }

    private fun respondAllow(responseGate: ScreeningResponseGate<CallResponse>) {
        // Before the response: Telecom unbinds this service once it has it.
        if (!responseGate.hasResponded) SeniorCare.holdSoundForRing(applicationContext)
        val response =
            CallResponse
                .Builder()
                .setDisallowCall(false)
                .setRejectCall(false)
                .build()
        responseGate.respond(response)
    }
}
