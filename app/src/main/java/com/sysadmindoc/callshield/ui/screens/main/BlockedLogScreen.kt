package com.sysadmindoc.callshield.ui.screens.main

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallerCountry
import com.sysadmindoc.callshield.data.LOG_SEARCH_LIMIT
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.PhoneSubscriptionHelper
import com.sysadmindoc.callshield.data.SmsBodyRedactor
import com.sysadmindoc.callshield.data.abroadFromEvery
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.BlockReasonGroup
import com.sysadmindoc.callshield.domain.model.LogFilter
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.ui.BlockButtons
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.NumberSelectionBar
import com.sysadmindoc.callshield.ui.SecureWindow
import com.sysadmindoc.callshield.ui.SelectableRow
import com.sysadmindoc.callshield.ui.SelectionAction
import com.sysadmindoc.callshield.ui.ShowBlockButtonsIcon
import com.sysadmindoc.callshield.ui.SimBadge
import com.sysadmindoc.callshield.ui.TemporaryDecisionDuration
import com.sysadmindoc.callshield.ui.TemporaryDecisionMenu
import com.sysadmindoc.callshield.ui.accessibleSwipeActions
import com.sysadmindoc.callshield.ui.applySelectionAction
import com.sysadmindoc.callshield.ui.applyTemporaryDecision
import com.sysadmindoc.callshield.ui.blockReasonAccessibilityLabelRes
import com.sysadmindoc.callshield.ui.blockReasonGroupLabelRes
import com.sysadmindoc.callshield.ui.expandableStateSemantics
import com.sysadmindoc.callshield.ui.firstPageFailed
import com.sysadmindoc.callshield.ui.friendlyMatchReasonLabel
import com.sysadmindoc.callshield.ui.isStaleFor
import com.sysadmindoc.callshield.ui.rememberBlockButtons
import com.sysadmindoc.callshield.ui.rememberBlockGuard
import com.sysadmindoc.callshield.ui.rememberHomeRegion
import com.sysadmindoc.callshield.ui.rememberHomeRegions
import com.sysadmindoc.callshield.ui.rememberNumberPlaceLine
import com.sysadmindoc.callshield.ui.rememberReportsToOperator
import com.sysadmindoc.callshield.ui.rememberTemporaryDecisionDurations
import com.sysadmindoc.callshield.ui.singleChoiceChip
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.copyToClipboard
import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.launchViewUrlSafely
import com.sysadmindoc.callshield.util.localizedDateTimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BlockedLogScreen(
    viewModel: MainViewModel,
    compactHeader: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    NotificationHelper.cancelAllBlockedNotifications(context.applicationContext)
                    viewModel.fillCallSims()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val showSims by produceState(false, context) {
        value = withContext(Dispatchers.IO) { PhoneSubscriptionHelper.multiSimBadges(context).isNotEmpty() }
    }
    val resources = LocalResources.current
    val dateFormat = remember(context) { localizedDateTimeFormat(context) }
    val logCount by viewModel.logCount.collectAsStateWithLifecycle()
    val privateNames by viewModel.privateNames.collectAsStateWithLifecycle()
    val hidesBlockButtons by viewModel.hidesBlockButtons.collectAsStateWithLifecycle()
    val blockButtons = rememberBlockButtons(hidesBlockButtons)
    val blockGuard = rememberBlockGuard(viewModel)
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    val availableReasonCodes by viewModel.logReasonCodes.collectAsStateWithLifecycle()
    var filterMode by rememberSaveable { mutableIntStateOf(0) }
    var selectedReasonCodeWire by rememberSaveable { mutableStateOf("") }
    // A Statistics row opens the log at one group of reasons, from its start of day.
    var selectedGroupKey by rememberSaveable { mutableStateOf("") }
    var groupSince by rememberSaveable { mutableLongStateOf(0L) }
    var showReasonMenu by rememberSaveable { mutableStateOf(false) }
    var grouped by rememberSaveable { mutableStateOf(false) }
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val allowReason = stringResource(R.string.blocked_log_temporary_allow_reason)
    val blockReason = stringResource(R.string.blocked_log_temporary_block_reason)
    val logClearedMessage = stringResource(R.string.blocked_log_log_cleared)
    val undoLabel = stringResource(R.string.blocked_log_undo)
    val blockedFromLog = stringResource(R.string.desc_blocked_from_log)
    val logSearchQuery by viewModel.logSearchQuery.collectAsStateWithLifecycle()
    val logSearchResults by viewModel.logSearchResults.collectAsStateWithLifecycle()
    val isSearching = logSearchQuery.length >= 2

    // Picked by number, so every row of a picked number shows as picked. A new
    // filter, grouping or search starts over.
    var selectedNumbers by rememberSaveable(filterMode, selectedReasonCodeWire, selectedGroupKey, grouped, logSearchQuery) {
        mutableStateOf(emptySet<String>())
    }
    val selecting = selectedNumbers.isNotEmpty()
    BackHandler(enabled = selecting) { selectedNumbers = emptySet() }

    fun togglePicked(number: String) {
        selectedNumbers = if (number in selectedNumbers) selectedNumbers - number else selectedNumbers + number
    }

    fun applyToPicked(action: SelectionAction) {
        val numbers = selectedNumbers.toList()
        val apply = {
            selectedNumbers = emptySet()
            hapticConfirm(context)
            scope.launch { applySelectionAction(viewModel, snackbarHost, resources, action, numbers, blockedFromLog) }
            Unit
        }
        // Report blocks too.
        if (action == SelectionAction.NOT_SPAM) apply() else blockGuard(numbers, apply)
    }

    fun temporaryDecision(
        number: String,
        allow: Boolean,
        duration: TemporaryDecisionDuration,
    ) {
        val apply = {
            hapticConfirm(context)
            scope.launch {
                applyTemporaryDecision(viewModel, snackbarHost, resources, number, allow, duration, if (allow) allowReason else blockReason)
            }
            Unit
        }
        if (allow) apply() else blockGuard(listOf(number), apply)
    }

    // No confirmation: the log clears at once and its rows wait in memory
    // until the snackbar goes, so Undo puts every one back.
    fun clearLog() {
        hapticConfirm(context)
        selectedNumbers = emptySet()
        scope.launch {
            val cleared = viewModel.clearLogUndoable().getOrNull() ?: return@launch
            // A second tap finds nothing to clear; the first snackbar keeps the rows.
            if (cleared.isEmpty()) return@launch
            snackbarHost.currentSnackbarData?.dismiss()
            val choice = snackbarHost.showSnackbar(logClearedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
            if (choice == SnackbarResult.ActionPerformed) viewModel.undoClearLog(cleared)
        }
    }
    val selectedReasonCode = BlockReasonCode.fromStored(selectedReasonCodeWire).takeIf { selectedReasonCodeWire.isNotBlank() }
    val selectedGroup = BlockReasonGroup.fromKey(selectedGroupKey)
    val mediaFilter =
        when (filterMode) {
            1 -> 1
            2 -> 0
            else -> null
        }
    val logFilter =
        LogFilter(
            isCall = mediaFilter,
            reasonCodes =
                selectedGroup?.codes?.map { it.wireValue }?.sorted()
                    ?: selectedReasonCode?.let { listOf(it.wireValue) },
            since = if (selectedGroup != null) groupSince else 0L,
        )
    // One pager per list in the view model follows these chips. The tab's
    // saved state and the view model live alike, so they only differ after
    // process death, when this sets the filter before the lists first load.
    SideEffect { viewModel.setLogFilter(logFilter) }
    val drillDown by viewModel.logDrillDown.collectAsStateWithLifecycle()
    LaunchedEffect(drillDown?.id) {
        val request = drillDown ?: return@LaunchedEffect
        filterMode = 0
        selectedReasonCodeWire = ""
        selectedGroupKey = request.group.key
        groupSince = request.since
        viewModel.setLogSearchQuery("")
        viewModel.consumeLogDrillDown(request)
    }
    val pagedCalls = viewModel.blockedCalls.collectAsLazyPagingItems()
    val groupedCalls = viewModel.groupedBlockedCalls.collectAsLazyPagingItems()
    // A new filter starts at the top of its list.
    val listState = rememberSaveable(filterMode, selectedReasonCodeWire, selectedGroupKey, saver = LazyListState.Saver) { LazyListState() }
    val groupedListState =
        rememberSaveable(filterMode, selectedReasonCodeWire, selectedGroupKey, saver = LazyListState.Saver) { LazyListState() }
    val activeItemCount = if (grouped) groupedCalls.itemCount else pagedCalls.itemCount
    val activeRefreshState = if (grouped) groupedCalls.loadState.refresh else pagedCalls.loadState.refresh
    // Right after a chip changes, the rows on screen are still the last filter's.
    val stale = if (grouped) groupedCalls.isStaleFor(logFilter) else pagedCalls.isStaleFor(logFilter)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        bottomBar = {
            if (selecting) {
                NumberSelectionBar(
                    count = selectedNumbers.size,
                    onCancel = { selectedNumbers = emptySet() },
                    onAction = ::applyToPicked,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    blockButtons = blockButtons,
                    online = !strictOffline || rememberReportsToOperator(),
                )
            }
        },
        containerColor = Black,
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.blocked_log_heading),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = CatText,
                )
                if (!compactHeader) {
                    Text(
                        stringResource(R.string.blocked_log_intro),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
            }
            // Filter chips
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Chips that don't fit in large text go to a second line, and the two buttons stay on screen.
                FlowRow(modifier = Modifier.weight(1f).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = filterMode == 0,
                        onClick = { filterMode = 0 },
                        label = { Text(stringResource(R.string.blocked_log_filter_all, logCount ?: 0)) },
                        modifier = Modifier.singleChoiceChip(),
                        shape = RoundedCornerShape(8.dp),
                        colors =
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SurfaceBright,
                                selectedLabelColor = CatGreen,
                                containerColor = Color.Transparent,
                                labelColor = CatSubtext,
                            ),
                        border = null,
                    )
                    FilterChip(
                        selected = filterMode == 1,
                        onClick = { filterMode = 1 },
                        label = { Text(stringResource(R.string.blocked_log_filter_calls)) },
                        modifier = Modifier.singleChoiceChip(),
                        shape = RoundedCornerShape(8.dp),
                        colors =
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SurfaceBright,
                                selectedLabelColor = CatGreen,
                                containerColor = Color.Transparent,
                                labelColor = CatSubtext,
                            ),
                        border = null,
                    )
                    FilterChip(
                        selected = filterMode == 2,
                        onClick = { filterMode = 2 },
                        label = { Text(stringResource(R.string.blocked_log_filter_sms)) },
                        modifier = Modifier.singleChoiceChip(),
                        shape = RoundedCornerShape(8.dp),
                        colors =
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SurfaceBright,
                                selectedLabelColor = CatGreen,
                                containerColor = Color.Transparent,
                                labelColor = CatSubtext,
                            ),
                        border = null,
                    )
                }
                IconButton(onClick = { grouped = !grouped }) {
                    Icon(
                        if (grouped) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GroupWork,
                        contentDescription = stringResource(if (grouped) R.string.cd_ungroup else R.string.cd_group),
                        tint = if (grouped) CatYellow else CatOverlay,
                    )
                }
                if ((logCount ?: 0) > 0) {
                    IconButton(onClick = ::clearLog) {
                        Icon(Icons.Default.DeleteSweep, stringResource(R.string.cd_clear_log), tint = CatRed)
                    }
                }
            }

            if (availableReasonCodes.isNotEmpty() || selectedGroup != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box {
                        FilterChip(
                            selected = selectedReasonCode != null || selectedGroup != null,
                            onClick = { showReasonMenu = true },
                            label = {
                                Text(
                                    when {
                                        selectedGroup != null -> {
                                            stringResource(
                                                R.string.blocked_log_filter_group,
                                                stringResource(blockReasonGroupLabelRes(selectedGroup)),
                                            )
                                        }

                                        selectedReasonCode != null -> {
                                            friendlyMatchReasonLabel(selectedReasonCode.wireValue)
                                        }

                                        else -> {
                                            stringResource(R.string.blocked_log_filter_reason)
                                        }
                                    },
                                )
                            },
                            // It opens the reason menu, so it reads as a drop-down, not a check box.
                            modifier = Modifier.semantics { role = Role.DropdownList },
                            shape = RoundedCornerShape(8.dp),
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = SurfaceBright,
                                    selectedLabelColor = CatGreen,
                                    containerColor = Color.Transparent,
                                    labelColor = CatSubtext,
                                ),
                            border = null,
                        )
                        DropdownMenu(
                            expanded = showReasonMenu,
                            onDismissRequest = { showReasonMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.blocked_log_filter_all_reasons)) },
                                onClick = {
                                    selectedReasonCodeWire = ""
                                    selectedGroupKey = ""
                                    showReasonMenu = false
                                },
                            )
                            availableReasonCodes.forEach { reasonCode ->
                                DropdownMenuItem(
                                    text = { Text(friendlyMatchReasonLabel(reasonCode.wireValue)) },
                                    onClick = {
                                        selectedReasonCodeWire = reasonCode.wireValue
                                        selectedGroupKey = ""
                                        showReasonMenu = false
                                    },
                                )
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = logSearchQuery,
                onValueChange = viewModel::setLogSearchQuery,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                placeholder = { Text(stringResource(R.string.blocked_log_search_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CatOverlay) },
                trailingIcon =
                    if (logSearchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { viewModel.setLogSearchQuery("") }) {
                                Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.cd_close_search), tint = CatOverlay)
                            }
                        }
                    } else {
                        null
                    },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedTextColor = CatText,
                        unfocusedTextColor = CatText,
                        cursorColor = CatGreen,
                        focusedBorderColor = CatGreen,
                        unfocusedBorderColor = CatMuted.copy(alpha = 0.3f),
                    ),
            )

            if (isSearching) {
                if (logSearchResults.isEmpty()) {
                    BlockedLogEmptyState(
                        compact = compactHeader,
                        title = stringResource(R.string.blocked_log_search_empty),
                        subtitle = stringResource(R.string.blocked_log_search_empty_body),
                        accentColor = CatPeach,
                    )
                } else {
                    LogSearchResultsList(
                        results = logSearchResults,
                        viewModel = viewModel,
                        onTemporaryDecision = ::temporaryDecision,
                        selecting = selecting,
                        selectedNumbers = selectedNumbers,
                        onSelect = ::togglePicked,
                        blockButtons = blockButtons,
                        showSims = showSims,
                    )
                }
            } else if (firstPageFailed(activeRefreshState, stale, activeItemCount)) {
                BlockedLogEmptyState(
                    compact = compactHeader,
                    title = stringResource(R.string.blocked_log_empty_filter_title),
                    subtitle = stringResource(R.string.blocked_log_empty_filter_body),
                    accentColor = CatRed,
                    actionLabel = stringResource(R.string.blocked_log_show_all),
                    onAction = {
                        filterMode = 0
                        selectedReasonCodeWire = ""
                        selectedGroupKey = ""
                        if (grouped) groupedCalls.retry() else pagedCalls.retry()
                    },
                )
            } else if (stale || ((activeRefreshState is LoadState.Loading || logCount == null) && activeItemCount == 0)) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CatGreen)
                }
            } else if (activeItemCount == 0) {
                BlockedLogEmptyState(
                    compact = compactHeader,
                    title =
                        if (logCount == 0) {
                            stringResource(R.string.blocked_log_empty_all_title)
                        } else {
                            stringResource(R.string.blocked_log_empty_filter_title)
                        },
                    subtitle =
                        if (logCount == 0) {
                            stringResource(R.string.blocked_log_empty_all_body)
                        } else {
                            stringResource(R.string.blocked_log_empty_filter_body)
                        },
                    accentColor = if (logCount == 0) CatGreen else CatPeach,
                    actionLabel = if (logCount == 0) null else stringResource(R.string.blocked_log_show_all),
                    onAction =
                        if (logCount == 0) {
                            null
                        } else {
                            {
                                filterMode = 0
                                selectedReasonCodeWire = ""
                                selectedGroupKey = ""
                            }
                        },
                )
            } else if (grouped) {
                // Grouped view
                LazyColumn(
                    state = groupedListState,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        count = groupedCalls.itemCount,
                        key = groupedCalls.itemKey { it.item.call.number },
                    ) { index ->
                        val group = groupedCalls[index]?.item ?: return@items
                        val call = group.call
                        SelectableRow(
                            label = PhoneFormatter.formatIsolated(call.number),
                            selecting = selecting,
                            selected = call.number in selectedNumbers,
                            onSelect = { togglePicked(call.number) },
                            longPressSelects = false,
                        ) {
                            GroupedCallItem(
                                call = call,
                                count = group.occurrences,
                                callerName = privateNames[call.number],
                                onTap = { viewModel.openNumberDetail(call.number) },
                                onBlock = { blockGuard(listOf(call.number)) { viewModel.blockNumber(call.number) } },
                                onSelect = { togglePicked(call.number) },
                                blockButtons = blockButtons,
                            )
                        }
                    }
                }
            } else {
                // Swipe-to-dismiss list
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        count = pagedCalls.itemCount,
                        key = pagedCalls.itemKey { it.item.id },
                    ) { index ->
                        val call = pagedCalls[index]?.item ?: return@items
                        // rememberSaveable (keyed by the item's stable id via the
                        // LazyColumn saveable registry) keeps the entrance animation
                        // from replaying every time a row scrolls off-screen and back.
                        var visible by rememberSaveable(call.id) { mutableStateOf(false) }
                        val deletedMessage = stringResource(R.string.blocked_log_deleted)
                        val undoLabel = stringResource(R.string.blocked_log_undo)
                        val blockedFromSwipeDescription = stringResource(R.string.desc_blocked_from_log_swipe)
                        val blockFailedMessage = stringResource(R.string.lookup_block_failed)
                        val blockedMessage =
                            stringResource(
                                R.string.blocked_log_number_blocked,
                                PhoneFormatter.formatIsolated(call.number),
                            )
                        val deleteActionLabel = stringResource(R.string.blocked_log_action_delete)
                        val blockActionLabel = stringResource(R.string.blocked_log_action_block)
                        LaunchedEffect(call.id) {
                            kotlinx.coroutines.delay(index.toLong().coerceAtMost(15) * 30)
                            visible = true
                        }
                        AnimatedVisibility(visible = visible, enter = slideInVertically { 40 } + fadeIn()) {
                            val dismissState = rememberSwipeToDismissBoxState()
                            var actionHandled by remember(call.id) { mutableStateOf(false) }

                            fun deleteEntryWithUndo() {
                                viewModel.deleteLogEntry(call)
                                hapticTick(context)
                                scope.launch {
                                    val result =
                                        snackbarHost.showSnackbar(
                                            message = deletedMessage,
                                            actionLabel = undoLabel,
                                            duration = SnackbarDuration.Short,
                                        )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        viewModel.restoreLogEntry(call)
                                    }
                                }
                            }

                            fun blockEntry() {
                                scope.launch {
                                    val block = viewModel.blockNumberUndoable(call.number, "spam", blockedFromSwipeDescription)
                                    val undo = block.getOrNull()
                                    if (block.isFailure) {
                                        snackbarHost.showSnackbar(blockFailedMessage)
                                        return@launch
                                    }
                                    if (undo == null) return@launch
                                    hapticConfirm(context)
                                    // Offer Undo for assistive actions as well as the gesture.
                                    val result =
                                        snackbarHost.showSnackbar(
                                            message = blockedMessage,
                                            actionLabel = undoLabel,
                                            duration = SnackbarDuration.Short,
                                        )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        viewModel.undoBlock(undo)
                                    }
                                }
                            }

                            fun blockEntryWithUndo() = blockGuard(listOf(call.number), ::blockEntry)

                            // With Senior care hiding Block, neither TalkBack nor a swipe offers it.
                            val swipeActions =
                                listOfNotNull(
                                    CustomAccessibilityAction(deleteActionLabel) {
                                        deleteEntryWithUndo()
                                        true
                                    },
                                    if (blockButtons.visible) {
                                        CustomAccessibilityAction(blockActionLabel) {
                                            blockEntryWithUndo()
                                            true
                                        }
                                    } else {
                                        null
                                    },
                                )
                            LaunchedEffect(dismissState.currentValue) {
                                when (dismissState.currentValue) {
                                    SwipeToDismissBoxValue.EndToStart -> {
                                        if (actionHandled) return@LaunchedEffect
                                        actionHandled = true
                                        // Clear the dismissed value before the row
                                        // leaves the list. The state is saveable and
                                        // keyed by call.id, so Undo — which re-inserts
                                        // the same id — would otherwise restore an
                                        // already-dismissed state and delete the entry
                                        // again. snapTo (not reset) because disposal
                                        // cancels an in-flight animation.
                                        dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                                        deleteEntryWithUndo()
                                    }

                                    SwipeToDismissBoxValue.StartToEnd -> {
                                        if (actionHandled) return@LaunchedEffect
                                        actionHandled = true
                                        // Offer Undo — a permanent block is the more consequential
                                        // swipe and one accidental right-swipe otherwise sticks.
                                        blockEntryWithUndo()
                                        dismissState.reset()
                                    }

                                    SwipeToDismissBoxValue.Settled -> {
                                        actionHandled = false
                                    }
                                }
                            }
                            SelectableRow(
                                label = PhoneFormatter.formatIsolated(call.number),
                                selecting = selecting,
                                selected = call.number in selectedNumbers,
                                onSelect = { togglePicked(call.number) },
                                longPressSelects = false,
                            ) {
                                SwipeToDismissBox(
                                    state = dismissState,
                                    modifier = Modifier.accessibleSwipeActions(swipeActions),
                                    enableDismissFromStartToEnd = blockButtons.visible,
                                    backgroundContent = {
                                        val direction = dismissState.dismissDirection
                                        val color =
                                            when (direction) {
                                                SwipeToDismissBoxValue.StartToEnd -> CatYellow.copy(alpha = 0.3f)
                                                SwipeToDismissBoxValue.EndToStart -> CatRed.copy(alpha = 0.3f)
                                                else -> SurfaceBright
                                            }
                                        val icon =
                                            when (direction) {
                                                SwipeToDismissBoxValue.StartToEnd -> Icons.Default.Block
                                                SwipeToDismissBoxValue.EndToStart -> Icons.Default.Delete
                                                else -> Icons.Default.Block
                                            }
                                        val align =
                                            when (direction) {
                                                SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
                                                else -> Alignment.CenterEnd
                                            }
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxSize()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(color)
                                                    .padding(horizontal = 20.dp),
                                            contentAlignment = align,
                                        ) {
                                            Icon(icon, null, tint = CatText)
                                        }
                                    },
                                ) {
                                    BlockedCallItem(
                                        call = call,
                                        callerName = privateNames[call.number],
                                        onTap = { viewModel.openNumberDetail(call.number) },
                                        onTemporaryAllow = { temporaryDecision(call.number, allow = true, duration = it) },
                                        onTemporaryBlock = { temporaryDecision(call.number, allow = false, duration = it) },
                                        onSelect = { togglePicked(call.number) },
                                        blockButtons = blockButtons,
                                        online = !strictOffline,
                                        showSim = showSims,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockedLogEmptyState(
    title: String,
    subtitle: String,
    accentColor: Color,
    compact: Boolean,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    FramedEmptyState(
        title = title,
        subtitle = subtitle,
        icon = Icons.Default.CheckCircle,
        accentColor = accentColor,
        iconDescription = stringResource(R.string.cd_no_items),
        compact = compact,
        action =
            if (actionLabel != null && onAction != null) {
                { PremiumCompactButton(label = actionLabel, icon = Icons.Default.Refresh, color = accentColor, onClick = onAction) }
            } else {
                null
            },
    )
}

@Suppress("FunctionNaming", "LongMethod", "ktlint:standard:function-naming")
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun BlockedCallItem(
    call: BlockedCall,
    callerName: String? = null,
    onTap: () -> Unit,
    onTemporaryAllow: (TemporaryDecisionDuration) -> Unit,
    onTemporaryBlock: (TemporaryDecisionDuration) -> Unit,
    onSelect: () -> Unit,
    blockButtons: BlockButtons = BlockButtons.Shown,
    // False in strict offline mode, which hides the web search (#62).
    online: Boolean = true,
    // Only a phone with more than one SIM needs to say which one rang.
    showSim: Boolean = false,
) {
    val context = LocalContext.current
    val dateFormat = remember(context) { localizedDateTimeFormat(context, withSeconds = true) }
    val homeRegion = rememberHomeRegion()
    val location = rememberCallerPlace(call.number, homeRegion, call.isCall)
    var expanded by rememberSaveable(call.id) { mutableStateOf(false) }
    val temporaryDurations = rememberTemporaryDecisionDurations()
    val copiedShortMessage = stringResource(R.string.blocked_log_copied_short)
    val clipLabelPhone = stringResource(R.string.clip_label_phone)
    val expandedStateDescription = stringResource(R.string.accessibility_state_expanded)
    val collapsedStateDescription = stringResource(R.string.accessibility_state_collapsed)

    // A long press picks the call; Copy waits in the row's actions.
    PremiumCard(
        cornerRadius = 12.dp,
        onClick = onTap,
        onLongClick = onSelect,
        onLongClickLabel = stringResource(R.string.blocklist_select_action),
    ) {
        Column {
            val eventColor =
                if (call.wasBlocked) {
                    if (call.isCall) CatRed else CatMauve
                } else {
                    CatGreen
                }
            Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier =
                        Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(ShapeMd))
                            .background(eventColor.copy(alpha = 0.12f))
                            .border(1.dp, eventColor.copy(alpha = 0.25f), RoundedCornerShape(ShapeMd)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector =
                            if (call.isCall) {
                                if (call.wasBlocked) Icons.Default.PhoneDisabled else Icons.Default.Phone
                            } else {
                                if (call.wasBlocked) Icons.Default.SpeakerNotesOff else Icons.Default.MarkEmailRead
                            },
                        contentDescription =
                            stringResource(
                                if (call.wasBlocked) {
                                    if (call.isCall) R.string.blocked_log_blocked_call else R.string.blocked_log_blocked_sms
                                } else {
                                    R.string.blocked_log_safety_exempted
                                },
                            ),
                        tint = eventColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    CallerNameAndNumber(callerName, call.number)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(dateFormat.format(Date(call.timestamp)), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                        if (showSim && call.simLabel != null) SimBadge(call.simLabel)
                        if (location != null) Text(location, style = MaterialTheme.typography.labelSmall, color = CatOverlay)
                    }
                    if (call.reasonCode != BlockReasonCode.UNKNOWN) {
                        val reasonSource =
                            if (call.reasonCode == BlockReasonCode.CATEGORY_POLICY) call.matchReason else call.reasonCode.wireValue
                        val categoryPolicy =
                            remember(call.reasonCode, call.matchReason) {
                                com.sysadmindoc.callshield.data.CategoryCallPolicy
                                    .parseMatchSource(reasonSource)
                            }
                        val reasonText =
                            if (categoryPolicy == null) {
                                friendlyMatchReasonLabel(call.reasonCode.wireValue)
                            } else {
                                stringResource(
                                    R.string.detail_category_action_source,
                                    stringResource(categoryPolicy.category.stringResId),
                                    stringResource(categoryPolicy.action.labelResId),
                                )
                            }
                        val confidenceText =
                            if (call.confidence < 100) {
                                stringResource(R.string.confidence_suffix, call.confidence)
                            } else {
                                ""
                            }
                        // Feature A: prepend the resolved CallCategory label.
                        // Falls back silently to just the raw reason if the
                        // resolver lands on Unknown — no noise, no mislabels.
                        val category =
                            remember(call.reasonCode, reasonSource, call.type, call.confidence) {
                                com.sysadmindoc.callshield.data.CallCategoryResolver.resolveFromLog(
                                    matchReason = reasonSource,
                                    type = call.type,
                                    description = "",
                                    confidence = call.confidence,
                                )
                            }
                        val label =
                            if (category != com.sysadmindoc.callshield.data.CallCategory.Unknown) {
                                "${category.emoji} ${stringResource(category.stringResId)} · $reasonText$confidenceText"
                            } else {
                                "$reasonText$confidenceText"
                            }
                        val accessibilityReason = stringResource(blockReasonAccessibilityLabelRes(call.reasonCode, call.isCall))
                        Text(
                            label,
                            modifier =
                                Modifier.semantics {
                                    contentDescription = accessibilityReason
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = CatPeach,
                        )
                    }
                    val redactedSmsBody =
                        remember(call.smsBody) {
                            SmsBodyRedactor.redactForPreview(call.smsBody)
                        }
                    if (redactedSmsBody != null) {
                        Text(
                            redactedSmsBody,
                            style = MaterialTheme.typography.bodySmall,
                            color = CatSubtext,
                            maxLines = 2,
                        )
                    }
                    call.pipelineDiagnostic?.takeIf(String::isNotBlank)?.let { diagnostic ->
                        Text(
                            stringResource(R.string.blocked_log_pipeline_diagnostic, diagnostic),
                            style = MaterialTheme.typography.labelSmall,
                            color = CatRed,
                        )
                    }
                }
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier =
                        Modifier.expandableStateSemantics(
                            expanded = expanded,
                            expandedStateDescription = expandedStateDescription,
                            collapsedStateDescription = collapsedStateDescription,
                            onExpandedChange = { expanded = it },
                        ),
                ) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription =
                            stringResource(
                                if (expanded) R.string.cd_collapse else R.string.cd_expand,
                            ),
                        tint = CatOverlay,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Expandable action buttons
            AnimatedVisibility(visible = expanded) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val digits = filterAsciiDigits(call.number)
                    // Search Google
                    if (online) {
                        SmallActionButton(Icons.Default.Search, stringResource(R.string.blocked_log_google), CatBlue) {
                            val url = "https://www.google.com/search?q=${Uri.encode("$digits phone number spam")}"
                            context.launchViewUrlSafely(url)
                        }
                    }
                    // Check databases (open number detail)
                    SmallActionButton(Icons.Default.Storage, stringResource(R.string.blocked_log_databases), CatGreen) { onTap() }
                    // Copy
                    SmallActionButton(Icons.Default.ContentCopy, stringResource(R.string.blocked_log_copy), CatSubtext) {
                        context.copyToClipboard(clipLabelPhone, call.number, copiedShortMessage)
                    }
                    // Detail
                    SmallActionButton(Icons.Default.Info, stringResource(R.string.blocked_log_detail), CatMauve) { onTap() }
                    TemporaryDecisionMenu(
                        label = stringResource(R.string.temporary_decision_allow),
                        icon = Icons.Default.CheckCircle,
                        color = CatGreen,
                        durations = temporaryDurations,
                        onSelect = onTemporaryAllow,
                    )
                    if (blockButtons.visible) {
                        TemporaryDecisionMenu(
                            label = stringResource(R.string.temporary_decision_block),
                            icon = Icons.Default.Block,
                            color = CatYellow,
                            durations = temporaryDurations,
                            onSelect = onTemporaryBlock,
                        )
                    } else {
                        SmallActionButton(Icons.Default.Visibility, stringResource(R.string.show_block_buttons), CatYellow) {
                            blockButtons.reveal()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SmallActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    PremiumCompactButton(label = label, icon = icon, color = color, onClick = onClick)
}

/** The repeat badge's tint. Its count is drawn in the same accent, which at 15% fell to 4.30:1 in Light. */
internal const val REPEAT_BADGE_TINT = 0.10f

/**
 * Where [number] is from: "International call from Jamaica" (or "text"
 * when it isn't [isCall]) when that's another country than the SIM's, else
 * the number's place and original carrier, or null.
 */
@Composable
private fun rememberCallerPlace(
    number: String,
    homeRegion: String?,
    isCall: Boolean,
): String? {
    val homes = rememberHomeRegions()
    val abroad = remember(number, homes) { abroadFromEvery(homes) { CallerCountry.abroad(number, it) } }
    val location = rememberNumberPlaceLine(number, homeRegion)
    val label = if (isCall) R.string.caller_abroad else R.string.caller_abroad_text
    return abroad?.let { stringResource(label, CallerCountry.displayName(it)) } ?: location
}

@Suppress("LongMethod")
@Composable
fun GroupedCallItem(
    call: BlockedCall,
    callerName: String? = null,
    count: Int,
    onTap: () -> Unit,
    onBlock: () -> Unit,
    onSelect: (() -> Unit)? = null,
    blockButtons: BlockButtons = BlockButtons.Shown,
) {
    val homeRegion = rememberHomeRegion()
    val location = rememberCallerPlace(call.number, homeRegion, call.isCall)

    val accentColor =
        if (count >= 5) {
            CatRed
        } else if (count >= 3) {
            CatPeach
        } else {
            CatYellow
        }

    PremiumCard(
        cornerRadius = 12.dp,
        accentColor = if (count >= 5) CatRed.copy(alpha = 0.5f) else null,
        onClick = onTap,
        onLongClick = onSelect,
        onLongClickLabel = stringResource(R.string.blocklist_select_action),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        // Drawing doesn't mirror on its own, and the padding below does.
                        val stripWidth = 3.dp.toPx()
                        val stripStart = if (layoutDirection == LayoutDirection.Rtl) size.width - stripWidth else 0f
                        drawRect(
                            color = accentColor.copy(alpha = 0.5f),
                            topLeft = Offset(stripStart, 0f),
                            size = Size(stripWidth, size.height),
                        )
                    }.padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Count badge — color intensity scales with repeat count. Square-ish
            // rounded backdrop (10.dp) deliberately avoids a pill/full-circle
            // shape for text-bearing badges.
            val badgeShape = RoundedCornerShape(10.dp)
            Box(
                modifier =
                    Modifier
                        .size(40.dp)
                        .clip(badgeShape)
                        .background(accentColor.copy(alpha = REPEAT_BADGE_TINT))
                        .border(BorderStroke(1.dp, accentColor.copy(alpha = 0.3f)), badgeShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("${count}x", color = accentColor, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                CallerNameAndNumber(callerName, call.number)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (location != null) Text(location, style = MaterialTheme.typography.bodySmall, color = CatOverlay)
                    Text(
                        stringResource(if (call.isCall) R.string.blocked_log_call else R.string.blocked_log_sms),
                        style = MaterialTheme.typography.labelSmall,
                        color = CatSubtext,
                    )
                }
                if (call.reasonCode != BlockReasonCode.UNKNOWN) {
                    val accessibilityReason = stringResource(blockReasonAccessibilityLabelRes(call.reasonCode, call.isCall))
                    Text(
                        friendlyMatchReasonLabel(call.reasonCode.wireValue),
                        modifier =
                            Modifier.semantics {
                                contentDescription = accessibilityReason
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = CatPeach,
                    )
                }
            }
            if (blockButtons.visible) {
                IconButton(onClick = onBlock) {
                    Icon(Icons.Default.Block, stringResource(R.string.cd_block), tint = CatYellow)
                }
            } else {
                ShowBlockButtonsIcon(blockButtons, CatYellow)
            }
        }
    }
}

@Composable
private fun LogSearchResultsList(
    results: List<BlockedCall>,
    viewModel: MainViewModel,
    onTemporaryDecision: (number: String, allow: Boolean, duration: TemporaryDecisionDuration) -> Unit,
    selecting: Boolean,
    selectedNumbers: Set<String>,
    onSelect: (number: String) -> Unit,
    blockButtons: BlockButtons,
    showSims: Boolean,
) {
    val privateNames by viewModel.privateNames.collectAsStateWithLifecycle()
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (results.size > LOG_SEARCH_LIMIT) {
            item(key = "cut-off") {
                Text(
                    stringResource(R.string.blocked_log_search_cut_off, LOG_SEARCH_LIMIT),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
        }
        items(results.take(LOG_SEARCH_LIMIT), key = { it.id }) { call ->
            SelectableRow(
                label = PhoneFormatter.formatIsolated(call.number),
                selecting = selecting,
                selected = call.number in selectedNumbers,
                onSelect = { onSelect(call.number) },
                longPressSelects = false,
            ) {
                BlockedCallItem(
                    call = call,
                    callerName = privateNames[call.number],
                    onTap = { viewModel.openNumberDetail(call.number) },
                    onTemporaryAllow = { onTemporaryDecision(call.number, true, it) },
                    onTemporaryBlock = { onTemporaryDecision(call.number, false, it) },
                    onSelect = { onSelect(call.number) },
                    blockButtons = blockButtons,
                    online = !strictOffline,
                    showSim = showSims,
                )
            }
        }
    }
}

/** A log row's caller: the private name the user gave the number above it, or the number alone. */
@Composable
private fun CallerNameAndNumber(
    callerName: String?,
    number: String,
) {
    if (callerName.isNullOrBlank()) {
        Text(PhoneFormatter.formatIsolated(number), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
    } else {
        SecureWindow()
        Text(callerName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = CatGreen)
        Text(PhoneFormatter.formatIsolated(number), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
    }
}
