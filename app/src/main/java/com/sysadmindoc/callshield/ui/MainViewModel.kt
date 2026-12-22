@file:OptIn(kotlinx.coroutines.FlowPreview::class)

package com.sysadmindoc.callshield.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AppUpdateState
import com.sysadmindoc.callshield.data.BackupRestore
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.BlocklistExporter
import com.sysadmindoc.callshield.data.CallCategory
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.CallerLabelFiles
import com.sysadmindoc.callshield.data.CategoryCallAction
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.ContactGroup
import com.sysadmindoc.callshield.data.ContactGroupCatalog
import com.sysadmindoc.callshield.data.DatabaseSourceFilter
import com.sysadmindoc.callshield.data.DatabaseTypeFilter
import com.sysadmindoc.callshield.data.EmergencyNumberFloor
import com.sysadmindoc.callshield.data.FalsePositiveReport
import com.sysadmindoc.callshield.data.HardBlockStyle
import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.MessageCapabilitySource
import com.sysadmindoc.callshield.data.MessageCapabilityStatus
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.RuleConflictAnalyzer
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.StandingRuleConflict
import com.sysadmindoc.callshield.data.TimeSchedule
import com.sysadmindoc.callshield.data.TrustedListTransfer
import com.sysadmindoc.callshield.data.TrustedMedia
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
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.data.repository.BlocklistRepository
import com.sysadmindoc.callshield.data.repository.DB_PREFIX_MIN_MATCHES_DEFAULT
import com.sysadmindoc.callshield.data.repository.FeedMirrorSave
import com.sysadmindoc.callshield.di.ApplicationScope
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.BlockReasonGroup
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.domain.model.LogFilter
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.AnswerHangUpController
import com.sysadmindoc.callshield.service.AppUpdateWorker
import com.sysadmindoc.callshield.service.BlockedCallEnder
import com.sysadmindoc.callshield.service.CallLogScanner
import com.sysadmindoc.callshield.service.HotListSyncWorker
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.ProtectionHold
import com.sysadmindoc.callshield.service.SmsInboxScanner
import com.sysadmindoc.callshield.ui.theme.AppThemeMode
import com.sysadmindoc.callshield.ui.theme.syncApplicationNightMode
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * A user-facing status line plus whether it represents success. Carrying the
 * boolean means the UI never has to sniff the (localized) message text with
 * `startsWith("Restored ")` / `startsWith("Applied")` to pick success vs error
 * styling — that broke under non-English locales and the shipped pseudolocales.
 */
data class StatusMessage(
    val text: String,
    val success: Boolean,
)

