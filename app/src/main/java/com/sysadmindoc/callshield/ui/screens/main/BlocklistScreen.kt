package com.sysadmindoc.callshield.ui.screens.main

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.PhoneDisabled
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.DatabaseSourceFilter
import com.sysadmindoc.callshield.data.DatabaseTypeFilter
import com.sysadmindoc.callshield.data.ExistingBlockRules
import com.sysadmindoc.callshield.data.HashWildcardMatcher
import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.RuleConflict
import com.sysadmindoc.callshield.data.RuleConflictAnalyzer
import com.sysadmindoc.callshield.data.RuleConflictRule
import com.sysadmindoc.callshield.data.RuleConflictWinner
import com.sysadmindoc.callshield.data.StandingRuleConflict
import com.sysadmindoc.callshield.data.StandingRuleConflictKind
import com.sysadmindoc.callshield.data.TimeSchedule
import com.sysadmindoc.callshield.data.TrustedListTransfer
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.SelectableRow
import com.sysadmindoc.callshield.ui.accessibleSwipeActions
import com.sysadmindoc.callshield.ui.firstPageFailed
import com.sysadmindoc.callshield.ui.isStaleFor
import com.sysadmindoc.callshield.ui.rememberCanonicalNumber
import com.sysadmindoc.callshield.ui.singleChoiceChip
import com.sysadmindoc.callshield.ui.spamTypeLabelRes
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatOverlay
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.FramedEmptyState
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import com.sysadmindoc.callshield.ui.theme.PremiumCompactButton
import com.sysadmindoc.callshield.ui.theme.PremiumIconTile
import com.sysadmindoc.callshield.ui.theme.SectionHeader
import com.sysadmindoc.callshield.ui.theme.ShapeLg
import com.sysadmindoc.callshield.ui.theme.StatusPill
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.ui.theme.hapticConfirm
import com.sysadmindoc.callshield.ui.theme.hapticTick
import com.sysadmindoc.callshield.ui.theme.isShortContent
import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.hasMinAsciiDigits
import com.sysadmindoc.callshield.util.sanitizePhoneNumberInput
import kotlinx.coroutines.launch
import java.text.NumberFormat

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

