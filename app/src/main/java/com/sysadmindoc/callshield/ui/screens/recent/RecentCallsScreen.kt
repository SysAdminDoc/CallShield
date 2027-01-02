package com.sysadmindoc.callshield.ui.screens.recent

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.PhoneMissed
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallLogSimBadges
import com.sysadmindoc.callshield.data.CallRingTimes
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.PhoneSubscriptionHelper
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.CallTimingLog
import com.sysadmindoc.callshield.ui.BlockButtons
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.MessengerCallCompactButton
import com.sysadmindoc.callshield.ui.MessengerCallOption
import com.sysadmindoc.callshield.ui.NumberSelectionBar
import com.sysadmindoc.callshield.ui.SecureWindow
import com.sysadmindoc.callshield.ui.SelectableRow
import com.sysadmindoc.callshield.ui.SelectionAction
import com.sysadmindoc.callshield.ui.SimBadge
import com.sysadmindoc.callshield.ui.TemporaryDecisionDuration
import com.sysadmindoc.callshield.ui.TemporaryDecisionMenu
import com.sysadmindoc.callshield.ui.applySelectionAction
import com.sysadmindoc.callshield.ui.applyTemporaryDecision
import com.sysadmindoc.callshield.ui.expandableStateSemantics
import com.sysadmindoc.callshield.ui.friendlyMatchReasonLabel
import com.sysadmindoc.callshield.ui.preferredFirst
import com.sysadmindoc.callshield.ui.rememberBlockButtons
import com.sysadmindoc.callshield.ui.rememberBlockGuard
import com.sysadmindoc.callshield.ui.rememberHomeRegion
import com.sysadmindoc.callshield.ui.rememberMessengerCallOptions
import com.sysadmindoc.callshield.ui.rememberNumberPlaceLine
import com.sysadmindoc.callshield.ui.rememberReportsToOperator
import com.sysadmindoc.callshield.ui.rememberTemporaryDecisionDurations
import com.sysadmindoc.callshield.ui.singleChoiceChip
import com.sysadmindoc.callshield.ui.startMessengerCall
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.copyToClipboard
import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.hasMinAsciiDigits
import com.sysadmindoc.callshield.util.launchViewUrlSafely
import com.sysadmindoc.callshield.util.localizedDateTimeFormat
import com.sysadmindoc.callshield.util.normalizePhoneNumberInput
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.*

data class RecentCall(
    val number: String,
    val type: Int, // CallLog.Calls.INCOMING_TYPE, etc.
    val date: Long,
    val duration: Int,
    /** CallShield blocked this call as spam when it came in. */
    val isSpam: Boolean = false,
    val spamReason: String = "",
    val contactName: String? = null,
    /** The reason the number is flagged now, though this call wasn't blocked. */
    val flaggedSinceReason: String? = null,
    /** The private name the user gave the number on the trusted list. */
    val privateName: String? = null,
    /** How long it rang, from the phone-state changes CallShield saw; null when it didn't see the call. */
    val ringSeconds: Int? = null,
    /** CallLog.Calls.BLOCK_REASON for a blocked call. */
    val blockReason: Int = CallLog.Calls.BLOCK_REASON_NOT_BLOCKED,
    /** CallLog.Calls.MISSED_REASON bits, or null before Android 12, which has no such column. */
    val missedReason: Long? = null,
    /** Carrier + last-4 SIM label on multi-SIM phones, or null on single-SIM / unmatched rows. */
    val simBadge: String? = null,
) {
    /** The caller hid their number, so there's nothing to call, copy, look up or block. */
    val hidden: Boolean get() = number.isBlank()

    /** The name the row shows: the contact's, then the private one (see CallerDisplayName). */
    val displayName: String? get() = CallerDisplayName.pick(contactName, privateName)
}

/** How many calls Recent reads at a time. */
internal const val RECENT_PAGE = 100

/** Which calls to read: the newest [limit], or the newest [limit] from before [olderThan]. */
data class RecentCallPage(
    val limit: Int = RECENT_PAGE,
    val olderThan: Long? = null,
)

/** A row from the phone's call log, before CallShield's verdict is added. */
internal data class CallLogEntry(
    /** Blank when the caller hid it. */
    val number: String,
    val type: Int,
    val date: Long,
    val duration: Int,
    /** Seconds it rang, matched from CallTimingLog; null when CallShield didn't see it. */
    val ringSeconds: Int? = null,
    val blockReason: Int = CallLog.Calls.BLOCK_REASON_NOT_BLOCKED,
    val missedReason: Long? = null,
    val simBadge: String? = null,
)

/**
 * Gives each call the verdict CallShield logged when it came in: a block of
 * the same number within [LOGGED_BLOCK_MATCH_MS] of the call. A call with no
 * such block whose number is flagged now keeps that reason apart, so the Spam
 * filter and count hold only calls that were spam at the time.
 */
