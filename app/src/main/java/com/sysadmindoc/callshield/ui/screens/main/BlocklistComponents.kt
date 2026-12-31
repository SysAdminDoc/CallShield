package com.sysadmindoc.callshield.ui.screens.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.DatabaseSourceFilter
import com.sysadmindoc.callshield.data.DatabaseTypeFilter
import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.StandingRuleConflict
import com.sysadmindoc.callshield.data.StandingRuleConflictKind
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.SecureWindow
import com.sysadmindoc.callshield.ui.SelectableRow
import com.sysadmindoc.callshield.ui.accessibleSwipeActions
import com.sysadmindoc.callshield.ui.firstPageFailed
import com.sysadmindoc.callshield.ui.isStaleFor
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
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import com.sysadmindoc.callshield.ui.theme.PremiumCompactButton
import com.sysadmindoc.callshield.ui.theme.SectionHeader
import com.sysadmindoc.callshield.ui.theme.ShapeLg
import com.sysadmindoc.callshield.ui.theme.StatusPill
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.util.filterAsciiDigits
import java.text.NumberFormat

@Composable
internal fun BlocklistOverviewCard(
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
internal fun RuleConflictAuditCard(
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
internal fun RuleTabLabel(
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
internal fun EmptyStateCard(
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
internal fun SelectableRuleRow(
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
internal fun SelectionActionBar(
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
                if (rule.ignoreAccents) {
                    StatusPill(
                        text = stringResource(R.string.blocklist_ignores_accents),
                        color = CatMauve,
                        horizontalPadding = 8.dp,
                        verticalPadding = 4.dp,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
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
internal fun KeywordPresetCard(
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
internal fun TrustedListHeader(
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
    if (entry.name.isNotBlank() || entry.reminder.isNotBlank()) SecureWindow()
    PremiumCard(cornerRadius = 12.dp, accentColor = accent) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The private photo (#60) in the icon's place, when there is one.
            TrustedPhotoAvatar(entry.photoFile, 40.dp) {
                Icon(
                    if (entry.isEmergency) Icons.Default.PriorityHigh else Icons.Default.CheckCircle,
                    null,
                    tint = accent,
                    modifier = Modifier.size(24.dp),
                )
            }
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
                if (entry.reminder.isNotBlank()) {
                    Text(
                        stringResource(R.string.trusted_reminder_line, entry.reminder),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatText,
                    )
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
internal fun DatabaseTabContent(viewModel: MainViewModel) {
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
internal fun <T> ChoiceChipRow(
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
internal fun blocklistSortLabel(sort: BlocklistSort): String =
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
