package com.sysadmindoc.callshield.data.checker

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.data.NumberingPlan
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.SenderProvenance
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryImpl
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.CallSuspicion
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.ScreeningDiagnostics
import kotlinx.coroutines.CancellationException

/**
 * Priority-sorted detection pipeline.
 *
 * Every detection layer — whitelist, contacts, GitHub DB, prefix, wildcard,
 * ML scorer, heuristics, campaign burst, push-alert bridge, time block, etc. —
 * implements [IChecker] and returns a [BlockResult] if it has an opinion, or
 * `null` to pass the decision to the next checker.
 *
 * The pipeline sorts checkers by [priority] descending, runs them in order,
 * and returns the first non-null result (see [CheckerPipeline.run]). A
 * terminal catch-all at `Int.MIN_VALUE` guarantees every call terminates.
 *
 * Inspired by SpamBlocker's `IChecker` architecture (github.com/aj3423/SpamBlocker)
 * — the cleanest pattern we found in the OSS landscape for keeping detection
 * logic modular, testable, and extensible.
 *
 * ## Hot-path contract
 *
 * [check] runs inside the CallScreeningService 5-second budget.
 * Implementations MUST:
 *   - Read from [CheckContext.prefs] (a pre-loaded snapshot), never
 *     re-open `DataStore.data.first()`.
 *   - Use [CheckContext.timeLeftMillis] to skip or shortcut work when time is tight.
 *   - Not block on network calls unless racing with a budget (see Race.kt).
 */
interface IChecker {
    /**
     * Higher runs first. Keep a stable numeric ladder so adding a new
     * checker between two existing priorities is a one-line change.
     */
    val priority: Int

    /**
     * A short, stable identifier used in logs and in [BlockResult.matchSource]
     * when the checker produces a block. Must be snake_case ASCII — it is
     * persisted in the blocked-call log.
     */
    val name: String

    /**
     * True for a layer that judges a caller by itself, from downloaded data,
     * a score, a pattern or a region. The pipeline skips those for a number
     * whose series has to ring past them ([CheckContext.ringsPastAutomatic]).
     * A block the person chose, quiet hours and contacts-only mode aren't.
     */
    val isAutomatic: Boolean get() = false

    /**
     * Optional gate — returning `false` causes the pipeline to skip this
     * checker without invoking [check]. Used for settings toggles and
     * schedule/SIM-slot gating (see future HashWildcardChecker.isEnabled).
     *
     * Default: always enabled.
     */
    suspend fun isEnabled(ctx: CheckContext): Boolean = true

    /**
     * Run the detection layer. Return:
     *   - [BlockResult.block] → the call/SMS is spam, stop the pipeline.
     *   - [BlockResult.allow] → the call/SMS is trusted, stop the pipeline
     *     (e.g. whitelist, contacts, recently-dialed, push-alert).
     *   - `null` → no opinion, continue.
     */
    suspend fun check(ctx: CheckContext): BlockResult?
}

/**
 * Per-call context. Built once per incoming call/SMS and passed through the
 * entire pipeline so checkers share a consistent view of prefs, timing, and
 * derived values instead of each fetching its own.
 *
 * Construction is cheap; do it on every incoming call.
 */