private data class BlocklistWorkspaceModel(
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
            if (result == SnackbarResult.ActionPerformed) restore()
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
        ) = deleteWithUndo(
            delete = { rows.forEach(delete) },
            restore = { rows.forEach(restore) },
            message = resources.getQuantityString(R.plurals.blocklist_selection_removed, rows.size, rows.size),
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
                removeRules(whitelistEntries.filter { it.id in ids }, { viewModel.removeFromWhitelist(it) }, { viewModel.restoreWhitelistEntry(it) })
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
                    count = spamCount,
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
                                                deleteWithUndo(
                                                    delete = { viewModel.removeFromWhitelist(entry) },
                                                    restore = { viewModel.restoreWhitelistEntry(entry) },
                                                )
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
                                    .height(54.dp),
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
            viewModel.blockNumber(number, description = description)
            showAddDialog = false
            hapticConfirm(context)
            scope.launch {
                snackbarHost.showSnackbar(
                    numberBlockedMessage,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }
    if (showWildcardDialog) {
        AddWildcardDialog(
            existingWhitelist = whitelistEntries,
            onDismiss = { showWildcardDialog = false },
        ) { pattern, isRegex, description, schedule ->
            viewModel.addWildcardRule(pattern, isRegex, description, schedule)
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
        ) { pattern, description, schedule ->
            viewModel.addHashWildcardRule(pattern, description, schedule)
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
    if (renaming != null) {
        val nameSavedMessage = stringResource(R.string.trusted_name_saved)
        EditTrustedNameDialog(
            entry = renaming,
            onDismiss = { renamingTrustedId = null },
        ) { name, note ->
            renamingTrustedId = null
            hapticTick(context)
            scope.launch {
                val previous = viewModel.renameTrusted(renaming.id, name, note) ?: return@launch
                snackbarHost.currentSnackbarData?.dismiss()
                val result = snackbarHost.showSnackbar(nameSavedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) viewModel.restoreTrustedName(previous)
            }
        }
    }
    if (showKeywordDialog) {
        AddKeywordDialog(onDismiss = { showKeywordDialog = false }) { keyword, caseSensitive, description, schedule ->
            viewModel.addKeywordRule(keyword, caseSensitive, description, schedule)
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

@Composable
private fun BlocklistOverviewCard(
    workspace: BlocklistWorkspaceModel,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    PremiumCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionHeader(workspace.title, CatGreen)
            Text(
                text =
                    if (workspace.addActionLabel == null) {
                        pluralStringResource(R.plurals.blocklist_count_saved, workspace.count, workspace.count)
                    } else {
                        pluralStringResource(R.plurals.blocklist_count_active_rules, workspace.count, workspace.count)
                    },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = CatText,
            )
            if (!compact) {
                Text(workspace.subtitle, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                workspace.primaryUtilityLabel?.let { label ->
                    PremiumCompactButton(
                        label = label,
                        icon = Icons.Default.FileOpen,
                        color = CatGreen,
                        onClick = { workspace.onPrimaryUtility?.invoke() },
                    )
                }
                workspace.secondaryUtilityLabel?.let { label ->
                    var showOptions by remember { mutableStateOf(false) }
                    Box {
                        PremiumCompactButton(
                            label = label,
                            icon = Icons.Default.Share,
                            color = CatGreen,
                            onClick = {
                                if (workspace.secondaryUtilityOptions.isEmpty()) {
                                    workspace.onSecondaryUtility?.invoke()
                                } else {
                                    showOptions = true
                                }
                            },
                        )
                        DropdownMenu(expanded = showOptions, onDismissRequest = { showOptions = false }) {
                            workspace.secondaryUtilityOptions.forEach { (optionLabel, onPick) ->
                                DropdownMenuItem(
                                    text = { Text(optionLabel) },
                                    onClick = {
                                        showOptions = false
                                        onPick()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleConflictAuditCard(
    conflicts: List<StandingRuleConflict>,
    onOpenRules: (StandingRuleConflictKind) -> Unit,
    onDismiss: (StandingRuleConflict) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier.testTag("blocklist_conflict_audit"),
        color = CatYellow.copy(alpha = 0.12f),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PriorityHigh, contentDescription = null, tint = CatYellow)
                Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(
                        text = pluralStringResource(R.plurals.rule_conflict_count, conflicts.size, conflicts.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = CatText,
                    )
                    Text(
                        text = stringResource(R.string.rule_conflict_audit_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(
                        text =
                            stringResource(
                                if (expanded) R.string.rule_conflict_hide else R.string.rule_conflict_review,
                            ),
                        color = CatYellow,
                    )
                }
            }
            if (expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    conflicts.forEach { conflict ->
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(
                                        onClickLabel = stringResource(R.string.rule_conflict_open),
                                        role = Role.Button,
                                    ) { onOpenRules(conflict.kind) }
                                    .padding(top = 8.dp),
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        R.string.rule_conflict_audit_pair,
                                        conflict.winningRule,
                                        conflict.winnerPriority,
                                        conflict.overriddenRule,
                                        conflict.overriddenPriority,
                                    ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = CatText,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(R.string.rule_conflict_audit_sample, PhoneFormatter.formatIsolated(conflict.sampleNumber)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CatSubtext,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { onOpenRules(conflict.kind) }) {
                                    Text(stringResource(R.string.rule_conflict_open), color = CatYellow)
                                }
                                IconButton(
                                    onClick = { onDismiss(conflict) },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.rule_conflict_dismiss),
                                        tint = CatSubtext,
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
private fun RuleTabLabel(
    label: String,
    selected: Boolean,
) {
    Surface(
        color = if (selected) CatGreen.copy(alpha = 0.12f) else SurfaceBright,
        shape = RoundedCornerShape(ShapeLg),
        border = BorderStroke(1.dp, if (selected) CatGreen else CatOverlay.copy(alpha = 0.3f)),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) CatText else CatSubtext,
        )
    }
}

@Composable
private fun EmptyStateCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    onRetry: (() -> Unit)? = null,
    compact: Boolean = false,
    clearOfAddButton: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    FramedEmptyState(
        title = title,
        subtitle = subtitle,
        icon = icon,
        accentColor = accentColor,
        iconDescription = stringResource(R.string.cd_empty_list),
        // The Add button is 54dp tall with 16dp below it.
        modifier = if (clearOfAddButton) Modifier.padding(bottom = 70.dp) else Modifier,
        compact = compact,
        action =
            action ?: onRetry?.let { retry ->
                {
                    TextButton(onClick = retry) {
                        Text(stringResource(R.string.blocklist_retry), color = accentColor)
                    }
                }
            },
    )
}

/** A rule row a long press selects; see [SelectableRow]. */
@Composable
private fun SelectableRuleRow(
    label: String,
    selecting: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    content: @Composable () -> Unit,
) {
    SelectableRow(
        label = label,
        selecting = selecting,
        selected = selected,
        onSelect = onSelect,
        modifier = Modifier.testTag(BLOCKLIST_SELECTABLE_ROW_TAG),
        content = content,
    )
}

/** Stands in for the Add button while rows are selected. */
@Composable
private fun SelectionActionBar(
    count: Int,
    actionLabel: String,
    actionIcon: ImageVector,
    onCancel: () -> Unit,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.testTag(BLOCKLIST_SELECTION_BAR_TAG),
        shape = RoundedCornerShape(ShapeLg),
        color = SurfaceBright,
        border = BorderStroke(1.dp, CatRed.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = 54.dp)
                    .padding(start = 4.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.dialog_cancel), color = CatSubtext, fontWeight = FontWeight.SemiBold)
            }
            Text(
                pluralStringResource(R.plurals.blocklist_selection_count, count, count),
                // TalkBack reads the new count as rows are picked.
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                color = CatText,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall,
            )
            PremiumActionButton(
                label = actionLabel,
                icon = actionIcon,
                color = CatRed,
                onClick = onAction,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("DEPRECATION")
@Composable
internal fun SwipeToRemoveBlocklistItem(
    number: SpamNumber,
    onRemove: () -> Unit,
) {
    var removalHandled by remember(number.id) { mutableStateOf(false) }
    val currentOnRemove by rememberUpdatedState(onRemove)

    fun removeOnce(): Boolean {
        if (removalHandled) return false
        removalHandled = true
        currentOnRemove()
        return true
    }

    val unblockActionLabel = stringResource(R.string.cd_unblock)

    val dismissState =
        rememberSwipeToDismissBoxState(
            confirmValueChange = { targetValue ->
                if (targetValue == SwipeToDismissBoxValue.EndToStart && !removalHandled) {
                    removeOnce()
                    // Keep the reusable saveable state settled so Undo can
                    // reinsert this same item id without immediately removing it.
                    false
                } else {
                    true
                }
            },
        )
    SwipeToDismissBox(
        state = dismissState,
        modifier =
            Modifier
                .testTag(BLOCKLIST_SWIPE_ITEM_TAG)
                // The visual swipe is a convenience, never the only path to
                // the destructive action for switch-access users.
                .accessibleSwipeActions(
                    listOf(
                        CustomAccessibilityAction(unblockActionLabel) {
                            removeOnce()
                        },
                    ),
                ),
        backgroundContent = {
            val active = dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) CatRed.copy(alpha = 0.28f) else SurfaceBright)
                        .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Default.Delete, null, tint = CatText)
            }
        },
    ) {
        BlocklistItem(number, onUnblock = onRemove)
    }
}

@Composable
fun BlocklistItem(
    number: SpamNumber,
    onUnblock: () -> Unit,
) {
    PremiumCard(cornerRadius = 12.dp, accentColor = CatRed) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Block, null, tint = CatRed, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(PhoneFormatter.formatIsolated(number.number), fontWeight = FontWeight.SemiBold, color = CatText)
                if (number.description.isNotEmpty()) {
                    Text(
                        com.sysadmindoc.callshield.ui
                            .readableNumberDescription(number),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
                StatusPill(
                    text = stringResource(R.string.blocklist_manual_badge),
                    color = CatRed,
                    horizontalPadding = 8.dp,
                    verticalPadding = 4.dp,
                    textStyle = MaterialTheme.typography.labelSmall,
                )
            }
            IconButton(onClick = onUnblock) {
                Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.cd_unblock), tint = CatOverlay)
            }
        }
    }
}

@Composable
fun WildcardRuleItem(
    rule: WildcardRule,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    PremiumCard(cornerRadius = 12.dp, accentColor = CatYellow) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (rule.isRegex) Icons.Default.Code else Icons.Default.FilterAlt,
                null,
                tint = CatYellow,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(rule.pattern, fontWeight = FontWeight.SemiBold, color = CatText)
                if (rule.description.isNotEmpty()) {
                    Text(rule.description, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                }
                StatusPill(
                    text = stringResource(if (rule.isRegex) R.string.blocklist_regex else R.string.blocklist_wildcard),
                    color = CatYellow,
                    horizontalPadding = 8.dp,
                    verticalPadding = 4.dp,
                    textStyle = MaterialTheme.typography.labelSmall,
                )
                SchedulePill(rule.schedule)
            }
            androidx.compose.material3.Switch(
                checked = rule.enabled,
                onCheckedChange = onToggle,
                // Name the switch so TalkBack announces the rule it toggles
                // instead of an anonymous "on/off, switch" (the row also has a
                // delete action, so it can't be a single toggleable node).
                modifier = Modifier.semantics { contentDescription = rule.pattern },
                colors =
                    androidx.compose.material3.SwitchDefaults.colors(
                        checkedTrackColor = CatGreen,
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    ),
            )
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Close, stringResource(R.string.cd_delete_rule), tint = CatRed.copy(alpha = 0.7f))
            }
        }
    }
}

@Composable
fun KeywordRuleItem(
    rule: SmsKeywordRule,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    PremiumCard(cornerRadius = 12.dp, accentColor = CatMauve) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.TextFields, null, tint = CatMauve, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("\"${rule.keyword}\"", fontWeight = FontWeight.SemiBold, color = CatText)
                // A preset's rules carry its marker, which is English, so they show the label instead.
                val description =
                    if (rule.description == KeywordPreset.POLITICAL.marker) {
                        stringResource(R.string.keyword_preset_political_tag)
                    } else {
                        rule.description
                    }
                if (description.isNotEmpty()) {
                    Text(description, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                }
                StatusPill(
                    text = stringResource(if (rule.caseSensitive) R.string.blocklist_case_sensitive else R.string.blocklist_case_insensitive),
                    color = CatMauve,
                    horizontalPadding = 8.dp,
                    verticalPadding = 4.dp,
                    textStyle = MaterialTheme.typography.labelSmall,
                )
                SchedulePill(rule.schedule)
            }
            androidx.compose.material3.Switch(
                checked = rule.enabled,
                onCheckedChange = onToggle,
                // Name the switch so TalkBack announces the rule it toggles
                // instead of an anonymous "on/off, switch" (the row also has a
                // delete action, so it can't be a single toggleable node).
                modifier = Modifier.semantics { contentDescription = rule.keyword },
                colors =
                    androidx.compose.material3.SwitchDefaults.colors(
                        checkedTrackColor = CatGreen,
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    ),
            )
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Close, stringResource(R.string.cd_delete_rule), tint = CatRed.copy(alpha = 0.7f))
            }
        }
    }
}