internal suspend fun recentCallsWithVerdicts(
    repo: SpamRepository,
    entries: List<CallLogEntry>,
    contactNames: Map<String, String?> = emptyMap(),
): List<RecentCall> {
    val oldest = entries.minOfOrNull { it.date } ?: return emptyList()
    val blocks = repo.recentSpamBlocks(oldest - LOGGED_BLOCK_MATCH_MS).filter { it.isCall }
    // A hidden number is matched to its block by time alone: the log has no digits for either.
    val numbers = entries.map { it.number }.filter { it.isNotBlank() }.distinct()
    val formsByNumber = numbers.associateWith { repo.lookupForms(repo.normalizeNumber(it)).toSet() }
    val loggedBlocks =
        entries.map { entry ->
            val digits = filterAsciiDigits(entry.number)
            blocks.firstOrNull { block ->
                (block.number in formsByNumber[entry.number].orEmpty() || filterAsciiDigits(block.number) == digits) &&
                    kotlin.math.abs(block.timestamp - entry.date) <= LOGGED_BLOCK_MATCH_MS
            }
        }
    val flaggedNow =
        entries
            .filterIndexed { index, entry -> loggedBlocks[index] == null && entry.number.isNotBlank() }
            .map { it.number }
            .distinct()
            .associateWith { repo.isSpam(it, realtimeCall = false).takeIf { result -> result.isSpam }?.matchSource }
    val privateNames = repo.privateNamesFor(numbers.filter { contactNames[it] == null })
    return entries.zip(loggedBlocks) { entry, block ->
        RecentCall(
            number = entry.number,
            type = entry.type,
            date = entry.date,
            duration = entry.duration,
            isSpam = block != null,
            spamReason = block?.matchReason.orEmpty(),
            contactName = contactNames[entry.number],
            flaggedSinceReason = if (block == null) flaggedNow[entry.number] else null,
            privateName = privateNames[entry.number],
            ringSeconds = entry.ringSeconds,
            blockReason = entry.blockReason,
            missedReason = entry.missedReason,
            simBadge = entry.simBadge,
        )
    }
}

/** How far apart a logged block and the phone's row for the same call can be, as the call-frequency check matches them. */
private const val LOGGED_BLOCK_MATCH_MS = 10_000L