data class CheckContext(
    val appContext: Context,
    /** The digit-only, `+`-prefixed normalized number. Never blank. */
    val number: String,
    /** SMS message body, null for calls. */
    val smsBody: String? = null,
    /**
     * When `false`, checkers must not record campaign state, pop overlays,
     * or mutate any "this is a live call" telemetry — the call happened in
     * the past and is being re-scored by [com.sysadmindoc.callshield.service.CallLogScanner]
     * or [com.sysadmindoc.callshield.service.SmsInboxScanner].
     */
    val realtimeCall: Boolean,
    /** Pre-loaded DataStore snapshot — share across all checkers. */
    val prefs: Preferences,
    /**
     * STIR/SHAKEN carrier verification status when available
     * ([android.telecom.Connection.VERIFICATION_STATUS_FAILED] etc).
     * `null` when the caller can't supply one — historical scans, SMS, or
     * pre-Android-11 devices. Consumed by [StirShakenChecker]; every other
     * checker ignores this field.
     */
    val verificationStatus: Int? = null,
    /**
     * Carrier-presented caller name (CNAP), when Telecom exposes it with an
     * allowed presentation. This is deliberately not a contacts-derived name.
     */
    val callerName: String? = null,
    /** Optional parsed carrier identity metadata and calibrated DNO/line-type signals. */
    val callerIdentity: CallerIdentity? = null,
    /**
     * Millisecond clock for budget accounting. Production uses the monotonic
     * [android.os.SystemClock.elapsedRealtime]: the wall clock can step (NTP
     * correction, manual/carrier time change) mid-call, which would either
     * abort the pipeline early (fail-open, weaker layers skipped) or overrun
     * the real Android 5-second deadline. Injectable for deterministic tests.
     */
    val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** Entry timestamp (from [clock]) for budget accounting. */
    val startTimeMillis: Long = clock(),
    /**
     * When an SMS sender was explicitly allowed by the user (manual whitelist,
     * emergency contact, contact whitelist, temporary allow) in the shared
     * chain, that allow's matchSource is carried into the SMS extension chain
     * so behavioral SMS checkers (burst, content) yield to the user's intent.
     * `null` for calls and for SMS with no user-intent allow. Explicit keyword
     * rules still inspect these senders — only statistical checks yield.
     */
    val trustedAllowSource: String? = null,
    /**
     * True only when the user previously sent an SMS to this sender. The
     * shared heuristic checker suppresses message-content scoring for this
     * relationship so the later, globally ordered SMS trust rule can decide.
     */
    val smsContextTrusted: Boolean = false,
    /**
     * True for a live SMS that is the first text from a full phone number the
     * user has never texted and has no earlier message from. Only the reply
     * bait rule in [com.sysadmindoc.callshield.data.SmsContentAnalyzer] reads it.
     */
    val smsFirstContact: Boolean = false,
    /** Region-scoped sender-ID/numbering evidence for SMS only. */
    val senderProvenance: SenderProvenance? = null,
    /**
     * Other spellings the same line may be stored under: the +1 and national
     * forms of a NANP number libphonenumber rejects (see
     * [com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer.equivalentForms]).
     */
    val alternateForms: List<String> = emptyList(),
    /** The phone's home region, which decides how a bare number reads ([NumberingPlan.from]). */
    val homeRegionIso: String? = null,
    /** The SIM subscription a live text arrived on, when the broadcast named one. Null for calls and rescans. */
    val subscriptionId: Int? = null,
    /** The countries of the phone's other SIMs, home as well for the rules that go by country. */
    val otherSimRegions: List<String> = emptyList(),
) {
    /** Shared plan classification for NANP-only checkers in this evaluation. */
    val numberingPlan: NumberingPlan = NumberingPlan.from(number, homeRegionIso)

    /** The number is in a series no automatic layer may stop ([RegulatoryPrefix.ringsPastAutomatic]). */
    val ringsPastAutomatic: Boolean by lazy {
        RegulatoryPrefix.ringsPastAutomatic(prefs, number, isCall = smsBody == null) { listOf(homeRegionIso) + otherSimRegions } != null
    }

    /**
     * Set by [HeuristicChecker] when a live call scores too low to block. A
     * later checker can still block the call, so the screening service shows
     * it only once the call is going to ring.
     */
    var suspicion: CallSuspicion? = null

    /**
     * Forms to try when matching stored numbers exactly, canonical first.
     * Allow and block lookups both use it, so a number saved in any form
     * is recognized the same way on both sides.
     */
    val lookupForms: List<String>
        get() = listOf(number) + alternateForms

    /**
     * Milliseconds remaining before the 5-second Android CallScreeningService
     * deadline. Effective budget is 4500 ms — 500 ms buffer for the response
     * to actually arrive at the telecom stack.
     *
     * Checkers that do network I/O MUST compare against this and skip when
     * `timeLeftMillis() <= 0`.
     */
    fun timeLeftMillis(budgetMs: Long = 4500L): Long {
        val elapsed = clock() - startTimeMillis
        return (budgetMs - elapsed).coerceAtLeast(0)
    }
}

/**
 * The outcome of a checker.
 *
 * A checker returns `null` to pass, or constructs a [BlockResult] via
 * [block] or [allow]. The two factories match the two ways a checker can
 * stop the pipeline early.
 */