internal const val KEYWORD_PRESET_CARD_KEY = "keyword-preset-political"

/**
 * The political texts preset at the top of the Keywords tab. With none of its
 * rules in the list it offers to add the [missing] phrases. Once some are in,
 * it says how many and offers to take out only those.
 */
@Composable
private fun KeywordPresetCard(
    rulesInList: Int,
    missing: Int,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
) {
    PremiumCard(cornerRadius = 12.dp, accentColor = CatMauve) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Campaign, null, tint = CatMauve, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.keyword_preset_political_title), fontWeight = FontWeight.SemiBold, color = CatText)
                Text(
                    text =
                        when {
                            rulesInList > 0 -> pluralStringResource(R.plurals.keyword_preset_political_in_list, rulesInList, rulesInList)
                            missing > 0 -> pluralStringResource(R.plurals.keyword_preset_political_offer, missing, missing)
                            else -> stringResource(R.string.keyword_preset_political_already)
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
            // The short label fits beside the text; TalkBack hears which preset it acts on.
            if (rulesInList > 0) {
                Spacer(Modifier.width(8.dp))
                val label = stringResource(R.string.keyword_preset_political_remove)
                TextButton(onClick = onRemove, modifier = Modifier.semantics { contentDescription = label }) {
                    Text(stringResource(R.string.keyword_preset_remove), color = CatRed)
                }
            } else if (missing > 0) {
                Spacer(Modifier.width(8.dp))
                val label = stringResource(R.string.keyword_preset_political_add)
                TextButton(onClick = onAdd, modifier = Modifier.semantics { contentDescription = label }) {
                    Text(stringResource(R.string.keyword_preset_add), color = CatMauve)
                }
            }
        }
    }
}

/** A number the user says never calls them: calls showing it are blocked, calling it still works. */
@Composable
internal fun InboundOnlyItem(
    entry: InboundOnlyNumber,
    onRemove: () -> Unit,
) {
    PremiumCard(cornerRadius = 12.dp, accentColor = CatPeach) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.PhoneDisabled, null, tint = CatPeach, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(PhoneFormatter.formatIsolated(entry.number), fontWeight = FontWeight.SemiBold, color = CatText)
                if (entry.description.isNotEmpty()) {
                    Text(entry.description, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                }
                StatusPill(
                    text = stringResource(R.string.inbound_only_badge),
                    color = CatPeach,
                    horizontalPadding = 8.dp,
                    verticalPadding = 4.dp,
                    textStyle = MaterialTheme.typography.labelSmall,
                )
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.cd_remove), tint = CatOverlay)
            }
        }
    }
}

/**
 * What the trusted list shows for [query]: entries whose name or note holds
 * it, or whose number holds its digits. The names are only readable in
 * memory (the database keeps them sealed), so this can't be a query.
 */
internal fun filterTrusted(
    entries: List<WhitelistEntry>,
    query: String,
): List<WhitelistEntry> {
    val wanted = query.trim()
    if (wanted.isEmpty()) return entries
    val digits = filterAsciiDigits(wanted)
    return entries.filter { entry ->
        entry.name.contains(wanted, ignoreCase = true) ||
            entry.description.contains(wanted, ignoreCase = true) ||
            (digits.isNotEmpty() && filterAsciiDigits(entry.number).contains(digits))
    }
}

/** The trusted list's privacy line and search box. */
@Composable
private fun TrustedListHeader(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 4.dp)) {
        Text(
            stringResource(R.string.trusted_private_note),
            style = MaterialTheme.typography.bodySmall,
            color = CatSubtext,
        )
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text(stringResource(R.string.trusted_search_hint)) },
            leadingIcon = { Icon(Icons.Default.Search, null, tint = CatSubtext) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CatGreen,
                    cursorColor = CatGreen,
                ),
            modifier = Modifier.fillMaxWidth().testTag(TRUSTED_SEARCH_TAG),
        )
    }
}

