package com.sysadmindoc.callshield.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AttentionSound
import com.sysadmindoc.callshield.data.BackupRestore
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.CallCategory
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.CategoryCallAction
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.ContactGroup
import com.sysadmindoc.callshield.data.DatabaseSourceFilter
import com.sysadmindoc.callshield.data.DatabaseTypeFilter
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.HardBlockStyle
import com.sysadmindoc.callshield.data.KeepPrivate
import com.sysadmindoc.callshield.data.KeywordImportOutcome
import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.SavedContact
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.StandingRuleConflict
import com.sysadmindoc.callshield.data.TimeSchedule
import com.sysadmindoc.callshield.data.checker.PipelineTrace
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.BlockedCallGroup
import com.sysadmindoc.callshield.data.model.ExternalBlocklistPreview
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.ListCatalogEntry
import com.sysadmindoc.callshield.data.model.LogAggregate
import com.sysadmindoc.callshield.data.model.NumberSighting
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.data.repository.BlocklistRepository
import com.sysadmindoc.callshield.di.ApplicationScope
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.BlockReasonGroup
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.domain.model.LogFilter
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.CallLogScanner
import com.sysadmindoc.callshield.service.ProtectionHold
import com.sysadmindoc.callshield.service.SmsInboxScanner
import com.sysadmindoc.callshield.ui.theme.AppThemeMode
import com.sysadmindoc.callshield.ui.viewmodel.AttentionSoundViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.BackupExportViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.CaregiverViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.CommunityReportViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.LogAndLookupViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.MAIN_VIEW_MODEL_TAG
import com.sysadmindoc.callshield.ui.viewmodel.OnboardingViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.RulesViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.SettingsViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.SyncViewModelDelegate
import com.sysadmindoc.callshield.ui.viewmodel.TrustedMediaViewModelDelegate
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@Suppress("TooManyFunctions")
@HiltViewModel
class MainViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val appContext: Context,
        private val repo: SpamRepository,
        private val syncDatabase: SyncDatabaseUseCase,
        private val manageBlocklist: ManageBlocklistUseCase,
        private val exportLogs: ExportLogsUseCase,
        private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
        // Outlives this ViewModel: a Not spam still held when the screen goes
        // away finishes here. Tests take the default, since CallShieldApp's
        // scope is only set by the real Application.
        @param:ApplicationScope private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : ViewModel() {
        private val actionFailed =
            CoroutineExceptionHandler { _, e ->
                Log.e(MAIN_VIEW_MODEL_TAG, "View model action failed", e)
                Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
            }

        private val startupFailed = CoroutineExceptionHandler { _, e -> Log.e(MAIN_VIEW_MODEL_TAG, "Startup work failed", e) }

        private val logAndLookupDelegate = LogAndLookupViewModelDelegate(repo, savedStateHandle, viewModelScope)
        private val rulesDelegate = RulesViewModelDelegate(appContext, repo, manageBlocklist, viewModelScope, actionFailed)
        private val trustedMediaDelegate = TrustedMediaViewModelDelegate(appContext, repo, viewModelScope, actionFailed, startupFailed)
        private val syncDelegate = SyncViewModelDelegate(appContext, repo, syncDatabase, viewModelScope, actionFailed)
        private val backupExportDelegate =
            BackupExportViewModelDelegate(
                appContext,
                repo,
                exportLogs,
                viewModelScope,
                actionFailed,
            ) { rulesDelegate.userBlockedNumbers.value }
        private val communityDelegate =
            CommunityReportViewModelDelegate(appContext, repo, manageBlocklist, rulesDelegate, viewModelScope, appScope, actionFailed)
        private val caregiverDelegate = CaregiverViewModelDelegate(appContext, repo, viewModelScope, actionFailed)
        private val attentionSoundDelegate = AttentionSoundViewModelDelegate(appContext, repo, viewModelScope, actionFailed)
        private val settingsDelegate = SettingsViewModelDelegate(appContext, repo, viewModelScope, actionFailed)
        private val onboardingDelegate = OnboardingViewModelDelegate(appContext, repo, syncDelegate, viewModelScope, actionFailed)

        // Onboarding
        val onboardingDone: StateFlow<Boolean?> get() = onboardingDelegate.onboardingDone
        val reviewingSetup: StateFlow<Boolean> get() = onboardingDelegate.reviewingSetup

        fun completeOnboarding(
            stayOffline: Boolean = false,
            callsOnly: Boolean = false,
        ) = onboardingDelegate.completeOnboarding(stayOffline, callsOnly)

        fun restartOnboarding() = onboardingDelegate.restartOnboarding()

        fun leaveSetupReview() = onboardingDelegate.leaveSetupReview()

        init {
            viewModelScope.launch(startupFailed) {
                repo.observeRuleChanges().collectLatest { logAndLookupDelegate.recheckLookupOutcome() }
            }
            viewModelScope.launch(startupFailed) {
                val initialCount = repo.getSpamCount()
                val onboardingAlreadyDone = repo.onboardingDone.first()
                if (initialCount == 0 && onboardingAlreadyDone) syncDelegate.sync(showProgress = false)
            }
            viewModelScope.launch(startupFailed) { settingsDelegate.applySavedAppearance() }
            if (appContext.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                refreshContactGroups()
            }
        }

        override fun onCleared() {
            communityDelegate.flushPendingNotSpam()
            super.onCleared()
        }

        // Dashboard, log, statistics, paging, search, detail, and lookup
        data class LookupOutcome(
            val number: String,
            val result: SpamCheckResult,
            val trace: PipelineTrace?,
        )

        val totalBlocked: StateFlow<Int> get() = logAndLookupDelegate.totalBlocked
        val recentBlockedCalls: StateFlow<List<BlockedCall>> get() = logAndLookupDelegate.recentBlockedCalls
        val logCount: StateFlow<Int?> get() = logAndLookupDelegate.logCount
        val logCallCount: StateFlow<Int?> get() = logAndLookupDelegate.logCallCount
        val logSmsCount: StateFlow<Int?> get() = logAndLookupDelegate.logSmsCount
        val logReasonCodes: StateFlow<List<BlockReasonCode>> get() = logAndLookupDelegate.logReasonCodes
        val logReasonCounts: StateFlow<List<LogAggregate>?> get() = logAndLookupDelegate.logReasonCounts
        val logHourCounts: StateFlow<List<LogAggregate>?> get() = logAndLookupDelegate.logHourCounts
        val logTopNumbers: StateFlow<List<LogAggregate>> get() = logAndLookupDelegate.logTopNumbers
        val logAreaCodeCounts: StateFlow<List<LogAggregate>> get() = logAndLookupDelegate.logAreaCodeCounts
        val logMapAreaCodeCounts: StateFlow<List<LogAggregate>> get() = logAndLookupDelegate.logMapAreaCodeCounts
        val recentNanpSightings: StateFlow<List<NumberSighting>> get() = logAndLookupDelegate.recentNanpSightings
        val blockedToday: StateFlow<Int> get() = logAndLookupDelegate.blockedToday
        val blockedThisWeek: StateFlow<Int> get() = logAndLookupDelegate.blockedThisWeek
        val blockedCallsThisWeek: StateFlow<Int> get() = logAndLookupDelegate.blockedCallsThisWeek
        val blockedSmsThisWeek: StateFlow<Int> get() = logAndLookupDelegate.blockedSmsThisWeek
        val blockedLastWeek: StateFlow<Int> get() = logAndLookupDelegate.blockedLastWeek
        val databaseFilter: StateFlow<Pair<DatabaseTypeFilter, DatabaseSourceFilter>> get() = logAndLookupDelegate.databaseFilter
        val spamNumbers: Flow<PagingData<Filtered<Pair<DatabaseTypeFilter, DatabaseSourceFilter>, SpamNumber>>> get() = logAndLookupDelegate.spamNumbers
        val blockedCalls: Flow<PagingData<Filtered<LogFilter, BlockedCall>>> get() = logAndLookupDelegate.blockedCalls
        val groupedBlockedCalls: Flow<PagingData<Filtered<LogFilter, BlockedCallGroup>>> get() = logAndLookupDelegate.groupedBlockedCalls
        val logDrillDown: StateFlow<LogDrillDown?> get() = logAndLookupDelegate.logDrillDown
        val searchQuery: StateFlow<String> get() = logAndLookupDelegate.searchQuery
        val searchResults: Flow<PagingData<SpamNumber>> get() = logAndLookupDelegate.searchResults
        val searchResultCount: StateFlow<Int> get() = logAndLookupDelegate.searchResultCount
        val logSearchQuery: StateFlow<String> get() = logAndLookupDelegate.logSearchQuery
        val logSearchResults: StateFlow<List<BlockedCall>> get() = logAndLookupDelegate.logSearchResults
        val selectedNumber: StateFlow<String?> get() = logAndLookupDelegate.selectedNumber
        val lookupOutcome: StateFlow<LookupOutcome?> get() = logAndLookupDelegate.lookupOutcome
        val lookupNumberFieldRequested: StateFlow<Boolean> get() = logAndLookupDelegate.lookupNumberFieldRequested
        val sharedMessageWaiting: StateFlow<Boolean> get() = logAndLookupDelegate.sharedMessageWaiting

        /** The text in Lookup's message field, as Compose state. */
        var pastedMessage: String
            get() = logAndLookupDelegate.pastedMessage
            set(value) {
                logAndLookupDelegate.pastedMessage = value
            }

        fun setDatabaseFilter(
            type: DatabaseTypeFilter,
            source: DatabaseSourceFilter,
        ) = logAndLookupDelegate.setDatabaseFilter(type, source)

        fun setLogFilter(filter: LogFilter) = logAndLookupDelegate.setLogFilter(filter)

        fun openBlockedLog(
            group: BlockReasonGroup,
            since: Long,
        ) = logAndLookupDelegate.openBlockedLog(group, since)

        fun consumeLogDrillDown(request: LogDrillDown) = logAndLookupDelegate.consumeLogDrillDown(request)

        fun observeLogReasonCountsSince(since: Long): Flow<List<LogAggregate>> = logAndLookupDelegate.observeLogReasonCountsSince(since)

        fun observeLogDayCounts(since: Long): Flow<List<LogAggregate>> = logAndLookupDelegate.observeLogDayCounts(since)

        fun observeLogCountBetween(
            start: Long,
            end: Long,
        ): Flow<Int> = logAndLookupDelegate.observeLogCountBetween(start, end)

        fun observeBlockedCallsForNumber(number: String): Flow<List<BlockedCall>> = logAndLookupDelegate.observeBlockedCallsForNumber(number)

        fun observeSpamNumber(number: String): Flow<SpamNumber?> = logAndLookupDelegate.observeSpamNumber(number)

        fun lookupForms(number: String): List<String> = logAndLookupDelegate.lookupForms(number)

        fun setSearchQuery(query: String) = logAndLookupDelegate.setSearchQuery(query)

        fun setLogSearchQuery(query: String) = logAndLookupDelegate.setLogSearchQuery(query)

        fun openNumberDetail(number: String) = logAndLookupDelegate.openNumberDetail(number)

        fun closeNumberDetail() = logAndLookupDelegate.closeNumberDetail()

        fun clearLookupOutcome() = logAndLookupDelegate.clearLookupOutcome()

        fun requestLookupNumberField() = logAndLookupDelegate.requestLookupNumberField()

        fun consumeLookupNumberFieldRequest() = logAndLookupDelegate.consumeLookupNumberFieldRequest()

        fun openSharedMessage(text: String) = logAndLookupDelegate.openSharedMessage(text)

        fun consumeSharedMessage() = logAndLookupDelegate.consumeSharedMessage()

        internal suspend fun messageCheckSettings() = logAndLookupDelegate.messageCheckSettings()

        fun recordLookupOutcome(
            number: String,
            result: SpamCheckResult,
            trace: PipelineTrace?,
        ) = logAndLookupDelegate.recordLookupOutcome(number, result, trace)

        // Sync, external lists, feed mirror, and inbox/call-log scans
        val lastSyncTimestamp: StateFlow<Long> get() = syncDelegate.lastSyncTimestamp
        val databaseUpdated: StateFlow<String> get() = syncDelegate.databaseUpdated
        val lastSyncSource: StateFlow<String> get() = syncDelegate.lastSyncSource
        val externalBlocklistSubscriptions: StateFlow<List<ExternalBlocklistSubscription>> get() = syncDelegate.externalBlocklistSubscriptions
        val listCatalog: StateFlow<List<ListCatalogEntry>> get() = syncDelegate.listCatalog
        val feedMirrorUrl: StateFlow<String?> get() = syncDelegate.feedMirrorUrl
        val syncState: StateFlow<SyncState> get() = syncDelegate.syncState
        val spamCount: StateFlow<Int?> get() = syncDelegate.spamCount
        val scanResult: StateFlow<CallLogScanner.ScanResult?> get() = syncDelegate.scanResult
        val smsScanResult: StateFlow<SmsInboxScanner.ScanResult?> get() = syncDelegate.smsScanResult
        val scanningCalls: StateFlow<Boolean> get() = syncDelegate.scanningCalls
        val scanningSms: StateFlow<Boolean> get() = syncDelegate.scanningSms
        val externalBlocklistPreview: StateFlow<ExternalBlocklistPreview?> get() = syncDelegate.externalBlocklistPreview
        val externalBlocklistResult: StateFlow<StatusMessage?> get() = syncDelegate.externalBlocklistResult
        val externalBlocklistUndo: StateFlow<ExternalBlocklistSubscription?> get() = syncDelegate.externalBlocklistUndo
        val feedMirrorResult: StateFlow<StatusMessage?> get() = syncDelegate.feedMirrorResult

        fun sync() = syncDelegate.sync(showProgress = true)

        /**
         * Settings' "Update lists once": with offline mode on, one database sync
         * goes online. Offline mode is still on afterwards, for this and every
         * other request.
         */
        fun updateListsOnce() = syncDelegate.sync(showProgress = true, onlineOnce = true)

        fun previewExternalBlocklist(
            url: String,
            label: String = "",
            kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
        ) = syncDelegate.previewExternalBlocklist(url, label, kind)

        fun applyExternalBlocklist(
            url: String,
            label: String = "",
            kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
        ) = syncDelegate.applyExternalBlocklist(url, label, kind)

        fun importCallerLabelFile(uri: Uri) = syncDelegate.importCallerLabelFile(uri)

        fun addCatalogList(entry: ListCatalogEntry) = syncDelegate.addCatalogList(entry)

        fun setExternalBlocklistEnabled(
            subscription: ExternalBlocklistSubscription,
            enabled: Boolean,
        ) = syncDelegate.setExternalBlocklistEnabled(subscription, enabled)

        fun setExternalBlocklistMinReports(
            subscription: ExternalBlocklistSubscription,
            minReports: Int,
        ) = syncDelegate.setExternalBlocklistMinReports(subscription, minReports)

        fun removeExternalBlocklist(subscription: ExternalBlocklistSubscription) = syncDelegate.removeExternalBlocklist(subscription)

        fun undoRemoveExternalBlocklist() = syncDelegate.undoRemoveExternalBlocklist()

        fun clearExternalBlocklistResult() = syncDelegate.clearExternalBlocklistResult()

        fun saveFeedMirror(url: String) = syncDelegate.saveFeedMirror(url)

        fun removeFeedMirror() = syncDelegate.removeFeedMirror()

        fun clearFeedMirrorResult() = syncDelegate.clearFeedMirrorResult()

        fun scanCallLog() = syncDelegate.scanCallLog()

        fun scanSmsInbox() = syncDelegate.scanSmsInbox()

        // Backup, restore, import, and export
        val importResult: StateFlow<String?> get() = backupExportDelegate.importResult
        val keywordImport: StateFlow<KeywordImportOutcome?> get() = backupExportDelegate.keywordImport
        val restoreResult: StateFlow<StatusMessage?> get() = backupExportDelegate.restoreResult
        val restoreUndo: StateFlow<BackupRestore.RestoreUndo?> get() = backupExportDelegate.restoreUndo
        val restorePreview: StateFlow<BackupRestore.RestorePreview?> get() = backupExportDelegate.restorePreview

        fun clearImportResult() = backupExportDelegate.clearImportResult()

        fun clearKeywordImport() = backupExportDelegate.clearKeywordImport()

        fun clearRestoreResult() = backupExportDelegate.clearRestoreResult()

        fun clearRestorePreview() = backupExportDelegate.clearRestorePreview()

        fun exportTrusted(format: String) = backupExportDelegate.exportTrusted(format)

        fun importTrusted(uri: Uri) = backupExportDelegate.importTrusted(uri)

        fun exportKeywords(format: String) = backupExportDelegate.exportKeywords(format)

        fun importKeywords(uri: Uri) = backupExportDelegate.importKeywords(uri)

        fun undoKeywordImport(addedIds: List<Long>) = backupExportDelegate.undoKeywordImport(addedIds)

        fun exportBlocklist() = backupExportDelegate.exportBlocklist()

        fun importBlocklist(uri: Uri) = backupExportDelegate.importBlocklist(uri)

        fun backup(
            sections: Set<BackupRestore.BackupSection> = BackupRestore.defaultExportSections,
            passphrase: CharArray? = null,
        ) = backupExportDelegate.backup(sections, passphrase)

        fun saveBackup(
            target: Uri,
            sections: Set<BackupRestore.BackupSection>,
            passphrase: CharArray? = null,
        ) = backupExportDelegate.saveBackup(target, sections, passphrase)

        fun restore(
            uri: Uri,
            sections: Set<BackupRestore.BackupSection> = BackupRestore.defaultRestoreSections,
            passphrase: CharArray? = null,
        ) = backupExportDelegate.restore(uri, sections, passphrase)

        fun applyRestore(mode: BackupRestore.RestoreMode) = backupExportDelegate.applyRestore(mode)

        fun undoRestore() = backupExportDelegate.undoRestore()

        fun exportLog(includeRawSmsBodies: Boolean = false) = backupExportDelegate.exportLog(includeRawSmsBodies)

        fun exportRedressLog() = backupExportDelegate.exportRedressLog()

        // Rules, blocklist, wildcards, keywords, whitelist, inbound-only, and log mutations
        val blocklistSort: StateFlow<BlocklistSort> get() = rulesDelegate.blocklistSort
        val userBlockedNumbers: StateFlow<List<SpamNumber>> get() = rulesDelegate.userBlockedNumbers
        val wildcardRules: StateFlow<List<WildcardRule>> get() = rulesDelegate.wildcardRules
        val hashWildcardRules: StateFlow<List<HashWildcardRule>> get() = rulesDelegate.hashWildcardRules
        val whitelistEntries: StateFlow<List<WhitelistEntry>> get() = rulesDelegate.whitelistEntries
        val privateNames: StateFlow<Map<String, String>> get() = rulesDelegate.privateNames
        val inboundOnlyNumbers: StateFlow<List<InboundOnlyNumber>> get() = rulesDelegate.inboundOnlyNumbers
        val ruleConflicts: StateFlow<List<StandingRuleConflict>> get() = rulesDelegate.ruleConflicts
        val emergencyContacts: StateFlow<List<WhitelistEntry>> get() = rulesDelegate.emergencyContacts
        val keywordRules: StateFlow<List<SmsKeywordRule>> get() = rulesDelegate.keywordRules

        fun setBlocklistSort(sort: BlocklistSort) = rulesDelegate.setBlocklistSort(sort)

        fun blockNumber(
            number: String,
            type: String = "unknown",
            description: String = "",
        ) = rulesDelegate.blockNumber(number, type, description)

        fun temporaryBlockNumber(
            number: String,
            durationMillis: Long,
            type: String = "spam",
            description: String = "",
        ) = rulesDelegate.temporaryBlockNumber(number, durationMillis, type, description)

        fun temporaryAllowNumber(
            number: String,
            durationMillis: Long,
            description: String = "",
        ) = rulesDelegate.temporaryAllowNumber(number, durationMillis, description)

        suspend fun temporaryDecisionUndoable(
            number: String,
            allow: Boolean,
            durationMillis: Long,
            description: String,
        ): Result<BlocklistRepository.DecisionSnapshot?> = rulesDelegate.temporaryDecisionUndoable(number, allow, durationMillis, description)

        fun undoDecision(snapshot: BlocklistRepository.DecisionSnapshot) = rulesDelegate.undoDecision(snapshot)

        suspend fun clearLogUndoable(): Result<List<BlockedCall>> = rulesDelegate.clearLogUndoable()

        fun undoClearLog(calls: List<BlockedCall>) = rulesDelegate.undoClearLog(calls)

        suspend fun blockAreaCodeUndoable(
            wildcard: String,
            description: String,
        ): Result<BlocklistRepository.WildcardUndo?> = rulesDelegate.blockAreaCodeUndoable(wildcard, description)

        fun undoWildcardRule(undo: BlocklistRepository.WildcardUndo) = rulesDelegate.undoWildcardRule(undo)

        fun unblockNumber(number: SpamNumber) = rulesDelegate.unblockNumber(number)

        fun dismissRuleConflict(key: String) = rulesDelegate.dismissRuleConflict(key)

        fun restoreBlockedNumber(entity: SpamNumber) = rulesDelegate.restoreBlockedNumber(entity)

        fun unblockByNumber(number: String) = rulesDelegate.unblockByNumber(number)

        suspend fun blockNumberUndoable(
            number: String,
            type: String,
            description: String,
        ): Result<BlocklistRepository.BlockUndo?> = rulesDelegate.blockNumberUndoable(number, type, description)

        fun undoBlock(undo: BlocklistRepository.BlockUndo) = rulesDelegate.undoBlock(undo)

        fun fillCallSims() = logAndLookupDelegate.fillCallSims()

        fun deleteLogEntry(call: BlockedCall) = rulesDelegate.deleteLogEntry(call)

        fun restoreLogEntry(call: BlockedCall) = rulesDelegate.restoreLogEntry(call)

        fun clearLog() = rulesDelegate.clearLog()

        fun addWildcardRule(
            pattern: String,
            isRegex: Boolean,
            description: String,
            schedule: TimeSchedule = TimeSchedule(),
            lastsMillis: Long? = null,
        ) = rulesDelegate.addWildcardRule(pattern, isRegex, description, schedule, lastsMillis)

        fun deleteWildcardRule(rule: WildcardRule) = rulesDelegate.deleteWildcardRule(rule)

        fun addHashWildcardRule(
            pattern: String,
            description: String = "",
            schedule: TimeSchedule = TimeSchedule(),
            lastsMillis: Long? = null,
        ) = rulesDelegate.addHashWildcardRule(pattern, description, schedule, lastsMillis)

        fun deleteHashWildcardRule(rule: HashWildcardRule) = rulesDelegate.deleteHashWildcardRule(rule)

        fun toggleHashWildcardRule(
            id: Long,
            enabled: Boolean,
        ) = rulesDelegate.toggleHashWildcardRule(id, enabled)

        fun renewHashWildcardRule(
            id: Long,
            lastsMillis: Long?,
        ) = rulesDelegate.renewHashWildcardRule(id, lastsMillis)

        fun addKeywordRule(
            keyword: String,
            caseSensitive: Boolean = false,
            description: String = "",
            schedule: TimeSchedule = TimeSchedule(),
            ignoreAccents: Boolean = false,
        ) = rulesDelegate.addKeywordRule(keyword, caseSensitive, description, schedule, ignoreAccents)

        fun addKeywordPreset(
            preset: KeywordPreset,
            onAdded: (Int) -> Unit,
        ) = rulesDelegate.addKeywordPreset(preset, onAdded)

        fun deleteKeywordRule(rule: SmsKeywordRule) = rulesDelegate.deleteKeywordRule(rule)

        fun toggleKeywordRule(
            id: Long,
            enabled: Boolean,
        ) = rulesDelegate.toggleKeywordRule(id, enabled)

        fun toggleWildcardRule(
            id: Long,
            enabled: Boolean,
        ) = rulesDelegate.toggleWildcardRule(id, enabled)

        fun renewWildcardRule(
            id: Long,
            lastsMillis: Long?,
        ) = rulesDelegate.renewWildcardRule(id, lastsMillis)

        fun addToWhitelist(
            number: String,
            description: String = "",
            isEmergency: Boolean = false,
            name: String? = null,
        ) = rulesDelegate.addToWhitelist(number, description, isEmergency, name)

        suspend fun trustUndoable(
            number: String,
            description: String,
        ): BlocklistRepository.DecisionSnapshot? = rulesDelegate.trustUndoable(number, description)

        /**
         * Give a trusted entry a private name, note and the question to ask
         * (#53; null keeps the one it has). Returns the entry as it was once
         * the write lands, for the Undo; null when it's gone or failed.
         */
        suspend fun renameTrusted(
            id: Long,
            name: String,
            note: String,
            reminder: String? = null,
        ): WhitelistEntry? = rulesDelegate.renameTrusted(id, name, note, reminder)

        /** Copies [contact]'s name and numbers to the trusted list (#60); how that went, or null when it failed. */
        suspend fun keepPrivate(contact: SavedContact): KeepPrivate.Copied? = rulesDelegate.keepPrivate(contact)

        /** Undo [renameTrusted]: the name, note and question go back to what [previous] had. */
        fun restoreTrustedName(previous: WhitelistEntry) = rulesDelegate.restoreTrustedName(previous)

        /**
         * Stores the photo at [uri] for trusted entry [id] (#60), then runs
         * [cleanup] (the camera's temporary file goes). The entry's old photo
         * is deleted once the new one is in place; a toast says how it went.
         */
        fun setTrustedPhoto(
            id: Long,
            uri: Uri,
            cleanup: () -> Unit = {},
        ) = trustedMediaDelegate.setPhoto(id, uri, cleanup)

        /** Stores the sound at [uri] as trusted entry [id]'s ring sound (#60). */
        fun setTrustedRing(
            id: Long,
            uri: Uri,
        ) = trustedMediaDelegate.setRing(id, uri)

        /** Takes entry [id]'s photo off; [onRemoved] gets its Undo, and the file goes once that has passed. */
        fun removeTrustedPhoto(
            id: Long,
            onRemoved: (UndoableRemoval) -> Unit,
        ) = trustedMediaDelegate.removePhoto(id, onRemoved)

        /** [removeTrustedPhoto] for the entry's ring sound. */
        fun removeTrustedRing(
            id: Long,
            onRemoved: (UndoableRemoval) -> Unit,
        ) = trustedMediaDelegate.removeRing(id, onRemoved)

        /** Writes a copy of the ring sound [name] to [target], a document the user picked. */
        fun saveTrustedRingCopy(
            name: String,
            target: Uri,
        ) = trustedMediaDelegate.saveRingCopy(name, target)

        /** Deletes photos and ring sounds no trusted entry names any more, once an Undo can't bring one back. */
        fun forgetTrustedMediaOf(removed: List<WhitelistEntry>) = trustedMediaDelegate.forgetRemoved(removed)

        fun removeFromWhitelist(entry: WhitelistEntry) = rulesDelegate.removeFromWhitelist(entry)

        fun toggleWhitelistEmergency(
            id: Long,
            emergency: Boolean,
        ) = rulesDelegate.toggleWhitelistEmergency(id, emergency)

        fun setWhitelistRange(
            id: Long,
            rangeDigits: Int,
        ) = rulesDelegate.setWhitelistRange(id, rangeDigits)

        fun restoreWildcardRule(rule: WildcardRule) = rulesDelegate.restoreWildcardRule(rule)

        fun restoreHashWildcardRule(rule: HashWildcardRule) = rulesDelegate.restoreHashWildcardRule(rule)

        fun restoreKeywordRule(rule: SmsKeywordRule) = rulesDelegate.restoreKeywordRule(rule)

        fun restoreWhitelistEntry(entry: WhitelistEntry) = rulesDelegate.restoreWhitelistEntry(entry)

        suspend fun markInboundOnly(
            number: String,
            description: String = "",
        ): InboundOnlyNumber? = rulesDelegate.markInboundOnly(number, description)

        fun unmarkInboundOnly(number: String) = rulesDelegate.unmarkInboundOnly(number)

        fun restoreInboundOnly(entry: InboundOnlyNumber) = rulesDelegate.restoreInboundOnly(entry)

        // Caregiver PIN, senior care, call time limit, protection hold, expecting call, and profiles
        val protectionHold: StateFlow<ProtectionHold.Pending> get() = caregiverDelegate.protectionHold
        val seniorCare: StateFlow<SeniorCareSettings> get() = caregiverDelegate.seniorCare
        val hidesBlockButtons: StateFlow<Boolean?> get() = caregiverDelegate.hidesBlockButtons
        val callTimeLimit: StateFlow<CallTimeLimitPolicy.Settings> get() = caregiverDelegate.callTimeLimit
        val lockScreenCall: StateFlow<LockScreenCallSettings> get() = caregiverDelegate.lockScreenCall
        val expectingCallUntil: StateFlow<Long> get() = caregiverDelegate.expectingCallUntil
        val settingsPinSet: StateFlow<Boolean?> get() = caregiverDelegate.settingsPinSet
        val settingsUnlocked: StateFlow<Boolean> get() = caregiverDelegate.settingsUnlocked
        val activeProfile: StateFlow<BlockingProfiles.Profile?> get() = caregiverDelegate.activeProfile

        fun setBlockCalls(v: Boolean) = caregiverDelegate.setBlockCalls(v)

        fun setBlockSms(v: Boolean) = caregiverDelegate.setBlockSms(v)

        fun setSmsContent(v: Boolean) = caregiverDelegate.setSmsContent(v)

        fun setSelectedContactGroups(groupKeys: Set<String>) = caregiverDelegate.setSelectedContactGroups(groupKeys)

        fun setSeniorCare(enabled: Boolean) = caregiverDelegate.setSeniorCare(enabled)

        fun updateSeniorCare(change: (SeniorCareSettings) -> SeniorCareSettings) = caregiverDelegate.updateSeniorCare(change)

        fun recentCallsOpened() = caregiverDelegate.recentCallsOpened()

        /** Copies the sound at [uri] into the app as one more attention sound (#53). */
        fun addAttentionSound(uri: Uri) = attentionSoundDelegate.add(uri)

        /** Takes an own attention sound off the list; [onRemoved] gets its Undo, and the file goes once that has passed. */
        fun removeAttentionSound(
            file: String,
            onRemoved: (UndoableRemoval) -> Unit,
        ) = attentionSoundDelegate.remove(file, onRemoved)

        /** Copies the sound at [uri] into the app for missed-call reminders to play (#65). */
        fun setReminderRecording(uri: Uri) = attentionSoundDelegate.setReminderRecording(uri)

        /** Reminders go back to the chime; [onRemoved] gets the Undo, and the file goes once that has passed. */
        fun removeReminderRecording(onRemoved: (UndoableRemoval) -> Unit) = attentionSoundDelegate.removeReminderRecording(onRemoved)

        fun saveAttentionRingtone(
            sound: AttentionSound,
            onSaved: () -> Unit,
        ) = attentionSoundDelegate.saveAsRingtone(sound, onSaved)

        fun setCallTimeLimitEnabled(v: Boolean) = caregiverDelegate.setCallTimeLimitEnabled(v)

        fun setCallTimeLimitMinutes(minutes: Int) = caregiverDelegate.setCallTimeLimitMinutes(minutes)

        fun setCallTimeLimitScope(scope: CallTimeLimitPolicy.Scope) = caregiverDelegate.setCallTimeLimitScope(scope)

        fun setCallTimeLimitStrictUnknown(v: Boolean) = caregiverDelegate.setCallTimeLimitStrictUnknown(v)

        fun setOutgoingRingTimeout(v: Boolean) = caregiverDelegate.setOutgoingRingTimeout(v)

        fun setOutgoingRingTimeoutSeconds(seconds: Int) = caregiverDelegate.setOutgoingRingTimeoutSeconds(seconds)

        fun setTrustedPerson(person: CallTimeLimitPolicy.TrustedPerson?) = caregiverDelegate.setTrustedPerson(person)

        fun setLockScreenCallEnabled(v: Boolean) = caregiverDelegate.setLockScreenCallEnabled(v)

        fun updateLockScreenCall(change: (LockScreenCallSettings) -> LockScreenCallSettings) = caregiverDelegate.updateLockScreenCall(change)

        fun unlockSettings() = caregiverDelegate.unlockSettings()

        fun lockSettings() = caregiverDelegate.lockSettings()

        suspend fun isSettingsPinSet(): Boolean = caregiverDelegate.isSettingsPinSet()

        /** See [SpamRepository.blockNeedsPin]. */
        suspend fun blockNeedsPin(numbers: Collection<String>): Boolean = caregiverDelegate.blockNeedsPin(numbers)

        suspend fun checkSettingsPin(pin: String): SettingsPin.Check = caregiverDelegate.checkSettingsPin(pin)

        suspend fun settingsPinLockedUntil(): Long = caregiverDelegate.settingsPinLockedUntil()

        fun setSettingsPin(pin: String) = caregiverDelegate.setSettingsPin(pin)

        fun removeSettingsPin(onRemoved: (String) -> Unit) = caregiverDelegate.removeSettingsPin(onRemoved)

        fun restoreSettingsPin(storedHash: String) = caregiverDelegate.restoreSettingsPin(storedHash)

        internal fun startExpectingCall(length: ExpectingCall.Length) = caregiverDelegate.startExpectingCall(length)

        fun endExpectingCall() = caregiverDelegate.endExpectingCall()

        suspend fun applyProfile(profile: BlockingProfiles.Profile): BlockingProfiles.Snapshot = caregiverDelegate.applyProfile(profile)

        suspend fun applyProfileHeld(profile: BlockingProfiles.Profile): ProtectionHold.Replaced = caregiverDelegate.applyProfileHeld(profile)

        suspend fun undoProfile(snapshot: BlockingProfiles.Snapshot) = caregiverDelegate.undoProfile(snapshot)

        suspend fun profileWeakens(profile: BlockingProfiles.Profile): Boolean = caregiverDelegate.profileWeakens(profile)

        // Settings
        val appTheme get() = settingsDelegate.appTheme
        val blockCallsEnabled get() = settingsDelegate.blockCallsEnabled
        val blockSmsEnabled get() = settingsDelegate.blockSmsEnabled
        val blockUnknownEnabled get() = settingsDelegate.blockUnknownEnabled
        val stirShakenEnabled get() = settingsDelegate.stirShakenEnabled
        val stirTrustedAllowEnabled get() = settingsDelegate.stirTrustedAllowEnabled
        val contactVerifyWarningEnabled get() = settingsDelegate.contactVerifyWarningEnabled
        val autoMuteLowConfidenceEnabled get() = settingsDelegate.autoMuteLowConfidenceEnabled
        val neighborSpoofEnabled get() = settingsDelegate.neighborSpoofEnabled
        val heuristicsEnabled get() = settingsDelegate.heuristicsEnabled
        val smsContentEnabled get() = settingsDelegate.smsContentEnabled
        val smsBurstEnabled get() = settingsDelegate.smsBurstEnabled
        val urlStripQueryEnabled get() = settingsDelegate.urlStripQueryEnabled
        val remoteUrlLookupEnabled get() = settingsDelegate.remoteUrlLookupEnabled
        val strictOfflineEnabled get() = settingsDelegate.strictOfflineEnabled

        /** Messenger call buttons switched off in Settings (#57); none means all on. */
        val messengerCallsOff get() = settingsDelegate.messengerCallsOff

        /** Each number's chosen messenger, keyed by [messengerCallKey]. */
        val messengerCallDefaults get() = settingsDelegate.messengerCallDefaults

        /** "Tell me when a call is on 2G" (#68). */
        val twoGCallNotice get() = settingsDelegate.twoGCallNotice

        /** "Emergency alert status" (#81). */
        val emergencyAlertStatus get() = settingsDelegate.emergencyAlertStatus

        /** "Hide codes during calls" (#75). */
        val hideCodesDuringCalls get() = settingsDelegate.hideCodesDuringCalls
        internal val listenerAccessEverGranted get() = settingsDelegate.listenerAccessEverGranted
        val liveCallerEnrichmentEnabled get() = settingsDelegate.liveCallerEnrichmentEnabled
        val phoneBlockLookupEnabled get() = settingsDelegate.phoneBlockLookupEnabled
        val contactWhitelistEnabled get() = settingsDelegate.contactWhitelistEnabled
        val contactsOnlyEnabled get() = settingsDelegate.contactsOnlyEnabled
        val selectedContactGroups get() = settingsDelegate.selectedContactGroups
        val outgoingRiskWarningEnabled get() = settingsDelegate.outgoingRiskWarningEnabled
        val outgoingCallHoldEnabled get() = settingsDelegate.outgoingCallHoldEnabled
        val remoteControlAppWarningEnabled get() = settingsDelegate.remoteControlAppWarningEnabled
        val contactGroups: StateFlow<List<ContactGroup>> get() = settingsDelegate.contactGroups
        val contactGroupsLoading: StateFlow<Boolean> get() = settingsDelegate.contactGroupsLoading
        val regionBlockEnabled get() = settingsDelegate.regionBlockEnabled
        val enabledRegulatoryPrefixes get() = settingsDelegate.enabledRegulatoryPrefixes
        val meetingModeEnabled get() = settingsDelegate.meetingModeEnabled
        val meetingModeApps get() = settingsDelegate.meetingModeApps
        val meetingModeCalendar get() = settingsDelegate.meetingModeCalendar
        val allowedRegions get() = settingsDelegate.allowedRegions
        val blockInternationalEnabled get() = settingsDelegate.blockInternationalEnabled
        val internationalAllowed get() = settingsDelegate.internationalAllowed
        val cnapBlockPatterns get() = settingsDelegate.cnapBlockPatterns
        val categoryCallActions get() = settingsDelegate.categoryCallActions
        val dbPrefixExpansionEnabled get() = settingsDelegate.dbPrefixExpansionEnabled
        val dbPrefixMinMatches get() = settingsDelegate.dbPrefixMinMatches
        val aggressiveModeEnabled get() = settingsDelegate.aggressiveModeEnabled
        val answeredCallerTrustEnabled get() = settingsDelegate.answeredCallerTrustEnabled
        val answeredCallerThreshold get() = settingsDelegate.answeredCallerThreshold
        val answeredCallerWindowDays get() = settingsDelegate.answeredCallerWindowDays
        val emergencyCallbackGraceEnabled get() = settingsDelegate.emergencyCallbackGraceEnabled
        val emergencyCallbackWindowMinutes get() = settingsDelegate.emergencyCallbackWindowMinutes
        val timeBlockEnabled get() = settingsDelegate.timeBlockEnabled
        val timeBlockStart get() = settingsDelegate.timeBlockStart
        val timeBlockEnd get() = settingsDelegate.timeBlockEnd
        val freqEscalationEnabled get() = settingsDelegate.freqEscalationEnabled
        val freqThreshold get() = settingsDelegate.freqThreshold
        val autoCleanupEnabled get() = settingsDelegate.autoCleanupEnabled
        val cleanupDays get() = settingsDelegate.cleanupDays
        val appUpdateChecksEnabled get() = settingsDelegate.appUpdateChecksEnabled
        val appUpdateState get() = settingsDelegate.appUpdateState
        val mlScorerEnabled get() = settingsDelegate.mlScorerEnabled
        val rcsFilterEnabled get() = settingsDelegate.rcsFilterEnabled
        internal val smsMessageCapabilityStatus get() = settingsDelegate.smsMessageCapabilityStatus
        internal val notificationMessageCapabilityStatus get() = settingsDelegate.notificationMessageCapabilityStatus
        val postCallScreenEnabled get() = settingsDelegate.postCallScreenEnabled
        val notificationScreeningPackages get() = settingsDelegate.notificationScreeningPackages
        val silentVoicemailEnabled get() = settingsDelegate.silentVoicemailEnabled
        val answerHangUpEnabled get() = settingsDelegate.answerHangUpEnabled
        val hangUpDelaySeconds get() = settingsDelegate.hangUpDelaySeconds
        val hardBlockStyle get() = settingsDelegate.hardBlockStyle
        val pushAlertEnabled get() = settingsDelegate.pushAlertEnabled
        val appReleaseNotice get() = settingsDelegate.appReleaseNotice
        val pushAlertDisabledPackages get() = settingsDelegate.pushAlertDisabledPackages

        fun setAppTheme(theme: AppThemeMode) = settingsDelegate.setAppTheme(theme)

        fun setAppUpdateChecks(enabled: Boolean) = settingsDelegate.setAppUpdateChecks(enabled)

        fun checkForAppUpdate() = settingsDelegate.checkForAppUpdate()

        fun setBlockUnknown(v: Boolean) = settingsDelegate.setBlockUnknown(v)

        fun setStirShaken(v: Boolean) = settingsDelegate.setStirShaken(v)

        fun setStirTrustedAllow(v: Boolean) = settingsDelegate.setStirTrustedAllow(v)

        fun setContactVerifyWarning(v: Boolean) = settingsDelegate.setContactVerifyWarning(v)

        fun setAutoMuteLowConfidence(v: Boolean) = settingsDelegate.setAutoMuteLowConfidence(v)

        fun setNeighborSpoof(v: Boolean) = settingsDelegate.setNeighborSpoof(v)

        fun setHeuristics(v: Boolean) = settingsDelegate.setHeuristics(v)

        fun setSmsBurst(v: Boolean) = settingsDelegate.setSmsBurst(v)

        fun setUrlStripQuery(v: Boolean) = settingsDelegate.setUrlStripQuery(v)

        fun setRemoteUrlLookup(v: Boolean) = settingsDelegate.setRemoteUrlLookup(v)

        fun setStrictOffline(v: Boolean) = settingsDelegate.setStrictOffline(v)

        fun setMessengerCallEnabled(
            packageName: String,
            enabled: Boolean,
        ) = settingsDelegate.setMessengerCallEnabled(packageName, enabled)

        /** Calls to [number] start in [packageName]'s app first, or the phone again when it's null. */
        fun setMessengerCallDefault(
            number: String,
            packageName: String?,
        ) = settingsDelegate.setMessengerCallDefault(number, packageName)

        /** The key [messengerCallDefaults] uses for [number]. */
        fun messengerCallKey(number: String): String = settingsDelegate.messengerCallKey(number)

        fun setTwoGCallNotice(v: Boolean) = settingsDelegate.setTwoGCallNotice(v)

        fun setEmergencyAlertStatus(v: Boolean) = settingsDelegate.setEmergencyAlertStatus(v)

        fun setHideCodesDuringCalls(v: Boolean) = settingsDelegate.setHideCodesDuringCalls(v)

        fun setLiveCallerEnrichment(v: Boolean) = settingsDelegate.setLiveCallerEnrichment(v)

        fun setPhoneBlockLookup(v: Boolean) = settingsDelegate.setPhoneBlockLookup(v)

        fun setContactWhitelist(v: Boolean) = settingsDelegate.setContactWhitelist(v)

        fun setContactsOnly(v: Boolean) = settingsDelegate.setContactsOnly(v)

        fun setOutgoingRiskWarning(enabled: Boolean) = settingsDelegate.setOutgoingRiskWarning(enabled)

        fun setOutgoingCallHold(enabled: Boolean) = settingsDelegate.setOutgoingCallHold(enabled)

        fun setRemoteControlAppWarning(enabled: Boolean) = settingsDelegate.setRemoteControlAppWarning(enabled)

        fun setRegulatoryPrefix(
            prefix: RegulatoryPrefix,
            enabled: Boolean,
        ) = settingsDelegate.setRegulatoryPrefix(prefix, enabled)

        fun setMeetingMode(enabled: Boolean) = settingsDelegate.setMeetingMode(enabled)

        fun setMeetingModeCalendar(enabled: Boolean) = settingsDelegate.setMeetingModeCalendar(enabled)

        fun setMeetingModeApp(
            packageName: String,
            selected: Boolean,
        ) = settingsDelegate.setMeetingModeApp(packageName, selected)

        fun refreshContactGroups() = settingsDelegate.refreshContactGroups()

        fun saveRegionAndCnapRules(
            regionBlockEnabled: Boolean,
            allowedRegions: Set<String>,
            cnapBlockPatterns: Set<String>,
        ) = settingsDelegate.saveRegionAndCnapRules(regionBlockEnabled, allowedRegions, cnapBlockPatterns)

        fun setBlockInternational(v: Boolean) = settingsDelegate.setBlockInternational(v)

        fun setInternationalAllowed(countries: Set<String>) = settingsDelegate.setInternationalAllowed(countries)

        fun setCategoryCallAction(
            category: CallCategory,
            action: CategoryCallAction,
        ) = settingsDelegate.setCategoryCallAction(category, action)

        fun setDbPrefixExpansion(v: Boolean) = settingsDelegate.setDbPrefixExpansion(v)

        fun setDbPrefixMinMatches(v: Int) = settingsDelegate.setDbPrefixMinMatches(v)

        fun setAggressiveMode(v: Boolean) = settingsDelegate.setAggressiveMode(v)

        fun setAnsweredCallerTrust(v: Boolean) = settingsDelegate.setAnsweredCallerTrust(v)

        fun setAnsweredCallerThreshold(v: Int) = settingsDelegate.setAnsweredCallerThreshold(v)

        fun setFreqThreshold(v: Int) = settingsDelegate.setFreqThreshold(v)

        fun setAnsweredCallerWindowDays(v: Int) = settingsDelegate.setAnsweredCallerWindowDays(v)

        fun setEmergencyCallbackGrace(v: Boolean) = settingsDelegate.setEmergencyCallbackGrace(v)

        fun setEmergencyCallbackWindowMinutes(v: Int) = settingsDelegate.setEmergencyCallbackWindowMinutes(v)

        fun setTimeBlock(v: Boolean) = settingsDelegate.setTimeBlock(v)

        fun setTimeBlockStart(h: Int) = settingsDelegate.setTimeBlockStart(h)

        fun setTimeBlockEnd(h: Int) = settingsDelegate.setTimeBlockEnd(h)

        fun setFreqEscalation(v: Boolean) = settingsDelegate.setFreqEscalation(v)

        fun setAutoCleanup(v: Boolean) = settingsDelegate.setAutoCleanup(v)

        fun setCleanupDays(d: Int) = settingsDelegate.setCleanupDays(d)

        fun setMlScorer(v: Boolean) = settingsDelegate.setMlScorer(v)

        fun setRcsFilter(v: Boolean) = settingsDelegate.setRcsFilter(v)

        fun setPostCallScreen(v: Boolean) = settingsDelegate.setPostCallScreen(v)

        fun setNotificationScreeningPackage(
            packageName: String,
            enabled: Boolean,
        ) = settingsDelegate.setNotificationScreeningPackage(packageName, enabled)

        fun resetNotificationScreeningPackages(onReset: (UndoableRemoval) -> Unit) = settingsDelegate.resetNotificationScreeningPackages(onReset)

        fun setSilentVoicemail(v: Boolean) = settingsDelegate.setSilentVoicemail(v)

        fun setAnswerHangUpEnabled(v: Boolean) = settingsDelegate.setAnswerHangUpEnabled(v)

        fun setHangUpDelaySeconds(seconds: Int) = settingsDelegate.setHangUpDelaySeconds(seconds)

        fun setHardBlockStyle(style: HardBlockStyle) = settingsDelegate.setHardBlockStyle(style)

        fun setPushAlert(v: Boolean) = settingsDelegate.setPushAlert(v)

        fun dismissAppReleaseNotice(versionCode: Int) = settingsDelegate.dismissAppReleaseNotice(versionCode)

        fun setPushAlertPackageAllowed(
            pkg: String,
            allowed: Boolean,
        ) = settingsDelegate.setPushAlertPackageAllowed(pkg, allowed)

        fun resetPushAlertPackages(onReset: (UndoableRemoval) -> Unit) = settingsDelegate.resetPushAlertPackages(onReset)

        // Community contribution, Not spam undo, batch selection, and sharing
        data class ReportOutcome(
            val requestId: Long,
            val message: StatusMessage,
            val blockUndo: BlocklistRepository.BlockUndo?,
        )

        /** Report spam on an Indian phone: nothing was sent, and these blocks landed on this phone. */
        data class OperatorReport(
            val blockUndos: List<BlocklistRepository.BlockUndo> = emptyList(),
        )

        data class NotSpamOutcome(
            val requestId: Long,
            val result: CommunityContributor.ContributeResult,
        )

        data class SelectionOutcome(
            val done: Int,
            val alreadyReported: Int = 0,
            val failed: Int = 0,
            val blockUndos: List<BlocklistRepository.BlockUndo> = emptyList(),
            val notSpamRequests: List<Long> = emptyList(),
        ) {
            val undoable: Boolean get() = blockUndos.isNotEmpty() || notSpamRequests.isNotEmpty()
        }

        val contributeResult: StateFlow<StatusMessage?> get() = communityDelegate.contributeResult
        val reportOutcome: StateFlow<ReportOutcome?> get() = communityDelegate.reportOutcome
        val notSpamOutcome: StateFlow<NotSpamOutcome?> get() = communityDelegate.notSpamOutcome
        internal val communityReports get() = communityDelegate.communityReports

        fun clearContributeResult() = communityDelegate.clearContributeResult()

        fun reportSpam(
            number: String,
            type: String,
            blockHere: Boolean,
        ): Long? = communityDelegate.reportSpam(number, type, blockHere)

        val operatorReport: StateFlow<OperatorReport?> get() = communityDelegate.operatorReport

        fun showOperatorReport() = communityDelegate.showOperatorReport()

        fun undoOperatorReportBlock() = communityDelegate.undoOperatorReportBlock()

        fun dismissOperatorReport() = communityDelegate.dismissOperatorReport()

        fun clearReportOutcome() = communityDelegate.clearReportOutcome()

        fun clearReportOutcome(shown: ReportOutcome) = communityDelegate.clearReportOutcome(shown)

        fun scheduleNotSpam(
            number: String,
            description: String = appContext.getString(R.string.desc_reported_not_spam),
        ): Long = communityDelegate.scheduleNotSpam(number, description)

        fun undoNotSpam(requestId: Long) = communityDelegate.undoNotSpam(requestId)

        fun clearNotSpamOutcome() = communityDelegate.clearNotSpamOutcome()

        fun clearNotSpamOutcome(shown: NotSpamOutcome) = communityDelegate.clearNotSpamOutcome(shown)

        suspend fun blockPickedNumbers(
            numbers: Collection<String>,
            description: String,
        ): SelectionOutcome = communityDelegate.blockPickedNumbers(numbers, description)

        suspend fun reportPickedNumbers(numbers: Collection<String>): SelectionOutcome = communityDelegate.reportPickedNumbers(numbers)

        fun markPickedNotSpam(numbers: Collection<String>): SelectionOutcome = communityDelegate.markPickedNotSpam(numbers)

        fun undoSelection(outcome: SelectionOutcome) = communityDelegate.undoSelection(outcome)

        fun correctReport(number: String) = communityDelegate.correctReport(number)

        suspend fun falsePositiveReportText(
            number: String,
            result: SpamCheckResult,
        ): String = communityDelegate.falsePositiveReportText(number, result)

        internal fun contributeMessage(result: CommunityContributor.ContributeResult): String = communityDelegate.contributeMessage(result)

        fun shareAsSpam(
            number: String,
            reason: String = "",
        ) = communityDelegate.shareAsSpam(number, reason)
    }