data class BlockResult(
    val shouldBlock: Boolean,
    /** Stable identifier of the layer that decided. Matches [IChecker.name]. */
    val matchSource: String,
    /** Coarse type ("robocall", "sms_spam", "spoofed", "manual_whitelist"…). */
    val type: String = "",
    /** Human-readable reason, shown in the block log and detail screen. */
    val description: String = "",
    /** 0-100; unused for allow results. */
    val confidence: Int = 100,
    /** Stable persisted reason; [matchSource] remains the live checker identifier. */
    val reasonCode: BlockReasonCode = BlockReasonCode.fromMatchSource(matchSource),
    /** User-authored rule/row id when the deciding checker has one. */
    val ruleId: Long? = null,
    /**
     * Raw signal tokens behind a scored block ("neighbor_spoof", "toll_free"…).
     * [description] is display text in the app language, so code that
     * classifies a result reads these instead.
     */
    val signals: List<String> = emptyList(),
    /**
     * A trusted entry's reminder question, still sealed, and its photo file
     * name, so the call popup can show them without a second lookup inside
     * the screening deadline. Empty for every other result.
     */
    val trustedReminder: String = "",
    val trustedPhoto: String = "",
) {
    companion object {
        fun block(
            matchSource: String,
            type: String = "",
            description: String = "",
            confidence: Int = 100,
            ruleId: Long? = null,
            signals: List<String> = emptyList(),
        ) = BlockResult(true, matchSource, type, description, confidence, BlockReasonCode.fromMatchSource(matchSource), ruleId, signals)

        fun allow(
            matchSource: String,
            type: String = "",
            description: String = "",
            confidence: Int = 100,
            ruleId: Long? = null,
        ) = BlockResult(false, matchSource, type, description, confidence, BlockReasonCode.fromMatchSource(matchSource), ruleId)
    }
}

/**
 * A stable priority ladder. Higher runs first. Leave headroom between
 * numbers so new checkers can be inserted without renumbering.
 *
 * Keeping the ladder in a single object (rather than scattering magic
 * numbers across 11 files) prevents accidental reordering and makes the
 * full detection order reviewable at a glance.
 */
object CheckerPriority {
    // ── Safety floors — nothing below may block these decisions ────────
    const val EMERGENCY_FLOOR = 11_000 // recognized emergency / PSAP codes
    const val OTP_FLOOR = 10_900 // bounded verification-code messages
    const val EMERGENCY_FLOOR_MATCH_SOURCE = "emergency_floor"
    const val OTP_FLOOR_MATCH_SOURCE = "otp_floor"

    fun isSafetyFloor(matchSource: String): Boolean = matchSource == EMERGENCY_FLOOR_MATCH_SOURCE || matchSource == OTP_FLOOR_MATCH_SOURCE

    // ── Top-priority allows — can override every block below ─────────
    const val MANUAL_WHITELIST = 10_000 // user-added entries; emergency contacts
    const val CONTACT_WHITELIST = 9_000 // device contacts lookup

    // ── Carrier-signed block verdict — attestation C verified-fail.
    // MUST sit under the explicit-allow tier above (CONTACT_WHITELIST,
    // MANUAL_WHITELIST), otherwise a whitelisted emergency contact on a
    // non-STIR carrier is hard-rejected (v1.6.0 bug).
    const val CONTACTS_ONLY = 8_800 // contacts-only mode — block all non-contacts
    const val STIR_SHAKEN = 8_500

    // ── Explicit blocks — must NOT be overridden by recently-dialed ──
    // or push-alert. If the user intentionally blocked or wildcarded
    // this number, that intent is authoritative.
    const val USER_BLOCKLIST = 7_000 // personal exact blocks, permanent or active temporary
    const val SYSTEM_BLOCK_LIST = 6_900 // reserved for A4 — BlockedNumberContract
    const val WILDCARD_RULE = 5_500
    const val HASH_WILDCARD_RULE = 5_400 // reserved for A5 — length-locked # patterns