@Composable
fun WhitelistItem(
    entry: WhitelistEntry,
    onRemove: () -> Unit,
    onToggleEmergency: () -> Unit,
    onEdit: () -> Unit = {},
    onSetRange: (Int) -> Unit = {},
) {
    val accent = if (entry.isEmergency) CatRed else CatGreen
    val emergencyDescription =
        if (entry.isEmergency) {
            stringResource(R.string.emergency_contacts_unmark)
        } else {
            stringResource(R.string.emergency_contacts_mark_as)
        }
    PremiumCard(cornerRadius = 12.dp, accentColor = accent) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (entry.isEmergency) Icons.Default.PriorityHigh else Icons.Default.CheckCircle,
                null,
                tint = accent,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (entry.name.isNotBlank()) {
                    Text(entry.name, fontWeight = FontWeight.SemiBold, color = CatText)
                    Text(PhoneFormatter.formatIsolated(entry.number), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                } else {
                    Text(PhoneFormatter.formatIsolated(entry.number), fontWeight = FontWeight.SemiBold, color = CatText)
                }
                if (entry.description.isNotEmpty()) {
                    Text(entry.description, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                }
                if (entry.isEmergency) {
                    StatusPill(
                        text = stringResource(R.string.emergency_contacts_badge),
                        color = CatRed,
                        horizontalPadding = 8.dp,
                        verticalPadding = 4.dp,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
                if (entry.canCoverRange) {
                    WhitelistRangeControl(entry, onSetRange)
                }
            }
            IconButton(onClick = onEdit, modifier = Modifier.testTag(TRUSTED_EDIT_NAME_TAG)) {
                Icon(Icons.Default.Edit, stringResource(R.string.trusted_edit_name), tint = CatSubtext)
            }
            IconButton(
                onClick = onToggleEmergency,
                modifier = Modifier.semantics { contentDescription = emergencyDescription },
            ) {
                Icon(
                    if (entry.isEmergency) Icons.Default.Star else Icons.Default.StarBorder,
                    null,
                    tint = if (entry.isEmergency) CatRed else CatSubtext,
                )
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.cd_remove), tint = CatOverlay)
            }
        }
    }
}

/**
 * Shows the number block a permanent entry lets through, or offers one. Off
 * by default: the entry allows its exact number until the user picks a block.
 */
@Composable
private fun WhitelistRangeControl(
    entry: WhitelistEntry,
    onSetRange: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val covered = entry.rangeDigits > 0
    val tint = if (covered) CatGreen else CatSubtext
    Box {
        TextButton(
            onClick = { expanded = true },
            contentPadding = PaddingValues(horizontal = 0.dp),
            modifier = Modifier.testTag(WHITELIST_RANGE_TAG),
        ) {
            Icon(Icons.Default.Dialpad, null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (covered) {
                    stringResource(R.string.whitelist_range_covers, PhoneFormatter.formatBlockIsolated(entry.number, entry.rangeDigits))
                } else {
                    stringResource(R.string.whitelist_range_offer)
                },
                style = MaterialTheme.typography.labelMedium,
                color = tint,
            )
            Icon(Icons.Default.ArrowDropDown, null, tint = tint, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                stringResource(R.string.whitelist_range_menu_title),
                style = MaterialTheme.typography.labelMedium,
                color = CatSubtext,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            WhitelistEntry.RANGE_DIGIT_OPTIONS.forEach { digits ->
                DropdownMenuItem(
                    text = {
                        Text(
                            if (digits == 0) {
                                stringResource(R.string.whitelist_range_exact)
                            } else {
                                stringResource(
                                    R.string.whitelist_range_block,
                                    PhoneFormatter.formatBlockIsolated(entry.number, digits),
                                    NumberFormat.getIntegerInstance().format(blockSize(digits)),
                                )
                            },
                        )
                    },
                    onClick = {
                        expanded = false
                        onSetRange(digits)
                    },
                    trailingIcon =
                        if (digits == entry.rangeDigits) {
                            { Icon(Icons.Default.Check, null, tint = CatGreen) }
                        } else {
                            null
                        },
                )
            }
        }
    }
}

private const val DIGIT_VALUES = 10

/** How many numbers a block of the last [digits] digits holds: 100 for 2. */
private fun blockSize(digits: Int): Int = (1..digits).fold(1) { size, _ -> size * DIGIT_VALUES }

@Composable
private fun DatabaseTabContent(viewModel: MainViewModel) {
    // The chips live in the view model with the one pager that follows them.
    val filter by viewModel.databaseFilter.collectAsStateWithLifecycle()
    val (typeFilter, sourceFilter) = filter
    val numbers = viewModel.spamNumbers.collectAsLazyPagingItems()
    val filtered = typeFilter != DatabaseTypeFilter.ALL || sourceFilter != DatabaseSourceFilter.ALL
    val refreshState = numbers.loadState.refresh
    // Right after a chip changes, the rows on screen are still the last filter's.
    val stale = numbers.isStaleFor(filter)
    // A new filter starts at the top of its list.
    val listState = rememberSaveable(filter, saver = LazyListState.Saver) { LazyListState() }

    Column(modifier = Modifier.fillMaxSize()) {
        ChoiceChipRow(
            options = DatabaseTypeFilter.entries,
            selected = typeFilter,
            label = { databaseTypeLabel(it) },
            onSelect = { viewModel.setDatabaseFilter(it, sourceFilter) },
        )
        ChoiceChipRow(
            options = DatabaseSourceFilter.entries,
            selected = sourceFilter,
            label = { databaseSourceLabel(it) },
            onSelect = { viewModel.setDatabaseFilter(typeFilter, it) },
        )
        Box(modifier = Modifier.weight(1f)) {
            if (firstPageFailed(refreshState, stale, numbers.itemCount)) {
                EmptyStateCard(
                    title = stringResource(R.string.blocklist_load_error),
                    subtitle = stringResource(R.string.blocklist_load_error_sub),
                    icon = Icons.Default.PriorityHigh,
                    accentColor = CatRed,
                    onRetry = { numbers.retry() },
                )
            } else if (stale || (refreshState is LoadState.Loading && numbers.itemCount == 0)) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CatBlue)
                }
            } else if (numbers.itemCount == 0 && filtered) {
                EmptyStateCard(
                    title = stringResource(R.string.database_filter_empty_title),
                    subtitle = stringResource(R.string.database_filter_empty_body),
                    icon = Icons.Default.FilterAlt,
                    accentColor = CatBlue,
                )
            } else if (numbers.itemCount == 0) {
                EmptyStateCard(
                    title = stringResource(R.string.blocklist_empty_database),
                    subtitle = stringResource(R.string.blocklist_empty_database_sub),
                    icon = Icons.Default.Storage,
                    accentColor = CatBlue,
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        count = numbers.itemCount,
                        key = numbers.itemKey { it.item.id },
                    ) { index ->
                        numbers[index]?.let { row -> DatabaseItem(row.item) }
                    }
                    when (numbers.loadState.append) {
                        LoadState.Loading -> {
                            item {
                                Box(modifier = Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(color = CatBlue, modifier = Modifier.size(24.dp))
                                }
                            }
                        }

                        else -> {
                            Unit
                        }
                    }
                }
            }
        }
    }
}