/** One request from Statistics to open the Blocked log at [group], counting from [since]. */
data class LogDrillDown(
    val id: Int,
    val group: BlockReasonGroup,
    val since: Long,
)

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass", "TooManyFunctions")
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
        private companion object {
            const val TAG = "MainViewModel"

            /** How long a Replace restore can be undone. */
            const val RESTORE_UNDO_WINDOW_MS = 30_000L

            /** How long Not spam waits before it goes out, so its snackbar's Undo can take it back. */
            const val NOT_SPAM_UNDO_WINDOW_MS = 5_000L
            const val KEY_DATABASE_TYPE = "database_type_filter"
            const val KEY_DATABASE_SOURCE = "database_source_filter"
            const val DATABASE_PAGE_SIZE = 50
            const val SEARCH_PAGE_SIZE = 50
            const val LOG_PAGE_SIZE = 50
            const val DASHBOARD_RECENT_LOG_LIMIT = 50
            const val STATS_TOP_LIMIT = 10
            const val STATS_AREA_CODE_LIMIT = 15

            // More than North America has, counting a +1 number and a bare one apart.
            const val STATS_MAP_AREA_CODE_LIMIT = 2_000
            const val EXCHANGE_SIGHTING_LIMIT = 2_000
        }

        // Every action's launch below takes this. viewModelScope has no handler of its own, so a
        // write that throws (a full disk, a closed database) took the whole app down from
        // a tap. Declared first: the init blocks launch with it.
        private val actionFailed =
            CoroutineExceptionHandler { _, e ->
                Log.e(TAG, "View model action failed", e)
                Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
            }

        // Startup housekeeping only logs: the user didn't tap anything, so there's nothing to retry.
        private val startupFailed = CoroutineExceptionHandler { _, e -> Log.e(TAG, "Startup work failed", e) }

        // Every screen's state goes through this instead of stateIn. A Room or DataStore flow
        // that throws while a screen collects it (a dropped table, a corrupt page) ended on
        // viewModelScope with no handler and took the app down. It logs and keeps what the
        // screen last showed: the initial value when the first read fails, which each screen
        // already draws before its data loads. The next visit to the screen reads again.
        private fun <T> Flow<T>.screenState(initial: T): StateFlow<T> =
            catch { e -> Log.e(TAG, "Screen data failed", e) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

        val totalBlocked: StateFlow<Int> =
            repo
                .getTotalBlockedCount()
                .screenState(0)

        val recentBlockedCalls: StateFlow<List<BlockedCall>> =
            repo
                .observeRecentLog(DASHBOARD_RECENT_LOG_LIMIT)
                .screenState(emptyList())

        val logCount: StateFlow<Int> =
            repo
                .observeLogCount()
                .screenState(0)

        val logCallCount: StateFlow<Int> =
            repo
                .observeLogCallCount()
                .screenState(0)

        val logSmsCount: StateFlow<Int> =
            repo
                .observeLogSmsCount()
                .screenState(0)

        val logReasonCodes: StateFlow<List<BlockReasonCode>> =
            repo
                .observeLogReasonCodes()
                .map { values -> values.map(BlockReasonCode::fromStored) }
                .screenState(emptyList())

        val logReasonCounts: StateFlow<List<LogAggregate>> =
            repo
                .observeLogReasonCounts()
                .screenState(emptyList())

        val logHourCounts: StateFlow<List<LogAggregate>> =
            repo
                .observeLogHourCounts()
                .screenState(emptyList())

        val logTopNumbers: StateFlow<List<LogAggregate>> =
            repo
                .observeLogNumberCounts(STATS_TOP_LIMIT)
                .screenState(emptyList())

        val logAreaCodeCounts: StateFlow<List<LogAggregate>> =
            repo
                .observeLogAreaCodeCounts(STATS_AREA_CODE_LIMIT)
                .screenState(emptyList())

        /** Every area code in the log, for the statistics map. The list under it shows only the busiest. */
        val logMapAreaCodeCounts: StateFlow<List<LogAggregate>> =
            repo
                .observeLogAreaCodeCounts(STATS_MAP_AREA_CODE_LIMIT)
                .screenState(emptyList())

        // Rolling time anchor — re-emits the current wall-clock every minute so the
        // "today / this week / last week" and 14-day campaign-suggestion queries
        // below stay accurate when the app is left open for long periods instead of
        // baking a frozen timestamp into the Room query at VM construction time.
        private val timeAnchor: Flow<Long> =
            flow {
                while (true) {
                    emit(System.currentTimeMillis())
                    delay(60_000)
                }
            }

        /** Blocked North American numbers of the last 14 days, for the dashboard's exchange suggestion (slowCampaignExchanges). */
        val recentNanpSightings: StateFlow<List<NumberSighting>> =
            timeAnchor
                .flatMapLatest { now ->
                    repo.observeLogNanpSightingsSince(now - SLOW_CAMPAIGN_WINDOW_MS, EXCHANGE_SIGHTING_LIMIT)
                }.screenState(emptyList())

        val blockedToday: StateFlow<Int> =
            timeAnchor
                .flatMapLatest { now ->
                    val windows = buildDashboardTimeWindows(now)
                    repo.getBlockedCountSince(windows.todayStart)
                }.screenState(0)

        val blockedThisWeek: StateFlow<Int> =
            timeAnchor
                .flatMapLatest { now ->
                    val windows = buildDashboardTimeWindows(now)
                    repo.getBlockedCountSince(windows.weekStart)
                }.screenState(0)

        val blockedCallsThisWeek: StateFlow<Int> =
            timeAnchor
                .flatMapLatest { now ->
                    val windows = buildDashboardTimeWindows(now)
                    repo.getBlockedCountSinceByType(windows.weekStart, isCall = true)
                }.screenState(0)

        val blockedSmsThisWeek: StateFlow<Int> =
            timeAnchor
                .flatMapLatest { now ->
                    val windows = buildDashboardTimeWindows(now)
                    repo.getBlockedCountSinceByType(windows.weekStart, isCall = false)
                }.screenState(0)

        val blockedLastWeek: StateFlow<Int> =
            timeAnchor
                .flatMapLatest { now ->
                    val windows = buildDashboardTimeWindows(now)
                    repo.getBlockedCountBetween(windows.lastWeekStart, windows.lastWeekEnd)
                }.screenState(0)

        // Each paged list keeps one pager that follows its filter (see pagedWith).
        // The chips are saved state: after process death the tab restores its
        // scroll offset, which only fits the filter it was saved under.
        private val _databaseFilter =
            run {
                val type = savedStateHandle.get<String>(KEY_DATABASE_TYPE)
                val source = savedStateHandle.get<String>(KEY_DATABASE_SOURCE)
                MutableStateFlow(
                    (DatabaseTypeFilter.entries.firstOrNull { it.name == type } ?: DatabaseTypeFilter.ALL) to
                        (DatabaseSourceFilter.entries.firstOrNull { it.name == source } ?: DatabaseSourceFilter.ALL),
                )
            }

        /** The Database tab's type and source chips. */
        val databaseFilter: StateFlow<Pair<DatabaseTypeFilter, DatabaseSourceFilter>> = _databaseFilter

        fun setDatabaseFilter(
            type: DatabaseTypeFilter,
            source: DatabaseSourceFilter,
        ) {
            savedStateHandle[KEY_DATABASE_TYPE] = type.name
            savedStateHandle[KEY_DATABASE_SOURCE] = source.name
            _databaseFilter.value = type to source
        }

        val spamNumbers: Flow<PagingData<Filtered<Pair<DatabaseTypeFilter, DatabaseSourceFilter>, SpamNumber>>> =
            _databaseFilter.pagedWith(viewModelScope) { (type, source) ->
                // The Trending chip also matches the current hot list, so it pages
                // again when a new one is applied; other chips don't need it.
                val trending = if (source == DatabaseSourceFilter.TRENDING) repo.trendingNumbers.distinctUntilChanged() else flowOf(emptySet())
                trending.flatMapLatest { numbers ->
                    Pager(PagingConfig(pageSize = DATABASE_PAGE_SIZE, initialLoadSize = DATABASE_PAGE_SIZE * 2, enablePlaceholders = false)) {
                        repo.pageSpamNumbers(type, source, numbers)
                    }.flow
                }
            }

        // The block log's media, reason and time filter; both of its lists follow it.
        private val logFilter = MutableStateFlow(LogFilter())

        fun setLogFilter(filter: LogFilter) {
            logFilter.value = filter
        }

        val blockedCalls: Flow<PagingData<Filtered<LogFilter, BlockedCall>>> =
            logFilter.pagedWith(viewModelScope) { filter ->
                Pager(PagingConfig(pageSize = LOG_PAGE_SIZE, initialLoadSize = LOG_PAGE_SIZE * 2, enablePlaceholders = false)) {
                    repo.pageBlockedCalls(filter)
                }.flow
            }

        val groupedBlockedCalls: Flow<PagingData<Filtered<LogFilter, BlockedCallGroup>>> =
            logFilter.pagedWith(viewModelScope) { filter ->
                Pager(PagingConfig(pageSize = LOG_PAGE_SIZE, initialLoadSize = LOG_PAGE_SIZE * 2, enablePlaceholders = false)) {
                    repo.pageGroupedBlockedCalls(filter)
                }.flow
            }

        // A Statistics row asks for the Blocked log filtered to its group. The shell
        // switches to the log for it and the log takes the filter, then clears it.
        private val _logDrillDown = MutableStateFlow<LogDrillDown?>(null)
        val logDrillDown: StateFlow<LogDrillDown?> = _logDrillDown
        private var drillDownRequests = 0

        fun openBlockedLog(
            group: BlockReasonGroup,
            since: Long,
        ) {
            _logDrillDown.value = LogDrillDown(++drillDownRequests, group, since)
        }

        fun consumeLogDrillDown(request: LogDrillDown) {
            _logDrillDown.compareAndSet(request, null)
        }

        fun observeLogReasonCountsSince(since: Long): Flow<List<LogAggregate>> = repo.observeLogReasonCountsSince(since)

        fun observeLogDayCounts(since: Long): Flow<List<LogAggregate>> = repo.observeLogDayCounts(since)

        fun observeLogCountBetween(
            start: Long,
            end: Long,
        ): Flow<Int> = repo.observeLogCountBetween(start, end)

        fun observeBlockedCallsForNumber(number: String): Flow<List<BlockedCall>> = repo.observeBlockedCallsForNumber(number)

        fun observeSpamNumber(number: String): Flow<SpamNumber?> = repo.observeNumber(number)

        /** Every stored spelling of [number], the way screening matches it. */
        fun lookupForms(number: String): List<String> = repo.lookupForms(number)

        val blocklistSort: StateFlow<BlocklistSort> = repo.blocklistSort.screenState(BlocklistSort.NUMBER)

        /** The user's blocks in the chosen [blocklistSort]; blocked-call counts are only read for the most-blocked sort. */
        val userBlockedNumbers: StateFlow<List<SpamNumber>> =
            repo.blocklistSort
                .flatMapLatest { sort ->
                    val hitCounts = if (sort == BlocklistSort.MOST_BLOCKED) repo.observeUserBlockedHitCounts() else flowOf(emptyMap())
                    combine(repo.getUserBlockedNumbers(), hitCounts) { numbers, counts -> sort.sort(numbers, counts) }
                }.screenState(emptyList())

        fun setBlocklistSort(sort: BlocklistSort) {
            viewModelScope.launch(actionFailed) { repo.setBlocklistSort(sort) }
        }

        val wildcardRules: StateFlow<List<WildcardRule>> =
            repo
                .getAllWildcardRules()
                .screenState(emptyList())

        val hashWildcardRules: StateFlow<List<HashWildcardRule>> =
            repo
                .getAllHashWildcardRules()
                .screenState(emptyList())

        val whitelistEntries: StateFlow<List<WhitelistEntry>> =
            repo
                .getAllWhitelist()
                .screenState(emptyList())

        /** Stored number to the private name the user gave it, for the logs. */
        val privateNames: StateFlow<Map<String, String>> =
            repo
                .getAllWhitelist()
                .map(CallerDisplayName::namesByNumber)
                .screenState(emptyMap())

        /** Numbers the user says never call them, newest first. */
        val inboundOnlyNumbers: StateFlow<List<InboundOnlyNumber>> =
            repo
                .observeInboundOnlyNumbers()
                .screenState(emptyList())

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
                }.screenState(emptyList())

        val emergencyContacts: StateFlow<List<WhitelistEntry>> =
            repo
                .getEmergencyContacts()
                .screenState(emptyList())

        val keywordRules: StateFlow<List<SmsKeywordRule>> =
            repo
                .getAllKeywordRules()
                .screenState(emptyList())

        // Onboarding — tri-state: null until DataStore first emits, so the shell
        // renders a neutral surface for one frame instead of flashing the main
        // UI before onboarding (new install) or onboarding before the main UI.
        // Settings that can't be read would leave that surface up for good, and nearly
        // everyone it happens to finished setup long ago, so it shows the app.
        val onboardingDone: StateFlow<Boolean?> =
            repo.onboardingDone
                .catch { e ->
                    Log.e(TAG, "Screen data failed", e)
                    emit(true)
                }.screenState(null)

        // Search
        private val _searchQuery = MutableStateFlow("")
        val searchQuery: StateFlow<String> = _searchQuery
        private val debouncedSearchQuery = _searchQuery.debounce(300)
        val searchResults: Flow<PagingData<SpamNumber>> =
            debouncedSearchQuery
                .flatMapLatest { query ->
                    if (query.length >= 2) {
                        Pager(PagingConfig(pageSize = SEARCH_PAGE_SIZE, enablePlaceholders = false)) {
                            repo.pageSearchNumbers(query)
                        }.flow
                    } else {
                        flowOf(PagingData.empty())
                    }
                }.cachedIn(viewModelScope)

        /** Every match, not just the pages loaded so far. */
        val searchResultCount: StateFlow<Int> =
            debouncedSearchQuery
                .flatMapLatest { query ->
                    if (query.length >= 2) repo.observeSearchCount(query) else flowOf(0)
                }.screenState(0)

        private val _logSearchQuery = MutableStateFlow("")
        val logSearchQuery: StateFlow<String> = _logSearchQuery
        val logSearchResults: StateFlow<List<BlockedCall>> =
            _logSearchQuery
                .debounce(300)
                .flatMapLatest { query ->
                    if (query.length >= 2) repo.searchLog(query) else flowOf(emptyList())
                }.screenState(emptyList())

        fun setLogSearchQuery(query: String) {
            _logSearchQuery.value = query
        }

        // Detail navigation
        private val _selectedNumber = MutableStateFlow<String?>(null)
        val selectedNumber: StateFlow<String?> = _selectedNumber

        /**
         * Result of the Lookup tab's last check, held here so it survives tab
         * switches and rotation.
         *
         * [LookupOutcome.number] is the number that was actually checked. The
         * screen must render and act on that rather than on the live text
         * field, otherwise editing the input after a check leaves the previous
         * verdict on screen attached to a number that was never checked — and
         * Block/Report would act on it.
         */
        data class LookupOutcome(
            val number: String,
            val result: SpamCheckResult,
            val trace: PipelineTrace?,
        )

        private val _lookupOutcome = MutableStateFlow<LookupOutcome?>(null)
        val lookupOutcome: StateFlow<LookupOutcome?> = _lookupOutcome

        fun clearLookupOutcome() {
            _lookupOutcome.value = null
        }

        private val _lookupNumberFieldRequested = MutableStateFlow(false)

        /** True from [requestLookupNumberField] until Lookup has opened an empty, focused number field. */
        val lookupNumberFieldRequested: StateFlow<Boolean> = _lookupNumberFieldRequested

        /** More's Report spam number: Lookup should start over on the number field, not show the last check. */
        fun requestLookupNumberField() {
            _lookupOutcome.value = null
            _lookupNumberFieldRequested.value = true
        }

        fun consumeLookupNumberFieldRequest() {
            _lookupNumberFieldRequested.value = false
        }

        fun recordLookupOutcome(
            number: String,
            result: SpamCheckResult,
            trace: PipelineTrace?,
        ) {
            _lookupOutcome.value = LookupOutcome(number, result, trace)
        }

        init {
            // The card kept the verdict from before a rule changed under it: a
            // number blocked from it went on reading "No risk detected" beside
            // Block this number until the check was run again by hand.
            // Nobody tapped anything, so a failed recheck only logs.
            viewModelScope.launch(startupFailed) {
                repo.observeRuleChanges().collectLatest { recheckLookupOutcome() }
            }
        }

        private suspend fun recheckLookupOutcome() {
            val shown = _lookupOutcome.value ?: return
            val result = withContext(Dispatchers.IO) { repo.isSpam(shown.number, realtimeCall = false) }
            val trace = withContext(Dispatchers.IO) { repo.traceRules(shown.number) }
            // A check the person ran meanwhile, or a cleared card, stays as it is.
            _lookupOutcome.compareAndSet(shown, LookupOutcome(shown.number, result, trace))
        }

        // Settings
        val appTheme =
            repo.appTheme
                .map(AppThemeMode::fromStorage)
                // Seed from the synchronous SharedPreferences mirror so cold starts
                // paint the user's real theme on the first frame instead of flashing
                // the Amoled default until DataStore emits.
                .screenState(
                    AppThemeMode.fromStorage(repo.cachedAppTheme()),
                )
        val blockCallsEnabled = repo.blockCallsEnabled.screenState(true)
        val blockSmsEnabled = repo.blockSmsEnabled.screenState(true)
        val blockUnknownEnabled = repo.blockUnknownEnabled.screenState(false)
        val stirShakenEnabled = repo.stirShakenEnabled.screenState(true)
        val stirTrustedAllowEnabled = repo.stirTrustedAllowEnabled.screenState(true)
        val autoMuteLowConfidenceEnabled = repo.autoMuteLowConfidenceEnabled.screenState(false)
        val neighborSpoofEnabled = repo.neighborSpoofEnabled.screenState(true)
        val heuristicsEnabled = repo.heuristicsEnabled.screenState(true)
        val smsContentEnabled = repo.smsContentEnabled.screenState(true)
        val smsBurstEnabled = repo.smsBurstEnabled.screenState(true)
        val urlStripQueryEnabled =
            repo.urlStripQueryEnabled
                .screenState(true)
        val remoteUrlLookupEnabled =
            repo.remoteUrlLookupEnabled
                .screenState(false)

        /** Strict offline mode: no network request is made while this is on. */
        val strictOfflineEnabled = repo.strictOfflineEnabled.screenState(false)

        /** Messenger call buttons switched off in Settings (#57); none means all on. */
        val messengerCallsOff = repo.messengerCallsOff.screenState(emptySet())

        /** Each number's chosen messenger, keyed by [messengerCallKey]. */
        val messengerCallDefaults = repo.messengerCallDefaults.screenState(emptyMap())

        /** "Tell me when a call is on 2G" (#68). */
        val twoGCallNotice = repo.twoGCallNotice.screenState(false)
        val liveCallerEnrichmentEnabled =
            repo.liveCallerEnrichmentEnabled
                .screenState(false)
        val contactWhitelistEnabled = repo.contactWhitelistEnabled.screenState(true)
        val contactsOnlyEnabled =
            repo.contactsOnlyEnabled
                .screenState(false)
        val selectedContactGroups =
            repo.selectedContactGroups
                .screenState(emptySet())

        /** Changes waiting for a call from someone the user doesn't know to be over. */
        val protectionHold: StateFlow<ProtectionHold.Pending> = ProtectionHold.pending(appContext)
        val outgoingRiskWarningEnabled =
            repo.outgoingRiskWarningEnabled
                .screenState(false)
        val outgoingCallHoldEnabled =
            repo.outgoingCallHoldEnabled
                .screenState(false)
        private val _contactGroups = MutableStateFlow<List<ContactGroup>>(emptyList())
        val contactGroups: StateFlow<List<ContactGroup>> = _contactGroups
        private val _contactGroupsLoading = MutableStateFlow(false)
        val contactGroupsLoading: StateFlow<Boolean> = _contactGroupsLoading
        val regionBlockEnabled =
            repo.regionBlockEnabled
                .screenState(false)
        val enabledRegulatoryPrefixes =
            repo.enabledRegulatoryPrefixes
                .screenState(emptySet())
        val meetingModeEnabled =
            repo.meetingModeEnabled
                .screenState(false)
        val meetingModeApps =
            repo.meetingModeApps
                .screenState(emptySet())
        val allowedRegions =
            repo.allowedRegions
                .screenState(emptySet())
        val cnapTrustPatterns =
            repo.cnapTrustPatterns
                .screenState(emptySet())
        val cnapBlockPatterns =
            repo.cnapBlockPatterns
                .screenState(emptySet())
        val categoryCallActions =
            repo.categoryCallActions
                .screenState(emptyMap())
        val dbPrefixExpansionEnabled =
            repo.dbPrefixExpansionEnabled
                .screenState(false)
        val dbPrefixMinMatches = repo.dbPrefixMinMatches.screenState(DB_PREFIX_MIN_MATCHES_DEFAULT)
        val aggressiveModeEnabled = repo.aggressiveModeEnabled.screenState(false)
        val answeredCallerTrustEnabled =
            repo.answeredCallerTrustEnabled
                .screenState(true)
        val answeredCallerThreshold =
            repo.answeredCallerThreshold.screenState(
                CallbackDetector.DEFAULT_ANSWERED_CALLER_THRESHOLD,
            )
        val answeredCallerWindowDays =
            repo.answeredCallerWindowDays.screenState(
                CallbackDetector.DEFAULT_ANSWERED_CALLER_WINDOW_DAYS,
            )
        val emergencyCallbackGraceEnabled =
            repo.emergencyCallbackGraceEnabled
                .screenState(true)
        val emergencyCallbackWindowMinutes =
            repo.emergencyCallbackWindowMinutes.screenState(
                CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES,
            )
        val timeBlockEnabled = repo.timeBlockEnabled.screenState(false)
        val timeBlockStart = repo.timeBlockStart.screenState(22)
        val timeBlockEnd = repo.timeBlockEnd.screenState(7)
        val freqEscalationEnabled = repo.freqEscalationEnabled.screenState(true)
        val freqThreshold = repo.freqThreshold.screenState(3)
        val autoCleanupEnabled = repo.autoCleanupEnabled.screenState(false)
        val cleanupDays = repo.cleanupDays.screenState(30)

        val lastSyncTimestamp = repo.lastSyncTimestamp.screenState(0L)
        val lastSyncSource = repo.lastSyncSource.screenState("")
        val appUpdateChecksEnabled =
            repo.appUpdateChecksEnabled.screenState(false)
        val appUpdateState =
            repo.appUpdateState.screenState(AppUpdateState())

        val mlScorerEnabled = repo.mlScorerEnabled.screenState(true)
        val rcsFilterEnabled = repo.rcsFilterEnabled.screenState(true)
        internal val smsMessageCapabilityStatus =
            repo.smsMessageCapabilityStatus.screenState(
                MessageCapabilityStatus.notObserved(MessageCapabilitySource.SMS_BROADCAST, Build.VERSION.SDK_INT),
            )
        internal val notificationMessageCapabilityStatus =
            repo.notificationMessageCapabilityStatus.screenState(
                MessageCapabilityStatus.notObserved(MessageCapabilitySource.NOTIFICATION_LISTENER, Build.VERSION.SDK_INT),
            )
        val postCallScreenEnabled =
            repo.postCallScreenEnabled.screenState(false)
        val seniorCare = repo.seniorCare.screenState(SeniorCareSettings())

        /**
         * Senior care's Hide block buttons, or null until the store has
         * answered, so a screen never shows Block for a frame to someone who
         * hides it (see rememberBlockButtons). A failed read falls back to
         * the default, Block shown, as the screens did before.
         */
        val hidesBlockButtons: StateFlow<Boolean?> =
            repo.seniorCare
                .map<SeniorCareSettings, Boolean?> { it.hidesBlockButtons }
                .catch { e ->
                    Log.e(TAG, "Senior care read failed", e)
                    emit(false)
                }.screenState(null)
        val notificationScreeningPackages =
            repo.notificationScreeningPackages.screenState(
                com.sysadmindoc.callshield.data.NotificationScreeningSources.defaultEnabledPackages,
            )
        val silentVoicemailEnabled = repo.silentVoicemailEnabled.screenState(false)
        val answerHangUpEnabled = repo.answerHangUpEnabled.screenState(false)
        val hangUpDelaySeconds =
            repo.hangUpDelaySeconds.screenState(
                AnswerHangUpController.DEFAULT_DELAY_SECONDS,
            )
        val hardBlockStyle = repo.hardBlockStyle.screenState(HardBlockStyle.REJECT)
        val callTimeLimit = repo.callTimeLimitSettings.screenState(CallTimeLimitPolicy.Settings())
        val pushAlertEnabled = repo.pushAlertEnabled.screenState(true)
        val expectingCallUntil = repo.expectingCallUntil.screenState(0L)
        val appReleaseNotice = repo.appReleaseNotice.screenState(null)
        val pushAlertDisabledPackages =
            repo.pushAlertDisabledPackages
                .screenState(emptySet())
        val externalBlocklistSubscriptions =
            repo.externalBlocklistSubscriptions
                .screenState(emptyList())
        val listCatalog = repo.listCatalog.screenState(emptyList())
        val feedMirrorUrl = repo.feedMirrorUrl.screenState(null)

        private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
        val syncState: StateFlow<SyncState> = _syncState

        // Observe the row count directly from Room so it stays correct after any
        // mutation (sync, import, restore, manual block/unblock) without manual
        // refresh calls that were easy to forget on new write paths.
        val spamCount: StateFlow<Int> =
            repo
                .observeSpamCount()
                .screenState(0)

        private val _scanResult = MutableStateFlow<CallLogScanner.ScanResult?>(null)
        val scanResult: StateFlow<CallLogScanner.ScanResult?> = _scanResult

        private val _smsScanResult = MutableStateFlow<SmsInboxScanner.ScanResult?>(null)
        val smsScanResult: StateFlow<SmsInboxScanner.ScanResult?> = _smsScanResult

        private val _scanningCalls = MutableStateFlow(false)
        val scanningCalls: StateFlow<Boolean> = _scanningCalls

        private val _scanningSms = MutableStateFlow(false)
        val scanningSms: StateFlow<Boolean> = _scanningSms

        private val _importResult = MutableStateFlow<String?>(null)
        val importResult: StateFlow<String?> = _importResult

        private val _restoreResult = MutableStateFlow<StatusMessage?>(null)
        val restoreResult: StateFlow<StatusMessage?> = _restoreResult

        private val _restoreUndo = MutableStateFlow<BackupRestore.RestoreUndo?>(null)
        private var restoreUndoExpiry: Job? = null

        /** What the last Replace overwrote, while its result still offers to put it back. */
        val restoreUndo: StateFlow<BackupRestore.RestoreUndo?> = _restoreUndo

        private val _restorePreview = MutableStateFlow<BackupRestore.RestorePreview?>(null)
        val restorePreview: StateFlow<BackupRestore.RestorePreview?> = _restorePreview

        private val _externalBlocklistPreview = MutableStateFlow<ExternalBlocklistPreview?>(null)
        val externalBlocklistPreview: StateFlow<ExternalBlocklistPreview?> = _externalBlocklistPreview

        private val _externalBlocklistResult = MutableStateFlow<StatusMessage?>(null)
        val externalBlocklistResult: StateFlow<StatusMessage?> = _externalBlocklistResult

        private val _externalBlocklistUndo = MutableStateFlow<ExternalBlocklistSubscription?>(null)

        /** The list just removed, while the status line still offers to put it back. */
        val externalBlocklistUndo: StateFlow<ExternalBlocklistSubscription?> = _externalBlocklistUndo

        private val _feedMirrorResult = MutableStateFlow<StatusMessage?>(null)
        val feedMirrorResult: StateFlow<StatusMessage?> = _feedMirrorResult

        fun clearImportResult() {
            _importResult.value = null
        }

        fun clearRestoreResult() {
            _restoreResult.value = null
            setRestoreUndo(null)
        }

        /**
         * Offers [undo] for [RESTORE_UNDO_WINDOW_MS] and no longer. The window
         * runs here, not on the screen, so leaving Settings can't keep an old
         * snapshot waiting to wipe everything added since.
         */
        private fun setRestoreUndo(undo: BackupRestore.RestoreUndo?) {
            restoreUndoExpiry?.cancel()
            _restoreUndo.value = undo
            restoreUndoExpiry =
                undo?.let {
                    viewModelScope.launch(actionFailed) {
                        delay(RESTORE_UNDO_WINDOW_MS)
                        _restoreUndo.value = null
                    }
                }
        }

        fun clearRestorePreview() {
            _restorePreview.value = null
        }

        fun clearExternalBlocklistResult() {
            _externalBlocklistPreview.value = null
            _externalBlocklistResult.value = null
            _externalBlocklistUndo.value = null
        }

        fun clearContributeResult() {
            _contributeResult.value = null
        }

        init {
            viewModelScope.launch(startupFailed) {
                val initialCount = repo.getSpamCount()
                val onboardingAlreadyDone = repo.onboardingDone.first()
                if (initialCount == 0 && onboardingAlreadyDone) sync(showProgress = false)
            }
            // Backfill the synchronous theme mirror so the next cold start reflects
            // the current theme even for users who set it before this cache existed.
            viewModelScope.launch(startupFailed) {
                val persistedTheme = AppThemeMode.fromStorage(repo.appTheme.first())
                repo.cacheAppTheme(persistedTheme.storageValue)
                repo.cachePostCallScreenEnabled(repo.postCallScreenEnabled.first())
                syncApplicationNightMode(appContext, persistedTheme)
            }
            if (appContext.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                refreshContactGroups()
            }
        }

        // "Run setup again" reviews setup without clearing onboarding_done. Clearing it
        // made ProtectionHealthWorker treat a half-finished review as "not set up" and
        // drop the screening-off alert, and every launch reopened setup until it was
        // finished, which on the last step meant overwriting the user's settings.
        private val _reviewingSetup = MutableStateFlow(false)
        val reviewingSetup: StateFlow<Boolean> = _reviewingSetup.asStateFlow()

        /**
         * Finishes setup. [stayOffline] is the choice on its last step, saved and
         * followed before the first sync starts, so nothing goes out for someone
         * who picks it (#62). The workers wait for setup too.
         */
        fun completeOnboarding(stayOffline: Boolean = false) {
            _reviewingSetup.value = false
            viewModelScope.launch(actionFailed) {
                if (repo.isStrictOffline() != stayOffline) repo.setStrictOffline(stayOffline)
                // The app follows the stored switch a moment later; the sync below can't wait for that.
                StrictOffline.set(stayOffline)
                repo.setOnboardingDone(true)
                // The first sync. Offline, it loads the list that came with the app into an empty database.
                sync()
                if (!stayOffline) HotListSyncWorker.syncNow(appContext)
            }
        }

        fun restartOnboarding() {
            _reviewingSetup.value = true
        }

        fun leaveSetupReview() {
            _reviewingSetup.value = false
        }

        fun sync() = sync(showProgress = true)

        /**
         * Settings' "Update lists once": with offline mode on, one database sync
         * goes online. Offline mode is still on afterwards, for this and every
         * other request.
         */
        fun updateListsOnce() = sync(showProgress = true, onlineOnce = true)

        private fun sync(
            showProgress: Boolean,
            onlineOnce: Boolean = false,
        ) {
            viewModelScope.launch(actionFailed) {
                _syncState.value = SyncState.Syncing
                if (showProgress) NotificationHelper.showSyncProgress(appContext)
                try {
                    val result =
                        if (onlineOnce) {
                            StrictOffline.allowingRequestsOnce { syncDatabase(force = true) }
                        } else {
                            syncDatabase(force = true)
                        }
                    // Sync now also picks up a new release notice and list
                    // catalog, as the six-hour worker does. The one-time update
                    // is the database alone.
                    if (result.success && !result.offline && !onlineOnce) {
                        try {
                            repo.refreshAppReleaseNotice()
                            repo.refreshListCatalog()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Release notice or list catalog refresh failed", e)
                        }
                    }
                    _syncState.value =
                        if (result.success) {
                            if (result.warning) {
                                SyncState.Warning(result.message)
                            } else {
                                SyncState.Success(result.message)
                            }
                        } else {
                            SyncState.Error(result.message)
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Left at Syncing, the Sync button would stay disabled until the app restarts.
                    Log.e(TAG, "Sync failed", e)
                    _syncState.value = SyncState.Error(appContext.getString(R.string.action_failed))
                } finally {
                    if (showProgress) NotificationHelper.hideSyncProgress(appContext)
                }
            }
        }

        fun previewExternalBlocklist(
            url: String,
            label: String = "",
            kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
        ) {
            _externalBlocklistUndo.value = null
            viewModelScope.launch(actionFailed) {
                val result = repo.previewExternalBlocklistSubscription(url, label, kind)
                _externalBlocklistPreview.value = result.preview
                _externalBlocklistResult.value = StatusMessage(result.message, result.success)
            }
        }

        fun applyExternalBlocklist(
            url: String,
            label: String = "",
            kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
        ) {
            _externalBlocklistUndo.value = null
            viewModelScope.launch(actionFailed) {
                val result = repo.applyExternalBlocklistSubscription(url, label, kind)
                _externalBlocklistPreview.value = if (result.success) null else result.preview
                _externalBlocklistResult.value = StatusMessage(result.message, result.success)
            }
        }

        /** Adds the caller label list in a picked file; the same file name again replaces it. */
        fun importCallerLabelFile(uri: Uri) {
            _externalBlocklistUndo.value = null
            viewModelScope.launch(actionFailed) {
                val result = CallerLabelFiles.importFromUri(appContext, repo, uri)
                _externalBlocklistPreview.value = null
                _externalBlocklistResult.value = StatusMessage(result.message, result.success)
            }
        }

        fun addCatalogList(entry: ListCatalogEntry) {
            _externalBlocklistUndo.value = null
            viewModelScope.launch(actionFailed) {
                val result = repo.applyCatalogListSubscription(entry)
                _externalBlocklistPreview.value = null
                _externalBlocklistResult.value = StatusMessage(result.message, result.success)
            }
        }

        fun setExternalBlocklistEnabled(
            subscription: ExternalBlocklistSubscription,
            enabled: Boolean,
        ) {
            _externalBlocklistUndo.value = null
            viewModelScope.launch(actionFailed) {
                val result = repo.setExternalBlocklistSubscriptionEnabled(subscription.id, enabled)
                _externalBlocklistResult.value = StatusMessage(result.message, result.success)
            }
        }

        fun removeExternalBlocklist(subscription: ExternalBlocklistSubscription) {
            viewModelScope.launch(actionFailed) {
                val result = repo.removeExternalBlocklistSubscription(subscription.id)
                _externalBlocklistUndo.value = subscription.takeIf { result.success }
                _externalBlocklistResult.value = StatusMessage(result.message, result.success)
            }
        }

        fun undoRemoveExternalBlocklist() {
            val removed = _externalBlocklistUndo.value ?: return
            _externalBlocklistUndo.value = null
            viewModelScope.launch(actionFailed) {
                val result = repo.undoRemoveExternalBlocklistSubscription(removed.id)
                _externalBlocklistResult.value = StatusMessage(result.message, result.success)
            }
        }

        fun saveFeedMirror(url: String) {
            viewModelScope.launch(actionFailed) {
                _feedMirrorResult.value = StatusMessage(appContext.getString(R.string.settings_feed_mirror_checking), success = true)
                _feedMirrorResult.value =
                    when (repo.saveFeedMirrorUrl(url)) {
                        FeedMirrorSave.SAVED -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_saved), success = true)
                        FeedMirrorSave.INVALID -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_invalid), success = false)
                        FeedMirrorSave.UNVERIFIED -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_unverified), success = false)
                        FeedMirrorSave.OFFLINE -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_offline), success = false)
                    }
            }
        }

        fun removeFeedMirror() {
            viewModelScope.launch(actionFailed) {
                repo.setFeedMirrorUrl(null)
                _feedMirrorResult.value = StatusMessage(appContext.getString(R.string.settings_feed_mirror_removed), success = true)
            }
        }

        fun clearFeedMirrorResult() {
            _feedMirrorResult.value = null
        }

        fun scanCallLog() {
            if (_scanningCalls.value) return
            _scanningCalls.value = true
            viewModelScope.launch(actionFailed) {
                try {
                    _scanResult.value = CallLogScanner.scan(appContext)
                } catch (e: Exception) {
                    _scanResult.value =
                        CallLogScanner.ScanResult(
                            0,
                            0,
                            emptyList(),
                            error = scanFailedMessage(e),
                        )
                } finally {
                    _scanningCalls.value = false
                }
            }
        }

        fun scanSmsInbox() {
            if (_scanningSms.value) return
            _scanningSms.value = true
            viewModelScope.launch(actionFailed) {
                try {
                    _smsScanResult.value = SmsInboxScanner.scan(appContext)
                } catch (e: Exception) {
                    _smsScanResult.value =
                        SmsInboxScanner.ScanResult(
                            0,
                            0,
                            emptyList(),
                            error = scanFailedMessage(e),
                        )
                } finally {
                    _scanningSms.value = false
                }
            }
        }

        // Search
        fun setSearchQuery(query: String) {
            _searchQuery.value = query
        }

        // Detail navigation
        fun openNumberDetail(number: String) {
            // Canonicalize before matching — the detail screen compares against
            // canonicalized store rows, so a national-format call-log number
            // ("555-123-4567") must be normalized or it finds nothing.
            _selectedNumber.value = repo.normalizeNumber(number)
        }

        fun closeNumberDetail() {
            _selectedNumber.value = null
        }

        // Blocklist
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
            viewModelScope.launch(actionFailed) {
                manageBlocklist.blockNumber(number, type, description)
                // A permanent block always goes in (only an emergency number is refused, above).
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
            viewModelScope.launch(actionFailed) { manageBlocklist.temporaryBlockNumber(number, expiresAt, type, description) }
        }

        fun temporaryAllowNumber(
            number: String,
            durationMillis: Long,
            description: String = "",
        ) {
            val expiresAt = System.currentTimeMillis() + durationMillis.coerceAtLeast(0L)
            viewModelScope.launch(actionFailed) { manageBlocklist.temporaryAllowNumber(number, expiresAt, description) }
        }

        /**
         * A temporary allow or block that returns what it replaced, for an Undo.
         * Success with null means nothing changed: a permanent rule of the other
         * kind wins, or the number is an emergency number.
         */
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
                Log.e(TAG, "Temporary decision failed", e)
                Result.failure(e)
            }
        }

        fun undoDecision(snapshot: BlocklistRepository.DecisionSnapshot) = launchUndo("temporary decision") { repo.restoreDecision(snapshot) }

        /** Clear the log and return its rows, which the snackbar's Undo puts back. */
        suspend fun clearLogUndoable(): Result<List<BlockedCall>> =
            try {
                Result.success(repo.clearCallLogUndoable())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Clearing the log failed", e)
                Result.failure(e)
            }

        fun undoClearLog(calls: List<BlockedCall>) = launchUndo("clearing the log") { repo.restoreCallLog(calls) }

        /** Block every number in an area code by its [wildcard] (see areaCodeBlock) and return what the rule replaced, for an Undo. */
        suspend fun blockAreaCodeUndoable(
            wildcard: String,
            description: String,
        ): Result<BlocklistRepository.WildcardUndo?> =
            try {
                Result.success(repo.addWildcardRuleUndoable(wildcard, isRegex = false, description = description))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Blocking an area code failed", e)
                Result.failure(e)
            }

        fun undoWildcardRule(undo: BlocklistRepository.WildcardUndo) = launchUndo("an area code block") { repo.undoWildcardRule(undo) }

        private fun launchUndo(
            what: String,
            undo: suspend () -> Unit,
        ) {
            viewModelScope.launch(actionFailed) {
                try {
                    undo()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Undo of $what failed", e)
                    Toast.makeText(appContext, appContext.getString(R.string.undo_failed), Toast.LENGTH_LONG).show()
                }
            }
        }

        fun unblockNumber(number: SpamNumber) {
            viewModelScope.launch(actionFailed) { manageBlocklist.unblockNumber(number) }
        }

        fun dismissRuleConflict(key: String) {
            viewModelScope.launch(actionFailed) { repo.dismissRuleConflict(key) }
        }

        /**
         * Restore a removed block by re-inserting the exact captured row, so an
         * undo preserves a temporary block's expiry (and reports/firstSeen)
         * instead of re-deriving it as a permanent block.
         */
        fun restoreBlockedNumber(entity: SpamNumber) {
            viewModelScope.launch(actionFailed) { repo.restoreBlockedNumber(entity) }
        }

        /** Undo a block created by number string (e.g. an accidental log swipe). */
        fun unblockByNumber(number: String) {
            viewModelScope.launch(actionFailed) { repo.unblockByNumber(number) }
        }

        /**
         * Block from a swipe in the block log. [undoBlock] with the result
         * reverses this block alone: removing the number's blocks would also
         * clear one the user saved earlier in another spelling. It returns
         * once the block is written, so the caller never reports a block
         * that didn't happen: null when the number can't be blocked (an
         * emergency number, which shows its own message), a failure when the
         * write threw.
         */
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
                Log.e(TAG, "Swipe block failed", e)
                Result.failure(e)
            }
        }

        fun undoBlock(undo: BlocklistRepository.BlockUndo) {
            viewModelScope.launch(actionFailed) {
                try {
                    repo.undoBlock(undo)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Undo of a swipe block failed", e)
                    Toast.makeText(appContext, appContext.getString(R.string.blocked_log_undo_failed), Toast.LENGTH_LONG).show()
                }
            }
        }

        fun deleteLogEntry(call: BlockedCall) {
            viewModelScope.launch(actionFailed) { repo.deleteBlockedCall(call) }
        }

        fun restoreLogEntry(call: BlockedCall) {
            viewModelScope.launch(actionFailed) { repo.insertBlockedCall(call) }
        }

        fun clearLog() {
            viewModelScope.launch(actionFailed) { repo.clearCallLog() }
        }

        // Wildcards
        fun addWildcardRule(
            pattern: String,
            isRegex: Boolean,
            description: String,
            schedule: TimeSchedule = TimeSchedule(),
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.addWildcardRule(pattern, isRegex, description, schedule) }
        }

        fun deleteWildcardRule(rule: WildcardRule) {
            viewModelScope.launch(actionFailed) { manageBlocklist.deleteWildcardRule(rule) }
        }

        // Hash wildcard rules (A5 — length-locked `#` patterns)
        //
        // addHashWildcardRule returns a Boolean via the repository but the
        // ViewModel wrapper is fire-and-forget — the Compose layer validates
        // patterns before calling this so any rejected write is already a bug.
        fun addHashWildcardRule(
            pattern: String,
            description: String = "",
            schedule: TimeSchedule = TimeSchedule(),
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.addHashWildcardRule(pattern, description, schedule) }
        }

        fun deleteHashWildcardRule(rule: HashWildcardRule) {
            viewModelScope.launch(actionFailed) { manageBlocklist.deleteHashWildcardRule(rule) }
        }

        fun toggleHashWildcardRule(
            id: Long,
            enabled: Boolean,
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.toggleHashWildcardRule(id, enabled) }
        }

        // SMS keyword rules
        fun addKeywordRule(
            keyword: String,
            caseSensitive: Boolean = false,
            description: String = "",
            schedule: TimeSchedule = TimeSchedule(),
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.addKeywordRule(keyword, caseSensitive, description, schedule) }
        }

        /** Adds [preset]'s missing phrases, then hands [onAdded] how many went in. */
        fun addKeywordPreset(
            preset: KeywordPreset,
            onAdded: (Int) -> Unit,
        ) {
            viewModelScope.launch(actionFailed) { onAdded(manageBlocklist.addKeywordPreset(preset)) }
        }

        fun deleteKeywordRule(rule: SmsKeywordRule) {
            viewModelScope.launch(actionFailed) { manageBlocklist.deleteKeywordRule(rule) }
        }

        fun toggleKeywordRule(
            id: Long,
            enabled: Boolean,
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.toggleKeywordRule(id, enabled) }
        }

        fun toggleWildcardRule(
            id: Long,
            enabled: Boolean,
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.toggleWildcardRule(id, enabled) }
        }

        // Whitelist
        fun addToWhitelist(
            number: String,
            description: String = "",
            isEmergency: Boolean = false,
            name: String? = null,
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.addToWhitelist(number, description, isEmergency, name = name) }
        }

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
        ): WhitelistEntry? =
            try {
                repo.setWhitelistName(id, name, note, reminder)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Naming a trusted caller failed", e)
                Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                null
            }

        /** Undo [renameTrusted]: the name, note and question go back to what [previous] had. */
        fun restoreTrustedName(previous: WhitelistEntry) = launchUndo("a trusted name") { repo.setWhitelistName(previous.id, previous.name, previous.description, previous.reminder) }

        /**
         * Stores the photo at [uri] for trusted entry [id] (#60), then runs
         * [cleanup] (the camera's temporary file goes). The entry's old photo
         * is deleted once the new one is in place; a toast says how it went.
         */
        fun setTrustedPhoto(
            id: Long,
            uri: Uri,
            cleanup: () -> Unit = {},
        ) = importTrustedMedia(id, uri, ring = false, cleanup = cleanup)

        /** Stores the sound at [uri] as trusted entry [id]'s ring sound (#60). */
        fun setTrustedRing(
            id: Long,
            uri: Uri,
        ) = importTrustedMedia(id, uri, ring = true)

        fun removeTrustedPhoto(id: Long) = clearTrustedMedia(id, ring = false)

        fun removeTrustedRing(id: Long) = clearTrustedMedia(id, ring = true)

        /** Writes a copy of the ring sound [name] to [target], a document the user picked. */
        fun saveTrustedRingCopy(
            name: String,
            target: Uri,
        ) {
            viewModelScope.launch(actionFailed) {
                val saved = withContext(Dispatchers.IO) { TrustedMedia.copyTo(appContext, name, target) }
                toast(if (saved) R.string.trusted_ring_copy_saved else R.string.action_failed)
            }
        }

        /** Deletes photos and ring sounds no trusted entry names any more, once an Undo can't bring one back. */
        fun forgetUnusedTrustedMedia() {
            viewModelScope.launch(startupFailed) { repo.forgetUnusedTrustedMedia() }
        }

        private fun importTrustedMedia(
            id: Long,
            uri: Uri,
            ring: Boolean,
            cleanup: () -> Unit = {},
        ) {
            viewModelScope.launch {
                val message =
                    try {
                        val name =
                            withContext(Dispatchers.IO) {
                                if (ring) TrustedMedia.importRing(appContext, uri) else TrustedMedia.importPhoto(appContext, uri)
                            }
                        val previous = if (ring) repo.setWhitelistRing(id, name) else repo.setWhitelistPhoto(id, name)
                        withContext(Dispatchers.IO) {
                            // The entry went while the file copied: the new file goes too.
                            TrustedMedia.delete(appContext, if (previous == null) name else previous)
                        }
                        when {
                            previous == null -> R.string.action_failed
                            ring -> R.string.trusted_ring_saved
                            else -> R.string.trusted_photo_saved
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: TrustedMedia.ImportException) {
                        Log.w(TAG, "A trusted ${if (ring) "ring sound" else "photo"} couldn't be read", e)
                        when {
                            e.failure == TrustedMedia.Failure.TOO_BIG -> R.string.trusted_ring_too_big
                            ring -> R.string.trusted_ring_unreadable
                            else -> R.string.trusted_photo_unreadable
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Storing a trusted ${if (ring) "ring sound" else "photo"} failed", e)
                        R.string.action_failed
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) { cleanup() }
                    }
                toast(message)
            }
        }

        private fun clearTrustedMedia(
            id: Long,
            ring: Boolean,
        ) {
            viewModelScope.launch(actionFailed) {
                val previous = if (ring) repo.setWhitelistRing(id, "") else repo.setWhitelistPhoto(id, "")
                withContext(Dispatchers.IO) { TrustedMedia.delete(appContext, previous) }
                toast(if (ring) R.string.trusted_ring_removed else R.string.trusted_photo_removed)
            }
        }

        private fun toast(message: Int) = Toast.makeText(appContext, appContext.getString(message), Toast.LENGTH_SHORT).show()

        fun exportTrusted(format: String) {
            launchExport {
                val entries = repo.getPermanentWhitelist()
                TrustedListTransfer.exportAndShare(appContext, entries, format)
            }
        }

        fun importTrusted(uri: Uri) {
            viewModelScope.launch(actionFailed) {
                _importResult.value = TrustedListTransfer.importFromUri(appContext, repo, uri)
            }
        }

        fun removeFromWhitelist(entry: WhitelistEntry) {
            viewModelScope.launch(actionFailed) { manageBlocklist.removeFromWhitelist(entry) }
        }

        fun toggleWhitelistEmergency(
            id: Long,
            emergency: Boolean,
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.setWhitelistEmergency(id, emergency) }
        }

        fun setWhitelistRange(
            id: Long,
            rangeDigits: Int,
        ) {
            viewModelScope.launch(actionFailed) { manageBlocklist.setWhitelistRange(id, rangeDigits) }
        }

        // ── Undo support for rule deletion ────────────────────────────────
        // Deleting a rule used to be instant, silent, and unrecoverable, with
        // the X sitting right next to each rule's enable switch. Undo writes
        // the deleted row back as it was. Re-adding it through the add paths
        // switched a disabled rule back on and made a temporary allow permanent.
        fun restoreWildcardRule(rule: WildcardRule) {
            viewModelScope.launch(actionFailed) { repo.restoreWildcardRule(rule) }
        }

        fun restoreHashWildcardRule(rule: HashWildcardRule) {
            viewModelScope.launch(actionFailed) { repo.restoreHashWildcardRule(rule) }
        }

        fun restoreKeywordRule(rule: SmsKeywordRule) {
            viewModelScope.launch(actionFailed) { repo.restoreKeywordRule(rule) }
        }

        fun restoreWhitelistEntry(entry: WhitelistEntry) {
            viewModelScope.launch(actionFailed) { repo.restoreWhitelistEntry(entry) }
        }

        /**
         * Mark [number] as one that never calls. Returns once the mark is
         * written, so the caller never offers Undo for a mark that didn't
         * happen: null when the number can't take one (an emergency number
         * or a short code, each with its own message) or the write failed.
         */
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
                    // A short code is too short to be a company's published line.
                    if (mark == null) {
                        Toast.makeText(appContext, appContext.getString(R.string.inbound_only_too_short), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Marking a number as never calling failed", e)
                Toast.makeText(appContext, appContext.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                null
            }
        }

        /** Remove the mark from [number] in every spelling. Also the Undo for [markInboundOnly]. */
        fun unmarkInboundOnly(number: String) {
            viewModelScope.launch(actionFailed) { repo.unmarkInboundOnly(number) }
        }

        /** Undo a removed mark, keeping its note and date. */
        fun restoreInboundOnly(entry: InboundOnlyNumber) = launchUndo("a never-calls mark") { repo.restoreInboundOnly(entry) }

        // Export/import
        fun exportBlocklist() {
            val numbers = userBlockedNumbers.value
            if (numbers.isEmpty()) return
            launchExport {
                exportLogs.exportBlocklist(numbers)
            }
        }

        /**
         * Exports/backups write to cache storage and can legitimately fail
         * (full data partition, oversized encrypted payload). An uncaught
         * throw in [viewModelScope] crashes the process — catch, log, and
         * tell the user instead.
         */
        private fun launchExport(work: suspend () -> Unit) {
            viewModelScope.launch(actionFailed) {
                try {
                    work()
                } catch (e: Exception) {
                    Log.w("MainViewModel", "Export failed", e)
                    Toast
                        .makeText(appContext, appContext.getString(R.string.export_share_failed), Toast.LENGTH_LONG)
                        .show()
                }
            }
        }

        fun importBlocklist(uri: Uri) {
            viewModelScope.launch(actionFailed) {
                val result = BlocklistExporter.importFromUri(appContext, uri)
                _importResult.value = result.message
            }
        }

        // Backup/restore
        fun backup(
            sections: Set<BackupRestore.BackupSection> = BackupRestore.defaultExportSections,
            passphrase: CharArray? = null,
        ) {
            val ownedPassphrase = passphrase?.copyOf()
            passphrase?.fill('\u0000')
            launchExport {
                try {
                    BackupRestore.shareBackup(appContext, sections, ownedPassphrase)
                } finally {
                    ownedPassphrase?.fill('\u0000')
                }
            }
        }

        fun restore(
            uri: Uri,
            sections: Set<BackupRestore.BackupSection> = BackupRestore.defaultRestoreSections,
            passphrase: CharArray? = null,
        ) {
            val ownedPassphrase = passphrase?.copyOf()
            passphrase?.fill('\u0000')
            setRestoreUndo(null)
            viewModelScope.launch(actionFailed) {
                try {
                    val result = BackupRestore.previewRestoreFromUri(appContext, uri, sections, ownedPassphrase)
                    if (result.success) {
                        _restorePreview.value = result.preview
                        _restoreResult.value = null
                    } else {
                        _restorePreview.value = null
                        _restoreResult.value = StatusMessage(result.message, success = false)
                    }
                } finally {
                    ownedPassphrase?.fill('\u0000')
                }
            }
        }

        fun applyRestore(mode: BackupRestore.RestoreMode) {
            val preview =
                _restorePreview.value ?: run {
                    _restoreResult.value =
                        StatusMessage(appContext.getString(R.string.backup_restore_no_preview), success = false)
                    return
                }
            viewModelScope.launch(actionFailed) {
                val result = BackupRestore.restoreFromPreview(appContext, preview, mode)
                setRestoreUndo(result.undo)
                _restoreResult.value = StatusMessage(result.message, result.success)
                if (result.success) {
                    _restorePreview.value = null
                }
            }
        }

        fun undoRestore() {
            val undo = _restoreUndo.value ?: return
            setRestoreUndo(null)
            viewModelScope.launch(actionFailed) {
                val result = BackupRestore.undoRestore(appContext, undo)
                _restoreResult.value =
                    StatusMessage(
                        appContext.getString(
                            if (result.success) R.string.backup_restore_undone else R.string.backup_restore_undo_failed,
                        ),
                        result.success,
                    )
            }
        }

        // Settings
        fun setAppTheme(theme: AppThemeMode) =
            viewModelScope.launch(actionFailed) {
                repo.setAppTheme(theme.storageValue)
                syncApplicationNightMode(appContext, theme)
            }

        fun setAppUpdateChecks(enabled: Boolean) {
            viewModelScope.launch(actionFailed) {
                repo.setAppUpdateChecksEnabled(enabled)
                if (enabled) {
                    AppUpdateWorker.schedule(appContext)
                    AppUpdateWorker.checkNow(appContext)
                } else {
                    AppUpdateWorker.cancel(appContext)
                }
            }
        }

        fun checkForAppUpdate() {
            if (appUpdateChecksEnabled.value && !strictOfflineEnabled.value) AppUpdateWorker.checkNow(appContext)
        }

        fun setBlockCalls(v: Boolean) = setHeldSwitch(ProtectionHold.Switch.BLOCK_CALLS, v)

        fun setBlockSms(v: Boolean) = setHeldSwitch(ProtectionHold.Switch.BLOCK_SMS, v)

        private fun setHeldSwitch(
            switch: ProtectionHold.Switch,
            enabled: Boolean,
        ) = viewModelScope.launch(actionFailed) {
            announceHold(ProtectionHold.setSwitch(appContext, switch, enabled, repo))
        }

        /** On Main whoever calls it: [applyProfileHeld] and [undoProfile] are suspend funs any scope can call. */
        private suspend fun announceHold(outcome: ProtectionHold.Outcome) {
            if (outcome !is ProtectionHold.Outcome.Held) return
            withContext(Dispatchers.Main.immediate) {
                Toast.makeText(appContext, ProtectionHold.heldNotice(appContext, outcome.releaseAt), Toast.LENGTH_LONG).show()
            }
        }

        fun setBlockUnknown(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setBlockUnknown(v) }

        fun setStirShaken(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setStirShaken(v) }

        fun setStirTrustedAllow(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setStirTrustedAllow(v) }

        fun setAutoMuteLowConfidence(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setAutoMuteLowConfidence(v) }

        fun setNeighborSpoof(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setNeighborSpoof(v) }

        fun setHeuristics(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setHeuristics(v) }

        fun setSmsContent(v: Boolean) = setHeldSwitch(ProtectionHold.Switch.SMS_CONTENT, v)

        fun setSmsBurst(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setSmsBurst(v) }

        fun setUrlStripQuery(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setUrlStripQuery(v) }

        fun setRemoteUrlLookup(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setRemoteUrlLookup(v) }

        fun setStrictOffline(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setStrictOffline(v) }

        fun setMessengerCallEnabled(
            packageName: String,
            enabled: Boolean,
        ) = viewModelScope.launch(actionFailed) { repo.setMessengerCallEnabled(packageName, enabled) }

        /** Calls to [number] start in [packageName]'s app first, or the phone again when it's null. */
        fun setMessengerCallDefault(
            number: String,
            packageName: String?,
        ) = viewModelScope.launch(actionFailed) { repo.setMessengerCallDefault(number, packageName) }

        /** The key [messengerCallDefaults] uses for [number]. */
        fun messengerCallKey(number: String): String = repo.normalizeNumber(number)

        fun setTwoGCallNotice(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setTwoGCallNotice(v) }

        fun setLiveCallerEnrichment(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setLiveCallerEnrichment(v) }

        fun setContactWhitelist(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setContactWhitelist(v) }

        fun setContactsOnly(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setContactsOnly(v) }

        fun setSelectedContactGroups(groupKeys: Set<String>) =
            viewModelScope.launch(actionFailed) {
                announceHold(ProtectionHold.setContactGroups(appContext, groupKeys, repo))
            }

        fun setOutgoingRiskWarning(enabled: Boolean) =
            viewModelScope.launch(actionFailed) {
                repo.setOutgoingRiskWarning(enabled)
            }

        fun setOutgoingCallHold(enabled: Boolean) =
            viewModelScope.launch(actionFailed) {
                repo.setOutgoingCallHold(enabled)
            }

        fun setRegulatoryPrefix(
            prefix: RegulatoryPrefix,
            enabled: Boolean,
        ) = viewModelScope.launch(actionFailed) {
            repo.setRegulatoryPrefix(prefix, enabled)
        }

        fun setMeetingMode(enabled: Boolean) =
            viewModelScope.launch(actionFailed) {
                repo.setMeetingMode(enabled)
            }

        fun setMeetingModeApp(
            packageName: String,
            selected: Boolean,
        ) = viewModelScope.launch(actionFailed) {
            repo.setMeetingModeApp(packageName, selected)
        }

        fun refreshContactGroups() {
            viewModelScope.launch(actionFailed) {
                (appContext.applicationContext as? CallShieldApp)?.ensureContactsObserver()
                SpamHeuristics.clearContactCache()
                _contactGroupsLoading.value = true
                try {
                    val groups =
                        withContext(Dispatchers.IO) {
                            ContactGroupCatalog.loadGroups(appContext)
                        }
                    val selectedKeys = repo.selectedContactGroups.first()
                    val migratedKeys = ContactGroupCatalog.migrateSelectedKeys(groups, selectedKeys)
                    if (migratedKeys != selectedKeys) {
                        repo.setSelectedContactGroups(migratedKeys)
                        SpamHeuristics.clearContactCache()
                    }
                    _contactGroups.value = groups
                } finally {
                    _contactGroupsLoading.value = false
                }
            }
        }

        suspend fun readCallerNameUnavailable(): Boolean = repo.readCallerNameSupport() == com.sysadmindoc.callshield.data.CallerNameSupport.NOT_PROVIDED

        fun saveRegionAndCnapRules(
            regionBlockEnabled: Boolean,
            allowedRegions: Set<String>,
            cnapTrustPatterns: Set<String>,
            cnapBlockPatterns: Set<String>,
        ) = viewModelScope.launch(actionFailed) {
            repo.setAllowedRegions(allowedRegions)
            repo.setRegionBlock(regionBlockEnabled && allowedRegions.isNotEmpty())
            repo.setCnapTrustPatterns(cnapTrustPatterns)
            repo.setCnapBlockPatterns(cnapBlockPatterns)
        }

        fun setCategoryCallAction(
            category: CallCategory,
            action: CategoryCallAction,
        ) = viewModelScope.launch(actionFailed) { repo.setCategoryCallAction(category, action) }

        fun setDbPrefixExpansion(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setDbPrefixExpansion(v) }

        fun setDbPrefixMinMatches(v: Int) = viewModelScope.launch(actionFailed) { repo.setDbPrefixMinMatches(v) }

        fun setAggressiveMode(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setAggressiveMode(v) }

        fun setAnsweredCallerTrust(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setAnsweredCallerTrust(v) }

        fun setAnsweredCallerThreshold(v: Int) = viewModelScope.launch(actionFailed) { repo.setAnsweredCallerThreshold(v) }

        fun setFreqThreshold(v: Int) = viewModelScope.launch(actionFailed) { repo.setFreqThreshold(v) }

        fun setAnsweredCallerWindowDays(v: Int) = viewModelScope.launch(actionFailed) { repo.setAnsweredCallerWindowDays(v) }

        fun setEmergencyCallbackGrace(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setEmergencyCallbackGrace(v) }

        fun setEmergencyCallbackWindowMinutes(v: Int) = viewModelScope.launch(actionFailed) { repo.setEmergencyCallbackWindowMinutes(v) }

        fun setTimeBlock(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setTimeBlock(v) }

        fun setTimeBlockStart(h: Int) = viewModelScope.launch(actionFailed) { repo.setTimeBlockStart(h) }

        fun setTimeBlockEnd(h: Int) = viewModelScope.launch(actionFailed) { repo.setTimeBlockEnd(h) }

        fun setFreqEscalation(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setFreqEscalation(v) }

        fun setAutoCleanup(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setAutoCleanup(v) }

        fun setCleanupDays(d: Int) = viewModelScope.launch(actionFailed) { repo.setCleanupDays(d) }

        fun setMlScorer(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setMlScorer(v) }

        fun setRcsFilter(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setRcsFilter(v) }

        fun setPostCallScreen(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setPostCallScreen(v) }

        /** The senior care master switch; the first time it's on, it turns on the recommended aids. */
        fun setSeniorCare(enabled: Boolean) = viewModelScope.launch(actionFailed) { repo.setSeniorCareEnabled(enabled) }

        fun updateSeniorCare(change: (SeniorCareSettings) -> SeniorCareSettings) = viewModelScope.launch(actionFailed) { repo.updateSeniorCare(change) }

        fun setNotificationScreeningPackage(
            packageName: String,
            enabled: Boolean,
        ) = viewModelScope.launch(actionFailed) { repo.setNotificationScreeningPackage(packageName, enabled) }

        fun resetNotificationScreeningPackages() = viewModelScope.launch(actionFailed) { repo.resetNotificationScreeningPackages() }

        fun setSilentVoicemail(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setSilentVoicemail(v) }

        fun setAnswerHangUpEnabled(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setAnswerHangUpEnabled(v) }

        fun setHangUpDelaySeconds(seconds: Int) = viewModelScope.launch(actionFailed) { repo.setHangUpDelaySeconds(seconds) }

        fun setHardBlockStyle(style: HardBlockStyle) = viewModelScope.launch(actionFailed) { repo.setHardBlockStyle(style) }

        fun setCallTimeLimitEnabled(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setCallTimeLimitEnabled(v) }

        fun setCallTimeLimitMinutes(minutes: Int) = viewModelScope.launch(actionFailed) { repo.setCallTimeLimitMinutes(minutes) }

        fun setCallTimeLimitScope(scope: CallTimeLimitPolicy.Scope) = viewModelScope.launch(actionFailed) { repo.setCallTimeLimitScope(scope) }

        fun setCallTimeLimitStrictUnknown(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setCallTimeLimitStrictUnknown(v) }

        fun setOutgoingRingTimeout(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setOutgoingRingTimeout(v) }

        fun setOutgoingRingTimeoutSeconds(seconds: Int) = viewModelScope.launch(actionFailed) { repo.setOutgoingRingTimeoutSeconds(seconds) }

        fun setTrustedPerson(person: CallTimeLimitPolicy.TrustedPerson?) = viewModelScope.launch(actionFailed) { repo.setTrustedPerson(person) }

        // Settings PIN (caregiver lock). Null until the private store has been read,
        // so Settings never flashes open before the PIN asks, and the PIN never
        // flashes up on a phone without one.
        val settingsPinSet: StateFlow<Boolean?> = repo.settingsPinSet.screenState<Boolean?>(null)
        private val _settingsUnlocked = MutableStateFlow(false)

        /** Settings stays open after the PIN until the user leaves it or the app sits in the background for a while. */
        val settingsUnlocked: StateFlow<Boolean> = _settingsUnlocked

        fun unlockSettings() {
            _settingsUnlocked.value = true
        }

        fun lockSettings() {
            _settingsUnlocked.value = false
        }

        /** Asked at the moment of a tap, so a gate never acts on a value from before the store was read. */
        suspend fun isSettingsPinSet(): Boolean =
            try {
                repo.settingsPinSet.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An unreadable private store has lost the PIN's hash too; nothing could check it.
                Log.w(TAG, "Couldn't read the Settings PIN", e)
                false
            }

        suspend fun checkSettingsPin(pin: String): SettingsPin.Check = repo.checkSettingsPin(pin)

        suspend fun settingsPinLockedUntil(): Long = repo.settingsPinLockedUntil()

        /** Sets or changes the PIN. Settings, where this is done, stays open. */
        fun setSettingsPin(pin: String) =
            viewModelScope.launch(actionFailed) {
                _settingsUnlocked.value = true
                repo.setSettingsPin(pin)
            }

        /** Removes the PIN; [onRemoved] gets what Undo needs to put it back. On the view model so closing the sheet can't cut it short. */
        fun removeSettingsPin(onRemoved: (String) -> Unit) =
            viewModelScope.launch(actionFailed) {
                repo.removeSettingsPin()?.let(onRemoved)
            }

        /** Undo of [removeSettingsPin]; like setting one, it keeps the Settings it was done from open. */
        fun restoreSettingsPin(storedHash: String) =
            viewModelScope.launch(actionFailed) {
                _settingsUnlocked.value = true
                repo.restoreSettingsPin(storedHash)
            }

        fun setPushAlert(v: Boolean) = viewModelScope.launch(actionFailed) { repo.setPushAlert(v) }

        fun dismissAppReleaseNotice(versionCode: Int) = viewModelScope.launch(actionFailed) { repo.dismissAppReleaseNotice(versionCode) }

        internal fun startExpectingCall(length: com.sysadmindoc.callshield.data.ExpectingCall.Length) =
            viewModelScope.launch(actionFailed) {
                com.sysadmindoc.callshield.service.ExpectingCallController
                    .start(appContext, repo, length)
            }

        fun endExpectingCall() =
            viewModelScope.launch(actionFailed) {
                com.sysadmindoc.callshield.service.ExpectingCallController
                    .end(appContext, repo)
            }

        /** Per-package opt-in/out for the A3 allowlist editor. */
        fun setPushAlertPackageAllowed(
            pkg: String,
            allowed: Boolean,
        ) {
            viewModelScope.launch(actionFailed) { repo.togglePushAlertPackage(pkg, allowed) }
        }

        fun resetPushAlertPackages() {
            viewModelScope.launch(actionFailed) { repo.resetPushAlertPackages() }
        }

        // Profiles
        // Persisted in DataStore (SpamRepository.KEY_ACTIVE_PROFILE) so the dashboard
        // chip stays selected across process death and ViewModel recreation. Issue #2:
        // tapping "Maximum" reset on next render because the StateFlow was in-memory only.
        val activeProfile: StateFlow<BlockingProfiles.Profile?> =
            repo.activeProfileName
                .map { name -> name?.let { runCatching { BlockingProfiles.Profile.valueOf(it) }.getOrNull() } }
                .screenState(null)

        suspend fun applyProfile(profile: BlockingProfiles.Profile): BlockingProfiles.Snapshot = applyProfileHeld(profile).previous

        /** Like [applyProfile], saying whether the switches it turns off are waiting for a call to be over. */
        suspend fun applyProfileHeld(profile: BlockingProfiles.Profile): ProtectionHold.Replaced = BlockingProfiles.apply(appContext, profile).also { announceHold(it.outcome) }

        suspend fun undoProfile(snapshot: BlockingProfiles.Snapshot) {
            announceHold(BlockingProfiles.restore(appContext, snapshot))
        }

        /**
         * Whether [profile] turns a control off, judged against what's saved
         * rather than what a screen shows (#66). Unreadable counts as yes, so
         * the PIN is asked rather than skipped.
         */
        suspend fun profileWeakens(profile: BlockingProfiles.Profile): Boolean =
            try {
                val saved =
                    BlockingProfiles.Settings(
                        blockCalls = repo.blockCallsEnabled.first(),
                        analyzeSms = repo.blockSmsEnabled.first(),
                        blockHidden = repo.blockUnknownEnabled.first(),
                        aggressive = repo.aggressiveModeEnabled.first(),
                        quietHours = repo.timeBlockEnabled.first(),
                        contactsOnly = repo.contactsOnlyEnabled.first(),
                    )
                BlockingProfiles.weakens(saved, profile.settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read the saved protection switches", e)
                true
            }

        // Anonymous community contribution
        private val _contributeResult = MutableStateFlow<StatusMessage?>(null)
        val contributeResult: StateFlow<StatusMessage?> = _contributeResult

        /**
         * What Report on a number's screen did: the report's result, and the
         * undo for the block it added on this phone. [requestId] is what
         * [reportSpam] returned, so a screen shows only the outcome of its own
         * tap and not one left over from a number it has since left.
         */
        data class ReportOutcome(
            val requestId: Long,
            val message: StatusMessage,
            val blockUndo: BlocklistRepository.BlockUndo?,
        )

        private val _reportOutcome = MutableStateFlow<ReportOutcome?>(null)
        val reportOutcome: StateFlow<ReportOutcome?> = _reportOutcome

        // Screens save these ids across a rotation and a process restart, so a
        // new process starts past any id the last one handed out.
        private var reportRequests = SystemClock.elapsedRealtime()
        private var reportJob: Job? = null

        /**
         * Report on a number's screen: block the number on this phone, then
         * send the anonymous report. One report rarely blocks a number for
         * everyone, so a reporter who didn't also tap Block kept getting the
         * calls. [blockHere] is false when the user blocked it already, which
         * leaves that block (a temporary one, say) as it was. The outcome's
         * undo removes the block only; the report stays sent. A report that
         * can't go out yet is queued, so the block stays either way.
         *
         * Returns the request's id, or null for a tap while the last report is
         * still on its way: that tap would read the first block as the row to
         * restore, and its Undo would keep the number blocked.
         */
        fun reportSpam(
            number: String,
            type: String,
            blockHere: Boolean,
        ): Long? {
            if (reportJob?.isActive == true) return null
            val requestId = ++reportRequests
            // A number nothing flagged has no type; the report goes out as
            // spam, so the block it adds here says spam too, not "Other".
            val reportType = type.ifBlank { "spam" }
            reportJob =
                viewModelScope.launch(actionFailed) {
                    val blockUndo =
                        if (blockHere) {
                            blockNumberUndoable(number, reportType, appContext.getString(R.string.detail_blocked_from_report)).getOrNull()
                        } else {
                            null
                        }
                    val result = CommunityContributor.contribute(appContext, repo.normalizeNumber(number), reportType)
                    _reportOutcome.value = ReportOutcome(requestId, result.toStatusMessage(), blockUndo)
                }
            return requestId
        }

        fun clearReportOutcome() {
            _reportOutcome.value = null
        }

        /**
         * Clear [shown] once its screen is done showing it. An outcome that
         * landed while it showed stays for the screen to show next; clearing
         * whatever was there dropped it unseen.
         */
        fun clearReportOutcome(shown: ReportOutcome) {
            _reportOutcome.compareAndSet(shown, null)
        }

        /**
         * What a held Not spam did once it went out. [requestId] is what
         * [scheduleNotSpam] returned, so a screen shows only its own taps'
         * outcomes and not one another screen asked for.
         */
        data class NotSpamOutcome(
            val requestId: Long,
            val result: CommunityContributor.ContributeResult,
        )

        private val _notSpamOutcome = MutableStateFlow<NotSpamOutcome?>(null)
        val notSpamOutcome: StateFlow<NotSpamOutcome?> = _notSpamOutcome
        private var notSpamRequests = SystemClock.elapsedRealtime()

        /** A Not spam tap waiting out its Undo window. */
        private data class HeldNotSpam(
            val requestId: Long,
            val number: String,
            val description: String,
            val job: Job,
        )

        // Held taps keyed by the normalized number, so the same number in two
        // spellings is one hold. A second tap on a number restarts its wait. One
        // shared job used to mean a tap on another number dropped the first,
        // unsent, behind a snackbar saying done.
        private val pendingNotSpam = mutableMapOf<String, HeldNotSpam>()

        /**
         * Not spam on a number's screen or in Lookup. After
         * [NOT_SPAM_UNDO_WINDOW_MS] the number goes on the allow list with
         * [description] and the not-spam report is sent, unless [undoNotSpam]
         * took it back first. Returns the request's id.
         */
        fun scheduleNotSpam(
            number: String,
            description: String = appContext.getString(R.string.desc_reported_not_spam),
        ): Long {
            val requestId = ++notSpamRequests
            val key = repo.normalizeNumber(number)
            pendingNotSpam.remove(key)?.job?.cancel()
            val job =
                viewModelScope.launch(actionFailed) {
                    delay(NOT_SPAM_UNDO_WINDOW_MS)
                    // Going out now, so a late Undo can't stop it halfway.
                    if (pendingNotSpam[key]?.requestId == requestId) pendingNotSpam.remove(key)
                    manageBlocklist.addToWhitelist(number, description)
                    val result = CommunityContributor.reportNotSpam(appContext, key)
                    _notSpamOutcome.value = NotSpamOutcome(requestId, result)
                }
            pendingNotSpam[key] = HeldNotSpam(requestId, number, description, job)
            return requestId
        }

        fun undoNotSpam(requestId: Long) {
            val held = pendingNotSpam.entries.firstOrNull { it.value.requestId == requestId } ?: return
            held.value.job.cancel()
            pendingNotSpam.remove(held.key)
        }

        /**
         * The screen's Undo is gone with the screen, so a tap still waiting goes
         * out now rather than being dropped unsent with this ViewModel's scope.
         * Lookup used to write the moment it was tapped; this keeps that promise.
         */
        override fun onCleared() {
            val held = pendingNotSpam.values.toList()
            pendingNotSpam.clear()
            for (hold in held) {
                hold.job.cancel()
                appScope.launch(Dispatchers.Main + actionFailed) {
                    manageBlocklist.addToWhitelist(hold.number, hold.description)
                    CommunityContributor.reportNotSpam(appContext, repo.normalizeNumber(hold.number))
                }
            }
            super.onCleared()
        }

        fun clearNotSpamOutcome() {
            _notSpamOutcome.value = null
        }

        /** Clear [shown] once its screen is done showing it, keeping one that landed meanwhile. */
        fun clearNotSpamOutcome(shown: NotSpamOutcome) {
            _notSpamOutcome.compareAndSet(shown, null)
        }

        /**
         * What Block, Report or Not spam did to the calls picked in Recent or
         * the Blocked log. [done] counts the numbers it acted on. One Undo
         * takes back [blockUndos] and the [notSpamRequests] still waiting; a
         * report that went out stays sent.
         */
        data class SelectionOutcome(
            val done: Int,
            val alreadyReported: Int = 0,
            val failed: Int = 0,
            val blockUndos: List<BlocklistRepository.BlockUndo> = emptyList(),
            val notSpamRequests: List<Long> = emptyList(),
        ) {
            val undoable: Boolean get() = blockUndos.isNotEmpty() || notSpamRequests.isNotEmpty()
        }

        // One batch at a time: a second batch that met the first's block
        // would save it as the row its Undo puts back, and keep the number blocked.
        private val pickedNumbersLock = Mutex()

        /**
         * Each picked number once, however it's spelled, in the order picked.
         * Emergency lines are left out of a block with one message for all of them.
         */
        private fun pickedNumbers(
            numbers: Collection<String>,
            blocking: Boolean,
        ): List<String> {
            val distinct = numbers.filter { repo.normalizeNumber(it).isNotBlank() }.distinctBy { repo.normalizeNumber(it) }
            if (!blocking) return distinct
            val (emergency, rest) = distinct.partition { EmergencyNumberFloor.isProtected(it) }
            if (emergency.isNotEmpty()) {
                Toast.makeText(appContext, appContext.getString(R.string.emergency_number_block_refused), Toast.LENGTH_LONG).show()
            }
            return rest
        }

        // Runs on in the ViewModel when the screen goes, so a batch is never cut off halfway.
        private suspend fun <T> pickedNumbersJob(work: suspend () -> T): T = viewModelScope.async { pickedNumbersLock.withLock { work() } }.await()

        private suspend fun blockPicked(
            number: String,
            type: String,
            description: String,
        ): BlocklistRepository.BlockUndo? =
            try {
                repo.blockNumberUndoable(number, type, description)?.also { BlockedCallEnder.afterBlock(appContext, number) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Blocking a picked number failed", e)
                null
            }

        /** Block every picked number. */
        suspend fun blockPickedNumbers(
            numbers: Collection<String>,
            description: String,
        ): SelectionOutcome =
            pickedNumbersJob {
                val undos = mutableListOf<BlocklistRepository.BlockUndo>()
                var failed = 0
                for (number in pickedNumbers(numbers, blocking = true)) {
                    val undo = blockPicked(number, "spam", description)
                    if (undo == null) failed++ else undos += undo
                }
                SelectionOutcome(done = undos.size, failed = failed, blockUndos = undos)
            }

        /**
         * Report every picked number, blocking each here first as Report on a
         * number's screen does. A number already blocked here keeps its block
         * as it was. A number this phone reported in the last day isn't sent
         * again and counts in [SelectionOutcome.alreadyReported].
         */
        suspend fun reportPickedNumbers(numbers: Collection<String>): SelectionOutcome =
            pickedNumbersJob {
                val undos = mutableListOf<BlocklistRepository.BlockUndo>()
                var done = 0
                var already = 0
                var failed = 0
                val blockedFromReport = appContext.getString(R.string.detail_blocked_from_report)
                for (number in pickedNumbers(numbers, blocking = true)) {
                    val normalized = repo.normalizeNumber(number)
                    val blockedHere = repo.lookupForms(normalized).any { repo.observeNumber(it).first()?.isUserBlocked == true }
                    if (!blockedHere) blockPicked(number, "spam", blockedFromReport)?.let { undos += it }
                    val result = CommunityContributor.contribute(appContext, normalized, "spam")
                    when {
                        result.outcome == CommunityContributor.ContributeOutcome.ALREADY_SUBMITTED -> already++
                        result.success || result.outcome == CommunityContributor.ContributeOutcome.QUEUED -> done++
                        else -> failed++
                    }
                }
                SelectionOutcome(done = done, alreadyReported = already, failed = failed, blockUndos = undos)
            }

        /**
         * Not spam for every picked number. Each waits out
         * [NOT_SPAM_UNDO_WINDOW_MS] like a tap on a number's screen, so one
         * Undo inside that window stops all of them.
         */
        fun markPickedNotSpam(numbers: Collection<String>): SelectionOutcome {
            val description = appContext.getString(R.string.desc_reported_not_spam)
            val requests = pickedNumbers(numbers, blocking = false).map { scheduleNotSpam(it, description) }
            return SelectionOutcome(done = requests.size, notSpamRequests = requests)
        }

        /** Undo for a batch: the waiting Not spam taps stop, and the blocks come off newest first. */
        fun undoSelection(outcome: SelectionOutcome) {
            outcome.notSpamRequests.forEach(::undoNotSpam)
            if (outcome.blockUndos.isEmpty()) return
            launchUndo("a batch of blocks") {
                pickedNumbersLock.withLock { outcome.blockUndos.asReversed().forEach { repo.undoBlock(it) } }
            }
        }

        /** This device's reports from the last 90 days, for My reports. */
        internal val communityReports =
            repo.communityReports.screenState(emptyList())

        /**
         * Sends not spam for a number this device reported as spam by mistake.
         * It goes through the outbox like any report; nothing is allow-listed.
         */
        fun correctReport(number: String) {
            viewModelScope.launch(actionFailed) {
                _contributeResult.value = CommunityContributor.reportNotSpam(appContext, number).toStatusMessage()
            }
        }

        /** The text to share for a number the user thinks was flagged wrongly ([FalsePositiveReport]). */
        suspend fun falsePositiveReportText(
            number: String,
            result: SpamCheckResult,
        ): String {
            val database = repo.readAcceptedSpamFeedMetadata()
            return FalsePositiveReport.text(
                number = repo.normalizeNumber(number),
                result = result,
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                databaseVersion = database.version,
                databaseUpdated = database.updated,
            )
        }

        /** What to tell the user after a community report, by what actually happened to it. */
        internal fun contributeMessage(result: CommunityContributor.ContributeResult): String = result.toStatusMessage().text

        /**
         * Localize the typed outcome. The network layer's `message` field is
         * hardcoded-English diagnostics — showing it verbatim regressed the
         * v1.7.26 StatusMessage i18n contract on the Number Detail screen.
         */
        private fun CommunityContributor.ContributeResult.toStatusMessage(): StatusMessage {
            val text =
                when (outcome) {
                    CommunityContributor.ContributeOutcome.REPORTED_SPAM -> {
                        appContext.getString(R.string.contribute_reported_spam)
                    }

                    CommunityContributor.ContributeOutcome.REPORTED_NOT_SPAM -> {
                        appContext.getString(R.string.contribute_reported_not_spam)
                    }

                    CommunityContributor.ContributeOutcome.INVALID_NUMBER -> {
                        appContext.getString(R.string.contribute_invalid_number)
                    }

                    CommunityContributor.ContributeOutcome.RATE_LIMITED -> {
                        rateLimitedMessage(appContext.resources, retryAfterSeconds)
                    }

                    CommunityContributor.ContributeOutcome.SERVER_ERROR -> {
                        appContext.getString(R.string.contribute_server_error)
                    }

                    CommunityContributor.ContributeOutcome.NETWORK_ERROR -> {
                        appContext.getString(R.string.contribute_network_error)
                    }

                    CommunityContributor.ContributeOutcome.ALREADY_SUBMITTED -> {
                        appContext.getString(R.string.contribute_already_submitted)
                    }

                    CommunityContributor.ContributeOutcome.QUEUED -> {
                        appContext.getString(R.string.contribute_queued)
                    }

                    CommunityContributor.ContributeOutcome.OFFLINE_MODE -> {
                        appContext.getString(R.string.contribute_offline_mode)
                    }
                }
            return StatusMessage(text, success)
        }

        // Share spam warning
        fun shareAsSpam(
            number: String,
            reason: String = "",
        ) {
            com.sysadmindoc.callshield.data.SpamSharer
                .share(appContext, number, reason)
        }

        // Log export
        fun exportLog(includeRawSmsBodies: Boolean = false) {
            launchExport {
                val exported =
                    exportLogs.exportBlockedLog(
                        readBatch = { beforeTimestamp, beforeId, limit ->
                            repo.readBlockedCallsBatch(beforeTimestamp, beforeId, limit)
                        },
                        includeRawSmsBodies = includeRawSmsBodies,
                    )
                if (!exported) {
                    Toast
                        .makeText(appContext, appContext.getString(R.string.export_log_empty), Toast.LENGTH_SHORT)
                        .show()
                    return@launchExport
                }
            }
        }

        fun exportRedressLog() {
            launchExport {
                val exported =
                    exportLogs.exportRedressLog { beforeTimestamp, beforeId, limit ->
                        repo.readBlockedCallsBatch(beforeTimestamp, beforeId, limit)
                    }
                if (!exported) {
                    Toast
                        .makeText(appContext, appContext.getString(R.string.export_redress_empty), Toast.LENGTH_SHORT)
                        .show()
                    return@launchExport
                }
            }
        }

        private fun scanFailedMessage(error: Throwable): String =
            appContext.getString(
                R.string.dashboard_scan_failed,
                error.message ?: appContext.getString(R.string.dashboard_scan_unknown_error),
            )
    }

sealed class SyncState {
    data object Idle : SyncState()

    data object Syncing : SyncState()

    data class Success(
        val message: String,
    ) : SyncState()

    data class Warning(
        val message: String,
    ) : SyncState()

    data class Error(
        val message: String,
    ) : SyncState()
}