    // ── Conditional allows — trust signals that sit UNDER explicit
    // user blocks but ABOVE weaker detection layers.
    //
    // TEMPORARY_ALLOW sits above PREFIX_MATCH because spam_prefixes has no
    // user-facing creation path — it is purely downloaded reputation data
    // ("Block area code" creates a WildcardRule instead), and the shipped
    // feed includes whole country codes. "Allow temporarily" from the
    // Blocked Log is exactly the recovery action for a relative calling
    // from a prefix-blocked country; below PREFIX it silently did nothing.
    // User wildcard/hash rules still beat it (explicit user intent wins).
    //
    // STIR_SHAKEN_TRUSTED: a carrier-signed PASSED attestation is a strong
    // trust signal, but the user's explicit blocklist / wildcard rules AND
    // the categorical prefix feed are authoritative and MUST win against it
    // (SIM-box fraud can carry A-attestation). It beats every statistical
    // layer below, but an exact downloaded row only when that row's evidence,
    // community reports included, is older than a year and the number isn't
    // trending (StirShakenTrustChecker.decidePure).
    // Paired with STIR_SHAKEN (block side) above.
    // EXPECTING_CALL: the user said a call from an unknown number is coming.
    // It sits under their blocklist, system list and wildcard rules and under a
    // failed STIR/SHAKEN check, which still block; contacts-only mode stands
    // aside for it (ContactsOnlyChecker), and it beats everything downloaded or
    // statistical below.
    const val EXPECTING_CALL = 5_360
    const val TEMPORARY_ALLOW = 5_350 // one-off false-positive recovery
    const val PREFIX_MATCH = 5_320 // downloaded prefix reputation rows (country/NPA ranges)
    const val REGULATORY_PREFIX = 5_310 // opt-in country telemarketing prefix blocks
    const val STIR_SHAKEN_TRUSTED = 5_300
    const val GITHUB_DATABASE = 5_200 // downloaded exact reputation rows
    const val DB_PREFIX_EXPANSION = 5_150 // auto-block last-2-digit siblings of DB entries
    const val RECENTLY_DIALED = 5_000 // user just called this number
    const val EMERGENCY_CALLBACK = 4_980 // callback grace after local emergency call
    const val ANSWERED_CALLER = 4_950 // user has answered this number repeatedly
    const val REPEATED_URGENT = 4_900 // same number called 2+ times in 5 min
    const val CALLER_NAME_TRUST = 4_850 // carrier-presented name matches a user trust pattern
    const val PUSH_ALERT_BRIDGE = 4_700 // reserved for A3 — notification-bridged allow
    const val SMS_BURST = 4_650 // repeated unknown SMS sender/prefix in short window
    const val CAMPAIGN_RECORDER = 4_500 // side-effect only (records bounded local evidence)

    // ── Weaker blocks (statistical / heuristic / temporal) ───────────
    const val INTERNATIONAL_BLOCK = 4_310 // opt-in block of calls from other countries, under the same allows as the region rules
    const val REGION_BLOCK = 4_300 // opt-in block outside user-selected NANP regions
    const val TIME_BLOCK = 4_000
    const val FREQUENCY_ESCALATION = 3_500
    const val HEURISTIC = 3_000
    const val CAMPAIGN_BURST = 2_500
    const val CALLER_NAME_BLOCK = 2_250 // late CNAP-name block; every explicit and behavioral allow wins
    const val ML_SCORER = 2_000

    // ── Last word for calls that would otherwise ring ────────────────
    // Meeting mode silences (never rejects) a non-contact call during a
    // meeting. Below every trusted caller's allow and every spam layer: spam
    // keeps its real verdict and a trusted caller is never held back.
    const val MEETING_MODE = 1_500

    // Names a protected series (India 1600, 1601 and 140) once nothing the
    // person chose has stopped the call. It can sit this low because the
    // pipeline skips every automatic layer for such a number, so only their
    // own rules, quiet hours, contacts-only and meeting mode come before it.
    const val REGULATORY_ALLOW = 1_400

    // ── SMS-only extension chain ─────────────────────────────────────
    // These run in a separate pipeline (`smsExtensions`) after the shared
    // chain passes, so they never compete with the call ladder at runtime.
    // They keep their own explicit constants — rather than borrowing
    // call-ladder values by arithmetic (e.g. `WILDCARD_RULE - 100`) — so a
    // future renumber of the call ladder cannot silently reorder SMS checks.
    // Values are chosen to preserve the historical relative ordering:
    // keyword block → trusted-sender allow → content analysis.
    const val SMS_KEYWORD = 5_400 // keyword rule block
    const val SMS_CARRIER_LABEL = 4_750 // the carrier renamed the sender to its scam label
    const val SMS_CONTEXT_TRUST = 4_700 // trusted-sender allow (notification/context)
    const val SMS_CONTENT = 1_900 // content heuristic analysis