/** A row of chips that scrolls sideways, with exactly one selected. */
@Composable
private fun <T> ChoiceChipRow(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(contentPadding)
                .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { option ->
            FilterChip(
                selected = option == selected,
                onClick = { onSelect(option) },
                label = { Text(label(option)) },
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
    }
}

@Composable
private fun blocklistSortLabel(sort: BlocklistSort): String =
    stringResource(
        when (sort) {
            BlocklistSort.NEWEST -> R.string.blocklist_sort_newest
            BlocklistSort.NUMBER -> R.string.blocklist_sort_number
            BlocklistSort.MOST_BLOCKED -> R.string.blocklist_sort_most_blocked
        },
    )

@Composable
private fun databaseTypeLabel(filter: DatabaseTypeFilter): String =
    stringResource(
        when (filter) {
            DatabaseTypeFilter.ALL -> R.string.database_filter_all_types
            DatabaseTypeFilter.ROBOCALL -> R.string.spam_type_robocall
            DatabaseTypeFilter.TELEMARKETER -> R.string.spam_type_telemarketer
            DatabaseTypeFilter.SPAM -> R.string.spam_type_spam
            DatabaseTypeFilter.SPAM_TEXT -> R.string.spam_type_sms_spam
            DatabaseTypeFilter.OTHER -> R.string.spam_type_other
        },
    )

@Composable
private fun databaseSourceLabel(filter: DatabaseSourceFilter): String =
    stringResource(
        when (filter) {
            DatabaseSourceFilter.ALL -> R.string.database_filter_all_sources
            DatabaseSourceFilter.DATABASE -> R.string.database_filter_source_database
            DatabaseSourceFilter.TRENDING -> R.string.database_filter_source_trending
            DatabaseSourceFilter.LISTS -> R.string.database_filter_source_lists
            DatabaseSourceFilter.MINE -> R.string.database_filter_source_mine
        },
    )

@Composable
fun DatabaseItem(number: SpamNumber) {
    val typeColor =
        when (number.type.lowercase()) {
            "robocall" -> CatRed
            "scam" -> com.sysadmindoc.callshield.ui.theme.CatPeach
            "telemarketer" -> CatYellow
            else -> CatBlue
        }
    PremiumCard(cornerRadius = 12.dp, accentColor = typeColor) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp)
                    // One TalkBack stop per entry, like the rule rows.
                    .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Storage, null, tint = typeColor, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(PhoneFormatter.formatIsolated(number.number), fontWeight = FontWeight.SemiBold, color = CatText)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        // A type the app knows reads in the app language; a list's own label reads as written.
                        text = spamTypeLabelRes(number.type)?.let { stringResource(it) } ?: number.type.replace('_', ' ').replaceFirstChar { it.uppercase() },
                        color = typeColor,
                        horizontalPadding = 8.dp,
                        verticalPadding = 4.dp,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                    StatusPill(
                        text =
                            pluralStringResource(
                                R.plurals.blocklist_reports,
                                number.reports,
                                number.reports,
                            ),
                        color = CatBlue,
                        horizontalPadding = 8.dp,
                        verticalPadding = 4.dp,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
                if (number.description.isNotEmpty()) {
                    Text(
                        com.sysadmindoc.callshield.ui
                            .readableNumberDescription(number),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
            }
        }
    }
}

@Composable
fun AddNumberDialog(
    existingWhitelist: List<WhitelistEntry> = emptyList(),
    onDismiss: () -> Unit,
    // Offered when set: the number is saved as one that never calls, so
    // calling it out keeps working and no allow lets a call from it ring.
    onMarkInboundOnly: ((String, String) -> Unit)? = null,
    onAdd: (String, String) -> Unit,
) {
    var number by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var inboundOnly by rememberSaveable { mutableStateOf(false) }
    val normalizedNumber = rememberCanonicalNumber(number)
    val canConfirm = hasMinAsciiDigits(normalizedNumber)
    val conflict =
        remember(normalizedNumber, existingWhitelist, inboundOnly) {
            if (canConfirm && !inboundOnly) RuleConflictAnalyzer.forExactBlock(normalizedNumber, existingWhitelist) else null
        }

    fun confirm() {
        val markInboundOnly = onMarkInboundOnly
        if (inboundOnly && markInboundOnly != null) {
            markInboundOnly(normalizedNumber, description.trim())
        } else {
            onAdd(normalizedNumber, description.trim())
        }
    }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        title = { Text(stringResource(R.string.dialog_block_number)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = number,
                    onValueChange = { number = sanitizePhoneInput(it) },
                    label = { Text(stringResource(R.string.dialog_phone_number)) },
                    placeholder = { Text(stringResource(R.string.dialog_phone_placeholder)) },
                    singleLine = true,
                    supportingText =
                        if (canConfirm) {
                            { Text(PhoneFormatter.formatIsolated(normalizedNumber), color = CatSubtext) }
                        } else {
                            null
                        },
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone,
                            imeAction = androidx.compose.ui.text.input.ImeAction.Next,
                        ),
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatGreen,
                            cursorColor = CatGreen,
                        ),
                )
                conflict?.let { RuleConflictWarning(it) }
                androidx.compose.material3.OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.dialog_description_optional)) },
                    singleLine = true,
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        ),
                    keyboardActions =
                        androidx.compose.foundation.text.KeyboardActions(
                            onDone = {
                                if (canConfirm) confirm()
                            },
                        ),
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatGreen,
                            cursorColor = CatGreen,
                        ),
                )
                if (onMarkInboundOnly != null) {
                    // The whole row toggles, so TalkBack reads the label with the checkbox.
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = inboundOnly,
                                    role = Role.Checkbox,
                                    onValueChange = { inboundOnly = it },
                                ).testTag(BLOCKLIST_INBOUND_ONLY_CHECKBOX_TAG),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = inboundOnly,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = CatPeach),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.inbound_only_mark), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.inbound_only_mark_desc), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                        }
                    }
                }
            }
        },
        confirmButton = {
            PremiumActionButton(
                label = stringResource(R.string.dialog_block),
                icon = Icons.Default.Block,
                color = CatRed,
                onClick = { confirm() },
                enabled = canConfirm,
            )
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_cancel), color = CatSubtext)
            }
        },
    )
}

