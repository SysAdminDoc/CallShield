package com.sysadmindoc.callshield.data.repository

import android.content.Context
import android.os.Build
import android.provider.CallLog
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.data.CategoryCallPolicy
import com.sysadmindoc.callshield.data.EmergencyNumberFloor
import com.sysadmindoc.callshield.data.MISSED_AS_UNWANTED
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SenderProvenance
import com.sysadmindoc.callshield.data.SenderProvenanceResolver
import com.sysadmindoc.callshield.data.SmsTextNormalizer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.checker.CheckContext
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.checker.CheckerPipeline
import com.sysadmindoc.callshield.data.checker.CheckerPriority
import com.sysadmindoc.callshield.data.checker.IChecker
import com.sysadmindoc.callshield.data.checker.PipelineTrace
import com.sysadmindoc.callshield.data.checker.SpamCheckers
import com.sysadmindoc.callshield.data.local.SpamDao
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.SpamPrefix
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.data.toSpamCheckResult
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.ScreeningDiagnostics
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.filterAsciiDigitsLast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

@Suppress("TooManyFunctions", "ReturnCount")
class SpamRepositoryImpl(
    private val context: Context,
    private val dao: SpamDao,
    private val settingsRepository: SettingsRepository,
    private val checkerDependencies: CheckerDependencies = CheckerDependencies(),
    private val normalizePhone: (String) -> String,
    private val normalizeSenderIdentity: (String) -> String,
    private val senderProvenanceResolver: SenderProvenanceResolver = SenderProvenanceResolver(),
    /** The phone's home region now; it can change while the process runs. */
    private val senderRegionIso: () -> String? = { null },
    private val otherSimRegions: () -> List<String> = { emptyList() },
    /** Every stored spelling of a canonical number, canonical first. */
    private val equivalentForms: (String) -> List<String> = { listOf(it) },
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    // isSpam() is the critical real-time path. Loading all prefixes,
    // wildcard rules, and keyword rules from Room on every call adds
    // avoidable I/O latency, so writes invalidate these process caches.
    // A generation counter prevents a stale DAO query from overwriting
    // a null set by a concurrent invalidation.
    @Volatile private var cacheGeneration = 0L

    @Volatile private var cachedPrefixes: List<SpamPrefix>? = null

    @Volatile private var cachedPrefixDeadline = Long.MAX_VALUE

    @Volatile private var cachedWildcardRules: List<WildcardRule>? = null

    @Volatile private var cachedKeywordRules: List<SmsKeywordRule>? = null

    @Volatile private var cachedHashWildcardRules: List<HashWildcardRule>? = null

    /** The numbers the user blocked themselves, each with its block's expiry (null = permanent). */
    @Volatile private var cachedOwnBlocks: Map<String, Long?>? = null

    internal fun invalidatePrefixCache() {
        cacheGeneration++
        cachedPrefixes = null
    }

    internal fun invalidateWildcardCache() {
        cacheGeneration++
        cachedWildcardRules = null
    }

    internal fun invalidateKeywordCache() {
        cacheGeneration++
        cachedKeywordRules = null
    }

    internal fun invalidateHashWildcardCache() {
        cacheGeneration++
        cachedHashWildcardRules = null
    }

    internal fun invalidateOwnBlockCache() {
        cacheGeneration++
        cachedOwnBlocks = null
    }

    internal fun invalidateAllCaches() {
        cacheGeneration++
        cachedPrefixes = null
        cachedWildcardRules = null
        cachedKeywordRules = null
        cachedHashWildcardRules = null
        cachedOwnBlocks = null
    }

    /**
     * Whether the user blocked one of [forms] themselves, permanently or for a
     * time that hasn't run out. Only their own exact blocks count: a downloaded
     * row, a wildcard, a range or a prefix doesn't. Read from memory, since the
     * screening service asks before it lets a saved contact ring.
     */
    internal suspend fun hasOwnBlockCachedInternal(forms: List<String>): Boolean {
        val blocks =
            cachedOwnBlocks ?: run {
                val gen = cacheGeneration
                val loaded = dao.getUserBlockedNumbersSync().associate { it.number to it.expiresAt }
                if (cacheGeneration == gen) cachedOwnBlocks = loaded
                loaded
            }
        if (blocks.isEmpty()) return false
        val now = wallClock()
        return forms.any { form -> form in blocks && blocks[form].let { it == null || it > now } }
    }

    internal suspend fun findWhitelistEntryInternal(normalized: String): WhitelistEntry? = dao.findPermanentWhitelistEntry(normalized)

    /**
     * A permanent entry whose number block covers one of [forms] (see
     * [WhitelistEntry.rangeDigits]). The allow list outranks the user's blocks,
     * so a number the user blocked by itself stays blocked inside an allowed block.
     */
    internal suspend fun findWhitelistRangeEntryInternal(forms: List<String>): WhitelistEntry? {
        val entry = forms.firstNotNullOfOrNull { dao.findWhitelistRangeEntry(it) } ?: return null
        return entry.takeUnless { forms.any { form -> findByNumberInternal(form)?.isUserBlocked == true } }
    }

    internal suspend fun findTemporaryWhitelistEntryInternal(normalized: String): WhitelistEntry? = dao.findActiveTemporaryWhitelistEntry(normalized, wallClock())

    internal suspend fun findByNumberInternal(normalized: String): SpamNumber? = dao.findByNumber(normalized)?.activeDecision(wallClock())

    /**
     * How many different listed numbers share all but the last two digits with
     * one of [forms]. A number listed in two spellings counts once.
     */
    internal suspend fun dbPrefixMatchCount(forms: List<String>): Int {
        val now = wallClock()
        return forms
            .mapNotNull(::dbExpansionPrefix)
            .distinct()
            .flatMap { prefix -> dao.numbersByPrefix(prefix, prefixRangeUpperBound(prefix), now, PREFIX_MATCH_ROW_LIMIT) }
            .map(normalizePhone)
            .distinct()
            .size
    }

    internal suspend fun getPrefixesCachedInternal(): List<SpamPrefix> {
        val now = wallClock()
        cachedPrefixes?.let { if (now < cachedPrefixDeadline) return it }
        val gen = cacheGeneration
        val result = dao.getAllPrefixes(now)
        if (cacheGeneration == gen) {
            cachedPrefixDeadline = result.mapNotNull(SpamPrefix::evidenceExpiresAt).minOrNull() ?: Long.MAX_VALUE
            cachedPrefixes = result
        }
        return result
    }

    internal suspend fun getActiveWildcardsCachedInternal(): List<WildcardRule> {
        cachedWildcardRules?.let { return it }
        val gen = cacheGeneration
        val result = dao.getActiveWildcardRules()
        if (cacheGeneration == gen) cachedWildcardRules = result
        return result
    }

    internal suspend fun getActiveKeywordsCachedInternal(): List<SmsKeywordRule> {
        cachedKeywordRules?.let { return it }
        val gen = cacheGeneration
        val result = dao.getActiveKeywordRules()
        if (cacheGeneration == gen) cachedKeywordRules = result
        return result
    }

    /** The first of the user's keyword rules active now that [body] matches, or null. */
    internal suspend fun firstKeywordRuleMatch(
        body: String,
        now: Calendar = Calendar.getInstance(),
    ): SmsKeywordRule? {
        val rules = getActiveKeywordsCachedInternal()
        if (rules.isEmpty()) return null
        val folded = SmsTextNormalizer.fold(body)
        // Worked out for the first active rule that ignores accents and shared with the rest.
        val unaccented = lazy(LazyThreadSafetyMode.NONE) { SmsTextNormalizer.foldAccents(folded) }
        return rules.firstOrNull { it.matchesNow(body, now, folded, unaccented::value) }
    }

    internal suspend fun getActiveHashWildcardsCachedInternal(): List<HashWildcardRule> {
        cachedHashWildcardRules?.let { return it }
        val gen = cacheGeneration
        val result = dao.getActiveHashWildcardRules()
        if (cacheGeneration == gen) cachedHashWildcardRules = result
        return result
    }

    /**
     * Loads the rule caches the first screened call would otherwise load inside
     * its five-second budget. Runs when the process starts, which covers boot
     * and app updates.
     */
    internal suspend fun warmScreeningCaches() {
        getPrefixesCachedInternal()
        getActiveWildcardsCachedInternal()
        getActiveHashWildcardsCachedInternal()
        getActiveKeywordsCachedInternal()
        hasOwnBlockCachedInternal(emptyList())
    }

    internal fun hasWarmScreeningCachesForTests(): Boolean =
        cachedPrefixes != null &&
            cachedWildcardRules != null &&
            cachedKeywordRules != null &&
            cachedHashWildcardRules != null &&
            cachedOwnBlocks != null

    internal suspend fun getCallFrequencySinceInternal(
        number: String,
        since: Long,
    ): Int =
        withContext(Dispatchers.IO) {
            val last7 = filterAsciiDigitsLast(number, 7)
            if (last7.length != 7) return@withContext 0
            val callerDigits = filterAsciiDigits(number)
            val callerForms = equivalentForms(number).toSet()
            val blockedTimes = dao.getBlockedCallTimesSince(number, since)
            val hasMissedReason = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val projection =
                if (hasMissedReason) {
                    arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE, CallLog.Calls.MISSED_REASON)
                } else {
                    arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE)
                }
            try {
                val cursor =
                    context.contentResolver.query(
                        CallLog.Calls.CONTENT_URI,
                        projection,
                        "${CallLog.Calls.TYPE} IN (?, ?) AND ${CallLog.Calls.DATE} > ? AND ${CallLog.Calls.NUMBER} LIKE ?",
                        arrayOf(
                            CallLog.Calls.INCOMING_TYPE.toString(),
                            CallLog.Calls.MISSED_TYPE.toString(),
                            since.toString(),
                            "%$last7",
                        ),
                        "${CallLog.Calls.DATE} DESC",
                    ) ?: return@withContext 0
                cursor.use { rows ->
                    val numberIndex = rows.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                    val dateIndex = rows.getColumnIndexOrThrow(CallLog.Calls.DATE)
                    val typeIndex = rows.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                    val missedReasonIndex = if (hasMissedReason) rows.getColumnIndexOrThrow(CallLog.Calls.MISSED_REASON) else -1
                    val noRingReasons =
                        CallLog.Calls.USER_MISSED_CALL_SCREENING_SERVICE_SILENCED or
                            CallLog.Calls.USER_MISSED_DND_MODE or
                            CallLog.Calls.AUTO_MISSED_EMERGENCY_CALL or
                            CallLog.Calls.AUTO_MISSED_MAXIMUM_RINGING or
                            CallLog.Calls.AUTO_MISSED_MAXIMUM_DIALING or
                            MISSED_AS_UNWANTED
                    var count = 0
                    while (rows.moveToNext()) {
                        val rowNumber = rows.getString(numberIndex) ?: continue
                        val timestamp = rows.getLong(dateIndex)
                        val type = rows.getInt(typeIndex)
                        val silenced =
                            type == CallLog.Calls.MISSED_TYPE && hasMissedReason &&
                                (rows.getLong(missedReasonIndex) and noRingReasons) != 0L
                        val sameCaller = filterAsciiDigits(rowNumber) == callerDigits || normalizePhone(rowNumber) in callerForms
                        if (silenced || !sameCaller) continue
                        if (blockedTimes.any { kotlin.math.abs(it - timestamp) <= 10_000L }) continue
                        count++
                    }
                    count
                }
            } catch (_: RuntimeException) {
                // A missing or denied call-log provider cannot justify a block.
                0
            }
        }

    internal suspend fun getRecentBlockedNumbersInternal(since: Long): List<BlockedCall> = dao.getRecentBlockedNumbers(since)

    private val callChain: List<IChecker> by lazy {
        SpamCheckers.buildCallChain(this, context, checkerDependencies)
    }
    private val smsExtensions: List<IChecker> by lazy {
        SpamCheckers.buildSmsExtensions(this, context, checkerDependencies)
    }

    suspend fun isSpam(
        number: String,
        smsBody: String? = null,
        realtimeCall: Boolean = true,
        prefsSnapshot: Preferences? = null,
        callerIdentity: CallerIdentity? = null,
        smsContextTrusted: Boolean = false,
        senderProvenance: SenderProvenance? = null,
    ): SpamCheckResult {
        val normalized = normalizePhone(number)
        if (normalized.isBlank()) return SpamCheckResult(false)

        // A call from a number the user says never calls them is a spoof,
        // whatever any allow says. Lookup and the number screen ask here
        // too, so they show the same verdict the phone acts on. Texts don't.
        if (smsBody == null && !EmergencyNumberFloor.isProtected(normalized)) {
            dao.findInboundOnly(equivalentForms(normalized))?.let { mark ->
                return SpamCheckResult(
                    isSpam = true,
                    matchSource = BlockReasonCode.INBOUND_ONLY.wireValue,
                    description = mark.description,
                )
            }
        }

        val prefs = prefsSnapshot ?: settingsRepository.readPrefsSnapshot()
        val ctx =
            CheckContext(
                appContext = context,
                number = normalized,
                smsBody = smsBody,
                realtimeCall = realtimeCall,
                prefs = prefs,
                verificationStatus = callerIdentity?.verificationStatus,
                callerIdentity = callerIdentity,
                smsContextTrusted = smsContextTrusted,
                senderProvenance = senderProvenance,
                alternateForms = equivalentForms(normalized).drop(1),
                homeRegionIso = senderRegionIso(),
                otherSimRegions = otherSimRegions(),
            )

        val pipelineRun = CheckerPipeline.runWithDiagnostics(callChain, ctx)
        val stoppedByContactsOnly = smsBody == null && !realtimeCall && contactsOnlyWouldStop(ctx)
        val verdict = pipelineRun.result
        if (verdict == null) {
            return SpamCheckResult(
                isSpam = false,
                screeningDiagnostics = pipelineRun.diagnostics,
                suspicion = ctx.suspicion,
                stoppedByContactsOnly = stoppedByContactsOnly,
            )
        }

        val result =
            verdict
                .toSpamCheckResult(pipelineRun.diagnostics)
                .copy(suspicion = ctx.suspicion, stoppedByContactsOnly = stoppedByContactsOnly)
        return if (smsBody == null) CategoryCallPolicy.apply(result, prefs) else result
    }

    /**
     * Whether Contacts only would stop a live call from this number. That's a
     * rule about who may ring, so a lookup gets it as a note and never as its
     * verdict on the number. Only the checks that outrank the mode are asked.
     */
    private suspend fun contactsOnlyWouldStop(ctx: CheckContext): Boolean {
        if (ctx.prefs[SpamRepository.KEY_CONTACTS_ONLY] != true) return false
        val upToContactsOnly = callChain.filter { it.priority >= CheckerPriority.CONTACTS_ONLY }
        return CheckerPipeline.run(upToContactsOnly, ctx.copy(realtimeCall = true))?.matchSource == "contacts_only"
    }

    suspend fun isSpamSms(
        number: String,
        body: String,
        realtimeCall: Boolean = true,
        prefsSnapshot: Preferences? = null,
        fromSmsInbox: Boolean = true,
        subscriptionId: Int? = null,
    ): SpamCheckResult {
        val prefs = prefsSnapshot ?: settingsRepository.readPrefsSnapshot()
        val senderProvenance = senderProvenanceResolver.resolve(number, senderRegionIso())
        // A sender with letters or an "@" has no number to trust or block by.
        val canonicalPhone = if (PhoneIdentityCanonicalizer.isPhoneSender(number)) normalizePhone(number) else ""
        val smsContextTrusted =
            canonicalPhone.isNotBlank() &&
                checkerDependencies.smsContextChecker.isTrustedSender(context, canonicalPhone)
        // Reply bait only means something in a stranger's first text. A rescan
        // finds the old message itself in the inbox, so it applies only live,
        // and an RCS or chat message never reaches the inbox, so every one of
        // them would read as a first text.
        val smsFirstContact =
            realtimeCall &&
                fromSmsInbox &&
                !smsContextTrusted &&
                canonicalPhone.isNotBlank() &&
                checkerDependencies.smsContextChecker.isFirstMessageFrom(context, canonicalPhone)
        var trustedAllowSource: String? = null
        var sharedDiagnostics: ScreeningDiagnostics? = null
        if (canonicalPhone.isNotBlank()) {
            val numberResult =
                isSpam(
                    canonicalPhone,
                    smsBody = body,
                    realtimeCall = realtimeCall,
                    prefsSnapshot = prefs,
                    smsContextTrusted = smsContextTrusted,
                    senderProvenance = senderProvenance,
                )
            sharedDiagnostics = numberResult.screeningDiagnostics
            if (numberResult.isSpam) return numberResult
            if (CheckerPriority.isSafetyFloor(numberResult.matchSource)) {
                // A safety-floor allow must also bypass the SMS-only extension
                // chain; otherwise keyword/content checks could undo it.
                return numberResult
            }
            // Carry a user-intent allow into the SMS extension chain so the
            // behavioral burst/content checkers yield to it (whitelisted /
            // contact / temporarily-allowed senders must not be blocked by
            // sms_burst or sms_content). Keyword rules still inspect them.
            if (numberResult.matchSource in USER_TRUSTED_ALLOW_SOURCES) {
                trustedAllowSource = numberResult.matchSource
            }
        }

        val normalized = normalizeSenderIdentity(number)
        if (normalized.isBlank()) return SpamCheckResult(false)
        val ctx =
            CheckContext(
                appContext = context,
                number = normalized,
                smsBody = body,
                realtimeCall = realtimeCall,
                prefs = prefs,
                trustedAllowSource = trustedAllowSource,
                smsContextTrusted = smsContextTrusted,
                smsFirstContact = smsFirstContact,
                senderProvenance = senderProvenance,
                homeRegionIso = senderRegionIso(),
                otherSimRegions = otherSimRegions(),
                subscriptionId = subscriptionId,
            )
        val pipelineRun = CheckerPipeline.runWithDiagnostics(smsExtensions, ctx)
        val verdict = pipelineRun.result
        if (verdict == null) {
            return SpamCheckResult(
                isSpam = false,
                screeningDiagnostics = ScreeningDiagnostics.merge(sharedDiagnostics, pipelineRun.diagnostics),
            )
        }

        return verdict.toSpamCheckResult(ScreeningDiagnostics.merge(sharedDiagnostics, pipelineRun.diagnostics))
    }

    fun normalizeNumber(number: String): String = normalizePhone(number)

    /** The name of every checker in the call chain and the SMS extensions. */
    internal val checkerNames: List<String> get() = (callChain + smsExtensions).map { it.name }

    suspend fun traceRules(number: String): PipelineTrace {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return PipelineTrace(emptyList(), false)
        val prefs = settingsRepository.readPrefsSnapshot()
        val ctx =
            CheckContext(
                appContext = context,
                number = normalized,
                realtimeCall = false,
                prefs = prefs,
                alternateForms = equivalentForms(normalized).drop(1),
                homeRegionIso = senderRegionIso(),
                otherSimRegions = otherSimRegions(),
            )
        return CheckerPipeline.traceAll(callChain, ctx)
    }

    companion object {
        /**
         * Allow matchSources that represent an explicit user-intent trust and
         * so must suppress the behavioral SMS burst/content checkers. Keyword
         * rules (SMS_KEYWORD) deliberately still inspect these senders.
         */
        private val USER_TRUSTED_ALLOW_SOURCES =
            setOf("manual_whitelist", "emergency_contact", "contact_whitelist", "temporary_allow")

        /** The stored-number prefix a prefix-expansion match looks under, or null for a number too short to have one. */
        internal fun dbExpansionPrefix(normalized: String): String? = normalized.takeIf { it.length >= 9 }?.dropLast(2)

        /** Exclusive upper bound for an ASCII/BINARY B-tree range scan covering all strings starting with [prefix]. */
        internal fun prefixRangeUpperBound(prefix: String): String {
            require(prefix.isNotEmpty()) { "prefix must not be empty" }
            val last = prefix.last()
            require(last < Char.MAX_VALUE) { "prefix cannot increment Char.MAX_VALUE" }
            return prefix.dropLast(1) + (last.code + 1).toChar()
        }

        /** Enough rows to count past the highest minimum a user can pick. */
        private const val PREFIX_MATCH_ROW_LIMIT = 200
    }
}