    // ── Catch-all ─────────────────────────────────────────────────────
    const val PASS_BY_DEFAULT = Int.MIN_VALUE
}

/**
 * Run a set of checkers priority-descending, return the first non-null
 * result. If every checker passes, returns `null` — callers map `null` to
 * their own "not spam" default.
 *
 * The pipeline does NOT sort on every run — callers should pass an
 * already-sorted list (see [SpamCheckers.sorted]) to keep the hot path fast.
 */
object CheckerPipeline {
    /**
     * Compatibility API for callers that only need the winning verdict.
     * Production screening uses [runWithDiagnostics] so partial evaluation is
     * retained without changing the existing checker test contract.
     */
    suspend fun run(
        sortedCheckers: List<IChecker>,
        ctx: CheckContext,
    ): BlockResult? = runWithDiagnostics(sortedCheckers, ctx).result

    suspend fun runWithDiagnostics(
        sortedCheckers: List<IChecker>,
        ctx: CheckContext,
    ): PipelineRunResult {
        val failedCheckers = mutableListOf<String>()
        for ((index, checker) in sortedCheckers.withIndex()) {
            if (ctx.timeLeftMillis() <= 0L) {
                return PipelineRunResult(
                    result = null,
                    diagnostics =
                        ScreeningDiagnostics(
                            budgetExhausted = true,
                            cutoffChecker = checker.name,
                            unevaluatedCheckers = sortedCheckers.drop(index).map(IChecker::name),
                            failedCheckers = failedCheckers.toList(),
                        ),
                )
            }
            if (checker.isAutomatic && ctx.ringsPastAutomatic) continue
            val enabled =
                try {
                    checker.isEnabled(ctx)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    Log.w("CheckerPipeline", "Checker ${checker.name} enablement failed", failure)
                    failedCheckers += checker.name
                    false
                }
            if (!enabled) continue
            val result =
                try {
                    checker.check(ctx)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    Log.w("CheckerPipeline", "Checker ${checker.name} failed", failure)
                    failedCheckers += checker.name
                    null
                }
            if (result != null) {
                return PipelineRunResult(
                    result = result,
                    diagnostics = ScreeningDiagnostics(failedCheckers = failedCheckers.toList()).takeIf { it.hasIssues },
                )
            }
        }
        return PipelineRunResult(
            result = null,
            diagnostics = ScreeningDiagnostics(failedCheckers = failedCheckers.toList()).takeIf { it.hasIssues },
        )
    }

    /**
     * Diagnostic mode: run ALL checkers and collect every non-null result
     * instead of short-circuiting on the first. Used by the lookup screen
     * rule tester, never on the hot screening path.
     */
    suspend fun traceAll(
        sortedCheckers: List<IChecker>,
        ctx: CheckContext,
    ): PipelineTrace {
        val entries = mutableListOf<PipelineTraceEntry>()
        for (checker in sortedCheckers) {
            val enabled =
                try {
                    checker.isEnabled(ctx)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    Log.w("CheckerPipeline", "Checker ${checker.name} enablement failed during trace", failure)
                    entries.add(PipelineTraceEntry(checker.name, checker.priority, PipelineTraceVerdict.ERROR))
                    continue
                }
            if (!enabled) {
                entries.add(PipelineTraceEntry(checker.name, checker.priority, PipelineTraceVerdict.DISABLED))
                continue
            }
            if (checker.isAutomatic && ctx.ringsPastAutomatic) {
                entries.add(PipelineTraceEntry(checker.name, checker.priority, PipelineTraceVerdict.PASS))
                continue
            }
            var failed = false
            val result =
                try {
                    checker.check(ctx)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    Log.w("CheckerPipeline", "Checker ${checker.name} failed during trace", failure)
                    entries.add(PipelineTraceEntry(checker.name, checker.priority, PipelineTraceVerdict.ERROR))
                    failed = true
                    null
                }
            if (failed) continue
            if (result == null) {
                entries.add(PipelineTraceEntry(checker.name, checker.priority, PipelineTraceVerdict.PASS))
            } else if (result.shouldBlock) {
                entries.add(PipelineTraceEntry(checker.name, checker.priority, PipelineTraceVerdict.BLOCK, result))
            } else {
                entries.add(PipelineTraceEntry(checker.name, checker.priority, PipelineTraceVerdict.ALLOW, result))
            }
        }
        val blocks = entries.filter { it.verdict == PipelineTraceVerdict.BLOCK }
        val allows = entries.filter { it.verdict == PipelineTraceVerdict.ALLOW }
        return PipelineTrace(entries, hasConflict = blocks.isNotEmpty() && allows.isNotEmpty())
    }
}