@Composable
fun AddWildcardDialog(
    existingWhitelist: List<WhitelistEntry> = emptyList(),
    onDismiss: () -> Unit,
    onAdd: (String, Boolean, String, TimeSchedule) -> Unit,
) {
    var pattern by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var isRegex by rememberSaveable { mutableStateOf(false) }
    var regexErrorDetail by remember { mutableStateOf<String?>(null) }
    // Screening refuses backtracking-prone shapes, so a rule saved with one
    // would show as active and never match.
    var regexTooComplex by remember { mutableStateOf(false) }
    var scheduleState by rememberSaveable(stateSaver = ScheduleUiState.Saver) { mutableStateOf(ScheduleUiState()) }
    val trimmedPattern = pattern.trim()
    val conflict =
        remember(trimmedPattern, isRegex, existingWhitelist) {
            if (trimmedPattern.isBlank()) {
                null
            } else {
                RuleConflictAnalyzer.forWildcardBlock(trimmedPattern, isRegex, existingWhitelist)
            }
        }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        title = { Text(stringResource(R.string.dialog_add_wildcard_rule)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = pattern,
                    onValueChange = {
                        pattern = it
                        regexErrorDetail = null
                        regexTooComplex = false
                    },
                    label = { Text(stringResource(if (isRegex) R.string.dialog_regex_label else R.string.dialog_pattern_label)) },
                    placeholder = { Text(stringResource(if (isRegex) R.string.dialog_regex_placeholder else R.string.dialog_wildcard_placeholder)) },
                    singleLine = true,
                    isError = regexErrorDetail != null || regexTooComplex,
                    supportingText =
                        when {
                            regexErrorDetail != null -> {
                                { Text(stringResource(R.string.dialog_invalid_regex, regexErrorDetail.orEmpty()), color = CatRed) }
                            }

                            regexTooComplex -> {
                                { Text(stringResource(R.string.dialog_regex_too_complex), color = CatRed) }
                            }

                            else -> {
                                null
                            }
                        },
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatYellow,
                            cursorColor = CatYellow,
                        ),
                )
                conflict?.let { RuleConflictWarning(it) }
                androidx.compose.material3.OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.dialog_description)) },
                    singleLine = true,
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatYellow,
                            cursorColor = CatYellow,
                        ),
                )
                // The whole row toggles, so the label is tappable and TalkBack
                // reads it with the checkbox instead of an unnamed checkbox.
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = isRegex,
                                role = Role.Checkbox,
                                onValueChange = {
                                    isRegex = it
                                    regexErrorDetail = null
                                    regexTooComplex = false
                                },
                            ).testTag(BLOCKLIST_REGEX_CHECKBOX_TAG),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = isRegex,
                        onCheckedChange = null,
                        colors =
                            androidx.compose.material3.CheckboxDefaults
                                .colors(checkedColor = CatYellow),
                    )
                    Text(stringResource(R.string.dialog_use_regex), style = MaterialTheme.typography.bodySmall)
                }
                GradientDivider(color = CatYellow)
                ScheduleSection(scheduleState) { scheduleState = it }
            }
        },
        confirmButton = {
            PremiumActionButton(
                label = stringResource(R.string.dialog_add),
                icon = Icons.Default.Add,
                color = CatYellow,
                onClick = {
                    if (trimmedPattern.isNotBlank() && !scheduleState.needsDaySelection) {
                        if (isRegex) {
                            try {
                                Regex(trimmedPattern)
                                if (WildcardRule.isSafeRegexPattern(trimmedPattern)) {
                                    onAdd(trimmedPattern, true, description.trim(), scheduleState.toSchedule())
                                } else {
                                    regexTooComplex = true
                                }
                            } catch (e: Exception) {
                                regexErrorDetail = e.message ?: ""
                            }
                        } else {
                            onAdd(trimmedPattern, false, description.trim(), scheduleState.toSchedule())
                        }
                    }
                },
                enabled = trimmedPattern.isNotBlank() && !scheduleState.needsDaySelection,
            )
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_cancel), color = CatSubtext)
            }
        },
    )
}

@Composable
fun AddWhitelistDialog(
    existingBlocks: List<SpamNumber> = emptyList(),
    existingWildcardRules: List<WildcardRule> = emptyList(),
    existingHashWildcardRules: List<HashWildcardRule> = emptyList(),
    onDismiss: () -> Unit,
    onAdd: (number: String, name: String, description: String, emergency: Boolean) -> Unit,
) {
    var number by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var emergency by rememberSaveable { mutableStateOf(false) }
    val normalizedNumber = rememberCanonicalNumber(number)
    val canConfirm = hasMinAsciiDigits(normalizedNumber)
    val conflict =
        remember(
            normalizedNumber,
            emergency,
            existingBlocks,
            existingWildcardRules,
            existingHashWildcardRules,
        ) {
            if (canConfirm) {
                RuleConflictAnalyzer.forWhitelist(
                    number = normalizedNumber,
                    emergency = emergency,
                    rules =
                        ExistingBlockRules(
                            exactBlocks = existingBlocks,
                            wildcardRules = existingWildcardRules,
                            hashWildcardRules = existingHashWildcardRules,
                        ),
                )
            } else {
                null
            }
        }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        title = { Text(stringResource(R.string.dialog_add_to_whitelist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = number,
                    onValueChange = { number = sanitizePhoneInput(it) },
                    label = { Text(stringResource(R.string.dialog_phone_number)) },
                    singleLine = true,
                    supportingText =
                        if (canConfirm) {
                            { Text(PhoneFormatter.formatIsolated(normalizedNumber), color = CatSubtext) }
                        } else {
                            null
                        },
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone,
                            imeAction = androidx.compose.ui.text.input.ImeAction.Next,
                        ),
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatGreen,
                            cursorColor = CatGreen,
                        ),
                )
                conflict?.let { RuleConflictWarning(it) }
                TrustedNameField(name) { name = it }
                androidx.compose.material3.OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.dialog_description)) },
                    singleLine = true,
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        ),
                    keyboardActions =
                        androidx.compose.foundation.text.KeyboardActions(
                            onDone = {
                                if (canConfirm) onAdd(normalizedNumber, name.trim(), description.trim(), emergency)
                            },
                        ),
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatGreen,
                            cursorColor = CatGreen,
                        ),
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(value = emergency, role = Role.Checkbox, onValueChange = { emergency = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = emergency,
                        onCheckedChange = null,
                        colors =
                            androidx.compose.material3.CheckboxDefaults
                                .colors(checkedColor = CatRed),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.emergency_contacts_mark_as), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.emergency_contacts_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = CatSubtext,
                        )
                    }
                }
                Text(stringResource(R.string.dialog_whitelist_note), style = MaterialTheme.typography.labelSmall, color = CatSubtext)
            }
        },
        confirmButton = {
            PremiumActionButton(
                label =
                    if (emergency) {
                        stringResource(R.string.emergency_contacts_add)
                    } else {
                        stringResource(R.string.dialog_whitelist)
                    },
                icon = if (emergency) Icons.Default.PriorityHigh else Icons.Default.CheckCircle,
                color = if (emergency) CatRed else CatGreen,
                onClick = { onAdd(normalizedNumber, name.trim(), description.trim(), emergency) },
                enabled = canConfirm,
            )
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_cancel), color = CatSubtext)
            }
        },
    )
}

