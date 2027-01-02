package com.sysadmindoc.callshield.ui.screens.main

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.ExistingBlockRules
import com.sysadmindoc.callshield.data.HashWildcardMatcher
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.RuleConflict
import com.sysadmindoc.callshield.data.RuleConflictAnalyzer
import com.sysadmindoc.callshield.data.RuleConflictRule
import com.sysadmindoc.callshield.data.RuleConflictWinner
import com.sysadmindoc.callshield.data.TimeSchedule
import com.sysadmindoc.callshield.data.TrustedReminder
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.ui.CardSnackbarHost
import com.sysadmindoc.callshield.ui.SecureDialogProperties
import com.sysadmindoc.callshield.ui.rememberCanonicalNumber
import com.sysadmindoc.callshield.ui.rememberCardUndo
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import com.sysadmindoc.callshield.ui.theme.StatusPill
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.util.hasMinAsciiDigits
import com.sysadmindoc.callshield.util.sanitizePhoneNumberInput
import java.text.NumberFormat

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
    onAdd: (pattern: String, isRegex: Boolean, description: String, schedule: TimeSchedule, lastsMillis: Long?) -> Unit,
) {
    var pattern by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var duration by rememberSaveable { mutableStateOf(RuleDuration.ALWAYS) }
    var isRegex by rememberSaveable { mutableStateOf(false) }
    var regexInvalid by remember { mutableStateOf(false) }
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
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                androidx.compose.material3.OutlinedTextField(
                    value = pattern,
                    onValueChange = {
                        pattern = it
                        regexInvalid = false
                        regexTooComplex = false
                    },
                    label = { Text(stringResource(if (isRegex) R.string.dialog_regex_label else R.string.dialog_pattern_label)) },
                    placeholder = { Text(stringResource(if (isRegex) R.string.dialog_regex_placeholder else R.string.dialog_wildcard_placeholder)) },
                    singleLine = true,
                    isError = regexInvalid || regexTooComplex,
                    supportingText =
                        when {
                            regexInvalid -> {
                                { Text(stringResource(R.string.dialog_invalid_regex), color = CatRed) }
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
                                    regexInvalid = false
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
                RuleDurationSection(duration) { duration = it }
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
                                    onAdd(trimmedPattern, true, description.trim(), scheduleState.toSchedule(), duration.millis)
                                } else {
                                    regexTooComplex = true
                                }
                            } catch (e: Exception) {
                                // The parser's text is English and points at an index, so the
                                // field says what to do and the log keeps the detail.
                                Log.w("BlocklistDialogs", "The pattern isn't a valid regex", e)
                                regexInvalid = true
                            }
                        } else {
                            onAdd(trimmedPattern, false, description.trim(), scheduleState.toSchedule(), duration.millis)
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
        properties = SecureDialogProperties,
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

/**
 * Edits a trusted entry's private name, note and the question to ask (#53);
 * those save with Save, and the snackbar offers Undo. The photo and ring
 * sound (#60) change at once through [media], each with its own toast, or
 * an Undo in here for a removal, and stay on this phone only.
 */
@Composable
internal fun EditTrustedNameDialog(
    entry: WhitelistEntry,
    onDismiss: () -> Unit,
    media: TrustedMediaActions = TrustedMediaActions(),
    recorderAvailable: Boolean = hasSoundRecorder(androidx.compose.ui.platform.LocalContext.current),
    onSave: (name: String, note: String, reminder: String) -> Unit,
) {
    var name by rememberSaveable(entry.id) { mutableStateOf(entry.name) }
    var note by rememberSaveable(entry.id) { mutableStateOf(entry.description) }
    var reminder by rememberSaveable(entry.id) { mutableStateOf(entry.reminder) }
    val save = { onSave(name.trim(), note.trim(), TrustedReminder.sanitize(reminder)) }
    // Closing the editor ends an Undo that's still up.
    val undo = rememberCardUndo()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        properties = SecureDialogProperties,
        title = { Text(stringResource(R.string.trusted_edit_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(PhoneFormatter.formatIsolated(entry.number), fontWeight = FontWeight.SemiBold, color = CatText)
                TrustedNameField(name) { name = it }
                androidx.compose.material3.OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.dialog_description)) },
                    singleLine = true,
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Next,
                        ),
                    colors =
                        androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CatGreen,
                            cursorColor = CatGreen,
                        ),
                )
                TrustedReminderField(reminder) { reminder = it }
                GradientDivider(color = CatGreen)
                TrustedPhotoSection(entry, media, undo)
                TrustedRingSection(entry, media, recorderAvailable, undo)
                // Together, so the snackbar's place adds no gap while it's empty.
                Column {
                    Text(stringResource(R.string.trusted_media_local_only), style = MaterialTheme.typography.labelSmall, color = CatSubtext)
                    CardSnackbarHost(undo.host)
                }
            }
        },
        confirmButton = {
            PremiumActionButton(
                label = stringResource(R.string.settings_save),
                icon = Icons.Default.Check,
                color = CatGreen,
                onClick = save,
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
    onAdd: (keyword: String, caseSensitive: Boolean, ignoreAccents: Boolean, description: String, schedule: TimeSchedule) -> Unit,
) {
    var keyword by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var caseSensitive by rememberSaveable { mutableStateOf(false) }
    var ignoreAccents by rememberSaveable { mutableStateOf(false) }
    var scheduleState by rememberSaveable(stateSaver = ScheduleUiState.Saver) { mutableStateOf(ScheduleUiState()) }
    val trimmedKeyword = keyword.trim()

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = com.sysadmindoc.callshield.ui.theme.SurfaceBright,
        title = { Text(stringResource(R.string.dialog_block_sms_keyword)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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
                KeywordOption(checked = caseSensitive, label = stringResource(R.string.blocklist_case_sensitive)) { caseSensitive = it }
                KeywordOption(
                    checked = ignoreAccents,
                    label = stringResource(R.string.blocklist_ignore_accents),
                    example = stringResource(R.string.dialog_keyword_accents_example),
                ) { ignoreAccents = it }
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
                    onAdd(trimmedKeyword, caseSensitive, ignoreAccents, description.trim(), scheduleState.toSchedule())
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

@Composable
private fun KeywordOption(
    checked: Boolean,
    label: String,
    example: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors =
                androidx.compose.material3.CheckboxDefaults
                    .colors(checkedColor = CatMauve),
        )
        Column {
            Text(label, style = MaterialTheme.typography.bodySmall)
            if (example != null) Text(example, style = MaterialTheme.typography.labelSmall, color = CatSubtext)
        }
    }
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
internal fun formatCoverage(count: Long): String =
    java.text.NumberFormat
        .getIntegerInstance()
        .format(count)

/** [count] as a plural quantity, which Android takes as an Int. */
internal fun pluralQuantity(count: Long): Int = count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

@Composable
fun HashWildcardRuleItem(
    rule: HashWildcardRule,
    onToggle: (Boolean) -> Unit,
    onRenew: (Long?) -> Unit,
    onDelete: () -> Unit,
) {
    val ended = rememberRuleEnded(rule.expiresAt)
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
                RuleEndPill(rule.expiresAt, ended)
            }
            PatternRuleSwitch(rule.pattern, rule.enabled, ended, onToggle, onRenew)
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
    onAdd: (pattern: String, description: String, schedule: TimeSchedule, lastsMillis: Long?) -> Unit,
) {
    var pattern by rememberSaveable { mutableStateOf("") }
    var duration by rememberSaveable { mutableStateOf(RuleDuration.ALWAYS) }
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
                // One that has ended covers nothing, and adding its pattern again replaces it.
                val now = System.currentTimeMillis()
                existing
                    .asSequence()
                    .filterNot { it.isExpired(now) }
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
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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
                RuleDurationSection(duration) { duration = it }
                ScheduleSection(scheduleState) { scheduleState = it }
            }
        },
        confirmButton = {
            PremiumActionButton(
                label = stringResource(R.string.hash_wildcard_dialog_add),
                icon = Icons.Default.Tune,
                color = CatPeach,
                onClick = { onAdd(trimmed, description.trim(), scheduleState.toSchedule(), duration.millis) },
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
