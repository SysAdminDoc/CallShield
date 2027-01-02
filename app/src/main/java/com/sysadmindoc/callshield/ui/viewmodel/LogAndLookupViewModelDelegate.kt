@file:OptIn(kotlinx.coroutines.FlowPreview::class)

package com.sysadmindoc.callshield.ui.viewmodel

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.sysadmindoc.callshield.data.DatabaseSourceFilter
import com.sysadmindoc.callshield.data.DatabaseTypeFilter
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.checker.PipelineTrace
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.BlockedCallGroup
import com.sysadmindoc.callshield.data.model.LogAggregate
import com.sysadmindoc.callshield.data.model.NumberSighting
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.BlockReasonGroup
import com.sysadmindoc.callshield.domain.model.LogFilter
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.ui.Filtered
import com.sysadmindoc.callshield.ui.LogDrillDown
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.SLOW_CAMPAIGN_WINDOW_MS
import com.sysadmindoc.callshield.ui.buildDashboardTimeWindows
import com.sysadmindoc.callshield.ui.pagedWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What decides how strictly Lookup reads a pasted text and whether its links leave the phone. */
internal data class MessageCheckSettings(
    val aggressive: Boolean,
    val remoteLookup: Boolean,
    val stripQuery: Boolean,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class LogAndLookupViewModelDelegate(
    private val repo: SpamRepository,
    private val savedStateHandle: SavedStateHandle,
    private val scope: CoroutineScope,
) {
    private companion object {
        const val TAG = "LogAndLookup"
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

    val totalBlocked: StateFlow<Int> = repo.getTotalBlockedCount().screenState(scope, 0)
    val recentBlockedCalls: StateFlow<List<BlockedCall>> = repo.observeRecentLog(DASHBOARD_RECENT_LOG_LIMIT).screenState(scope, emptyList())

    /** Null until the log has been counted, which isn't the same as an empty log. */
    val logCount: StateFlow<Int?> = repo.observeLogCount().screenState(scope, null)

    // Insights shows these as numbers, so they too are null until counted, not 0.
    val logCallCount: StateFlow<Int?> = repo.observeLogCallCount().screenState(scope, null)
    val logSmsCount: StateFlow<Int?> = repo.observeLogSmsCount().screenState(scope, null)
    val logReasonCounts: StateFlow<List<LogAggregate>?> = repo.observeLogReasonCounts().screenState(scope, null)
    val logHourCounts: StateFlow<List<LogAggregate>?> = repo.observeLogHourCounts().screenState(scope, null)

    val logReasonCodes: StateFlow<List<BlockReasonCode>> =
        repo.observeLogReasonCodes().map { values -> values.map(BlockReasonCode::fromStored) }.screenState(scope, emptyList())
    val logTopNumbers: StateFlow<List<LogAggregate>> = repo.observeLogNumberCounts(STATS_TOP_LIMIT).screenState(scope, emptyList())
    val logAreaCodeCounts: StateFlow<List<LogAggregate>> = repo.observeLogAreaCodeCounts(STATS_AREA_CODE_LIMIT).screenState(scope, emptyList())
    val logMapAreaCodeCounts: StateFlow<List<LogAggregate>> = repo.observeLogAreaCodeCounts(STATS_MAP_AREA_CODE_LIMIT).screenState(scope, emptyList())

    private val timeAnchor: Flow<Long> =
        flow {
            while (true) {
                emit(System.currentTimeMillis())
                delay(60_000)
            }
        }

    val recentNanpSightings: StateFlow<List<NumberSighting>> =
        timeAnchor
            .flatMapLatest { now ->
                repo.observeLogNanpSightingsSince(now - SLOW_CAMPAIGN_WINDOW_MS, EXCHANGE_SIGHTING_LIMIT)
            }.screenState(scope, emptyList())

    val blockedToday: StateFlow<Int> =
        timeAnchor
            .flatMapLatest { now ->
                repo.getBlockedCountSince(buildDashboardTimeWindows(now).todayStart)
            }.screenState(scope, 0)

    val blockedThisWeek: StateFlow<Int> =
        timeAnchor
            .flatMapLatest { now ->
                repo.getBlockedCountSince(buildDashboardTimeWindows(now).weekStart)
            }.screenState(scope, 0)

    val blockedCallsThisWeek: StateFlow<Int> =
        timeAnchor
            .flatMapLatest { now ->
                repo.getBlockedCountSinceByType(buildDashboardTimeWindows(now).weekStart, isCall = true)
            }.screenState(scope, 0)

    val blockedSmsThisWeek: StateFlow<Int> =
        timeAnchor
            .flatMapLatest { now ->
                repo.getBlockedCountSinceByType(buildDashboardTimeWindows(now).weekStart, isCall = false)
            }.screenState(scope, 0)

    val blockedLastWeek: StateFlow<Int> =
        timeAnchor
            .flatMapLatest { now ->
                val windows = buildDashboardTimeWindows(now)
                repo.getBlockedCountBetween(windows.lastWeekStart, windows.lastWeekEnd)
            }.screenState(scope, 0)

    private val _databaseFilter =
        run {
            val type = savedStateHandle.get<String>(KEY_DATABASE_TYPE)
            val source = savedStateHandle.get<String>(KEY_DATABASE_SOURCE)
            MutableStateFlow(
                (DatabaseTypeFilter.entries.firstOrNull { it.name == type } ?: DatabaseTypeFilter.ALL) to
                    (DatabaseSourceFilter.entries.firstOrNull { it.name == source } ?: DatabaseSourceFilter.ALL),
            )
        }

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
        _databaseFilter.pagedWith(scope) { (type, source) ->
            val trending = if (source == DatabaseSourceFilter.TRENDING) repo.trendingNumbers.distinctUntilChanged() else flowOf(emptySet())
            trending.flatMapLatest { numbers ->
                Pager(PagingConfig(pageSize = DATABASE_PAGE_SIZE, initialLoadSize = DATABASE_PAGE_SIZE * 2, enablePlaceholders = false)) {
                    repo.pageSpamNumbers(type, source, numbers)
                }.flow
            }
        }

    private val logFilter = MutableStateFlow(LogFilter())

    fun setLogFilter(filter: LogFilter) {
        logFilter.value = filter
    }

    val blockedCalls: Flow<PagingData<Filtered<LogFilter, BlockedCall>>> =
        logFilter.pagedWith(scope) { filter ->
            Pager(PagingConfig(pageSize = LOG_PAGE_SIZE, initialLoadSize = LOG_PAGE_SIZE * 2, enablePlaceholders = false)) {
                repo.pageBlockedCalls(filter)
            }.flow
        }

    val groupedBlockedCalls: Flow<PagingData<Filtered<LogFilter, BlockedCallGroup>>> =
        logFilter.pagedWith(scope) { filter ->
            Pager(PagingConfig(pageSize = LOG_PAGE_SIZE, initialLoadSize = LOG_PAGE_SIZE * 2, enablePlaceholders = false)) {
                repo.pageGroupedBlockedCalls(filter)
            }.flow
        }

    private val _logDrillDown = MutableStateFlow<LogDrillDown?>(null)
    val logDrillDown: StateFlow<LogDrillDown?> = _logDrillDown
    private var drillDownRequests = 0

    fun openBlockedLog(
        group: BlockReasonGroup,
        since: Long,
    ) {
        _logDrillDown.value = LogDrillDown(++drillDownRequests, group, since)
    }

    /** Fills in the SIM of logged calls that don't have one yet, each time the Blocked log opens. */
    fun fillCallSims() {
        scope.launch {
            try {
                repo.fillCallSims()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.w(TAG, "Couldn't read which SIM logged calls came in on", failure)
            }
        }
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

    fun lookupForms(number: String): List<String> = repo.lookupForms(number)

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
            }.cachedIn(scope)

    val searchResultCount: StateFlow<Int> =
        debouncedSearchQuery
            .flatMapLatest { query ->
                if (query.length >= 2) repo.observeSearchCount(query) else flowOf(0)
            }.screenState(scope, 0)

    private val _logSearchQuery = MutableStateFlow("")
    val logSearchQuery: StateFlow<String> = _logSearchQuery
    val logSearchResults: StateFlow<List<BlockedCall>> =
        _logSearchQuery
            .debounce(300)
            .flatMapLatest { query ->
                if (query.length >= 2) repo.searchLog(query) else flowOf(emptyList())
            }.screenState(scope, emptyList())

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setLogSearchQuery(query: String) {
        _logSearchQuery.value = query
    }

    private val _selectedNumber = MutableStateFlow<String?>(null)
    val selectedNumber: StateFlow<String?> = _selectedNumber

    /** A text sender that's a name or an address has no page: its digits would open someone else's. */
    fun openNumberDetail(number: String) {
        _selectedNumber.value = repo.senderPhoneNumber(number).ifBlank { null }
    }

    fun closeNumberDetail() {
        _selectedNumber.value = null
    }

    private val _lookupOutcome = MutableStateFlow<MainViewModel.LookupOutcome?>(null)
    val lookupOutcome: StateFlow<MainViewModel.LookupOutcome?> = _lookupOutcome

    fun clearLookupOutcome() {
        _lookupOutcome.value = null
    }

    private val _lookupNumberFieldRequested = MutableStateFlow(false)
    val lookupNumberFieldRequested: StateFlow<Boolean> = _lookupNumberFieldRequested

    fun requestLookupNumberField() {
        _lookupOutcome.value = null
        _lookupNumberFieldRequested.value = true
    }

    fun consumeLookupNumberFieldRequest() {
        _lookupNumberFieldRequested.value = false
    }

    /** The text in Lookup's message field. Kept in memory only, since it can be someone's private message. */
    var pastedMessage by mutableStateOf("")

    private val _sharedMessageWaiting = MutableStateFlow(false)

    /** True from when a text is shared to CallShield until Lookup has started checking it. */
    val sharedMessageWaiting: StateFlow<Boolean> = _sharedMessageWaiting

    fun openSharedMessage(text: String) {
        // An open number detail replaces the tabs, which would hide Lookup.
        _selectedNumber.value = null
        pastedMessage = text
        _sharedMessageWaiting.value = true
    }

    fun consumeSharedMessage() {
        _sharedMessageWaiting.value = false
    }

    /** The settings a pasted text is checked with, read when the check starts: a screen's copies begin on defaults. */
    suspend fun messageCheckSettings() =
        MessageCheckSettings(
            aggressive = repo.aggressiveModeEnabled.first(),
            remoteLookup = repo.remoteUrlLookupEnabled.first() && !repo.strictOfflineEnabled.first(),
            stripQuery = repo.urlStripQueryEnabled.first(),
        )

    fun recordLookupOutcome(
        number: String,
        result: SpamCheckResult,
        trace: PipelineTrace?,
    ) {
        _lookupOutcome.value = MainViewModel.LookupOutcome(number, result, trace)
    }

    suspend fun recheckLookupOutcome() {
        val shown = _lookupOutcome.value ?: return
        val result = withContext(Dispatchers.IO) { repo.isSpam(shown.number, realtimeCall = false) }
        val trace = withContext(Dispatchers.IO) { repo.traceRules(shown.number) }
        _lookupOutcome.compareAndSet(shown, MainViewModel.LookupOutcome(shown.number, result, trace))
    }
}