data class PipelineRunResult(
    val result: BlockResult?,
    val diagnostics: ScreeningDiagnostics? = null,
)

enum class PipelineTraceVerdict { BLOCK, ALLOW, PASS, DISABLED, ERROR }

data class PipelineTraceEntry(
    val checkerName: String,
    val priority: Int,
    val verdict: PipelineTraceVerdict,
    val result: BlockResult? = null,
)

data class PipelineTrace(
    val entries: List<PipelineTraceEntry>,
    val hasConflict: Boolean,
)

/**
 * Factory for the canonical checker set plus SMS-only extensions.
 *
 * Held as a lazy-initialized list on [SpamRepositoryImpl] so we build the
 * pipeline once per process, not per call.
 */
object SpamCheckers {
    /** Call + SMS shared detection chain. */
    fun buildCallChain(
        repo: SpamRepositoryImpl,
        appContext: Context,
        dependencies: CheckerDependencies = CheckerDependencies(),
    ): List<IChecker> =
        buildList {
            add(EmergencyNumberFloorChecker())
            add(VerificationMessageFloorChecker(dependencies.smsContentAnalyzer))
            add(WhitelistChecker(repo))
            add(ContactWhitelistChecker(appContext, dependencies.spamHeuristics, hasOwnBlock = repo::hasOwnBlockCachedInternal))
            add(ContactsOnlyChecker(appContext, dependencies.spamHeuristics))
            add(StirShakenTrustChecker(repo))
            add(StirShakenChecker())
            add(UserBlocklistChecker(repo))
            add(TemporaryAllowChecker(repo))
            add(ExpectingCallChecker())
            add(DatabaseChecker(repo))
            add(DbPrefixExpansionChecker(repo))
            add(SystemBlockListChecker(appContext))
            add(PrefixChecker(repo))
            add(RegulatoryPrefixChecker())
            add(RegulatoryAllowChecker())
            add(WildcardChecker(repo))
            add(HashWildcardChecker(repo, dependencies.hashWildcardMatcher))
            add(RecentlyDialedChecker(appContext, dependencies.callbackDetector))
            add(EmergencyCallbackChecker(appContext, dependencies.callbackDetector))
            add(AnsweredCallerChecker(appContext, dependencies.callbackDetector))
            add(RepeatedUrgentChecker(appContext, dependencies.callbackDetector))
            add(CallerNameTrustChecker())
            add(PushAlertChecker(dependencies.spamHeuristics, dependencies.smsContextChecker))
            add(CampaignRecorderChecker(dependencies.campaignDetector))
            add(InternationalCallChecker(isContact = dependencies.spamHeuristics::isInContacts))
            add(RegionBlockChecker())
            add(TimeBlockChecker())
            add(FrequencyEscalationChecker(repo))
            add(HeuristicChecker(repo, appContext, dependencies.spamHeuristics))
            add(CampaignBurstChecker(dependencies.campaignDetector))
            add(CallerNameBlockChecker())
            add(MlScorerChecker(dependencies.spamMLScorer))
            add(MeetingModeChecker(appContext, dependencies.spamHeuristics))
        }.sortedByDescending { it.priority }

    /** SMS-specific extensions appended after the shared chain returns null. */
    fun buildSmsExtensions(
        repo: SpamRepositoryImpl,
        appContext: Context,
        dependencies: CheckerDependencies = CheckerDependencies(),
    ): List<IChecker> =
        buildList {
            add(CarrierScamLabelChecker(dependencies.receivingSimCountry))
            add(SmsContextTrustChecker())
            add(SmsBurstChecker(appContext, dependencies.smsContextChecker))
            add(SmsKeywordChecker(repo))
            add(SmsContentChecker(dependencies.smsContentAnalyzer))
        }.sortedByDescending { it.priority }
}
