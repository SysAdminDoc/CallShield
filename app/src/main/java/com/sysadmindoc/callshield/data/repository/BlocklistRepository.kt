package com.sysadmindoc.callshield.data.repository

import android.content.Context
import androidx.paging.PagingSource
import com.sysadmindoc.callshield.data.CallLogSims
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.EmergencyNumberFloor
import com.sysadmindoc.callshield.data.IMPORT_TRANSACTION_CHUNK
import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.KeywordTransferEntry
import com.sysadmindoc.callshield.data.LOG_SEARCH_LIMIT
import com.sysadmindoc.callshield.data.LocalBlocklistEntry
import com.sysadmindoc.callshield.data.OutgoingCallGuard
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.PhoneSubscriptionHelper
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.SmsContentAnalyzer
import com.sysadmindoc.callshield.data.SpamNumberWhitelistResolution
import com.sysadmindoc.callshield.data.TimeSchedule
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.data.TrustedReminder
import com.sysadmindoc.callshield.data.TrustedTransferEntry
import com.sysadmindoc.callshield.data.escapeLikeQuery
import com.sysadmindoc.callshield.data.local.SpamDao
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.BlockedCallGroup
import com.sysadmindoc.callshield.data.model.FlaggedTextNumber
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.LogAggregate
import com.sysadmindoc.callshield.data.model.NumberSighting
import com.sysadmindoc.callshield.data.model.PendingBlockedCallLog
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.SpamPrefix
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.data.normalizePhoneNumber
import com.sysadmindoc.callshield.data.openedPrivateFields
import com.sysadmindoc.callshield.data.resolveSpamNumberForWhitelist
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.LogFilter
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.ui.widget.CallShieldWidget
import com.sysadmindoc.callshield.util.filterAsciiDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Both screening paths see one text within seconds; a minute covers a slow listener. */
internal const val TEXT_DUPLICATE_WINDOW_MS = 60_000L

private val WHITESPACE_RUN = Regex("\\s+")

/**
 * Whether two sightings of a flagged text can be the same message. Only the
 * other path's copy can be cut short or empty: the notification listener
 * sees a body the notification may truncate or hide (an encrypted RCS
 * placeholder), so across paths a missing body, or one the other starts
 * with, matches. Two sightings on the same path match only when their text
 * does, so "Hi" and a later "Hi, your parcel is held" stay two texts.
 */
internal fun sameFlaggedText(
    first: String?,
    second: String?,
    samePath: Boolean = false,
): Boolean {
    fun comparable(body: String?) =
        body
            .orEmpty()
            .trim()
            .removeSuffix("…")
            .removeSuffix("...")
            .trim()
            .replace(WHITESPACE_RUN, " ")
    val a = comparable(first)
    val b = comparable(second)
    if (samePath) return a == b
    return a.isEmpty() || b.isEmpty() || a.startsWith(b) || b.startsWith(a)
}

/** The notification listener logs its sightings under an rcs_ reason. */
private fun fromListener(matchReason: String) = matchReason.startsWith("rcs_")