/** The private name a trusted caller shows under, capped as the repository stores it. */
@Composable
private fun TrustedNameField(
    name: String,
    onNameChange: (String) -> Unit,
) {
    androidx.compose.material3.OutlinedTextField(
        value = name,
        onValueChange = { onNameChange(it.take(CallerDisplayName.MAX_NAME_LENGTH)) },
        label = { Text(stringResource(R.string.trusted_name_label)) },
        supportingText = { Text(stringResource(R.string.trusted_name_supporting), color = CatSubtext) },
        singleLine = true,
        modifier = Modifier.testTag(TRUSTED_NAME_FIELD_TAG),
        keyboardOptions =
            androidx.compose.foundation.text.KeyboardOptions(
                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words,
                imeAction = androidx.compose.ui.text.input.ImeAction.Next,
            ),
        colors =
            androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CatGreen,
                cursorColor = CatGreen,
            ),
    )
}

/** Edits a trusted entry's private name and note. Saving is immediate; the snackbar offers Undo. */
@Composable
internal fun EditTrustedNameDialog(
    entry: WhitelistEntry,
    onDismiss: () -> Unit,
    onSave: (name: String, note: String) -> Unit,
) {
    var name by rememberSaveable(entry.id) { mutableStateOf(entry.name) }
    var note by rememberSaveable(entry.id) { mutableStateOf(entry.description) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        title = { Text(stringResource(R.string.trusted_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(PhoneFormatter.formatIsolated(entry.number), fontWeight = FontWeight.SemiBold, color = CatText)
                TrustedNameField(name) { name = it }
                androidx.compose.material3.OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.dialog_description)) },
                    singleLine = true,
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        ),
                    keyboardActions =
                        androidx.compose.foundation.text.KeyboardActions(
                            onDone = { onSave(name.trim(), note.trim()) },
                        ),
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatGreen,
                            cursorColor = CatGreen,
                        ),
                )
            }
        },
        confirmButton = {
            PremiumActionButton(
                label = stringResource(R.string.settings_save),
                icon = Icons.Default.Check,
                color = CatGreen,
                onClick = { onSave(name.trim(), note.trim()) },
            )
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_cancel), color = CatSubtext)
            }
        },
    )
}

@Composable
fun AddKeywordDialog(
    onDismiss: () -> Unit,
    onAdd: (String, Boolean, String, TimeSchedule) -> Unit,
) {
    var keyword by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var caseSensitive by rememberSaveable { mutableStateOf(false) }
    var scheduleState by rememberSaveable(stateSaver = ScheduleUiState.Saver) { mutableStateOf(ScheduleUiState()) }
    val trimmedKeyword = keyword.trim()

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        title = { Text(stringResource(R.string.dialog_block_sms_keyword)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text(stringResource(R.string.dialog_keyword)) },
                    placeholder = { Text(stringResource(R.string.dialog_keyword_placeholder)) },
                    singleLine = true,
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatMauve,
                            cursorColor = CatMauve,
                        ),
                )
                androidx.compose.material3.OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.dialog_description)) },
                    singleLine = true,
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatMauve,
                            cursorColor = CatMauve,
                        ),
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(value = caseSensitive, role = Role.Checkbox, onValueChange = { caseSensitive = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = caseSensitive,
                        onCheckedChange = null,
                        colors =
                            androidx.compose.material3.CheckboxDefaults
                                .colors(checkedColor = CatMauve),
                    )
                    Text(stringResource(R.string.blocklist_case_sensitive), style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.dialog_keyword_note), style = MaterialTheme.typography.labelSmall, color = CatSubtext)
                GradientDivider(color = CatMauve)
                ScheduleSection(scheduleState) { scheduleState = it }
            }
        },
        confirmButton = {
            PremiumActionButton(
                label = stringResource(R.string.dialog_add),
                icon = Icons.Default.TextFields,
                color = CatMauve,
                onClick = {
                    onAdd(trimmedKeyword, caseSensitive, description.trim(), scheduleState.toSchedule())
                },
                enabled = trimmedKeyword.isNotBlank() && !scheduleState.needsDaySelection,
            )
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_cancel), color = CatSubtext)
            }
        },
    )
}

/** The rule-conflict warning's tint. Warning text on a 12% tint over the dialog fell to 4.44:1 in Light. */
internal const val RULE_CONFLICT_TINT = 0.06f

@Composable
private fun RuleConflictWarning(conflict: RuleConflict) {
    val winner =
        stringResource(
            when (conflict.winner) {
                RuleConflictWinner.EMERGENCY_ALLOW -> R.string.rule_conflict_emergency_allow
                RuleConflictWinner.WHITELIST -> R.string.rule_conflict_whitelist
            },
        )
    val overridden =
        stringResource(
            when (conflict.overriddenRule) {
                RuleConflictRule.EXACT_BLOCK -> R.string.rule_conflict_exact_block
                RuleConflictRule.WILDCARD_BLOCK -> R.string.rule_conflict_wildcard_block
                RuleConflictRule.RANGE_BLOCK -> R.string.rule_conflict_range_block
            },
        )
    Surface(
        color = CatYellow.copy(alpha = RULE_CONFLICT_TINT),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text =
                stringResource(
                    R.string.rule_conflict_warning,
                    winner,
                    overridden,
                    PhoneFormatter.formatIsolated(conflict.sampleNumber),
                ),
            style = MaterialTheme.typography.labelMedium,
            color = CatYellow,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

private fun sanitizePhoneInput(input: String): String = sanitizePhoneNumberInput(input)

// ─────────────────────────────────────────────────────────────────────
// A5 — Hash wildcard ("range") rules UI
// ─────────────────────────────────────────────────────────────────────

/** Format a coverage count with thousand-separators (e.g. 10_000 → "10,000"). */
private fun formatCoverage(count: Long): String =
    java.text.NumberFormat
        .getIntegerInstance()
        .format(count)

/** [count] as a plural quantity, which Android takes as an Int. */
private fun pluralQuantity(count: Long): Int = count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

@Composable
fun HashWildcardRuleItem(
    rule: HashWildcardRule,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val coverage = remember(rule.pattern) { HashWildcardMatcher.coveredNumberCount(rule.pattern) }
    PremiumCard(cornerRadius = 12.dp, accentColor = CatPeach) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Tune, null, tint = CatPeach, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    rule.pattern,
                    fontWeight = FontWeight.SemiBold,
                    color = CatText,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
                if (rule.description.isNotEmpty()) {
                    Text(
                        rule.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
                StatusPill(
                    text = pluralStringResource(R.plurals.hash_wildcard_item_covers, pluralQuantity(coverage), formatCoverage(coverage)),
                    color = CatPeach,
                    horizontalPadding = 8.dp,
                    verticalPadding = 4.dp,
                    textStyle = MaterialTheme.typography.labelSmall,
                )
                SchedulePill(rule.schedule)
            }
            androidx.compose.material3.Switch(
                checked = rule.enabled,
                onCheckedChange = onToggle,
                // Name the switch so TalkBack announces the rule it toggles —
                // a list of range rules is otherwise a row of identical
                // unnamed switches.
                modifier = Modifier.semantics { contentDescription = rule.pattern },
                colors =
                    androidx.compose.material3.SwitchDefaults.colors(
                        checkedTrackColor = CatGreen,
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    ),
            )
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Default.Close,
                    stringResource(R.string.cd_delete_rule),
                    tint = CatRed.copy(alpha = 0.7f),
                )
            }
        }
    }
}

