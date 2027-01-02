package com.sysadmindoc.callshield.ui.screens.main

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.KeywordListTransfer
import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.StandingRuleConflictKind
import com.sysadmindoc.callshield.data.TrustedListTransfer
import com.sysadmindoc.callshield.data.TrustedReminder
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.rememberBlockGuard
import com.sysadmindoc.callshield.ui.rememberSettingsPinGuard
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SectionHeader
import com.sysadmindoc.callshield.ui.theme.hapticConfirm
import com.sysadmindoc.callshield.ui.theme.hapticTick
import com.sysadmindoc.callshield.ui.theme.isShortContent
import kotlinx.coroutines.launch

private const val BLOCKLIST_TAB_BLOCKED = 0
private const val BLOCKLIST_TAB_WILDCARDS = 1
private const val BLOCKLIST_TAB_RANGES = 2 // A5: length-locked # patterns
private const val BLOCKLIST_TAB_KEYWORDS = 3
private const val BLOCKLIST_TAB_WHITELIST = 4
private const val BLOCKLIST_TAB_DATABASE = 5
internal const val BLOCKLIST_SWIPE_ITEM_TAG = "blocklist_swipe_item"
internal const val BLOCKLIST_REGEX_CHECKBOX_TAG = "blocklist_regex_checkbox"
internal const val BLOCKLIST_INBOUND_ONLY_CHECKBOX_TAG = "blocklist_inbound_only_checkbox"
internal const val BLOCKLIST_SNACKBAR_HOST_TAG = "blocklist_snackbar_host"
internal const val WHITELIST_RANGE_TAG = "whitelist_range"
internal const val TRUSTED_EDIT_NAME_TAG = "trusted_edit_name"
internal const val TRUSTED_NAME_FIELD_TAG = "trusted_name_field"
internal const val TRUSTED_SEARCH_TAG = "trusted_search"
internal const val BLOCKLIST_SELECTABLE_ROW_TAG = "blocklist_selectable_row"
internal const val BLOCKLIST_SELECTION_BAR_TAG = "blocklist_selection_bar"