@Suppress("LargeClass", "TooManyFunctions", "LongParameterList")
class BlocklistRepository(
    private val context: Context,
    private val dao: SpamDao,
    private val settingsRepository: SettingsRepository,
    private val normalizeNumber: (String) -> String,
    private val normalizeLogIdentity: (String) -> String,
    /**
     * Every stored spelling of a canonical number, canonical first. Screening
     * matches all of them, so an edit that only touched one form could leave
     * an older allow beating a newer block, or a removed block still in force.
     */
    private val equivalentForms: (String) -> List<String> = { listOf(it) },
    private val invalidateWildcardCache: () -> Unit,
    private val invalidateKeywordCache: () -> Unit,
    private val invalidateHashWildcardCache: () -> Unit,
    /** Drops the screening copy of the user's own blocks; [runInTransaction] does it after each commit too. */
    private val invalidateOwnBlockCache: () -> Unit = {},
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
) {
    private companion object {
        const val MAX_SCHEDULE_HOUR = 23
        const val MAX_HASH_WILDCARD_PATTERN_LENGTH = 30
        const val MIN_CLEANUP_DAYS = 7
        const val MILLIS_PER_DAY = 86_400_000L
        const val PENDING_LOG_BATCH_LIMIT = 50
        const val PENDING_LOG_RETRY_DELAY_MS = 60_000L
        const val MIN_SEARCH_DIGITS = 4
        const val FLAGGED_TEXT_NUMBER_TTL_MS = 30L * MILLIS_PER_DAY
        const val MAX_FLAGGED_TEXT_NUMBERS = 500

        /** The newest calls whose SIM is looked up at once. */
        const val SIM_FILL_LIMIT = 500

        // One SQL variable each, and older Android allows 999; the published hot
        // list stops at 500.
        const val MAX_TRENDING_FILTER = 900
        const val MAX_KEYWORD_IDS = 900
    }

    /** @return true when the number is blocked afterwards; false when refused (invalid input or a permanent allow wins). */
    suspend fun blockNumber(
        number: String,
        type: String = "unknown",
        description: String = "",
        expiresAt: Long? = null,
        // Bulk importers run their own single upfront cleanup — repeating the
        // 3 UPDATE/DELETE sweeps per row turns a 100k-row import into ~300k
        // extra statements inside the write lock.
        cleanupExpired: Boolean = true,
        // A restore: an allow or block this phone already has for the number
        // stays as it is, unless it's temporary and the backup's block is permanent.
        keepLocal: Boolean = false,
        // A restore passes the backup's block time so the newest-first sort keeps its order.
        blockedAt: Long? = null,
    ): Boolean {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return false
        if (EmergencyNumberFloor.isProtected(normalized)) return false
        // Atomic check-then-act: without the transaction a process death between
        // the whitelist delete and the block insert would strip the user's allow
        // without adding the block, and a concurrent addToWhitelist could
        // interleave to leave both rows present.
        var blocked = false
        runInTransaction {
            if (cleanupExpired) cleanupExpiredTemporaryDecisions()
            val existingWhitelist = equivalentForms(normalized).mapNotNull { dao.findWhitelistEntry(it) }
            val permanentAllowExists = expiresAt != null && existingWhitelist.any { it.expiresAt == null }
            // A local decision outlasts the backup's when it's permanent or both are temporary.
            val outlasts = { localExpiresAt: Long? -> localExpiresAt == null || expiresAt != null }
            val keptHere =
                keepLocal &&
                    (
                        existingWhitelist.any { outlasts(it.expiresAt) } ||
                            equivalentForms(normalized).mapNotNull { dao.findByNumber(it) }.any { it.isUserBlocked && outlasts(it.expiresAt) }
                    )
            if (!permanentAllowExists && !keptHere) {
                existingWhitelist.forEach { dao.deleteWhitelistEntry(it) }
                val now = System.currentTimeMillis()
                when (val existing = dao.findByNumber(normalized)) {
                    null -> {
                        dao.insertNumber(
                            SpamNumber(
                                number = normalized,
                                type = type.trim().ifBlank { "unknown" },
                                description = description.trim(),
                                source = "user",
                                isUserBlocked = true,
                                expiresAt = expiresAt,
                                blockedAt = blockedAt ?: now,
                            ),
                        )
                    }

                    else -> {
                        val permanentBlockExists = expiresAt != null && existing.isUserBlocked && existing.expiresAt == null
                        if (!permanentBlockExists) {
                            dao.insertNumber(
                                existing.copy(
                                    type = type.trim().ifBlank { existing.type },
                                    description = description.trim().ifBlank { existing.description },
                                    isUserBlocked = true,
                                    expiresAt = expiresAt,
                                    // Changing a block's length or label keeps its place in the newest-first sort.
                                    blockedAt = existing.blockedAt.takeIf { existing.isUserBlocked } ?: blockedAt ?: now,
                                ),
                            )
                        }
                    }
                }
                blocked = true
            }
        }
        return blocked
    }

    /** What one chunk of an import did: numbers blocked, and trusted numbers it left alone. */
    internal data class ChunkResult(
        val blocked: Int,
        val skippedTrusted: Int,
    )

    /**
     * Inserts or upgrades one bounded chunk of user-blocked entries in a single
     * Room transaction (no nested per-row savepoints), preserving emergency
     * protection while bounding SQLite write-lock hold time during large local
     * CSV/TXT imports. A number on the trusted list, in any spelling, is skipped:
     * a file can't take away a trusted caller's entry, name, question, photo or
     * ring sound, which a single Block can only do with Undo.
     */
    internal suspend fun blockNumbersChunk(entries: List<LocalBlocklistEntry>): ChunkResult {
        if (entries.isEmpty()) return ChunkResult(0, 0)
        var count = 0
        var skippedTrusted = 0
        runInTransaction {
            val now = System.currentTimeMillis()
            val toInsert = ArrayList<SpamNumber>(entries.size)
            val seenInChunk = HashSet<String>(entries.size * 2)
            for (entry in entries) {
                val normalized = normalizeNumber(entry.number)
                if (normalized.isBlank() || EmergencyNumberFloor.isProtected(normalized) || !seenInChunk.add(normalized)) {
                    continue
                }
                if (equivalentForms(normalized).any { dao.findWhitelistEntry(it) != null }) {
                    skippedTrusted++
                    continue
                }
                val existing = dao.findByNumber(normalized)
                toInsert.add(
                    if (existing == null) {
                        SpamNumber(
                            number = normalized,
                            type = entry.type.trim().ifBlank { "unknown" },
                            description = entry.description.trim(),
                            source = "user",
                            isUserBlocked = true,
                            expiresAt = null,
                            blockedAt = now,
                        )
                    } else {
                        existing.copy(
                            type = entry.type.trim().ifBlank { existing.type },
                            description = entry.description.trim().ifBlank { existing.description },
                            isUserBlocked = true,
                            expiresAt = null,
                            blockedAt = existing.blockedAt.takeIf { existing.isUserBlocked } ?: now,
                        )
                    },
                )
            }
            if (toInsert.isNotEmpty()) {
                dao.insertNumbers(toInsert)
                count = toInsert.size
            }
        }
        return ChunkResult(count, skippedTrusted)
    }

    suspend fun temporaryBlockNumber(
        number: String,
        expiresAt: Long,
        type: String = "unknown",
        description: String = "",
        keepLocal: Boolean = false,
        blockedAt: Long? = null,
    ) = blockNumber(number, type, description, expiresAt, keepLocal = keepLocal, blockedAt = blockedAt)

    suspend fun temporaryAllowNumber(
        number: String,
        expiresAt: Long,
        description: String = "",
    ) = addToWhitelist(number, description, isEmergency = false, expiresAt = expiresAt)

    suspend fun unblockNumber(number: SpamNumber) {
        if (number.source == "user") {
            dao.deleteNumber(number)
        } else {
            dao.insertNumber(number.copy(isUserBlocked = false, expiresAt = null, blockedAt = null))
        }
        invalidateOwnBlockCache()
    }

    /** Re-insert a previously-removed block row verbatim (undo). */
    suspend fun restoreBlockedNumber(number: SpamNumber): Boolean {
        if (EmergencyNumberFloor.isProtected(number.number) && number.isUserBlocked) return false
        dao.insertNumber(number)
        invalidateOwnBlockCache()
        return true
    }

    /** Remove the user's block of a number, in every spelling it could be saved under. */
    suspend fun unblockByNumber(number: String) {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return
        equivalentForms(normalized)
            .mapNotNull { dao.findByNumber(it) }
            .filter { it.isUserBlocked }
            .forEach { unblockNumber(it) }
    }

    /** What one block replaced: the row it created or changed, and the allows it removed. */
    data class BlockUndo(
        val number: String,
        val previous: SpamNumber?,
        val removedAllows: List<WhitelistEntry>,
    )

    /**
     * Block the way [blockNumber] does and return what the block replaced, so
     * an Undo puts back exactly that. Removing the block by number instead
     * would also clear the user's own earlier block in another spelling, drop
     * a note they'd saved on it, and leave the allows it removed deleted.
     */
    suspend fun blockNumberUndoable(
        number: String,
        type: String = "unknown",
        description: String = "",
    ): BlockUndo? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return null
        var undo: BlockUndo? = null
        runInTransaction {
            val previous = dao.findByNumber(normalized)
            val now = System.currentTimeMillis()
            val allows =
                equivalentForms(normalized)
                    .mapNotNull { dao.findWhitelistEntry(it) }
                    .filter { it.expiresAt == null || it.expiresAt > now }
            if (blockNumber(number, type, description)) undo = BlockUndo(normalized, previous, allows)
        }
        return undo
    }

    /** A number's block and allow rows in every spelling, as they were before a change. */
    data class DecisionSnapshot(
        val number: String,
        val blocked: List<SpamNumber>,
        val allowed: List<WhitelistEntry>,
    ) {
        /** The number was already trusted for good. */
        val trusted: Boolean get() = allowed.any { it.expiresAt == null }
    }

    /**
     * Whether blocking any of [numbers] would delete a trusted entry the
     * Settings PIN guards. A block deletes only entries for the number itself,
     * never one that covers it as part of a range.
     */
    suspend fun blockRemovesGuardedEntry(numbers: Collection<String>): Boolean {
        val now = System.currentTimeMillis()
        return numbers.any { number ->
            equivalentForms(normalizeNumber(number)).any { form ->
                dao.findWhitelistEntry(form)?.let { it.pinGuarded && !it.isExpired(now) } == true
            }
        }
    }

    private suspend fun snapshotDecision(normalized: String): DecisionSnapshot {
        val forms = equivalentForms(normalized)
        return DecisionSnapshot(
            number = normalized,
            blocked = forms.mapNotNull { dao.findByNumber(it) },
            allowed = forms.mapNotNull { dao.findWhitelistEntry(it) },
        )
    }

    /**
     * A temporary block or allow that returns what it replaced, or null when it
     * changed nothing (a permanent rule of the other kind wins, or the number
     * can't be blocked).
     */
    suspend fun temporaryDecisionUndoable(
        number: String,
        allow: Boolean,
        expiresAt: Long,
        type: String = "unknown",
        description: String = "",
    ): DecisionSnapshot? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return null
        var snapshot: DecisionSnapshot? = null
        runInTransaction {
            val before = snapshotDecision(normalized)
            val changed =
                if (allow) {
                    temporaryAllowNumber(number, expiresAt, description)
                } else {
                    temporaryBlockNumber(number, expiresAt, type, description)
                }
            // A permanent allow covers a temporary one, so nothing changed and there's nothing to undo.
            val alreadyAllowed = allow && before.allowed.any { it.expiresAt == null }
            if (changed && !alreadyAllowed) snapshot = before
        }
        return snapshot
    }

    /**
     * Trusts [number] for good and returns what that replaced, or null when
     * there's no number to store. One already trusted for good keeps its entry
     * as it is: writing over it turned an emergency contact into an ordinary
     * one and replaced its note.
     */
    suspend fun trustUndoable(
        number: String,
        description: String,
    ): DecisionSnapshot? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return null
        var snapshot: DecisionSnapshot? = null
        runInTransaction {
            val before = snapshotDecision(normalized)
            if (before.trusted || addToWhitelist(number, description)) snapshot = before
        }
        return snapshot
    }

    /** Put a number's rows back the way [temporaryDecisionUndoable] or [trustUndoable] found them. */
    suspend fun restoreDecision(snapshot: DecisionSnapshot) {
        runInTransaction {
            equivalentForms(snapshot.number).forEach { form ->
                val blockedBefore = snapshot.blocked.firstOrNull { it.number == form }
                val blockedNow = dao.findByNumber(form)
                when {
                    blockedBefore != null -> dao.insertNumber(blockedBefore)
                    blockedNow != null && blockedNow.isUserBlocked -> unblockNumber(blockedNow)
                }
                val allowedBefore = snapshot.allowed.firstOrNull { it.number == form }
                val allowedNow = dao.findWhitelistEntry(form)
                when {
                    allowedBefore != null -> dao.insertWhitelistEntry(allowedBefore)
                    allowedNow != null -> dao.deleteWhitelistEntry(allowedNow)
                }
            }
        }
    }

    /** Put back what [blockNumberUndoable] replaced. */
    suspend fun undoBlock(undo: BlockUndo) {
        runInTransaction {
            val previous = undo.previous
            if (previous != null) {
                dao.insertNumber(previous)
            } else {
                dao.findByNumber(undo.number)?.takeIf { it.isUserBlocked }?.let { unblockNumber(it) }
            }
            undo.removedAllows.forEach { dao.insertWhitelistEntry(it) }
        }
    }

    fun getAllWildcardRules(): Flow<List<WildcardRule>> = dao.getAllWildcardRules()

    suspend fun addWildcardRule(
        pattern: String,
        isRegex: Boolean = false,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        expiresAt: Long? = null,
    ) {
        val trimmedPattern = pattern.trim()
        if (trimmedPattern.isBlank()) return
        dao.insertWildcardRule(
            WildcardRule(
                pattern = trimmedPattern,
                isRegex = isRegex,
                description = description.trim(),
                scheduleDays = schedule.daysMask,
                scheduleStartHour = schedule.startHour.coerceIn(0, MAX_SCHEDULE_HOUR),
                scheduleEndHour = schedule.endHour.coerceIn(0, MAX_SCHEDULE_HOUR),
                expiresAt = expiresAt,
            ),
        )
        invalidateWildcardCache()
    }

    suspend fun deleteWildcardRule(rule: WildcardRule) {
        dao.deleteWildcardRule(rule)
        invalidateWildcardCache()
    }

    /**
     * Undo [deleteWildcardRule]: put the row back exactly as it was. Re-adding
     * it through [addWildcardRule] turned a rule the user had switched off
     * back on.
     */
    suspend fun restoreWildcardRule(rule: WildcardRule) {
        dao.insertWildcardRule(rule)
        invalidateWildcardCache()
    }

    /** What adding a wildcard rule replaced: the rule that had the same pattern, if any. */
    data class WildcardUndo(
        val pattern: String,
        val previous: WildcardRule?,
        /** False when an always-on rule for the pattern was already there; nothing was written. */
        val changed: Boolean = true,
    )

    /** Add a rule the way [addWildcardRule] does and return what it replaced. */
    suspend fun addWildcardRuleUndoable(
        pattern: String,
        isRegex: Boolean = false,
        description: String = "",
    ): WildcardUndo? {
        val trimmedPattern = pattern.trim()
        if (trimmedPattern.isBlank()) return null
        var undo: WildcardUndo? = null
        runInTransaction {
            val existing = dao.findWildcardRule(trimmedPattern)
            // A repeat tap keeps the first rule, so the first Undo still
            // removes it instead of putting back a copy of itself.
            val alreadyBlocks =
                existing != null && existing.enabled && existing.isRegex == isRegex && existing.scheduleDays == 0 && existing.expiresAt == null
            undo = WildcardUndo(trimmedPattern, existing, changed = !alreadyBlocks)
            if (!alreadyBlocks) addWildcardRule(trimmedPattern, isRegex, description)
        }
        // Again after the commit: a screening read between addWildcardRule's
        // invalidation and the commit would cache the rules without this one.
        invalidateWildcardCache()
        return undo
    }

    /** Put back the rule [addWildcardRuleUndoable] replaced, or remove the one it added. */
    suspend fun undoWildcardRule(undo: WildcardUndo) {
        runInTransaction {
            val previous = undo.previous
            if (previous != null) {
                dao.insertWildcardRule(previous)
            } else {
                dao.findWildcardRule(undo.pattern)?.let { dao.deleteWildcardRule(it) }
            }
        }
        invalidateWildcardCache()
    }

    suspend fun toggleWildcardRule(
        id: Long,
        enabled: Boolean,
    ) {
        dao.setWildcardRuleEnabled(id, enabled)
        invalidateWildcardCache()
    }

    /** Switch a rule back on until [expiresAt], or for good when that's null. */
    suspend fun renewWildcardRule(
        id: Long,
        expiresAt: Long?,
    ) {
        dao.renewWildcardRule(id, expiresAt)
        invalidateWildcardCache()
    }

    fun getAllHashWildcardRules(): Flow<List<HashWildcardRule>> = dao.getAllHashWildcardRules()

    suspend fun addHashWildcardRule(
        pattern: String,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        expiresAt: Long? = null,
    ): Boolean {
        val trimmed = pattern.trim()
        if (trimmed.isBlank() || trimmed.length > MAX_HASH_WILDCARD_PATTERN_LENGTH) return false
        dao.insertHashWildcardRule(
            HashWildcardRule(
                pattern = trimmed,
                description = description.trim(),
                scheduleDays = schedule.daysMask,
                scheduleStartHour = schedule.startHour.coerceIn(0, MAX_SCHEDULE_HOUR),
                scheduleEndHour = schedule.endHour.coerceIn(0, MAX_SCHEDULE_HOUR),
                expiresAt = expiresAt,
            ),
        )
        invalidateHashWildcardCache()
        return true
    }

    suspend fun deleteHashWildcardRule(rule: HashWildcardRule) {
        dao.deleteHashWildcardRule(rule)
        invalidateHashWildcardCache()
    }

    /** Undo [deleteHashWildcardRule] with the row as it was, switch and all. */
    suspend fun restoreHashWildcardRule(rule: HashWildcardRule) {
        dao.insertHashWildcardRule(rule)
        invalidateHashWildcardCache()
    }

    suspend fun toggleHashWildcardRule(
        id: Long,
        enabled: Boolean,
    ) {
        dao.setHashWildcardRuleEnabled(id, enabled)
        invalidateHashWildcardCache()
    }

    /** See [renewWildcardRule]. */
    suspend fun renewHashWildcardRule(
        id: Long,
        expiresAt: Long?,
    ) {
        dao.renewHashWildcardRule(id, expiresAt)
        invalidateHashWildcardCache()
    }

    suspend fun logBlockedCall(
        number: String,
        isCall: Boolean = true,
        smsBody: String? = null,
        matchReason: String = "",
        confidence: Int = 100,
        timestamp: Long = System.currentTimeMillis(),
        logKey: String? = null,
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
        origid: String? = null,
        simLabel: String? = null,
    ) {
        val normalizedNumber = normalizeLogIdentity(number)
        val inserted =
            dao.insertBlockedCallIgnoringDuplicate(
                BlockedCall(
                    number = normalizedNumber,
                    timestamp = timestamp,
                    isCall = isCall,
                    smsBody = smsBody,
                    matchReason = matchReason,
                    confidence = confidence,
                    logKey = logKey,
                    ruleId = ruleId,
                    reasonCode = BlockReasonCode.fromMatchSource(matchReason),
                    pipelineDiagnostic = pipelineDiagnostic,
                    origid = origid,
                    simLabel = simLabel,
                ),
            )
        if (inserted == -1L) return
        CallShieldWidget.refreshAll(context)
        NotificationHelper.notifyBlocked(
            context,
            number,
            matchReason,
            isCall,
            smsBody,
            databaseRowSource(number, matchReason),
            callerNameFor(number),
            hidesBlockButtons(),
        )
    }

    /** Senior care's Hide block buttons, read after the call or text was already answered. */
    private suspend fun hidesBlockButtons(): Boolean = settingsRepository.seniorCare.first().hidesBlockButtons

    /** The name a blocked alert shows: the contact's, else the private one (see [CallerDisplayName]). */
    private suspend fun callerNameFor(number: String): String? =
        try {
            CallerDisplayName.contactName(context, number) ?: privateNameFor(number)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    /**
     * The source of the row behind a database or prefix-expansion block,
     * found the way that check finds it, so the alert's Not spam can tell the
     * shared database from the user's list subscriptions, whose rows match
     * the same way. A prefix match that found shared rows reports one of them.
     * Null for any other block.
     */
    private suspend fun databaseRowSource(
        number: String,
        matchReason: String,
    ): String? {
        val now = System.currentTimeMillis()
        val forms = equivalentForms(normalizeNumber(number))
        return when (NotificationHelper.notSpamReasonCode(matchReason)) {
            BlockReasonCode.DATABASE -> {
                forms
                    .firstNotNullOfOrNull { form -> dao.findByNumber(form)?.activeDecision(now)?.takeUnless { it.isUserBlocked } }
                    ?.source
            }

            BlockReasonCode.DB_PREFIX_EXPANSION -> {
                val sources =
                    forms
                        .mapNotNull { SpamRepositoryImpl.dbExpansionPrefix(it) }
                        .flatMap { prefix -> dao.sourcesByPrefix(prefix, SpamRepositoryImpl.prefixRangeUpperBound(prefix), now) }
                sources.firstOrNull { NotificationHelper.isSharedDatabaseRow(it) } ?: sources.firstOrNull()
            }

            else -> {
                null
            }
        }
    }

    private val textLogLock = Mutex()

    /**
     * Logs a flagged text once. Google Messages and Samsung Messages are read
     * by both the SMS receiver and the notification listener, so one text
     * arrives twice, by paths that see it differently: a notification
     * truncates the body or carries none, number formats differ, and the
     * listener's reason carries an rcs_ prefix. So a sighting repeats one
     * logged from the same canonical sender inside [TEXT_DUPLICATE_WINDOW_MS]
     * when their bodies can be the same text ([sameFlaggedText]); a second,
     * different text from that sender gets its own row. The lock stops two
     * sightings that arrive together from both passing the check.
     *
     * @return true when this sighting was logged, false when it repeated one.
     */
    suspend fun logFlaggedText(
        number: String,
        smsBody: String?,
        matchReason: String,
        confidence: Int,
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
        timestamp: Long = System.currentTimeMillis(),
    ): Boolean =
        textLogLock.withLock {
            val sender = normalizeLogIdentity(number)
            // Every sighting, repeats too: the notification copy can be cut
            // short before the number and still be the one that got logged.
            rememberCallbackNumbersFrom(sender, smsBody, timestamp)
            val recent = dao.flaggedTextsSince(sender, timestamp - TEXT_DUPLICATE_WINDOW_MS)
            val listener = fromListener(matchReason)
            val repeat = recent.any { sameFlaggedText(it.body, smsBody, samePath = fromListener(it.matchReason) == listener) }
            if (repeat) return@withLock false
            logBlockedCall(
                number = number,
                isCall = false,
                smsBody = smsBody,
                matchReason = matchReason,
                confidence = confidence,
                timestamp = timestamp,
                ruleId = ruleId,
                pipelineDiagnostic = pipelineDiagnostic,
            )
            true
        }

    /** Keeps the numbers a flagged text that gets no log row of its own asks the reader to call. */
    suspend fun rememberCallbackNumbers(
        sender: String,
        smsBody: String?,
        timestamp: Long = System.currentTimeMillis(),
    ) = rememberCallbackNumbersFrom(normalizeLogIdentity(sender), smsBody, timestamp)

    /**
     * Forgets the numbers from [sender]'s flagged texts, and the number itself
     * in any of its [forms] as a callback number, once the user says it isn't spam.
     */
    suspend fun forgetFlaggedTextNumbers(
        sender: String,
        forms: List<String>,
    ) = dao.deleteFlaggedTextNumbers(normalizeLogIdentity(sender), forms)

    /** Keeps the numbers a flagged text asks the reader to call, for [FLAGGED_TEXT_NUMBER_TTL_MS]. */
    private suspend fun rememberCallbackNumbersFrom(
        sender: String,
        smsBody: String?,
        timestamp: Long,
    ) {
        if (smsBody.isNullOrBlank()) return
        val canonicalizer = PhoneIdentityCanonicalizer.cachedFromContext(context)
        val nanpHome = PhoneIdentityCanonicalizer.readsBareDigitsAsNanp(canonicalizer.homeRegionIso)
        val numbers = SmsContentAnalyzer.extractCallbackNumbers(smsBody, nanpHome, canonicalizer::nationalToE164)
        if (numbers.isEmpty()) return
        dao.upsertFlaggedTextNumbers(numbers.map { FlaggedTextNumber(number = it, sender = sender, seenAt = timestamp) })
        dao.deleteFlaggedTextNumbersBefore(timestamp - FLAGGED_TEXT_NUMBER_TTL_MS)
        dao.trimFlaggedTextNumbers(MAX_FLAGGED_TEXT_NUMBERS)
    }

    /** CallShield's latest block of a call or text from one of [forms], within [OutgoingCallGuard.RECENT_BLOCK_MS] of [now], or null. */
    suspend fun lastBlockFrom(
        forms: List<String>,
        now: Long,
    ): BlockedCall? = forms.takeIf { it.isNotEmpty() }?.let { dao.lastBlockFrom(it, now - OutgoingCallGuard.RECENT_BLOCK_MS) }

    /** When one of [forms] last appeared in a flagged text, within [FLAGGED_TEXT_NUMBER_TTL_MS] of [now], or null. */
    suspend fun lastFlaggedTextSighting(
        forms: List<String>,
        now: Long,
    ): Long? = forms.takeIf { it.isNotEmpty() }?.let { dao.lastFlaggedTextSighting(it, now - FLAGGED_TEXT_NUMBER_TTL_MS) }

    /**
     * Retain an allowed safety-floor decision for auditability without
     * presenting it as a block or sending a blocked notification.
     */
    suspend fun logScreeningExemption(
        number: String,
        isCall: Boolean = false,
        smsBody: String? = null,
        matchReason: String,
        type: String = "safety_floor",
        confidence: Int = 100,
        timestamp: Long = System.currentTimeMillis(),
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
    ) {
        val normalizedNumber = normalizeLogIdentity(number)
        val inserted =
            dao.insertBlockedCallIgnoringDuplicate(
                BlockedCall(
                    number = normalizedNumber,
                    timestamp = timestamp,
                    type = type,
                    wasBlocked = false,
                    isCall = isCall,
                    smsBody = smsBody,
                    matchReason = matchReason,
                    confidence = confidence,
                    ruleId = ruleId,
                    reasonCode = BlockReasonCode.fromMatchSource(matchReason),
                    pipelineDiagnostic = pipelineDiagnostic,
                ),
            )
        if (inserted != -1L) CallShieldWidget.refreshAll(context)
    }

    /**
     * Retain a fail-open decision whose checker chain was incomplete. This is
     * deliberately a non-blocked log row: the user should see that protection
     * degraded without mistaking the diagnostic for a spam verdict.
     */
    suspend fun logScreeningDiagnostic(
        number: String,
        isCall: Boolean = true,
        smsBody: String? = null,
        pipelineDiagnostic: String,
        timestamp: Long = System.currentTimeMillis(),
    ) {
        val normalizedNumber = normalizeLogIdentity(number)
        val inserted =
            dao.insertBlockedCallIgnoringDuplicate(
                BlockedCall(
                    number = normalizedNumber,
                    timestamp = timestamp,
                    type = "screening_diagnostic",
                    wasBlocked = false,
                    isCall = isCall,
                    smsBody = smsBody,
                    matchReason = BlockReasonCode.PIPELINE_DIAGNOSTIC.wireValue,
                    confidence = 0,
                    logKey = "screening-diagnostic|$normalizedNumber|$timestamp|${pipelineDiagnostic.hashCode()}",
                    reasonCode = BlockReasonCode.PIPELINE_DIAGNOSTIC,
                    pipelineDiagnostic = pipelineDiagnostic,
                ),
            )
        if (inserted != -1L) CallShieldWidget.refreshAll(context)
    }

    suspend fun enqueuePendingBlockedCallLog(
        idempotencyKey: String,
        number: String,
        isCall: Boolean = true,
        smsBody: String? = null,
        matchReason: String = "",
        confidence: Int = 100,
        timestamp: Long = System.currentTimeMillis(),
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
        origid: String? = null,
        simLabel: String? = null,
    ) {
        dao.insertPendingBlockedCallLog(
            PendingBlockedCallLog(
                idempotencyKey = idempotencyKey,
                number = normalizeLogIdentity(number),
                timestamp = timestamp,
                isCall = isCall,
                smsBody = smsBody,
                matchReason = matchReason,
                confidence = confidence,
                ruleId = ruleId,
                reasonCode = BlockReasonCode.fromMatchSource(matchReason),
                pipelineDiagnostic = pipelineDiagnostic,
                origid = origid,
                simLabel = simLabel,
            ),
        )
    }

    suspend fun flushPendingBlockedCallLogs(
        now: Long = System.currentTimeMillis(),
        limit: Int = PENDING_LOG_BATCH_LIMIT,
    ): Int {
        var consumed = 0
        val pendingLogs = dao.getReadyPendingBlockedCallLogs(now, limit)
        for (pendingLog in pendingLogs) {
            try {
                val inserted = dao.consumePendingBlockedCallLog(pendingLog)
                if (inserted != -1L) {
                    CallShieldWidget.refreshAll(context)
                    NotificationHelper.notifyBlocked(
                        context = context,
                        number = pendingLog.number,
                        reason = pendingLog.matchReason,
                        isCall = pendingLog.isCall,
                        smsBody = pendingLog.smsBody,
                        rowSource = databaseRowSource(pendingLog.number, pendingLog.matchReason),
                        callerName = callerNameFor(pendingLog.number),
                        hideBlock = hidesBlockButtons(),
                    )
                }
                consumed++
            } catch (_: Exception) {
                dao.markPendingBlockedCallLogFailed(
                    idempotencyKey = pendingLog.idempotencyKey,
                    nextAttemptAt = now + PENDING_LOG_RETRY_DELAY_MS,
                )
            }
        }
        return consumed
    }

    suspend fun getPendingBlockedCallLogCount(): Int = dao.getPendingBlockedCallLogCount()

    /**
     * Writes the SIM onto the calls logged since [since] that don't have one yet,
     * and returns how many still don't. Android tells a screening app nothing about
     * the SIM, so it's read from the phone's own call log, which has the call only
     * once it's over. Always 0 on a phone with one SIM, or without the permissions.
     */
    suspend fun fillCallSims(since: Long): Int =
        withContext(Dispatchers.IO) {
            val sims = PhoneSubscriptionHelper.multiSimBadges(context)
            val calls = if (sims.isEmpty()) emptyList() else dao.callsWithoutSim(since, SIM_FILL_LIMIT)
            if (calls.isEmpty()) return@withContext 0
            val phoneLog =
                CallLogSims.read(context, sims, from = calls.last().timestamp, to = calls.first().timestamp, normalize = normalizeLogIdentity)
                    ?: return@withContext 0
            val found = calls.mapNotNull { call -> CallLogSims.simOf(call, phoneLog)?.let { call.id to it } }.toMap()
            if (found.isNotEmpty()) dao.setCallSims(found)
            calls.size - found.size
        }

    suspend fun insertBlockedCall(call: BlockedCall) =
        dao.insertBlockedCall(
            BlockedCall(
                id = call.id,
                number = normalizeLogIdentity(call.number),
                timestamp = call.timestamp,
                type = call.type,
                wasBlocked = call.wasBlocked,
                isCall = call.isCall,
                smsBody = call.smsBody,
                matchReason = call.matchReason,
                confidence = call.confidence,
                logKey = call.logKey,
                ruleId = call.ruleId,
                reasonCode = call.reasonCode,
                pipelineDiagnostic = call.pipelineDiagnostic,
                origid = call.origid,
                simLabel = call.simLabel,
            ),
        )

    fun getBlockedCalls(): Flow<List<BlockedCall>> = dao.getBlockedCalls()

    suspend fun readBlockedCallsBatch(
        beforeTimestamp: Long,
        beforeId: Long,
        limit: Int,
    ): List<BlockedCall> = dao.readBlockedCallsBatch(beforeTimestamp, beforeId, limit)

    fun observeBlockedCallsForNumber(number: String): Flow<List<BlockedCall>> = dao.observeBlockedCallsForNumber(number)

    fun observeRecentLog(limit: Int): Flow<List<BlockedCall>> = dao.observeRecentLog(limit)

    fun pageBlockedCalls(filter: LogFilter): PagingSource<Int, BlockedCall> = dao.pageBlockedCalls(filter.isCall, filter.reasonCodes == null, filter.reasonCodes.orEmpty(), filter.since)

    fun pageGroupedBlockedCalls(filter: LogFilter): PagingSource<Int, BlockedCallGroup> = dao.pageGroupedBlockedCalls(filter.isCall, filter.reasonCodes == null, filter.reasonCodes.orEmpty(), filter.since)

    fun observeLogReasonCodes(): Flow<List<String>> = dao.observeLogReasonCodes()

    fun observeLogCount(): Flow<Int> = dao.observeLogCount()

    fun observeLogCallCount(): Flow<Int> = dao.observeLogCallCount()

    fun observeLogSmsCount(): Flow<Int> = dao.observeLogSmsCount()

    fun observeLogReasonCounts(): Flow<List<LogAggregate>> = dao.observeLogReasonCounts()

    fun observeLogReasonCountsSince(since: Long): Flow<List<LogAggregate>> = dao.observeLogReasonCountsSince(since)

    fun observeLogHourCounts(): Flow<List<LogAggregate>> = dao.observeLogHourCounts()

    fun observeLogDayCounts(since: Long): Flow<List<LogAggregate>> = dao.observeLogDayCounts(since)

    fun observeLogNumberCounts(limit: Int): Flow<List<LogAggregate>> = dao.observeLogNumberCounts(limit)

    fun observeLogAreaCodeCounts(limit: Int): Flow<List<LogAggregate>> = dao.observeLogAreaCodeCounts(limit)

    fun observeLogNanpSightingsSince(
        since: Long,
        limit: Int,
    ): Flow<List<NumberSighting>> = dao.observeLogNanpSightingsSince(since, limit)

    fun observeLogCountBetween(
        start: Long,
        end: Long,
    ): Flow<Int> = dao.observeLogCountBetween(start, end)

    fun getBlockedCallsByReasonCode(reasonCode: BlockReasonCode): Flow<List<BlockedCall>> = dao.getBlockedCallsByReasonCode(reasonCode)

    fun getBlockedCallsOnly(): Flow<List<BlockedCall>> = dao.getBlockedCallsOnly()

    fun getBlockedSmsOnly(): Flow<List<BlockedCall>> = dao.getBlockedSmsOnly()

    fun getTotalBlockedCount(): Flow<Int> = dao.getTotalBlockedCount()

    fun getBlockedCountSince(since: Long): Flow<Int> = dao.getBlockedCountSince(since)

    fun getBlockedCountSinceByType(
        since: Long,
        isCall: Boolean,
    ): Flow<Int> = dao.getBlockedCountSinceByType(since, isCall)

    fun getBlockedCountBetween(
        start: Long,
        end: Long,
    ): Flow<Int> = dao.getBlockedCountBetween(start, end)

    fun getAllSpamNumbers(): Flow<List<SpamNumber>> = dao.getAllSpamNumbers()

    fun observeNumber(number: String): Flow<SpamNumber?> = dao.observeNumber(number)

    fun pageSpamNumbers(
        type: String,
        source: String,
        trending: Collection<String> = emptyList(),
    ): PagingSource<Int, SpamNumber> =
        // Sorted first, so a list over the limit keeps the same numbers whatever order its set iterates in.
        dao.pageSpamNumbers(type, source, trending.sorted().take(MAX_TRENDING_FILTER))

    fun getUserBlockedNumbers(): Flow<List<SpamNumber>> =
        dao.getUserBlockedNumbers().map { rows ->
            val now = System.currentTimeMillis()
            rows.mapNotNull { it.activeDecision(now) }.filter { it.isUserBlocked }
        }

    fun observeUserBlockedHitCounts(): Flow<Map<String, Int>> = dao.observeUserBlockedHitCounts().map { counts -> counts.associate { it.number to it.cnt } }

    suspend fun getSpamCount(): Int = dao.getSpamCount()

    fun observeSpamCount(): Flow<Int> = dao.observeSpamCount()

    suspend fun clearCallLog() = dao.clearCallLog()

    /** Clear the log and return the rows it held, so an Undo can put them back. */
    suspend fun clearCallLogUndoable(): List<BlockedCall> {
        var cleared = emptyList<BlockedCall>()
        runInTransaction {
            cleared = dao.getAllCallLogOnce()
            dao.clearCallLog()
        }
        return cleared
    }

    suspend fun restoreCallLog(calls: List<BlockedCall>) {
        if (calls.isNotEmpty()) dao.insertBlockedCalls(calls)
    }

    suspend fun deleteBlockedCall(call: BlockedCall) = dao.deleteBlockedCall(call)

    fun pageSearchNumbers(query: String): PagingSource<Int, SpamNumber> {
        val (escaped, digitsQuery) = searchArguments(query)
        return dao.pageSearchNumbers(escaped, digitsQuery)
    }

    fun observeSearchCount(query: String): Flow<Int> {
        val (escaped, digitsQuery) = searchArguments(query)
        return dao.observeSearchCount(escaped, digitsQuery)
    }

    private fun searchArguments(query: String): Pair<String, String> {
        // Numbers are stored canonical (+E.164). Also search the digit-stripped
        // form so a user-typed "555-123-4567" / "(555) 123-4567" matches the
        // stored "+15551234567". Only when the query is meaningfully phone-like,
        // to avoid a stray digit in a text query widening results.
        // A national number's leading 0 isn't stored either.
        val digits = filterAsciiDigits(query).trimStart('0')
        val digitsQuery = if (digits.length >= MIN_SEARCH_DIGITS) digits else ""
        return escapeLikeQuery(query) to digitsQuery
    }

    /** Live trusted entries with their private names and notes opened, for screens. */
    fun getAllWhitelist(): Flow<List<WhitelistEntry>> =
        dao
            .getAllWhitelist()
            .map { rows ->
                val now = System.currentTimeMillis()
                rows.filterNot { it.isExpired(now) }.map { it.openedPrivateFields() }
            }.flowOn(Dispatchers.IO)

    fun getEmergencyContacts(): Flow<List<WhitelistEntry>> =
        dao
            .getEmergencyContacts()
            .map { rows ->
                val now = System.currentTimeMillis()
                rows.filterNot { it.isExpired(now) }.map { it.openedPrivateFields() }
            }.flowOn(Dispatchers.IO)

    /**
     * @param rangeDigits the number block a permanent entry covers (see
     *   [WhitelistEntry.rangeDigits]); null keeps what an existing permanent
     *   entry for the number already covers.
     * @return true when the number is whitelisted afterwards; false when refused (invalid input or a permanent block wins).
     */
    suspend fun addToWhitelist(
        number: String,
        description: String = "",
        isEmergency: Boolean = false,
        expiresAt: Long? = null,
        rangeDigits: Int? = null,
        // A restore: an allow or block this phone already has stays, unless it's
        // temporary and the backup's allow is permanent. Without it a backup's
        // plain allow turned an emergency allow into an ordinary one, or a
        // permanent one temporary.
        keepLocal: Boolean = false,
        // The private name to show for the caller; null keeps the one an entry
        // for the number already has, so re-allowing never drops it.
        name: String? = null,
        // The reminder question, kept the same way as the name.
        reminder: String? = null,
    ): Boolean {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return false
        // Sealed before the transaction, so no Keystore call holds the database.
        val storedNote = storedNote(description)
        val storedName = name?.let(::storedName)
        val storedReminder = reminder?.let(::storedReminder)
        // Atomic check-then-act — see blockNumber. Prevents a half-applied trust
        // change on process death and interleaving with a concurrent block.
        var whitelisted = false
        runInTransaction {
            cleanupExpiredTemporaryDecisions()
            val existingSpam = equivalentForms(normalized).mapNotNull { dao.findByNumber(it) }
            // A local decision outlasts the backup's when it's permanent or both are temporary.
            val outlasts = { localExpiresAt: Long? -> localExpiresAt == null || expiresAt != null }
            val keptHere =
                keepLocal &&
                    (
                        existingSpam.any { it.isUserBlocked && outlasts(it.expiresAt) } ||
                            equivalentForms(normalized).mapNotNull { dao.findWhitelistEntry(it) }.any { outlasts(it.expiresAt) }
                    )
            val permanentUserBlock = existingSpam.any { it.isUserBlocked && it.expiresAt == null }
            // A temporary allow has nothing to add to a permanent one. Written over
            // it, the number stopped being trusted when the time ran out, and its
            // question, photo and ring sound went with it.
            val permanentAllow =
                expiresAt != null && equivalentForms(normalized).any { form -> dao.findWhitelistEntry(form)?.let { it.expiresAt == null } == true }
            if (!keptHere && !permanentUserBlock && permanentAllow) {
                whitelisted = true
            } else if (!keptHere && !(expiresAt != null && permanentUserBlock)) {
                clearBlocksForAllow(existingSpam, expiresAt)
                val range = rangeDigits ?: dao.findWhitelistEntry(normalized)?.takeIf { it.expiresAt == null }?.rangeDigits ?: 0
                // Re-allowing a number keeps what its entry already carries: the
                // name and reminder unless new ones came, and its photo and ring
                // sound, which only the entry's editor changes.
                val existing = equivalentForms(normalized).firstNotNullOfOrNull { dao.findWhitelistEntry(it) }
                // A number first added on its own hides the range entry it was
                // covered by, so it takes that entry's question, photo and ring
                // sound. The name can be the whole office's, so it doesn't.
                val carried = existing ?: equivalentForms(normalized).firstNotNullOfOrNull { dao.findWhitelistRangeEntry(it) }
                val entry =
                    WhitelistEntry(
                        number = normalized,
                        description = storedNote,
                        isEmergency = isEmergency && expiresAt == null,
                        expiresAt = expiresAt,
                        name = storedName ?: existing?.name.orEmpty(),
                        reminder = storedReminder ?: carried?.reminder.orEmpty(),
                        photoFile = carried?.photoFile.orEmpty(),
                        ringFile = carried?.ringFile.orEmpty(),
                    )
                dao.insertWhitelistEntry(entry.copy(rangeDigits = if (entry.canCover(range)) range else 0))
                whitelisted = true
            } else if (keptHere) {
                // The allow already on this phone stays as it is, but a name or
                // reminder it doesn't have yet comes from the backup.
                val restoredName = storedName.orEmpty()
                val restoredReminder = storedReminder.orEmpty()
                if (restoredName.isNotBlank() || restoredReminder.isNotBlank()) {
                    equivalentForms(normalized)
                        .mapNotNull { dao.findWhitelistEntry(it) }
                        .filter { it.name.isBlank() || it.reminder.isBlank() }
                        .forEach {
                            dao.setWhitelistText(it.id, it.name.ifBlank { restoredName }, it.description, it.reminder.ifBlank { restoredReminder })
                        }
                }
            }
        }
        return whitelisted
    }

    suspend fun removeFromWhitelist(entry: WhitelistEntry) = dao.deleteWhitelistEntry(entry)

    /**
     * Undo [removeFromWhitelist] with the row as it was. Re-adding it through
     * [addToWhitelist] dropped its expiry, so a temporary allow came back for good.
     * A block made since the removal gives way as it would to [addToWhitelist],
     * so the number is never left both allowed and blocked. A photo or ring it
     * shared can have been deleted from the other entry in the meantime, and the
     * row comes back without it.
     */
    suspend fun restoreWhitelistEntry(entry: WhitelistEntry) {
        val (photo, ring) =
            withContext(Dispatchers.IO) {
                listOf(entry.photoFile, entry.ringFile).map { file -> file.takeIf { TrustedMedia.file(context, it) != null }.orEmpty() }
            }
        // The row comes back from a screen, opened; it goes back sealed.
        val stored =
            entry.copy(
                name = storedName(entry.name),
                description = storedNote(entry.description),
                reminder = storedReminder(entry.reminder),
                photoFile = photo,
                ringFile = ring,
            )
        runInTransaction {
            val existingSpam = equivalentForms(stored.number).mapNotNull { dao.findByNumber(it) }
            val permanentUserBlock = existingSpam.any { it.isUserBlocked && it.expiresAt == null }
            if (!(stored.expiresAt != null && permanentUserBlock)) {
                clearBlocksForAllow(existingSpam, stored.expiresAt)
                dao.insertWhitelistEntry(stored)
            }
        }
    }

    /**
     * Sets a trusted entry's private name and note. Returns the entry as it
     * was (still sealed, which this takes back as it is), for an Undo, or
     * null when it's gone.
     */
    suspend fun setWhitelistName(
        id: Long,
        name: String,
        note: String,
        // The reminder question; null keeps the one the entry has.
        reminder: String? = null,
    ): WhitelistEntry? {
        val storedName = storedName(name)
        val storedNote = storedNote(note)
        val storedReminder = reminder?.let(::storedReminder)
        var previous: WhitelistEntry? = null
        runInTransaction {
            val entry = dao.findWhitelistEntryById(id)
            if (entry != null) {
                dao.setWhitelistText(id, storedName, storedNote, storedReminder ?: entry.reminder)
                previous = entry
            }
        }
        return previous
    }

    /**
     * Points a trusted entry at a new photo file ("" for none). Returns the
     * file it named before ("" for none), or null when the entry is gone. The
     * old file stays until [forgetUnusedTrustedMedia] finds nothing naming it.
     */
    suspend fun setWhitelistPhoto(
        id: Long,
        photoFile: String,
    ): String? {
        var previous: String? = null
        runInTransaction {
            val entry = dao.findWhitelistEntryById(id)
            if (entry != null && dao.setWhitelistPhoto(id, photoFile) > 0) previous = entry.photoFile
        }
        return previous
    }

    /** [setWhitelistPhoto] for the entry's ring sound. */
    suspend fun setWhitelistRing(
        id: Long,
        ringFile: String,
    ): String? {
        var previous: String? = null
        runInTransaction {
            val entry = dao.findWhitelistEntryById(id)
            if (entry != null && dao.setWhitelistRing(id, ringFile) > 0) previous = entry.ringFile
        }
        return previous
    }

    /**
     * Puts [photoFile] and [ringFile] back on [number]'s entry where it has
     * none. A restore that replaced the trusted list calls it inside its own
     * transaction for the numbers it brought back.
     */
    suspend fun restoreTrustedMedia(
        number: String,
        photoFile: String,
        ringFile: String,
    ) {
        val entry = equivalentForms(number).firstNotNullOfOrNull { dao.findWhitelistEntry(it) } ?: return
        if (entry.photoFile.isEmpty() && photoFile.isNotEmpty()) dao.setWhitelistPhoto(entry.id, photoFile)
        if (entry.ringFile.isEmpty() && ringFile.isNotEmpty()) dao.setWhitelistRing(entry.id, ringFile)
    }

    /**
     * Deletes every trusted photo and ring sound file no entry names any more:
     * the entry was removed, or its file replaced. [alsoNamed] are files
     * something else still uses (senior care's own sounds). Runs once the Undo for a
     * removal has passed, and when the app starts. Returns how many went.
     */
    suspend fun forgetUnusedTrustedMedia(alsoNamed: Set<String> = emptySet()): Int {
        val named = dao.getTrustedMediaFiles().toSet() + alsoNamed
        return withContext(Dispatchers.IO) { TrustedMedia.deleteAllExcept(context, named) }
    }

    /**
     * Deletes [files] no entry names, after an entry was removed or its photo or
     * ring sound was replaced or taken off. Only these: another removal may
     * still be waiting on its own Undo. A number added inside a trusted block
     * shares the block's files, so the one that changes must leave the other's
     * in place. [alsoNamed] are files something else still uses.
     */
    suspend fun forgetTrustedMediaFiles(
        files: List<String>,
        alsoNamed: Set<String>,
    ) {
        val named = dao.getTrustedMediaFiles().toSet() + alsoNamed
        withContext(Dispatchers.IO) { files.filterNot(named::contains).forEach { TrustedMedia.delete(context, it) } }
    }

    /**
     * The live trusted entry for [number] in any stored spelling, else a
     * permanent entry covering it as part of its block, with its private text
     * opened. For screens and for the call popup once the call rings; never
     * for screening itself.
     */
    suspend fun trustedEntryFor(number: String): WhitelistEntry? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return null
        val now = System.currentTimeMillis()
        val forms = equivalentForms(normalized)
        val entry =
            forms.firstNotNullOfOrNull { form -> dao.findWhitelistEntry(form)?.takeUnless { it.isExpired(now) } }
                ?: forms.firstNotNullOfOrNull { dao.findWhitelistRangeEntry(it) }
        return entry?.openedPrivateFields()
    }

    /**
     * The private name for [number]: an entry for the number in any stored
     * spelling, else a permanent entry covering it as part of its block.
     * Opened, so it's for showing; a name this phone can't open counts as none.
     */
    suspend fun privateNameFor(number: String): String? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return null
        val forms = equivalentForms(normalized)
        val stored =
            dao
                .findNamedWhitelistEntries(forms, System.currentTimeMillis())
                .minByOrNull { forms.indexOf(it.number) }
                ?.name
                ?: if (dao.hasNamedWhitelistRange()) forms.firstNotNullOfOrNull { dao.findWhitelistRangeEntry(it) }?.name else null
        return stored?.let(PrivateText::open)?.takeIf { it.isNotBlank() }
    }

    /** [privateNameFor] for many numbers at once, keyed by the number as given; numbers without a name are left out. */
    suspend fun privateNamesFor(numbers: Collection<String>): Map<String, String> {
        val formsByNumber =
            numbers
                .distinct()
                .associateWith { number -> normalizeNumber(number).takeIf { it.isNotBlank() }?.let(equivalentForms).orEmpty() }
        val now = System.currentTimeMillis()
        val nameByForm =
            formsByNumber.values
                .flatten()
                .distinct()
                .chunked(MAX_TRENDING_FILTER)
                .flatMap { chunk -> dao.findNamedWhitelistEntries(chunk, now) }
                .associate { it.number to PrivateText.open(it.name) }
                .filterValues { it.isNotBlank() }
        val names = mutableMapOf<String, String>()
        formsByNumber.forEach { (number, forms) -> forms.firstNotNullOfOrNull { nameByForm[it] }?.let { names[number] = it } }
        if (names.size < formsByNumber.size && dao.hasNamedWhitelistRange()) {
            formsByNumber
                .filterKeys { it !in names }
                .forEach { (number, forms) ->
                    forms
                        .firstNotNullOfOrNull { dao.findWhitelistRangeEntry(it) }
                        ?.name
                        ?.let(PrivateText::open)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { names[number] = it }
                }
        }
        return names
    }

    /** Permanent trusted entries, opened for an export the user makes. */
    suspend fun getPermanentWhitelist(): List<WhitelistEntry> = withContext(Dispatchers.IO) { dao.getPermanentWhitelist().map { it.openedPrivateFields() } }

    /**
     * Seals every trusted name and note still stored plain: rows from before
     * encryption, or ones written while the Keystore couldn't seal. One row
     * at a time and only while the row still says what was read, so a long
     * list never holds the database and an edit made meanwhile wins. True
     * when nothing is left plain.
     */
    suspend fun sealPlainTrustedFields(): Boolean {
        var allSealed = true
        for (row in dao.getAllWhitelist().first()) {
            val name = PrivateText.seal(row.name)
            val note = PrivateText.seal(row.description)
            if (name != row.name || note != row.description) {
                if (dao.replaceWhitelistText(row.id, name, note, row.name, row.description) == 0) allSealed = false
            }
            if (!isStoredSealed(name) || !isStoredSealed(note)) allSealed = false
        }
        return allSealed
    }

    private fun isStoredSealed(stored: String) = stored.isEmpty() || PrivateText.isSealed(stored)

    /** A private name as stored: sanitized and sealed, or kept as it is when it's already sealed. */
    private fun storedName(name: String): String = if (PrivateText.isSealed(name)) name else PrivateText.seal(CallerDisplayName.sanitize(name))

    /** A private note as stored: trimmed and sealed, or kept as it is when it's already sealed. */
    private fun storedNote(note: String): String = if (PrivateText.isSealed(note)) note else PrivateText.seal(note.trim())

    /** A reminder question as stored: one line, capped and sealed, or kept as it is when it's already sealed. */
    private fun storedReminder(reminder: String): String = if (PrivateText.isSealed(reminder)) reminder else PrivateText.seal(TrustedReminder.sanitize(reminder))

    /** What [importTrustedEntries] did. */
    data class TrustedImportCounts(
        val added: Int,
        val updated: Int,
        val skipped: Int,
    )

    /**
     * Adds every entry to the trusted list, or gives an entry already there
     * the imported name and note. A blank name or note leaves the existing
     * one. Chunked like the blocklist import, so screening never waits on
     * one long write.
     */
    suspend fun importTrustedEntries(entries: List<TrustedTransferEntry>): TrustedImportCounts {
        var added = 0
        var updated = 0
        var skipped = 0
        for (chunk in entries.chunked(IMPORT_TRANSACTION_CHUNK)) {
            // An import brings plain text; it's sealed here, before the transaction.
            val sealed = chunk.map { (number, name, note) -> Triple(number, storedName(name), storedNote(note)) }
            runInTransaction {
                for ((number, name, note) in sealed) {
                    val normalized = normalizeNumber(number)
                    val existing =
                        normalized
                            .takeIf { it.isNotBlank() }
                            ?.let { equivalentForms(it).firstNotNullOfOrNull { form -> dao.findWhitelistEntry(form) } }
                    when {
                        normalized.isBlank() -> {
                            skipped++
                        }

                        existing != null && existing.expiresAt == null -> {
                            dao.setWhitelistName(
                                existing.id,
                                name.ifBlank { existing.name },
                                note.ifBlank { existing.description },
                            )
                            updated++
                        }

                        addToWhitelist(normalized, note, name = name.ifBlank { null }) -> {
                            added++
                        }

                        else -> {
                            skipped++
                        }
                    }
                }
            }
        }
        return TrustedImportCounts(added, updated, skipped)
    }

    fun observeInboundOnlyNumbers(): Flow<List<InboundOnlyNumber>> = dao.observeInboundOnlyNumbers()

    suspend fun getInboundOnlyNumbers(): List<InboundOnlyNumber> = dao.getInboundOnlyNumbers()

    /**
     * The mark covering [number] in any of its stored spellings, or null. An
     * emergency number never counts as marked, even if a row for one was
     * restored from somewhere.
     */
    suspend fun findInboundOnly(number: String): InboundOnlyNumber? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank() || EmergencyNumberFloor.isProtected(normalized)) return null
        return dao.findInboundOnly(equivalentForms(normalized))
    }

    /**
     * Mark [number] as one that never calls the user. Blocks, allows and
     * reports are left as they are, so removing the mark puts everything
     * back. Null when the number can't take one: an emergency number, or
     * too short to be a company's published line.
     */
    suspend fun markInboundOnly(
        number: String,
        description: String = "",
        addedAt: Long = System.currentTimeMillis(),
    ): InboundOnlyNumber? {
        val normalized = normalizeNumber(number)
        if (!InboundOnlyNumber.canMark(normalized) || EmergencyNumberFloor.isProtected(normalized)) return null
        val entry = InboundOnlyNumber(normalized, description.trim(), addedAt)
        runInTransaction {
            // One row per number, whichever spelling an older mark was saved in.
            dao.deleteInboundOnly(equivalentForms(normalized))
            dao.insertInboundOnly(entry)
        }
        return entry
    }

    /** Remove the mark from [number] in every spelling; returns the removed row, for an Undo. */
    suspend fun unmarkInboundOnly(number: String): InboundOnlyNumber? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return null
        val forms = equivalentForms(normalized)
        var removed: InboundOnlyNumber? = null
        runInTransaction {
            removed = dao.findInboundOnly(forms)
            dao.deleteInboundOnly(forms)
        }
        return removed
    }

    /** Put back a row [unmarkInboundOnly] removed, with its note and date. */
    suspend fun restoreInboundOnly(entry: InboundOnlyNumber) = dao.insertInboundOnly(entry)

    /** Clears the blocks an allow expiring at [allowExpiresAt] overrides: all of them, or only temporary ones for a temporary allow. */
    private suspend fun clearBlocksForAllow(
        existingSpam: List<SpamNumber>,
        allowExpiresAt: Long?,
    ) {
        existingSpam
            .filter { allowExpiresAt == null || it.expiresAt != null }
            .forEach { row ->
                when (val resolution = resolveSpamNumberForWhitelist(row)) {
                    SpamNumberWhitelistResolution.None -> Unit
                    is SpamNumberWhitelistResolution.Update -> dao.insertNumber(resolution.number)
                    is SpamNumberWhitelistResolution.Delete -> dao.deleteNumber(resolution.number)
                }
            }
    }

    suspend fun setWhitelistEmergency(
        id: Long,
        emergency: Boolean,
    ) = dao.setWhitelistEmergency(id, emergency)

    /** @return false when the entry is gone or can't cover a block that size (temporary, or too short a number). */
    suspend fun setWhitelistRange(
        id: Long,
        rangeDigits: Int,
    ): Boolean {
        var applied = false
        runInTransaction {
            val entry = dao.findWhitelistEntryById(id)
            if (entry != null && entry.canCover(rangeDigits)) {
                dao.setWhitelistRange(id, rangeDigits)
                applied = true
            }
        }
        return applied
    }

    suspend fun cleanupOldLogs() {
        cleanupExpiredTemporaryDecisions()
        if (settingsRepository.autoCleanupEnabled.first()) {
            val days = settingsRepository.cleanupDays.first().coerceAtLeast(MIN_CLEANUP_DAYS)
            val cutoff = System.currentTimeMillis() - days * MILLIS_PER_DAY
            dao.deleteLogOlderThan(cutoff)
        }
    }

    suspend fun cleanupExpiredTemporaryDecisions(
        now: Long = System.currentTimeMillis(),
    ): Int {
        val removedUserBlocks = dao.deleteExpiredUserOwnedBlocks(now)
        val clearedSyncedFlags = dao.clearExpiredSyncedUserBlockFlags(now)
        val removedWhitelistRows = dao.deleteExpiredWhitelistEntries(now)
        return removedUserBlocks + clearedSyncedFlags + removedWhitelistRows
    }

    fun observeAllPrefixes(): Flow<List<SpamPrefix>> = dao.observeAllPrefixes()

    fun getAllKeywordRules(): Flow<List<SmsKeywordRule>> = dao.getAllKeywordRules()

    suspend fun addKeywordRule(
        keyword: String,
        caseSensitive: Boolean = false,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        ignoreAccents: Boolean = false,
    ) {
        val trimmedKeyword = keyword.trim()
        if (trimmedKeyword.isBlank()) return
        dao.insertKeywordRule(
            SmsKeywordRule(
                keyword = trimmedKeyword,
                caseSensitive = caseSensitive,
                description = description.trim(),
                scheduleDays = schedule.daysMask,
                scheduleStartHour = schedule.startHour.coerceIn(0, MAX_SCHEDULE_HOUR),
                scheduleEndHour = schedule.endHour.coerceIn(0, MAX_SCHEDULE_HOUR),
                ignoreAccents = ignoreAccents,
            ),
        )
        invalidateKeywordCache()
    }

    /**
     * Adds the phrases of [preset] the list doesn't have yet, matched without
     * regard to case or spacing, and returns how many it added. A keyword the
     * user already has keeps their rule as it is.
     */
    suspend fun addKeywordPreset(preset: KeywordPreset): Int {
        val missing = preset.missingFrom(dao.getAllKeywords())
        if (missing.isEmpty()) return 0
        dao.insertKeywordRulesIfAbsent(preset.newRules(missing))
        invalidateKeywordCache()
        return missing.size
    }

    /**
     * Adds the [entries] the list doesn't have yet, all of them or none, and
     * returns the new rules' ids. A keyword already in the list
     * ([SmsKeywordRule.listKey]) keeps its rule, switch and schedule.
     */
    suspend fun importKeywordRules(entries: List<KeywordTransferEntry>): List<Long> {
        var added = emptyList<Long>()
        runInTransaction {
            val have = dao.getAllKeywords().mapTo(HashSet()) { SmsKeywordRule.listKey(it) }
            val rules =
                entries.filter { have.add(SmsKeywordRule.listKey(it.keyword)) }.map {
                    SmsKeywordRule(
                        keyword = it.keyword.trim(),
                        caseSensitive = it.caseSensitive,
                        description = it.description.trim(),
                        ignoreAccents = it.ignoreAccents,
                    )
                }
            // The Keywords tab lists the newest first, so the file's first line goes in last.
            added = dao.insertKeywordRulesIfAbsent(rules.asReversed()).filter { it > 0 }
        }
        invalidateKeywordCache()
        return added
    }

    /** Takes an import back: the rules with these [ids] and no others. */
    suspend fun removeKeywordRules(ids: List<Long>) {
        runInTransaction { ids.chunked(MAX_KEYWORD_IDS).forEach { dao.deleteKeywordRules(it) } }
        invalidateKeywordCache()
    }

    suspend fun deleteKeywordRule(rule: SmsKeywordRule) {
        dao.deleteKeywordRule(rule)
        invalidateKeywordCache()
    }

    /** Undo [deleteKeywordRule] with the row as it was, switch and all. */
    suspend fun restoreKeywordRule(rule: SmsKeywordRule) {
        dao.insertKeywordRule(rule)
        invalidateKeywordCache()
    }

    suspend fun toggleKeywordRule(
        id: Long,
        enabled: Boolean,
    ) {
        dao.setKeywordRuleEnabled(id, enabled)
        invalidateKeywordCache()
    }

    /**
     * The newest [LOG_SEARCH_LIMIT] log rows for [query], and one more when there are
     * more. A number is looked up by its digits, so it's found with the brackets and
     * dashes the app shows it with, or with the leading 0 that national numbers have
     * in many countries and stored ones don't.
     */
    fun searchLog(query: String): Flow<List<BlockedCall>> {
        val digits = if (query.any(Char::isLetter)) "" else normalizePhoneNumber(query).trimStart('0')
        return dao.searchLog(digits.ifEmpty { escapeLikeQuery(query) }, LOG_SEARCH_LIMIT + 1)
    }
}