/**
 * Add-range dialog. Validates:
 *   - Pattern contains at least one `#` (otherwise a simple user-blocklist
 *     entry is a better fit and the UI nudges the user toward that tab).
 *   - Coverage under 100,000,000 — beyond that the pattern is almost
 *     certainly too broad, so we refuse the add as a safety rail.
 *   - Overlap with any existing rule — shown as an inline warning
 *     ("Already covered by +33#######" / "Duplicate of existing rule")
 *     but only blocks saves on exact-duplicate (the narrower-covers-broader
 *     case is a user choice, not an error).
 */
@Composable
fun AddHashWildcardDialog(
    existing: List<HashWildcardRule>,
    existingWhitelist: List<WhitelistEntry> = emptyList(),
    onDismiss: () -> Unit,
    onAdd: (String, String, TimeSchedule) -> Unit,
) {
    var pattern by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    // A7 schedule state — kept local to the dialog; committed to the rule
    // only when the user presses "Add range". Default: disabled, so leaving
    // the whole section untouched produces the pre-A7 behaviour.
    var scheduleState by rememberSaveable(stateSaver = ScheduleUiState.Saver) { mutableStateOf(ScheduleUiState()) }
    val trimmed = pattern.trim()
    val conflict =
        remember(trimmed, existingWhitelist) {
            if (trimmed.isBlank()) null else RuleConflictAnalyzer.forHashWildcardBlock(trimmed, existingWhitelist)
        }

    val hashCount = remember(trimmed) { trimmed.count { it == '#' } }
    val coverage =
        remember(trimmed) {
            if (trimmed.isEmpty() || hashCount == 0) {
                0L
            } else {
                HashWildcardMatcher.coveredNumberCount(trimmed)
            }
        }
    val overlap =
        remember(trimmed, existing) {
            if (trimmed.isEmpty()) {
                null
            } else {
                existing
                    .asSequence()
                    .mapNotNull { rule ->
                        val kind = HashWildcardMatcher.coversOrCoveredBy(trimmed, rule.pattern)
                        if (kind == HashWildcardMatcher.Overlap.NONE) null else rule to kind
                    }.firstOrNull()
            }
        }

    val tooBroad = coverage > 100_000_000L
    val isDuplicate = overlap?.second == HashWildcardMatcher.Overlap.EQUAL
    val canConfirm =
        trimmed.isNotEmpty() && hashCount >= 1 && !tooBroad &&
            !isDuplicate && !scheduleState.needsDaySelection

    val overlapMessage: String? =
        overlap?.let { (rule, kind) ->
            when (kind) {
                HashWildcardMatcher.Overlap.EQUAL -> {
                    stringResource(R.string.hash_wildcard_dialog_overlap_equal)
                }

                HashWildcardMatcher.Overlap.B_COVERS_A -> {
                    stringResource(R.string.hash_wildcard_dialog_overlap_covered, rule.pattern)
                }

                HashWildcardMatcher.Overlap.A_COVERS_B -> {
                    stringResource(R.string.hash_wildcard_dialog_overlap_covers, rule.pattern)
                }

                HashWildcardMatcher.Overlap.NONE -> {
                    null
                }
            }
        }

    val patternError: String? =
        when {
            trimmed.isNotEmpty() && hashCount == 0 -> {
                stringResource(R.string.hash_wildcard_dialog_empty_error)
            }

            tooBroad -> {
                stringResource(R.string.hash_wildcard_dialog_too_broad)
            }

            else -> {
                null
            }
        }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        title = { Text(stringResource(R.string.hash_wildcard_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(stringResource(R.string.hash_wildcard_dialog_pattern_label)) },
                    placeholder = { Text(stringResource(R.string.hash_wildcard_dialog_pattern_hint)) },
                    singleLine = true,
                    isError = patternError != null,
                    supportingText = patternError?.let { msg -> { Text(msg, color = CatRed) } },
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatPeach,
                            cursorColor = CatPeach,
                        ),
                )
                conflict?.let { RuleConflictWarning(it) }
                androidx.compose.material3.OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.hash_wildcard_dialog_description_label)) },
                    singleLine = true,
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatPeach,
                            cursorColor = CatPeach,
                        ),
                )
                Text(
                    stringResource(R.string.hash_wildcard_dialog_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
                if (hashCount > 0 && !tooBroad) {
                    StatusPill(
                        text =
                            pluralStringResource(
                                R.plurals.hash_wildcard_dialog_coverage_label,
                                pluralQuantity(coverage),
                                formatCoverage(coverage),
                            ),
                        color = CatPeach,
                        horizontalPadding = 8.dp,
                        verticalPadding = 4.dp,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
                overlapMessage?.let { msg ->
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isDuplicate) CatRed else CatPeach,
                    )
                }

                GradientDivider(color = CatPeach)
                ScheduleSection(scheduleState) { scheduleState = it }
            }
        },
        confirmButton = {
            PremiumActionButton(
                label = stringResource(R.string.hash_wildcard_dialog_add),
                icon = Icons.Default.Tune,
                color = CatPeach,
                onClick = { onAdd(trimmed, description.trim(), scheduleState.toSchedule()) },
                enabled = canConfirm,
            )
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.hash_wildcard_dialog_cancel), color = CatSubtext)
            }
        },
    )
}