/** [loadCalls] reads a page of the phone's call log; tests hand it their own calls. */
@Composable
fun RecentCallsScreen(
    viewModel: MainViewModel,
    loadCalls: suspend (Context, RecentCallPage) -> List<RecentCall> = ::loadRecentCalls,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHost = remember { SnackbarHostState() }
    val hidesBlockButtons by viewModel.hidesBlockButtons.collectAsStateWithLifecycle()
    val blockButtons = rememberBlockButtons(hidesBlockButtons)
    val blockGuard = rememberBlockGuard(viewModel)
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    val messengersOff by viewModel.messengerCallsOff.collectAsStateWithLifecycle()
    val messengers = rememberMessengerCallOptions(messengersOff)
    val messengerDefaults by viewModel.messengerCallDefaults.collectAsStateWithLifecycle()
    var calls by remember { mutableStateOf<List<RecentCall>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var loadingOlder by remember { mutableStateOf(false) }
    // How many calls were asked for so far, kept across a rotation. Getting fewer means the log has no more.
    var wanted by rememberSaveable { mutableIntStateOf(RECENT_PAGE) }
    val moreToLoad = calls.size >= wanted
    var loadFailed by remember { mutableStateOf(false) }
    var initialLoadCompleted by remember { mutableStateOf(false) }
    var filterMode by rememberSaveable { mutableIntStateOf(0) } // 0=All, 1=Incoming, 2=Outgoing, 3=Missed, 4=Spam
    var hasCallLogPermission by remember(context) {
        mutableStateOf(
            CallShieldPermissions.isPermissionGranted(
                context,
                Manifest.permission.READ_CALL_LOG,
            ),
        )
    }

    fun refreshRecentCalls(showSkeleton: Boolean) {
        if (loading || refreshing || loadingOlder) return
        if (!hasCallLogPermission) {
            calls = emptyList()
            loading = false
            refreshing = false
            loadFailed = false
            initialLoadCompleted = true
            return
        }

        scope.launch {
            if (showSkeleton) {
                loading = true
            } else {
                refreshing = true
            }

            try {
                calls = loadCalls(context.applicationContext, RecentCallPage(limit = wanted))
                loadFailed = false
                initialLoadCompleted = true
            } catch (e: Exception) {
                android.util.Log.w("RecentCalls", "Recent-calls load failed", e)
                loadFailed = true
                initialLoadCompleted = true
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    /** Adds the next page. When it can't be read, the list stays as it is and its button tries again. */
    fun loadOlder() {
        val oldest = calls.lastOrNull() ?: return
        if (loading || refreshing || loadingOlder || !hasCallLogPermission) return
        loadingOlder = true
        scope.launch {
            try {
                calls = calls + loadCalls(context.applicationContext, RecentCallPage(olderThan = oldest.date))
                wanted += RECENT_PAGE
            } catch (e: Exception) {
                android.util.Log.w("RecentCalls", "Older calls couldn't be read", e)
            } finally {
                loadingOlder = false
            }
        }
    }

    val refreshRecentCallsState = rememberUpdatedState(::refreshRecentCalls)

    LaunchedEffect(context.applicationContext, hasCallLogPermission) {
        if (hasCallLogPermission) {
            refreshRecentCallsState.value(true)
        } else {
            calls = emptyList()
            loading = false
            refreshing = false
            loadFailed = false
            initialLoadCompleted = true
        }
    }

    DisposableEffect(lifecycleOwner, context.applicationContext) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    hasCallLogPermission =
                        CallShieldPermissions.isPermissionGranted(
                            context.applicationContext,
                            Manifest.permission.READ_CALL_LOG,
                        )
                    // Without the permission there are no calls here to have looked at.
                    if (hasCallLogPermission) viewModel.recentCallsOpened()
                }
                if (event == Lifecycle.Event.ON_RESUME && initialLoadCompleted && hasCallLogPermission) {
                    refreshRecentCallsState.value(false)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filtered =
        when (filterMode) {
            1 -> {
                calls.filter { it.type == CallLog.Calls.INCOMING_TYPE }
            }

            2 -> {
                calls.filter { it.type == CallLog.Calls.OUTGOING_TYPE }
            }

            3 -> {
                calls.filter {
                    it.type == CallLog.Calls.MISSED_TYPE ||
                        it.type == CallLog.Calls.REJECTED_TYPE ||
                        it.type == CallLog.Calls.BLOCKED_TYPE
                }
            }

            4 -> {
                calls.filter { it.isSpam }
            }

            else -> {
                calls
            }
        }
    val spamCount = calls.count { it.isSpam }
    val missedCount =
        calls.count {
            it.type == CallLog.Calls.MISSED_TYPE ||
                it.type == CallLog.Calls.REJECTED_TYPE ||
                it.type == CallLog.Calls.BLOCKED_TYPE
        }
    val incomingCount = calls.count { it.type == CallLog.Calls.INCOMING_TYPE }
    val outgoingCount = calls.count { it.type == CallLog.Calls.OUTGOING_TYPE }
    val contactCount = calls.count { it.contactName != null }
    val filterOptions =
        listOf(
            RecentFilterOption(
                mode = 0,
                label = stringResource(R.string.recent_filter_all, calls.size),
                color = CatGreen,
            ),
            RecentFilterOption(
                mode = 1,
                label = stringResource(R.string.recent_filter_incoming, incomingCount),
                color = CatBlue,
            ),
            RecentFilterOption(
                mode = 2,
                label = stringResource(R.string.recent_filter_outgoing, outgoingCount),
                color = CatTeal,
            ),
            RecentFilterOption(
                mode = 3,
                label = stringResource(R.string.recent_filter_missed, missedCount),
                color = CatPeach,
            ),
            RecentFilterOption(
                mode = 4,
                label = stringResource(R.string.recent_filter_spam, spamCount),
                color = CatRed,
            ),
        )

    // Picked by number, so every call from a picked number shows as picked.
    // A new filter starts over, and a number gone from the list drops out.
    var selectedNumbers by rememberSaveable(filterMode) { mutableStateOf(emptySet<String>()) }
    val shownNumbers = remember(filtered) { filtered.mapTo(HashSet()) { it.number } }
    val currentShownNumbers by rememberUpdatedState(shownNumbers)
    val picked = selectedNumbers.filter { it in shownNumbers }
    val selecting = picked.isNotEmpty()
    val blockedFromRecent = stringResource(R.string.desc_blocked_from_recent)
    BackHandler(enabled = selecting) { selectedNumbers = emptySet() }

    fun togglePicked(number: String) {
        selectedNumbers = if (number in selectedNumbers) selectedNumbers - number else selectedNumbers + number
    }

    fun applyToPicked(action: SelectionAction) {
        // Read at the tap: the bar's buttons can keep a lambda from the first pick.
        val numbers = selectedNumbers.filter { it in currentShownNumbers }
        val apply = {
            selectedNumbers = emptySet()
            hapticConfirm(context)
            scope.launch {
                applySelectionAction(viewModel, snackbarHost, resources, action, numbers, blockedFromRecent) { refreshRecentCalls(false) }
            }
            Unit
        }
        // Report blocks too.
        if (action == SelectionAction.NOT_SPAM) apply() else blockGuard(numbers, apply)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.recent_heading),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = CatText,
                )
                Text(
                    stringResource(R.string.recent_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
            if (!hasCallLogPermission) {
                RecentCallsPermissionState(
                    onOpenSettings = {
                        context.startActivitySafely(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}"),
                            ),
                        )
                    },
                )
            } else if (!loading) {
                if (!loadFailed || calls.isNotEmpty()) {
                    RecentCallsSummaryCard(
                        totalCount = calls.size,
                        spamCount = spamCount,
                        missedCount = missedCount,
                        contactCount = contactCount,
                        refreshing = refreshing,
                        onRefresh = { refreshRecentCalls(false) },
                    )
                }
                if (calls.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.selectableGroup(),
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(filterOptions.size) { index ->
                            val option = filterOptions[index]
                            FilterChip(
                                selected = filterMode == option.mode,
                                onClick = { filterMode = option.mode },
                                label = { Text(option.label) },
                                modifier = Modifier.singleChoiceChip(),
                                shape = RoundedCornerShape(8.dp),
                                border = null,
                                colors =
                                    FilterChipDefaults.filterChipColors(
                                        containerColor = Color.Transparent,
                                        selectedContainerColor = option.color.copy(alpha = 0.1f),
                                        selectedLabelColor = option.color,
                                    ),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                if (loadFailed) {
                    PremiumCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Default.SyncProblem, null, tint = CatPeach, modifier = Modifier.size(28.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.recent_load_error), color = CatText, fontWeight = FontWeight.SemiBold)
                                Text(
                                    stringResource(R.string.recent_load_error_body),
                                    color = CatSubtext,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            TextButton(onClick = { refreshRecentCalls(false) }) {
                                Text(stringResource(R.string.recent_retry), color = CatGreen)
                            }
                        }
                    }
                }
            }

            if (hasCallLogPermission && loading) {
                // Premium shimmer skeleton while loading
                Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    repeat(8) { SkeletonListItem(modifier = Modifier.fillMaxWidth()) }
                }
            } else if (hasCallLogPermission && filtered.isEmpty() && !loadFailed) {
                RecentEmptyStateCard(
                    title =
                        if (filterMode == 0) {
                            stringResource(R.string.recent_no_calls)
                        } else {
                            stringResource(R.string.recent_no_matching)
                        },
                    subtitle =
                        if (filterMode == 0) {
                            stringResource(R.string.recent_no_calls_desc)
                        } else {
                            stringResource(R.string.recent_no_matching_desc)
                        },
                    accentColor = if (filterMode == 0) CatBlue else CatPeach,
                    actionLabel =
                        when {
                            filterMode == 0 -> null
                            moreToLoad -> stringResource(R.string.recent_show_older)
                            else -> stringResource(R.string.recent_show_all)
                        },
                    onAction =
                        when {
                            filterMode == 0 -> null
                            moreToLoad -> ::loadOlder
                            else -> ({ filterMode = 0 })
                        },
                )
            } else if (hasCallLogPermission) {
                // Stable keys: the (number,date,type) triple is not guaranteed unique
                // (dual-SIM duplicates, MMS group rows, sync re-inserts), so disambiguate
                // collisions with a per-triple occurrence counter rather than the raw
                // index. A raw index shifts every key when one new call arrives at the
                // top, which re-keys — and so re-animates — every row on each refresh.
                val itemKeys =
                    remember(filtered) {
                        val seen = HashMap<String, Int>()
                        filtered.map { call ->
                            val base = "${call.number}|${call.date}|${call.type}"
                            val occurrence = seen.getOrDefault(base, 0)
                            seen[base] = occurrence + 1
                            if (occurrence == 0) base else "$base#$occurrence"
                        }
                    }
                val listState = rememberLazyListState()
                val scrolled by remember { derivedStateOf { listState.canScrollBackward } }
                LazyColumn(
                    state = listState,
                    // The selection bar covers the bottom, so the last call can scroll above it.
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = if (selecting) 136.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(
                        items = filtered,
                        key = { index, _ -> itemKeys[index] },
                    ) { index, call ->
                        // rememberSaveable persists across LazyColumn disposal (via the
                        // item's saveable registry) so a row that scrolls off and back does
                        // not replay its entrance animation. Only the first screenful has one.
                        var visible by rememberSaveable(itemKeys[index]) { mutableStateOf(index >= ANIMATED_ROWS) }
                        LaunchedEffect(itemKeys[index]) {
                            kotlinx.coroutines.delay(index.toLong().coerceAtMost(ANIMATED_ROWS.toLong()) * 25)
                            visible = true
                        }
                        AnimatedVisibility(visible = visible, enter = slideInVertically { 30 } + fadeIn()) {
                            val allowReason = stringResource(R.string.recent_temporary_allow_reason)
                            val blockReason = stringResource(R.string.recent_temporary_block_reason)
                            SelectableRow(
                                label = call.displayName ?: call.shownNumber(),
                                // A hidden number can't be blocked or reported, so there's nothing to pick.
                                selecting = selecting && !call.hidden,
                                selected = call.number in selectedNumbers,
                                onSelect = { togglePicked(call.number) },
                                longPressSelects = false,
                            ) {
                                RecentCallItem(
                                    call = call,
                                    onOpenDetail = { viewModel.openNumberDetail(call.number) },
                                    onTemporaryAllow = { duration ->
                                        scope.launch {
                                            applyTemporaryDecision(viewModel, snackbarHost, resources, call.number, allow = true, duration = duration, description = allowReason)
                                        }
                                    },
                                    onTemporaryBlock = { duration ->
                                        blockGuard(listOf(call.number)) {
                                            scope.launch {
                                                applyTemporaryDecision(viewModel, snackbarHost, resources, call.number, allow = false, duration = duration, description = blockReason)
                                            }
                                        }
                                    },
                                    onSelect = { togglePicked(call.number) },
                                    blockButtons = blockButtons,
                                    online = !strictOffline,
                                    messengers = messengers,
                                    preferredMessenger =
                                        if (messengerDefaults.isEmpty() || messengers.isEmpty()) {
                                            null
                                        } else {
                                            messengerDefaults[viewModel.messengerCallKey(call.number)]
                                        },
                                    onMessengerCall = { option ->
                                        context.startMessengerCall(scope, option.app, option.label, viewModel.messengerCallKey(call.number))
                                    },
                                )
                            }
                        }
                    }
                    if (moreToLoad) {
                        item(key = "older") {
                            // Rows have no height until they've animated in, so this can be composed before anyone
                            // scrolls. Under a filter the button asks, or a rare kind of call would read the whole log.
                            LaunchedEffect(calls.size, refreshing, scrolled) {
                                if (scrolled && filterMode == 0) loadOlder()
                            }
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (loadingOlder) {
                                    CircularProgressIndicator(modifier = Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp, color = CatGreen)
                                } else {
                                    TextButton(onClick = ::loadOlder) { Text(stringResource(R.string.recent_show_older), color = CatGreen) }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (selecting) {
            NumberSelectionBar(
                count = picked.size,
                onCancel = { selectedNumbers = emptySet() },
                onAction = ::applyToPicked,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                blockButtons = blockButtons,
                online = !strictOffline || rememberReportsToOperator(),
            )
        }
        SnackbarHost(snackbarHost, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

@Suppress(
    "FunctionNaming",
    "LongMethod",
    "CyclomaticComplexMethod",
    "ktlint:standard:function-naming",
)
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun RecentCallItem(
    call: RecentCall,
    onOpenDetail: () -> Unit,
    onTemporaryAllow: (TemporaryDecisionDuration) -> Unit,
    onTemporaryBlock: (TemporaryDecisionDuration) -> Unit,
    onSelect: (() -> Unit)? = null,
    blockButtons: BlockButtons = BlockButtons.Shown,
    // False in strict offline mode, which hides the web search (#62).
    online: Boolean = true,
    // Installed messengers to call the number in (#57), the number's chosen one first.
    messengers: List<MessengerCallOption> = emptyList(),
    preferredMessenger: String? = null,
    onMessengerCall: (MessengerCallOption) -> Unit = {},
) {
    val context = LocalContext.current
    val dateFormat = remember(context) { localizedDateTimeFormat(context, withSeconds = true) }
    val homeRegion = rememberHomeRegion()
    val location = rememberNumberPlaceLine(call.number, homeRegion)

    val typeIcon =
        when (call.type) {
            CallLog.Calls.INCOMING_TYPE -> Icons.AutoMirrored.Filled.CallReceived
            CallLog.Calls.OUTGOING_TYPE -> Icons.AutoMirrored.Filled.CallMade
            CallLog.Calls.MISSED_TYPE -> Icons.AutoMirrored.Filled.PhoneMissed
            CallLog.Calls.REJECTED_TYPE -> Icons.Default.CallEnd
            CallLog.Calls.BLOCKED_TYPE -> Icons.Default.Block
            CallLog.Calls.VOICEMAIL_TYPE -> Icons.Default.Voicemail
            else -> Icons.Default.Phone
        }
    // The direction icon and its tint are the only carriers of incoming vs
    // outgoing vs missed in this row — nothing textual repeats it — so it needs
    // a real description rather than being treated as decorative.
    val typeDescription =
        stringResource(
            when (call.type) {
                CallLog.Calls.INCOMING_TYPE -> R.string.cd_incoming_call
                CallLog.Calls.OUTGOING_TYPE -> R.string.cd_outgoing_call
                CallLog.Calls.MISSED_TYPE -> R.string.cd_missed_call
                CallLog.Calls.REJECTED_TYPE -> R.string.cd_rejected_call
                CallLog.Calls.BLOCKED_TYPE -> R.string.cd_blocked_call
                CallLog.Calls.VOICEMAIL_TYPE -> R.string.cd_voicemail_call
                else -> R.string.cd_call_type
            },
        )
    val typeColor =
        when (call.type) {
            CallLog.Calls.INCOMING_TYPE -> CatGreen
            CallLog.Calls.OUTGOING_TYPE -> CatBlue
            CallLog.Calls.MISSED_TYPE -> CatRed
            CallLog.Calls.REJECTED_TYPE -> CatPeach
            CallLog.Calls.BLOCKED_TYPE -> CatRed
            CallLog.Calls.VOICEMAIL_TYPE -> CatSubtext
            else -> CatSubtext
        }
    val riskDescription =
        when {
            call.contactName != null -> stringResource(R.string.recent_summary_known)
            call.isSpam -> stringResource(R.string.recent_summary_spam)
            call.flaggedSinceReason != null -> stringResource(R.string.recent_summary_flagged_since)
            else -> stringResource(R.string.stats_unknown_caller)
        }

    // Why it ended without a conversation, from the call log row; null for a call that was answered.
    val resources = LocalResources.current
    val endReason =
        remember(call.type, call.duration, call.blockReason, call.missedReason, call.spamReason, resources) {
            callEndReasons(call.type, call.duration, call.blockReason, call.missedReason, call.spamReason)
                .takeIf { it.isNotEmpty() }
                ?.joinToString(resources.getString(R.string.digest_source_separator)) { resources.getString(it) }
        }
    val callTimes = remember(call.ringSeconds, call.duration, resources) { recentCallTimes(resources, call.ringSeconds, call.duration) }

    var expanded by rememberSaveable(call.number, call.date) { mutableStateOf(false) }
    val temporaryDurations = rememberTemporaryDecisionDurations()
    val copiedMessage = stringResource(R.string.recent_copied)
    val clipLabelPhone = stringResource(R.string.clip_label_phone)
    val expandedStateDescription = stringResource(R.string.accessibility_state_expanded)
    val collapsedStateDescription = stringResource(R.string.accessibility_state_collapsed)

    PremiumCard(
        onClick = onOpenDetail.takeUnless { call.hidden },
        cornerRadius = 12.dp,
        onLongClick = onSelect.takeUnless { call.hidden },
        onLongClickLabel = stringResource(R.string.blocklist_select_action),
    ) {
        Column {
            Box {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val riskColor =
                        when {
                            call.contactName != null -> CatGreen
                            call.isSpam -> CatRed
                            call.flaggedSinceReason != null -> CatPeach
                            else -> CatYellow
                        }
                    Box(
                        modifier =
                            Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(ShapeMd))
                                .background(riskColor.copy(alpha = 0.12f))
                                .semantics { contentDescription = riskDescription },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(typeIcon, typeDescription, tint = typeColor, modifier = Modifier.size(24.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (call.displayName != null) {
                                    if (call.contactName.isNullOrBlank()) SecureWindow()
                                    Text(
                                        call.displayName.orEmpty(),
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = CatGreen,
                                    )
                                }
                                Text(
                                    call.shownNumber(),
                                    fontWeight =
                                        if (call.displayName == null) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Normal
                                        },
                                    style =
                                        if (call.displayName == null) {
                                            MaterialTheme.typography.bodyMedium
                                        } else {
                                            MaterialTheme.typography.bodySmall
                                        },
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(dateFormat.format(Date(call.date)), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                            if (call.simBadge != null) SimBadge(call.simBadge)
                            for (time in callTimes) {
                                Text(
                                    time.shown,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CatOverlay,
                                    modifier = Modifier.semantics { contentDescription = time.spoken },
                                )
                            }
                            if (endReason != null) {
                                Text(
                                    endReason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = typeColor,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        if (location != null) Text(location, style = MaterialTheme.typography.labelSmall, color = CatOverlay)
                        if (call.isSpam) {
                            Text(
                                friendlyMatchReasonLabel(call.spamReason),
                                style = MaterialTheme.typography.labelSmall,
                                color = CatRed,
                            )
                        } else if (call.flaggedSinceReason != null) {
                            Text(
                                stringResource(R.string.recent_flagged_since, friendlyMatchReasonLabel(call.flaggedSinceReason)),
                                style = MaterialTheme.typography.labelSmall,
                                color = CatPeach,
                            )
                        }
                    }
                    if (!call.hidden) {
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
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    GradientDivider(modifier = Modifier.padding(horizontal = 12.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val digits = filterAsciiDigits(call.number)
                        // Call comes first, or after the messenger this number is set to call in.
                        val ordered = messengers.preferredFirst(preferredMessenger)
                        val first = ordered.firstOrNull()?.takeIf { it.app.packageName == preferredMessenger }
                        first?.let { option -> MessengerCallCompactButton(option) { onMessengerCall(option) } }
                        RecentActionButton(
                            icon = Icons.Default.Call,
                            label = stringResource(R.string.detail_call),
                            color = CatGreen,
                        ) {
                            context.startActivitySafely(
                                Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", call.number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                        ordered.filter { it != first }.forEach { option ->
                            MessengerCallCompactButton(option) { onMessengerCall(option) }
                        }
                        if (online) {
                            RecentActionButton(
                                icon = Icons.Default.Search,
                                label = stringResource(R.string.recent_google),
                                color = CatBlue,
                            ) {
                                context.launchViewUrlSafely(
                                    "https://www.google.com/search?q=${
                                        android.net.Uri.encode("$digits phone number spam")
                                    }",
                                )
                            }
                        }
                        RecentActionButton(
                            icon = Icons.Default.ContentCopy,
                            label = stringResource(R.string.recent_copy),
                            color = CatSubtext,
                        ) {
                            context.copyToClipboard(clipLabelPhone, call.number, copiedMessage)
                        }
                        RecentActionButton(
                            icon = Icons.Default.Info,
                            label = stringResource(R.string.recent_detail),
                            color = CatMauve,
                        ) { onOpenDetail() }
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
                            RecentActionButton(
                                icon = Icons.Default.Visibility,
                                label = stringResource(R.string.show_block_buttons),
                                color = CatYellow,
                            ) { blockButtons.reveal() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RecentActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    PremiumCompactButton(label = label, icon = icon, color = color, onClick = onClick)
}

/** What the row calls the number: the number itself, or that it was hidden. */
@Composable
private fun RecentCall.shownNumber(): String = if (hidden) stringResource(R.string.stats_reason_hidden_number) else PhoneFormatter.formatIsolated(number)

@Suppress("LongMethod")
private suspend fun loadRecentCalls(
    context: Context,
    page: RecentCallPage,
): List<RecentCall> =
    withContext(Dispatchers.IO) {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val accessMode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_READ_CALL_LOG, Process.myUid(), context.packageName)
        if (accessMode == AppOpsManager.MODE_IGNORED || accessMode == AppOpsManager.MODE_ERRORED) {
            throw SecurityException("Call log access disabled by the system")
        }
        val repo = SpamRepository.getInstance(context)
        val cursor =
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                callLogProjection(Build.VERSION.SDK_INT),
                page.olderThan?.let { "${CallLog.Calls.DATE} < ?" },
                page.olderThan?.let { arrayOf(it.toString()) },
                "${CallLog.Calls.DATE} DESC",
            ) ?: error("Call log provider returned no cursor")
        cursor.use { c ->
            val rawCalls = readCallLogEntries(context, c, page.limit)
            val uniqueNumbers = rawCalls.map { it.number }.filter { it.isNotBlank() }.distinct()

            // Batch contact lookup
            val contactCache = mutableMapOf<String, String?>()
            for (num in uniqueNumbers) {
                if (num in contactCache) continue
                contactCache[num] =
                    try {
                        val uri =
                            Uri.withAppendedPath(
                                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                                Uri.encode(num),
                            )
                        val cc =
                            context.contentResolver.query(
                                uri,
                                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                                null,
                                null,
                                null,
                            )
                        cc?.use { if (it.moveToFirst()) it.getString(0) else null }
                    } catch (_: Exception) {
                        null
                    }
            }

            // How long each call rang, from the phone-state changes CallShield noted as they happened.
            val ringSeconds =
                CallRingTimes.ringSeconds(
                    rawCalls.map { CallRingTimes.LoggedCall(it.number, it.type, it.date, it.duration) },
                    CallTimingLog.read(context),
                )
            val timedCalls = rawCalls.zip(ringSeconds) { entry, ring -> entry.copy(ringSeconds = ring) }
            recentCallsWithVerdicts(repo, timedCalls, contactCache)
        }
    }

/**
 * The newest [limit] calls in [cursor], a [callLogProjection] query of the phone's call log. A caller who
 * hid their number has a blank one here; the log may hold nothing, or a code such as -2. Short codes are left out.
 */
internal fun readCallLogEntries(
    context: Context,
    cursor: Cursor,
    limit: Int = RECENT_PAGE,
): List<CallLogEntry> {
    val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
    val presentationIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER_PRESENTATION)
    val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
    val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
    val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
    val blockIdx = cursor.getColumnIndex(CallLog.Calls.BLOCK_REASON)
    val missedIdx = cursor.getColumnIndex(CALL_LOG_MISSED_REASON)
    val phoneAccountIdx = cursor.getColumnIndex(CallLog.Calls.PHONE_ACCOUNT_ID)
    val componentIdx = cursor.getColumnIndex(CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME)
    if (numIdx < 0) error("Call log provider did not return numbers")
    // Android 10 and 11 name a SIM's account by the card's serial number, so the phone is asked which SIM it is.
    val simBadges = CallLogSimBadges(context, PhoneSubscriptionHelper.activeSubscriptions(context))
    val rawCalls = mutableListOf<CallLogEntry>()
    while (rawCalls.size < limit && cursor.moveToNext()) {
        val number = cursor.getString(numIdx).orEmpty()
        val clean = normalizePhoneNumberInput(number)
        val hidden =
            !hasMinAsciiDigits(clean) &&
                (
                    number.isBlank() ||
                        presentationIdx >= 0 &&
                        !cursor.isNull(presentationIdx) &&
                        cursor.getInt(presentationIdx) != CallLog.Calls.PRESENTATION_ALLOWED
                )
        if (!hidden && !hasMinAsciiDigits(clean)) continue
        val accountId = if (phoneAccountIdx >= 0) cursor.getString(phoneAccountIdx) else null
        val component = if (componentIdx >= 0) cursor.getString(componentIdx) else null
        rawCalls.add(
            CallLogEntry(
                number = if (hidden) "" else clean,
                type = if (typeIdx >= 0) cursor.getInt(typeIdx) else 0,
                date = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0,
                duration = if (durIdx >= 0) cursor.getInt(durIdx) else 0,
                blockReason = if (blockIdx >= 0) cursor.getInt(blockIdx) else CallLog.Calls.BLOCK_REASON_NOT_BLOCKED,
                missedReason = if (missedIdx >= 0) cursor.getLong(missedIdx) else null,
                simBadge = simBadges.badgeOf(component, accountId),
            ),
        )
    }
    return rawCalls
}

/** The rows that slide in when the list opens. */
private const val ANIMATED_ROWS = 20

private data class RecentFilterOption(
    val mode: Int,
    val label: String,
    val color: Color,
)

@Composable
internal fun RecentCallsSummaryCard(
    totalCount: Int,
    spamCount: Int,
    missedCount: Int,
    contactCount: Int,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val formatter = remember { NumberFormat.getIntegerInstance() }
    PremiumCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), accentColor = CatGreen) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RecentSummaryPill(formatter.format(totalCount), stringResource(R.string.recent_summary_total), CatText, Modifier.weight(1f))
            RecentSummaryPill(formatter.format(spamCount), stringResource(R.string.recent_summary_spam), CatRed, Modifier.weight(1f))
            RecentSummaryPill(formatter.format(missedCount), stringResource(R.string.recent_summary_missed), CatYellow, Modifier.weight(1f))
            RecentSummaryPill(formatter.format(contactCount), stringResource(R.string.recent_summary_known), CatGreen, Modifier.weight(1f))
            IconButton(onClick = onRefresh, enabled = !refreshing) {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CatGreen)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.cd_refresh_recent), tint = CatGreen)
                }
            }
        }
    }
}

@Composable
private fun RecentSummaryPill(
    value: String,
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    // One TalkBack stop per pill, so each count is read with its label.
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = CatSubtext)
    }
}

@Composable
private fun RecentCallsPermissionState(
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PremiumIconTile(icon = Icons.Default.LockOpen, color = CatGreen, size = 42.dp, iconSize = 24.dp)
            Spacer(Modifier.width(10.dp))
            SectionHeader(stringResource(R.string.recent_permission_title))
        }
        Text(
            stringResource(R.string.recent_permission_body),
            style = MaterialTheme.typography.bodyMedium,
            color = CatSubtext,
        )
        PremiumActionButton(
            label = stringResource(R.string.recent_permission_cta),
            icon = Icons.Default.Settings,
            color = CatGreen,
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun RecentEmptyStateCard(
    title: String,
    subtitle: String,
    accentColor: Color,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.PhoneMissed,
                contentDescription = stringResource(R.string.cd_no_recent_calls),
                tint = accentColor,
                modifier = Modifier.size(42.dp),
            )
            Text(title, color = CatText, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, color = CatSubtext, style = MaterialTheme.typography.bodySmall)
            if (actionLabel != null && onAction != null) {
                PremiumCompactButton(
                    label = actionLabel,
                    icon = Icons.Default.Refresh,
                    color = accentColor,
                    onClick = onAction,
                )
            }
        }
    }
}
