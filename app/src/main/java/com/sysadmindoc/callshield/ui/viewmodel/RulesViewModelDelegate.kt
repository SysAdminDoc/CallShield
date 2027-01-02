package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.EmergencyNumberFloor
import com.sysadmindoc.callshield.data.KeepPrivate
import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.RuleConflictAnalyzer
import com.sysadmindoc.callshield.data.SavedContact
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.StandingRuleConflict
import com.sysadmindoc.callshield.data.TimeSchedule
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.data.repository.BlocklistRepository
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.service.BlockedCallEnder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
internal class RulesViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val manageBlocklist: ManageBlocklistUseCase,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    val blocklistSort: StateFlow<BlocklistSort> = repo.blocklistSort.screenState(scope, BlocklistSort.NUMBER)

    val userBlockedNumbers: StateFlow<List<SpamNumber>> =
        repo.blocklistSort
            .flatMapLatest { sort ->
                val hitCounts = if (sort == BlocklistSort.MOST_BLOCKED) repo.observeUserBlockedHitCounts() else flowOf(emptyMap())
                combine(repo.getUserBlockedNumbers(), hitCounts) { numbers, counts -> sort.sort(numbers, counts) }
            }.screenState(scope, emptyList())

    fun setBlocklistSort(sort: BlocklistSort) {
        scope.launch(actionFailed) { repo.setBlocklistSort(sort) }
    }

    val wildcardRules: StateFlow<List<WildcardRule>> = repo.getAllWildcardRules().screenState(scope, emptyList())

    val hashWildcardRules: StateFlow<List<HashWildcardRule>> = repo.getAllHashWildcardRules().screenState(scope, emptyList())

    val whitelistEntries: StateFlow<List<WhitelistEntry>> = repo.getAllWhitelist().screenState(scope, emptyList())

    val privateNames: StateFlow<Map<String, String>> =
        repo
            .getAllWhitelist()
            .map(CallerDisplayName::namesByNumber)
            .screenState(scope, emptyMap())

    val inboundOnlyNumbers: StateFlow<List<InboundOnlyNumber>> = repo.observeInboundOnlyNumbers().screenState(scope, emptyList())

    private val liveRuleConflicts: Flow<List<StandingRuleConflict>> =
        combine(
            userBlockedNumbers,
            wildcardRules,
            hashWildcardRules,
            whitelistEntries,
            repo.observeAllPrefixes(),
        ) { exactBlocks, wildcards, hashWildcards, whitelist, prefixes ->
            RuleConflictAnalyzer.audit(
                exactBlocks = exactBlocks,
                wildcardRules = wildcards,
                hashWildcardRules = hashWildcards,
                whitelist = whitelist,
                prefixes = prefixes,
            )
        }

    val ruleConflicts: StateFlow<List<StandingRuleConflict>> =
        liveRuleConflicts
            .combine(repo.dismissedRuleConflictKeys) { conflicts, dismissedKeys ->
                conflicts.filterNot { it.key in dismissedKeys }
            }.screenState(scope, emptyList())

    val emergencyContacts: StateFlow<List<WhitelistEntry>> = repo.getEmergencyContacts().screenState(scope, emptyList())

    val keywordRules: StateFlow<List<SmsKeywordRule>> = repo.getAllKeywordRules().screenState(scope, emptyList())

    fun blockNumber(
        number: String,
        type: String = "unknown",
        description: String = "",
    ) {
        if (EmergencyNumberFloor.isProtected(number)) {
            Toast
                .makeText(
                    appContext,
                    appContext.getString(R.string.emergency_number_block_refused),
                    Toast.LENGTH_LONG,
                ).show()
            return
        }
        scope.launch(actionFailed) {
            manageBlocklist.blockNumber(number, type, description)
            BlockedCallEnder.afterBlock(appContext, number)
        }
    }

    fun temporaryBlockNumber(
        number: String,
        durationMillis: Long,
        type: String = "spam",
        description: String = "",
    ) {
        val expiresAt = System.currentTimeMillis() + durationMillis.coerceAtLeast(0L)
        scope.launch(actionFailed) { manageBlocklist.temporaryBlockNumber(number, expiresAt, type, description) }
    }

    fun temporaryAllowNumber(
        number: String,
        durationMillis: Long,
        description: String = "",
    ) {
        val expiresAt = System.currentTimeMillis() + durationMillis.coerceAtLeast(0L)
        scope.launch(actionFailed) { manageBlocklist.temporaryAllowNumber(number, expiresAt, description) }
    }

    suspend fun temporaryDecisionUndoable(
        number: String,
        allow: Boolean,
        durationMillis: Long,
        description: String,
    ): Result<BlocklistRepository.DecisionSnapshot?> {
        val expiresAt = System.currentTimeMillis() + durationMillis.coerceAtLeast(0L)
        return try {
            val snapshot = repo.temporaryDecisionUndoable(number, allow, expiresAt, "spam", description)
            if (!allow && snapshot != null) BlockedCallEnder.afterBlock(appContext, number)
            Result.success(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Temporary decision failed", e)
            Result.failure(e)
        }
    }

    fun undoDecision(snapshot: BlocklistRepository.DecisionSnapshot) = launchUndoAction(scope, actionFailed, appContext, "temporary decision") { repo.restoreDecision(snapshot) }

    suspend fun clearLogUndoable(): Result<List<BlockedCall>> =
        try {
            Result.success(repo.clearCallLogUndoable())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Clearing the log failed", e)
            Result.failure(e)
        }

    fun undoClearLog(calls: List<BlockedCall>) = launchUndoAction(scope, actionFailed, appContext, "clearing the log") { repo.restoreCallLog(calls) }

    suspend fun blockAreaCodeUndoable(
        wildcard: String,
        description: String,
    ): Result<BlocklistRepository.WildcardUndo?> =
        try {
            Result.success(repo.addWildcardRuleUndoable(wildcard, isRegex = false, description = description))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Blocking an area code failed", e)
            Result.failure(e)
        }

    fun undoWildcardRule(undo: BlocklistRepository.WildcardUndo) = launchUndoAction(scope, actionFailed, appContext, "an area code block") { repo.undoWildcardRule(undo) }

    fun unblockNumber(number: SpamNumber) {
        scope.launch(actionFailed) { manageBlocklist.unblockNumber(number) }
    }

    fun dismissRuleConflict(key: String) {
        scope.launch(actionFailed) { repo.dismissRuleConflict(key) }
    }

    fun restoreBlockedNumber(entity: SpamNumber) {
        scope.launch(actionFailed) { repo.restoreBlockedNumber(entity) }
    }

    fun unblockByNumber(number: String) {
        scope.launch(actionFailed) { repo.unblockByNumber(number) }
    }

    suspend fun blockNumberUndoable(
        number: String,
        type: String,
        description: String,
    ): Result<BlocklistRepository.BlockUndo?> {
        if (EmergencyNumberFloor.isProtected(number)) {
            Toast
                .makeText(
                    appContext,
                    appContext.getString(R.string.emergency_number_block_refused),
                    Toast.LENGTH_LONG,
                ).show()
            return Result.success(null)
        }
        return try {
            val undo = repo.blockNumberUndoable(number, type, description)
            if (undo != null) BlockedCallEnder.afterBlock(appContext, number)
            Result.success(undo)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Swipe block failed", e)
            Result.failure(e)
        }
    }

    fun undoBlock(undo: BlocklistRepository.BlockUndo) {
        scope.launch(actionFailed) {
            try {
                repo.undoBlock(undo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(MAIN_VIEW_MODEL_TAG, "Undo of a swipe block failed", e)
                Toast.makeText(appContext, appContext.getString(R.string.blocked_log_undo_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    fun deleteLogEntry(call: BlockedCall) {
        scope.launch(actionFailed) { repo.deleteBlockedCall(call) }
    }

    fun restoreLogEntry(call: BlockedCall) {
        scope.launch(actionFailed) { repo.insertBlockedCall(call) }
    }

    fun clearLog() {
        scope.launch(actionFailed) { repo.clearCallLog() }
    }

    fun addWildcardRule(
        pattern: String,
        isRegex: Boolean,
        description: String,
        schedule: TimeSchedule = TimeSchedule(),
        lastsMillis: Long? = null,
    ) {
        val expiresAt = endOf(lastsMillis)
        scope.launch(actionFailed) { manageBlocklist.addWildcardRule(pattern, isRegex, description, schedule, expiresAt) }
    }

    fun renewWildcardRule(
        id: Long,
        lastsMillis: Long?,
    ) {
        val expiresAt = endOf(lastsMillis)
        scope.launch(actionFailed) { repo.renewWildcardRule(id, expiresAt) }
    }

    /** When something that lasts [lastsMillis] from now ends. Null stays null, for no end. */
    private fun endOf(lastsMillis: Long?): Long? = lastsMillis?.let { System.currentTimeMillis() + it }

    fun deleteWildcardRule(rule: WildcardRule) {
        scope.launch(actionFailed) { manageBlocklist.deleteWildcardRule(rule) }
    }

    fun addHashWildcardRule(
        pattern: String,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        lastsMillis: Long? = null,
    ) {
        val expiresAt = endOf(lastsMillis)
        scope.launch(actionFailed) { manageBlocklist.addHashWildcardRule(pattern, description, schedule, expiresAt) }
    }

    fun renewHashWildcardRule(
        id: Long,
        lastsMillis: Long?,
    ) {
        val expiresAt = endOf(lastsMillis)
        scope.launch(actionFailed) { repo.renewHashWildcardRule(id, expiresAt) }
    }

    fun deleteHashWildcardRule(rule: HashWildcardRule) {
        scope.launch(actionFailed) { manageBlocklist.deleteHashWildcardRule(rule) }
    }

    fun toggleHashWildcardRule(
        id: Long,
        enabled: Boolean,
    ) {
        scope.launch(actionFailed) { manageBlocklist.toggleHashWildcardRule(id, enabled) }
    }

    fun addKeywordRule(
        keyword: String,
        caseSensitive: Boolean = false,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        ignoreAccents: Boolean = false,
    ) {
        scope.launch(actionFailed) { manageBlocklist.addKeywordRule(keyword, caseSensitive, description, schedule, ignoreAccents) }
    }

    fun addKeywordPreset(
        preset: KeywordPreset,
        onAdded: (Int) -> Unit,
    ) {
        scope.launch(actionFailed) { onAdded(manageBlocklist.addKeywordPreset(preset)) }
    }

    fun deleteKeywordRule(rule: SmsKeywordRule) {
        scope.launch(actionFailed) { manageBlocklist.deleteKeywordRule(rule) }
    }

    fun toggleKeywordRule(
        id: Long,
        enabled: Boolean,
    ) {
        scope.launch(actionFailed) { manageBlocklist.toggleKeywordRule(id, enabled) }
    }

    fun toggleWildcardRule(
        id: Long,
        enabled: Boolean,
    ) {
        scope.launch(actionFailed) { manageBlocklist.toggleWildcardRule(id, enabled) }
    }

    fun addToWhitelist(
        number: String,
        description: String = "",
        isEmergency: Boolean = false,
        name: String? = null,
    ) {
        scope.launch(actionFailed) { manageBlocklist.addToWhitelist(number, description, isEmergency, name = name) }
    }

    /** Trusts [number] and returns what that replaced, for the Undo; null when it failed, which has already been said. */
    suspend fun trustUndoable(
        number: String,
        description: String,
    ): BlocklistRepository.DecisionSnapshot? =
        try {
            repo.trustUndoable(number, description)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Trusting a number failed", e)
            Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
            null
        }

    suspend fun renameTrusted(
        id: Long,
        name: String,
        note: String,
        reminder: String? = null,
    ): WhitelistEntry? =
        try {
            repo.setWhitelistName(id, name, note, reminder)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Naming a trusted caller failed", e)
            Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
            null
        }

    suspend fun keepPrivate(contact: SavedContact): KeepPrivate.Copied? =
        try {
            withContext(Dispatchers.IO) { KeepPrivate.copy(repo, contact) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Copying a contact to the trusted list failed", e)
            Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
            null
        }

    fun restoreTrustedName(previous: WhitelistEntry) =
        launchUndoAction(scope, actionFailed, appContext, "a trusted name") {
            repo.setWhitelistName(previous.id, previous.name, previous.description, previous.reminder)
        }

    fun removeFromWhitelist(entry: WhitelistEntry) {
        scope.launch(actionFailed) { manageBlocklist.removeFromWhitelist(entry) }
    }

    fun toggleWhitelistEmergency(
        id: Long,
        emergency: Boolean,
    ) {
        scope.launch(actionFailed) { manageBlocklist.setWhitelistEmergency(id, emergency) }
    }

    fun setWhitelistRange(
        id: Long,
        rangeDigits: Int,
    ) {
        scope.launch(actionFailed) { manageBlocklist.setWhitelistRange(id, rangeDigits) }
    }

    fun restoreWildcardRule(rule: WildcardRule) {
        scope.launch(actionFailed) { repo.restoreWildcardRule(rule) }
    }

    fun restoreHashWildcardRule(rule: HashWildcardRule) {
        scope.launch(actionFailed) { repo.restoreHashWildcardRule(rule) }
    }

    fun restoreKeywordRule(rule: SmsKeywordRule) {
        scope.launch(actionFailed) { repo.restoreKeywordRule(rule) }
    }

    fun restoreWhitelistEntry(entry: WhitelistEntry) {
        scope.launch(actionFailed) { repo.restoreWhitelistEntry(entry) }
    }

    suspend fun markInboundOnly(
        number: String,
        description: String = "",
    ): InboundOnlyNumber? {
        if (EmergencyNumberFloor.isProtected(number)) {
            Toast.makeText(appContext, appContext.getString(R.string.emergency_number_block_refused), Toast.LENGTH_LONG).show()
            return null
        }
        return try {
            repo.markInboundOnly(number, description).also { mark ->
                if (mark == null) {
                    Toast.makeText(appContext, appContext.getString(R.string.inbound_only_too_short), Toast.LENGTH_LONG).show()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Marking a number as never calling failed", e)
            Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
            null
        }
    }

    fun unmarkInboundOnly(number: String) {
        scope.launch(actionFailed) { repo.unmarkInboundOnly(number) }
    }

    fun restoreInboundOnly(entry: InboundOnlyNumber) = launchUndoAction(scope, actionFailed, appContext, "a never-calls mark") { repo.restoreInboundOnly(entry) }
}