internal data class BlocklistWorkspaceModel(
    val title: String,
    val subtitle: String,
    val count: Int,
    val accentColor: Color,
    val icon: ImageVector,
    val addActionLabel: String? = null,
    val primaryUtilityLabel: String? = null,
    val onPrimaryUtility: (() -> Unit)? = null,
    val secondaryUtilityLabel: String? = null,
    val onSecondaryUtility: (() -> Unit)? = null,
    // When set, the secondary button opens a menu of these choices instead.
    val secondaryUtilityOptions: List<Pair<String, () -> Unit>> = emptyList(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlocklistScreen(
    viewModel: MainViewModel,
    trustedListRequestId: Int? = null,
) {
    val context = LocalContext.current
    val userBlocked by viewModel.userBlockedNumbers.collectAsStateWithLifecycle()
    val blocklistSort by viewModel.blocklistSort.collectAsStateWithLifecycle()
    // Header count only — cheap Room COUNT, always observed. The full spam table
    // is collected lazily inside the Database tab (see DatabaseTabContent) so
    // opening Blocklist never materializes a ~100k-row list.
    val spamCount by viewModel.spamCount.collectAsStateWithLifecycle()
    val wildcardRules by viewModel.wildcardRules.collectAsStateWithLifecycle()
    val hashWildcardRules by viewModel.hashWildcardRules.collectAsStateWithLifecycle()
    val whitelistEntries by viewModel.whitelistEntries.collectAsStateWithLifecycle()
    val inboundOnlyNumbers by viewModel.inboundOnlyNumbers.collectAsStateWithLifecycle()
    val inboundOnlyRemovedMessage = stringResource(R.string.inbound_only_removed)
    val ruleConflicts by viewModel.ruleConflicts.collectAsStateWithLifecycle()
    val keywordRules by viewModel.keywordRules.collectAsStateWithLifecycle()
    val importResult by viewModel.importResult.collectAsStateWithLifecycle()
    val keywordImport by viewModel.keywordImport.collectAsStateWithLifecycle()
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showWildcardDialog by rememberSaveable { mutableStateOf(false) }
    var showRangeDialog by rememberSaveable { mutableStateOf(false) }
    var showWhitelistDialog by rememberSaveable { mutableStateOf(false) }
    var showKeywordDialog by rememberSaveable { mutableStateOf(false) }
    // The Private contacts shortcut opens straight on the trusted list.
    var tabIndex by rememberSaveable {
        mutableStateOf(if (trustedListRequestId != null) BLOCKLIST_TAB_WHITELIST else BLOCKLIST_TAB_BLOCKED)
    }
    // Once per request, so coming back to Rules later keeps the tab the user picked.
    var handledTrustedListRequest by rememberSaveable { mutableStateOf(trustedListRequestId) }
    LaunchedEffect(trustedListRequestId) {
        if (trustedListRequestId != null && trustedListRequestId != handledTrustedListRequest) {
            handledTrustedListRequest = trustedListRequestId
            tabIndex = BLOCKLIST_TAB_WHITELIST
        }
    }
    var trustedQuery by rememberSaveable { mutableStateOf("") }
    val shownTrusted = remember(whitelistEntries, trustedQuery) { filterTrusted(whitelistEntries, trustedQuery) }
    // Rows picked with a long press; switching tabs drops the selection.
    var selectedIds by rememberSaveable(tabIndex) { mutableStateOf(emptySet<Long>()) }
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val tabIds =
        when (tabIndex) {
            BLOCKLIST_TAB_BLOCKED -> userBlocked.map { it.id }
            BLOCKLIST_TAB_WILDCARDS -> wildcardRules.map { it.id }
            BLOCKLIST_TAB_RANGES -> hashWildcardRules.map { it.id }
            BLOCKLIST_TAB_KEYWORDS -> keywordRules.map { it.id }
            BLOCKLIST_TAB_WHITELIST -> shownTrusted.map { it.id }
            else -> emptyList()
        }
    // A selected row that left the list (another screen unblocked it) no longer counts.
    val selectedCount = tabIds.count { it in selectedIds }
    val selecting = selectedCount > 0
    BackHandler(enabled = selecting) { selectedIds = emptySet() }

    fun toggleSelected(id: Long) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds.intersect(tabIds.toSet()) + id
    }

    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { viewModel.importBlocklist(it) }
        }
    val trustedImportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { viewModel.importTrusted(it) }
        }
    val keywordImportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { viewModel.importKeywords(it) }
        }
    // The trusted entry whose name is being edited, by id so a rotation keeps the dialog.
    var renamingTrustedId by rememberSaveable { mutableStateOf<Long?>(null) }

    LaunchedEffect(importResult) {
        val message = importResult ?: return@LaunchedEffect
        snackbarHost.currentSnackbarData?.dismiss()
        snackbarHost.showSnackbar(message, duration = SnackbarDuration.Short)
        viewModel.clearImportResult()
    }

    val numberRemovedMessage = stringResource(R.string.blocklist_number_removed)
    val ruleRemovedMessage = stringResource(R.string.blocklist_rule_removed)
    val undoLabel = stringResource(R.string.blocklist_undo)

    LaunchedEffect(keywordImport) {
        val outcome = keywordImport ?: return@LaunchedEffect
        snackbarHost.currentSnackbarData?.dismiss()
        val result =
            snackbarHost.showSnackbar(
                message = outcome.message,
                actionLabel = undoLabel.takeIf { outcome.addedIds.isNotEmpty() },
                duration = SnackbarDuration.Long,
            )
        if (result == SnackbarResult.ActionPerformed) viewModel.undoKeywordImport(outcome.addedIds)
        viewModel.clearKeywordImport()
    }

    // The question to ask, the photo and the ring sound are how the user tells a
    // trusted caller is real, so taking one away or changing it, the whole entry
    // included, asks the Settings PIN (#53).
    val pinGuard = rememberSettingsPinGuard(viewModel)
    val blockGuard = rememberBlockGuard(viewModel)

    /**
     * Delete-with-undo for rules. Deleting a wildcard, range, keyword, or
     * trusted entry was instant and unrecoverable, with the delete button
     * sitting right beside each row's enable switch — one misclick silently
     * dropped a rule (or re-exposed the user to blocking, for an emergency
     * contact) with no feedback at all.
     */
    fun deleteWithUndo(
        delete: () -> Unit,
        restore: () -> Unit,
        message: String = ruleRemovedMessage,
        // Runs once the Undo is gone unused (a trusted entry's photo and ring sound go then).
        settled: () -> Unit = {},
    ) {
        delete()
        hapticTick(context)
        scope.launch {
            snackbarHost.currentSnackbarData?.dismiss()
            val result =
                snackbarHost.showSnackbar(
                    message = message,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) restore() else settled()
        }
    }

    fun removeBlockedNumberWithUndo(number: SpamNumber) {
        viewModel.unblockNumber(number)
        hapticTick(context)
        scope.launch {
            snackbarHost.currentSnackbarData?.dismiss()
            val result =
                snackbarHost.showSnackbar(
                    message = numberRemovedMessage,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) {
                // Re-insert the exact row so a temporary block keeps its expiry
                // instead of coming back as a permanent block.
                viewModel.restoreBlockedNumber(number)
            }
        }
    }

    val politicalPreset = KeywordPreset.POLITICAL
    val politicalPresetRules = remember(keywordRules) { politicalPreset.rulesIn(keywordRules) }
    val politicalPresetMissing = remember(keywordRules) { politicalPreset.missingFrom(keywordRules.map { it.keyword }).size }

    fun addPoliticalPreset() {
        val resources = context.resources
        viewModel.addKeywordPreset(politicalPreset) { added ->
            hapticTick(context)
            val message =
                if (added == 0) {
                    resources.getString(R.string.keyword_preset_political_already)
                } else {
                    resources.getQuantityString(R.plurals.keyword_preset_political_added, added, added)
                }
            scope.launch {
                snackbarHost.currentSnackbarData?.dismiss()
                snackbarHost.showSnackbar(message, duration = SnackbarDuration.Short)
            }
        }
    }

    /** Takes out only the rules the preset added, with one Undo for all of them. */
    fun removePoliticalPreset() {
        val rows = politicalPresetRules
        if (rows.isEmpty()) return
        deleteWithUndo(
            delete = { rows.forEach { viewModel.deleteKeywordRule(it) } },
            restore = { rows.forEach { viewModel.restoreKeywordRule(it) } },
            message = context.resources.getQuantityString(R.plurals.blocklist_selection_removed, rows.size, rows.size),
        )
    }

    /** Unblocks or deletes every selected row with one Undo that brings them all back. */
    fun removeSelected() {
        val ids = selectedIds
        selectedIds = emptySet()
        val resources = context.resources

        fun <T> removeRules(
            rows: List<T>,
            delete: (T) -> Unit,
            restore: (T) -> Unit,
            settled: () -> Unit = {},
        ) = deleteWithUndo(
            delete = { rows.forEach(delete) },
            restore = { rows.forEach(restore) },
            message = resources.getQuantityString(R.plurals.blocklist_selection_removed, rows.size, rows.size),
            settled = settled,
        )

        when (tabIndex) {
            BLOCKLIST_TAB_BLOCKED -> {
                val rows = userBlocked.filter { it.id in ids }
                deleteWithUndo(
                    delete = { rows.forEach { viewModel.unblockNumber(it) } },
                    // The exact rows come back, so temporary blocks keep their expiry.
                    restore = { rows.forEach { viewModel.restoreBlockedNumber(it) } },
                    message = resources.getQuantityString(R.plurals.blocklist_selection_unblocked, rows.size, rows.size),
                )
            }

            BLOCKLIST_TAB_WILDCARDS -> {
                removeRules(wildcardRules.filter { it.id in ids }, { viewModel.deleteWildcardRule(it) }, { viewModel.restoreWildcardRule(it) })
            }

            BLOCKLIST_TAB_RANGES -> {
                removeRules(hashWildcardRules.filter { it.id in ids }, { viewModel.deleteHashWildcardRule(it) }, { viewModel.restoreHashWildcardRule(it) })
            }

            BLOCKLIST_TAB_KEYWORDS -> {
                removeRules(keywordRules.filter { it.id in ids }, { viewModel.deleteKeywordRule(it) }, { viewModel.restoreKeywordRule(it) })
            }

            BLOCKLIST_TAB_WHITELIST -> {
                val rows = whitelistEntries.filter { it.id in ids }
                val remove = {
                    removeRules(
                        rows,
                        { viewModel.removeFromWhitelist(it) },
                        { viewModel.restoreWhitelistEntry(it) },
                        settled = { viewModel.forgetTrustedMediaOf(rows) },
                    )
                }
                if (rows.any { it.pinGuarded }) pinGuard(remove) else remove()
            }
        }
    }

    val workspace =
        when (tabIndex) {
            BLOCKLIST_TAB_BLOCKED -> {
                BlocklistWorkspaceModel(
                    title = stringResource(R.string.blocklist_overview_blocked_title),
                    subtitle = stringResource(R.string.blocklist_overview_blocked_subtitle),
                    count = userBlocked.size + inboundOnlyNumbers.size,
                    accentColor = CatRed,
                    icon = Icons.Default.Block,
                    addActionLabel = stringResource(R.string.blocklist_action_add_number),
                    primaryUtilityLabel = stringResource(R.string.blocklist_action_import),
                    onPrimaryUtility = {
                        // Match the backup restore picker: many providers report
                        // .json downloads as application/octet-stream, which made
                        // those files unselectable here but selectable there.
                        // No PIN: an import skips trusted numbers instead of replacing them.
                        importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    },
                    secondaryUtilityLabel =
                        userBlocked.takeIf { it.isNotEmpty() }?.let {
                            stringResource(R.string.blocklist_action_export)
                        },
                    onSecondaryUtility =
                        userBlocked.takeIf { it.isNotEmpty() }?.let {
                            { viewModel.exportBlocklist() }
                        },
                )
            }

            BLOCKLIST_TAB_WILDCARDS -> {
                BlocklistWorkspaceModel(
                    title = stringResource(R.string.blocklist_overview_wildcards_title),
                    subtitle = stringResource(R.string.blocklist_overview_wildcards_subtitle),
                    count = wildcardRules.size,
                    accentColor = CatYellow,
                    icon = Icons.Default.FilterAlt,
                    addActionLabel = stringResource(R.string.blocklist_action_add_wildcard),
                )
            }

            BLOCKLIST_TAB_RANGES -> {
                BlocklistWorkspaceModel(
                    title = stringResource(R.string.blocklist_overview_ranges_title),
                    subtitle = stringResource(R.string.blocklist_overview_ranges_subtitle),
                    count = hashWildcardRules.size,
                    accentColor = CatPeach,
                    icon = Icons.Default.Tune,
                    addActionLabel = stringResource(R.string.blocklist_action_add_range),
                )
            }

            BLOCKLIST_TAB_KEYWORDS -> {
                BlocklistWorkspaceModel(
                    title = stringResource(R.string.blocklist_overview_keywords_title),
                    subtitle = stringResource(R.string.blocklist_overview_keywords_subtitle),
                    count = keywordRules.size,
                    accentColor = CatMauve,
                    icon = Icons.Default.TextFields,
                    addActionLabel = stringResource(R.string.blocklist_action_add_keyword),
                    primaryUtilityLabel = stringResource(R.string.blocklist_action_import),
                    onPrimaryUtility = { keywordImportLauncher.launch(KeywordListTransfer.importMimeTypes) },
                    secondaryUtilityLabel =
                        keywordRules.takeIf { it.isNotEmpty() }?.let {
                            stringResource(R.string.blocklist_action_export)
                        },
                    secondaryUtilityOptions =
                        listOf(
                            stringResource(R.string.trusted_export_csv) to { viewModel.exportKeywords(KeywordListTransfer.FORMAT_CSV) },
                            stringResource(R.string.trusted_export_json) to { viewModel.exportKeywords(KeywordListTransfer.FORMAT_JSON) },
                            stringResource(R.string.keyword_export_txt) to { viewModel.exportKeywords(KeywordListTransfer.FORMAT_TXT) },
                        ),
                )
            }

            BLOCKLIST_TAB_WHITELIST -> {
                BlocklistWorkspaceModel(
                    title = stringResource(R.string.blocklist_overview_whitelist_title),
                    subtitle = stringResource(R.string.blocklist_overview_whitelist_subtitle),
                    count = whitelistEntries.size,
                    accentColor = CatGreen,
                    icon = Icons.Default.CheckCircle,
                    addActionLabel = stringResource(R.string.blocklist_action_add_trusted),
                    primaryUtilityLabel = stringResource(R.string.blocklist_action_import),
                    onPrimaryUtility = { trustedImportLauncher.launch(TrustedListTransfer.importMimeTypes) },
                    secondaryUtilityLabel =
                        whitelistEntries.takeIf { it.isNotEmpty() }?.let {
                            stringResource(R.string.blocklist_action_export)
                        },
                    secondaryUtilityOptions =
                        listOf(
                            stringResource(R.string.trusted_export_csv) to { viewModel.exportTrusted(TrustedListTransfer.FORMAT_CSV) },
                            stringResource(R.string.trusted_export_json) to { viewModel.exportTrusted(TrustedListTransfer.FORMAT_JSON) },
                        ),
                )
            }

            else -> {
                BlocklistWorkspaceModel(
                    title = stringResource(R.string.blocklist_overview_database_title),
                    subtitle = stringResource(R.string.blocklist_overview_database_subtitle),
                    count = spamCount ?: 0,
                    accentColor = CatBlue,
                    icon = Icons.Default.Storage,
                )
            }
        }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val short = isShortContent(maxHeight, LocalDensity.current.fontScale)
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.blocklist_heading),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = CatText,
                )
                // A short screen drops the intro and the card's explanation so an
                // empty tab's card fits above the Add button.
                if (!short) {
                    Text(
                        stringResource(R.string.blocklist_intro),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
            }
            BlocklistOverviewCard(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                workspace = workspace,
                compact = short,
            )

            if (ruleConflicts.isNotEmpty()) {
                RuleConflictAuditCard(
                    conflicts = ruleConflicts,
                    onOpenRules = { kind ->
                        tabIndex =
                            when (kind) {
                                StandingRuleConflictKind.WHITELIST_VS_EXACT -> BLOCKLIST_TAB_WHITELIST
                                StandingRuleConflictKind.WILDCARD_VS_EXACT -> BLOCKLIST_TAB_WILDCARDS
                                StandingRuleConflictKind.PREFIX_VS_HASH -> BLOCKLIST_TAB_RANGES
                            }
                    },
                    onDismiss = { viewModel.dismissRuleConflict(it.key) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            PrimaryScrollableTabRow(
                selectedTabIndex = tabIndex,
                containerColor = com.sysadmindoc.callshield.ui.theme.Black,
                contentColor = CatText,
                edgePadding = 8.dp,
                divider = {},
                // Selection is already communicated by label colour. A custom
                // full-width indicator rendered as a solid accent slab on
                // current Material 3, obscuring the content below the tabs.
                indicator = {},
            ) {
                Tab(
                    selected = tabIndex == BLOCKLIST_TAB_BLOCKED,
                    onClick = { tabIndex = BLOCKLIST_TAB_BLOCKED },
                    selectedContentColor = CatGreen,
                    unselectedContentColor = CatSubtext,
                    text = {
                        RuleTabLabel(
                            stringResource(R.string.blocklist_tab_blocked_short),
                            tabIndex == BLOCKLIST_TAB_BLOCKED,
                        )
                    },
                )
                Tab(
                    selected = tabIndex == BLOCKLIST_TAB_WILDCARDS,
                    onClick = { tabIndex = BLOCKLIST_TAB_WILDCARDS },
                    selectedContentColor = CatGreen,
                    unselectedContentColor = CatSubtext,
                    text = {
                        RuleTabLabel(
                            stringResource(R.string.blocklist_tab_wildcards_short),
                            tabIndex == BLOCKLIST_TAB_WILDCARDS,
                        )
                    },
                )
                Tab(
                    selected = tabIndex == BLOCKLIST_TAB_RANGES,
                    onClick = { tabIndex = BLOCKLIST_TAB_RANGES },
                    selectedContentColor = CatGreen,
                    unselectedContentColor = CatSubtext,
                    text = {
                        RuleTabLabel(
                            stringResource(R.string.blocklist_tab_ranges_short),
                            tabIndex == BLOCKLIST_TAB_RANGES,
                        )
                    },
                )
                Tab(
                    selected = tabIndex == BLOCKLIST_TAB_KEYWORDS,
                    onClick = { tabIndex = BLOCKLIST_TAB_KEYWORDS },
                    selectedContentColor = CatGreen,
                    unselectedContentColor = CatSubtext,
                    text = {
                        RuleTabLabel(
                            stringResource(R.string.blocklist_tab_keywords_short),
                            tabIndex == BLOCKLIST_TAB_KEYWORDS,
                        )
                    },
                )
                Tab(
                    selected = tabIndex == BLOCKLIST_TAB_WHITELIST,
                    onClick = { tabIndex = BLOCKLIST_TAB_WHITELIST },
                    selectedContentColor = CatGreen,
                    unselectedContentColor = CatSubtext,
                    text = {
                        RuleTabLabel(
                            stringResource(R.string.blocklist_tab_whitelist_short),
                            tabIndex == BLOCKLIST_TAB_WHITELIST,
                        )
                    },
                )
                Tab(
                    selected = tabIndex == BLOCKLIST_TAB_DATABASE,
                    onClick = { tabIndex = BLOCKLIST_TAB_DATABASE },
                    selectedContentColor = CatGreen,
                    unselectedContentColor = CatSubtext,
                    text = {
                        RuleTabLabel(
                            stringResource(R.string.blocklist_tab_database_short),
                            tabIndex == BLOCKLIST_TAB_DATABASE,
                        )
                    },
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                when (tabIndex) {
                    BLOCKLIST_TAB_BLOCKED -> {
                        if (userBlocked.isEmpty() && inboundOnlyNumbers.isEmpty()) {
                            EmptyStateCard(
                                compact = short,
                                clearOfAddButton = true,
                                title = stringResource(R.string.blocklist_empty_blocked),
                                subtitle = stringResource(R.string.blocklist_empty_blocked_sub),
                                icon = Icons.Default.Block,
                                accentColor = CatRed,
                            )
                        } else {
                            // A new sort starts at the top of its list.
                            val blockedListState = rememberSaveable(blocklistSort, saver = LazyListState.Saver) { LazyListState() }
                            LazyColumn(
                                state = blockedListState,
                                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 104.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                // The chips scroll away with the list, so a short screen
                                // keeps its rows clear of the Add button. One row has
                                // nothing to sort.
                                if (inboundOnlyNumbers.isNotEmpty()) {
                                    item(key = "inbound_only_header") {
                                        SectionHeader(stringResource(R.string.inbound_only_section), CatPeach)
                                    }
                                    items(inboundOnlyNumbers, key = { "inbound_only:${it.number}" }) { entry ->
                                        InboundOnlyItem(
                                            entry = entry,
                                            onRemove = {
                                                deleteWithUndo(
                                                    delete = { viewModel.unmarkInboundOnly(entry.number) },
                                                    restore = { viewModel.restoreInboundOnly(entry) },
                                                    message = inboundOnlyRemovedMessage,
                                                )
                                            },
                                        )
                                    }
                                    if (userBlocked.isNotEmpty()) {
                                        item(key = "blocked_header") {
                                            SectionHeader(stringResource(R.string.blocklist_overview_blocked_title), CatRed)
                                        }
                                    }
                                }
                                if (userBlocked.size > 1) {
                                    item(key = "sort") {
                                        ChoiceChipRow(
                                            options = BlocklistSort.entries,
                                            selected = blocklistSort,
                                            label = { blocklistSortLabel(it) },
                                            onSelect = { viewModel.setBlocklistSort(it) },
                                            contentPadding = PaddingValues(0.dp),
                                        )
                                    }
                                }
                                items(userBlocked, key = { it.id }) { number ->
                                    SelectableRuleRow(
                                        label = PhoneFormatter.formatIsolated(number.number),
                                        selecting = selecting,
                                        selected = number.id in selectedIds,
                                        onSelect = { toggleSelected(number.id) },
                                    ) {
                                        SwipeToRemoveBlocklistItem(
                                            number = number,
                                            onRemove = { removeBlockedNumberWithUndo(number) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    BLOCKLIST_TAB_WILDCARDS -> {
                        if (wildcardRules.isEmpty()) {
                            EmptyStateCard(
                                compact = short,
                                clearOfAddButton = true,
                                title = stringResource(R.string.blocklist_empty_wildcards),
                                subtitle = stringResource(R.string.blocklist_empty_wildcards_sub),
                                icon = Icons.Default.FilterAlt,
                                accentColor = CatYellow,
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 104.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(wildcardRules, key = { it.id }) { rule ->
                                    SelectableRuleRow(
                                        label = rule.pattern,
                                        selecting = selecting,
                                        selected = rule.id in selectedIds,
                                        onSelect = { toggleSelected(rule.id) },
                                    ) {
                                        WildcardRuleItem(
                                            rule = rule,
                                            onToggle = { viewModel.toggleWildcardRule(rule.id, it) },
                                            onRenew = { viewModel.renewWildcardRule(rule.id, it) },
                                            onDelete = {
                                                deleteWithUndo(
                                                    delete = { viewModel.deleteWildcardRule(rule) },
                                                    restore = { viewModel.restoreWildcardRule(rule) },
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    BLOCKLIST_TAB_RANGES -> {
                        if (hashWildcardRules.isEmpty()) {
                            EmptyStateCard(
                                compact = short,
                                clearOfAddButton = true,
                                title = stringResource(R.string.blocklist_empty_ranges),
                                subtitle = stringResource(R.string.blocklist_empty_ranges_sub),
                                icon = Icons.Default.Tune,
                                accentColor = CatPeach,
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 104.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(hashWildcardRules, key = { it.id }) { rule ->
                                    SelectableRuleRow(
                                        label = rule.pattern,
                                        selecting = selecting,
                                        selected = rule.id in selectedIds,
                                        onSelect = { toggleSelected(rule.id) },
                                    ) {
                                        HashWildcardRuleItem(
                                            rule = rule,
                                            onToggle = { viewModel.toggleHashWildcardRule(rule.id, it) },
                                            onRenew = { viewModel.renewHashWildcardRule(rule.id, it) },
                                            onDelete = {
                                                deleteWithUndo(
                                                    delete = { viewModel.deleteHashWildcardRule(rule) },
                                                    restore = { viewModel.restoreHashWildcardRule(rule) },
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    BLOCKLIST_TAB_KEYWORDS -> {
                        if (keywordRules.isEmpty()) {
                            EmptyStateCard(
                                compact = short,
                                clearOfAddButton = true,
                                title = stringResource(R.string.blocklist_empty_keywords),
                                subtitle = stringResource(R.string.blocklist_empty_keywords_sub),
                                icon = Icons.Default.TextFields,
                                accentColor = CatMauve,
                                action = {
                                    TextButton(onClick = { addPoliticalPreset() }) {
                                        Text(stringResource(R.string.keyword_preset_political_add), color = CatMauve)
                                    }
                                },
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 104.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (!selecting) {
                                    item(key = KEYWORD_PRESET_CARD_KEY) {
                                        KeywordPresetCard(
                                            rulesInList = politicalPresetRules.size,
                                            missing = politicalPresetMissing,
                                            onAdd = { addPoliticalPreset() },
                                            onRemove = { removePoliticalPreset() },
                                        )
                                    }
                                }
                                items(keywordRules, key = { it.id }) { rule ->
                                    SelectableRuleRow(
                                        label = rule.keyword,
                                        selecting = selecting,
                                        selected = rule.id in selectedIds,
                                        onSelect = { toggleSelected(rule.id) },
                                    ) {
                                        KeywordRuleItem(
                                            rule = rule,
                                            onToggle = { viewModel.toggleKeywordRule(rule.id, it) },
                                            onDelete = {
                                                deleteWithUndo(
                                                    delete = { viewModel.deleteKeywordRule(rule) },
                                                    restore = { viewModel.restoreKeywordRule(rule) },
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    BLOCKLIST_TAB_WHITELIST -> {
                        if (whitelistEntries.isEmpty()) {
                            EmptyStateCard(
                                compact = short,
                                clearOfAddButton = true,
                                title = stringResource(R.string.blocklist_empty_whitelist),
                                subtitle = stringResource(R.string.blocklist_empty_whitelist_sub),
                                icon = Icons.Default.CheckCircle,
                                accentColor = CatGreen,
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 104.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                item(key = "trusted_header") {
                                    TrustedListHeader(query = trustedQuery, onQueryChange = { trustedQuery = it })
                                }
                                if (shownTrusted.isEmpty()) {
                                    item(key = "trusted_none") {
                                        Text(
                                            stringResource(R.string.trusted_search_none, trustedQuery.trim()),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = CatSubtext,
                                            modifier = Modifier.padding(vertical = 12.dp),
                                        )
                                    }
                                }
                                items(shownTrusted, key = { it.id }) { entry ->
                                    SelectableRuleRow(
                                        label = entry.name.ifBlank { PhoneFormatter.formatIsolated(entry.number) },
                                        selecting = selecting,
                                        selected = entry.id in selectedIds,
                                        onSelect = { toggleSelected(entry.id) },
                                    ) {
                                        WhitelistItem(
                                            entry = entry,
                                            onRemove = {
                                                val remove = {
                                                    deleteWithUndo(
                                                        delete = { viewModel.removeFromWhitelist(entry) },
                                                        restore = { viewModel.restoreWhitelistEntry(entry) },
                                                        settled = { viewModel.forgetTrustedMediaOf(listOf(entry)) },
                                                    )
                                                }
                                                if (entry.pinGuarded) pinGuard(remove) else remove()
                                            },
                                            onToggleEmergency = { viewModel.toggleWhitelistEmergency(entry.id, !entry.isEmergency) },
                                            onEdit = { renamingTrustedId = entry.id },
                                            onSetRange = { digits -> viewModel.setWhitelistRange(entry.id, digits) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        // Only composed when the Database tab is active, so the
                        // full-table query is subscribed only while it's shown.
                        DatabaseTabContent(viewModel)
                    }
                }

                if (selecting) {
                    val unblocking = tabIndex == BLOCKLIST_TAB_BLOCKED
                    SelectionActionBar(
                        count = selectedCount,
                        actionLabel = stringResource(if (unblocking) R.string.blocklist_selection_unblock else R.string.blocklist_selection_delete),
                        actionIcon = if (unblocking) Icons.Default.RemoveCircleOutline else Icons.Default.Delete,
                        onCancel = { selectedIds = emptySet() },
                        onAction = { removeSelected() },
                        // Same place and size as the Add button it stands in for.
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                } else {
                    workspace.addActionLabel?.let { addLabel ->
                        PremiumActionButton(
                            label = addLabel,
                            icon = Icons.Default.Add,
                            color = CatGreen,
                            onClick = {
                                when (tabIndex) {
                                    BLOCKLIST_TAB_BLOCKED -> showAddDialog = true
                                    BLOCKLIST_TAB_WILDCARDS -> showWildcardDialog = true
                                    BLOCKLIST_TAB_RANGES -> showRangeDialog = true
                                    BLOCKLIST_TAB_KEYWORDS -> showKeywordDialog = true
                                    BLOCKLIST_TAB_WHITELIST -> showWhitelistDialog = true
                                }
                            },
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 16.dp)
                                    .heightIn(min = 54.dp),
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHost,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    // The Add button (or the selection bar in its place) is 54dp
                    // tall with 16dp below it, so the bar rises 8dp above it
                    // instead of covering it.
                    .padding(
                        start = 16.dp,
                        top = 12.dp,
                        end = 16.dp,
                        bottom = if (workspace.addActionLabel != null || selecting) 78.dp else 12.dp,
                    ).testTag(BLOCKLIST_SNACKBAR_HOST_TAG),
        )
    }

    val numberBlockedMessage = stringResource(R.string.blocklist_number_blocked)
    val ruleAddedMessage = stringResource(R.string.blocklist_rule_added)
    val emergencyContactsAddedMessage = stringResource(R.string.emergency_contacts_added)
    val numberWhitelistedMessage = stringResource(R.string.blocklist_number_whitelisted)
    val keywordRuleAddedMessage = stringResource(R.string.blocklist_keyword_rule_added)
    val inboundOnlyMarkedMessage = stringResource(R.string.inbound_only_marked)

    if (showAddDialog) {
        AddNumberDialog(
            existingWhitelist = whitelistEntries,
            onDismiss = { showAddDialog = false },
            onMarkInboundOnly = { number, description ->
                showAddDialog = false
                scope.launch {
                    if (viewModel.markInboundOnly(number, description) != null) {
                        hapticConfirm(context)
                        snackbarHost.showSnackbar(inboundOnlyMarkedMessage, duration = SnackbarDuration.Short)
                    }
                }
            },
        ) { number, description ->
            // The dialog goes first: the PIN sheet would open behind it.
            showAddDialog = false
            blockGuard(listOf(number)) {
                viewModel.blockNumber(number, description = description)
                hapticConfirm(context)
                scope.launch {
                    snackbarHost.showSnackbar(
                        numberBlockedMessage,
                        duration = SnackbarDuration.Short,
                    )
                }
            }
        }
    }
    if (showWildcardDialog) {
        AddWildcardDialog(
            existingWhitelist = whitelistEntries,
            onDismiss = { showWildcardDialog = false },
        ) { pattern, isRegex, description, schedule, lastsMillis ->
            viewModel.addWildcardRule(pattern, isRegex, description, schedule, lastsMillis)
            showWildcardDialog = false
            hapticTick(context)
            scope.launch {
                snackbarHost.showSnackbar(
                    ruleAddedMessage,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }
    if (showRangeDialog) {
        AddHashWildcardDialog(
            existing = hashWildcardRules,
            existingWhitelist = whitelistEntries,
            onDismiss = { showRangeDialog = false },
        ) { pattern, description, schedule, lastsMillis ->
            viewModel.addHashWildcardRule(pattern, description, schedule, lastsMillis)
            showRangeDialog = false
            hapticTick(context)
            scope.launch {
                snackbarHost.showSnackbar(
                    ruleAddedMessage,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }
    if (showWhitelistDialog) {
        AddWhitelistDialog(
            existingBlocks = userBlocked,
            existingWildcardRules = wildcardRules,
            existingHashWildcardRules = hashWildcardRules,
            onDismiss = { showWhitelistDialog = false },
        ) { number, name, description, emergency ->
            viewModel.addToWhitelist(number, description, isEmergency = emergency, name = name)
            showWhitelistDialog = false
            hapticTick(context)
            val message =
                if (emergency) {
                    emergencyContactsAddedMessage
                } else {
                    numberWhitelistedMessage
                }
            scope.launch { snackbarHost.showSnackbar(message, duration = SnackbarDuration.Short) }
        }
    }
    val renaming = renamingTrustedId?.let { id -> whitelistEntries.firstOrNull { it.id == id } }
    val trustedMedia =
        remember(viewModel, pinGuard) {
            TrustedMediaActions(
                guard = pinGuard,
                setPhoto = viewModel::setTrustedPhoto,
                removePhoto = viewModel::removeTrustedPhoto,
                setRing = viewModel::setTrustedRing,
                removeRing = viewModel::removeTrustedRing,
                saveRingCopy = viewModel::saveTrustedRingCopy,
            )
        }
    if (renaming != null) {
        val nameSavedMessage = stringResource(R.string.trusted_name_saved)
        EditTrustedNameDialog(
            entry = renaming,
            onDismiss = { renamingTrustedId = null },
            media = trustedMedia,
        ) { name, note, reminder ->
            val save = {
                renamingTrustedId = null
                hapticTick(context)
                scope.launch {
                    val previous = viewModel.renameTrusted(renaming.id, name, note, reminder) ?: return@launch
                    snackbarHost.currentSnackbarData?.dismiss()
                    val result = snackbarHost.showSnackbar(nameSavedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Short)
                    if (result == SnackbarResult.ActionPerformed) viewModel.restoreTrustedName(previous)
                }
                Unit
            }
            if (TrustedReminder.lowersProtection(renaming.reminder, reminder)) pinGuard(save) else save()
        }
    }
    if (showKeywordDialog) {
        AddKeywordDialog(onDismiss = { showKeywordDialog = false }) { keyword, caseSensitive, ignoreAccents, description, schedule ->
            viewModel.addKeywordRule(keyword, caseSensitive, description, schedule, ignoreAccents)
            showKeywordDialog = false
            hapticTick(context)
            scope.launch {
                snackbarHost.showSnackbar(
                    keywordRuleAddedMessage,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }
}
