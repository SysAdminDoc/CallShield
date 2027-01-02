@file:Suppress("TooManyFunctions", "ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PhoneMissed
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.CallShieldDeviceAdmin
import com.sysadmindoc.callshield.service.senior.SpeakerAccess
import com.sysadmindoc.callshield.ui.CardSnackbarHost
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.SecureSheetProperties
import com.sysadmindoc.callshield.ui.noAutofill
import com.sysadmindoc.callshield.ui.rememberPermissionRequest
import com.sysadmindoc.callshield.ui.rememberSettingsPinGuard
import com.sysadmindoc.callshield.ui.singleChoiceChip
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.copyToClipboard
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.launch

internal const val CALL_TIME_LIMIT_TOGGLE_TAG = "call_time_limit_toggle"
internal const val CALL_TIME_LIMIT_STRICT_TAG = "call_time_limit_strict"
internal const val TRUSTED_PERSON_ROW_TAG = "trusted_person_row"
internal const val TRUSTED_PERSON_NAME_TAG = "trusted_person_name"
internal const val TRUSTED_PERSON_NUMBER_TAG = "trusted_person_number"
internal const val SETTINGS_PIN_ROW_TAG = "settings_pin_row"
internal const val SETTINGS_PIN_NEW_TAG = "settings_pin_new"
internal const val SETTINGS_PIN_REPEAT_TAG = "settings_pin_repeat"
internal const val SETTINGS_PIN_SAVE_TAG = "settings_pin_save"
internal const val SETTINGS_PIN_REMOVE_TAG = "settings_pin_remove"
internal const val KEEP_INSTALLED_TOGGLE_TAG = "keep_installed_toggle"
internal const val CALL_CONTROL_ACCESS_TAG = "call_control_access"
internal const val OUTGOING_RING_TIMEOUT_TAG = "outgoing_ring_timeout_toggle"

/** Ending a call needs the first; seeing calls start and who they're with needs the other two. */
internal val CALL_TIME_LIMIT_PERMISSIONS =
    listOf(
        Manifest.permission.ANSWER_PHONE_CALLS,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CALL_LOG,
    )

/** Settings for someone looking after the phone's owner: the call time limit and the trusted person. */
@Composable
internal fun CaregiverSettings(
    viewModel: MainViewModel,
    contactsPermissionGranted: Boolean,
    allowContacts: () -> Unit,
    notificationsGranted: Boolean,
    onEnableNotifications: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val limit by viewModel.callTimeLimit.collectAsStateWithLifecycle()
    var showTrustedPerson by rememberSaveable { mutableStateOf(false) }
    var phoneGranted by remember(context) { mutableStateOf(hasCallTimeLimitPermissions(context)) }
    var callControl by remember(context) { mutableStateOf(SpeakerAccess.granted(context)) }
    var canOverlay by remember(context) { mutableStateOf(Settings.canDrawOverlays(context)) }
    val snackbar = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    val removedMessage = stringResource(R.string.trusted_person_removed)
    val undoLabel = stringResource(R.string.profile_undo)
    val pinSet by viewModel.settingsPinSet.collectAsStateWithLifecycle()
    var showPin by rememberSaveable { mutableStateOf(false) }
    var showGuide by rememberSaveable { mutableStateOf(false) }
    val pinSavedMessage = stringResource(R.string.settings_pin_saved)
    val pinRemovedMessage = stringResource(R.string.settings_pin_removed)

    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    phoneGranted = hasCallTimeLimitPermissions(context)
                    callControl = SpeakerAccess.granted(context)
                    canOverlay = Settings.canDrawOverlays(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Contacts rides along when the limit spares contacts. Refusing it only
    // makes every caller count as unknown, so it never sends anyone to App info.
    val permissionRequest =
        rememberPermissionRequest(R.string.permission_phone_in_app_info, appInfoFor = CALL_TIME_LIMIT_PERMISSIONS) {
            phoneGranted = hasCallTimeLimitPermissions(context)
            if (phoneGranted) viewModel.setCallTimeLimitEnabled(true)
        }

    fun turnOn() {
        val missing = CALL_TIME_LIMIT_PERMISSIONS.filterNot { CallShieldPermissions.isPermissionGranted(context, it) }
        val wantsContacts = limit.scope == CallTimeLimitPolicy.Scope.NOT_IN_CONTACTS && !contactsPermissionGranted
        if (missing.isEmpty()) {
            viewModel.setCallTimeLimitEnabled(true)
            if (wantsContacts) allowContacts()
        } else {
            permissionRequest(if (wantsContacts) missing + Manifest.permission.READ_CONTACTS else missing)
        }
    }

    SettingsCard(stringResource(R.string.settings_caregiver)) {
        SettingsToggle(
            title = stringResource(R.string.settings_call_time_limit),
            subtitle = stringResource(R.string.settings_call_time_limit_desc),
            icon = Icons.Default.Timer,
            checked = limit.enabled,
            toggleTag = CALL_TIME_LIMIT_TOGGLE_TAG,
        ) { enabled -> if (enabled) turnOn() else viewModel.setCallTimeLimitEnabled(false) }
        if (limit.enabled) {
            if (!phoneGranted) {
                CaregiverNote(stringResource(R.string.settings_call_time_limit_permissions_missing), Icons.Default.PhoneDisabled) {
                    permissionRequest(CALL_TIME_LIMIT_PERMISSIONS.filterNot { CallShieldPermissions.isPermissionGranted(context, it) })
                }
            }
            if (!notificationsGranted) {
                CaregiverNote(
                    stringResource(R.string.settings_call_time_limit_notifications_missing),
                    Icons.Default.NotificationsOff,
                    onEnableNotifications,
                )
            }
            // #60: with this access the warning is also a large card over the call screen.
            if (!canOverlay) {
                CaregiverNote(stringResource(R.string.settings_call_time_limit_card_note), Icons.Default.Layers) {
                    context.startActivitySafely(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                        onFailure = {
                            context.startActivitySafely(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                            )
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            val choices = CallTimeLimitPolicy.MINUTE_CHOICES
            SettingsNumberStepper(
                label = stringResource(R.string.settings_hang_up_delay),
                valueText = pluralStringResource(R.plurals.settings_call_time_limit_minutes, limit.minutes, limit.minutes),
                value = choices.indexOf(limit.minutes).coerceAtLeast(0),
                minValue = 0,
                maxValue = choices.lastIndex,
                onValueChange = { index -> viewModel.setCallTimeLimitMinutes(choices[index]) },
            )
            // A placed call's answer is only seen with call control (#53, #59).
            Text(
                stringResource(
                    if (callControl) R.string.settings_call_time_limit_counts_from_answer else R.string.settings_call_time_limit_counts_from_dialing,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            GradientDivider()
            CallTimeLimitScopeChooser(selected = limit.scope) { scope ->
                viewModel.setCallTimeLimitScope(scope)
                if (scope == CallTimeLimitPolicy.Scope.NOT_IN_CONTACTS && !contactsPermissionGranted) allowContacts()
            }
            if (limit.scope == CallTimeLimitPolicy.Scope.NOT_IN_CONTACTS && !contactsPermissionGranted) {
                CaregiverNote(stringResource(R.string.settings_call_time_limit_contacts_missing), Icons.Default.Contacts, allowContacts)
            }
            GradientDivider()
            SettingsToggle(
                title = stringResource(R.string.settings_call_time_limit_strict),
                subtitle = stringResource(R.string.settings_call_time_limit_strict_desc),
                icon = Icons.Default.TimerOff,
                checked = limit.strictUnknown,
                toggleTag = CALL_TIME_LIMIT_STRICT_TAG,
            ) { viewModel.setCallTimeLimitStrictUnknown(it) }
            GradientDivider()
            SettingsLinkRow(
                title = stringResource(R.string.settings_trusted_person),
                value = limit.trustedPerson?.let(::trustedPersonSummary) ?: stringResource(R.string.trusted_person_desc),
                icon = Icons.Default.Person,
                modifier = Modifier.testTag(TRUSTED_PERSON_ROW_TAG),
                stackValue = true,
                onClick = { showTrustedPerson = true },
            )
            // #53: a scammer can borrow a family member's number and voice.
            Text(
                stringResource(R.string.caregiver_fake_caller_warning),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
        }
        GradientDivider()
        // #53: a placed call nobody answers is hung up before a voicemail robot picks up. No redial.
        SettingsToggle(
            title = stringResource(R.string.settings_outgoing_ring_timeout),
            subtitle = stringResource(R.string.settings_outgoing_ring_timeout_desc),
            icon = Icons.AutoMirrored.Filled.PhoneMissed,
            checked = limit.ringTimeout,
            toggleTag = OUTGOING_RING_TIMEOUT_TAG,
            note = if (SpeakerAccess.supported) null else stringResource(R.string.settings_senior_speaker_needs_android_12),
        ) { viewModel.setOutgoingRingTimeout(it) }
        if (limit.ringTimeout) {
            SettingsNumberStepper(
                label = stringResource(R.string.settings_outgoing_ring_timeout_after),
                valueText = pluralStringResource(R.plurals.settings_hang_up_delay_value, limit.ringTimeoutSeconds, limit.ringTimeoutSeconds),
                value = limit.ringTimeoutSeconds,
                minValue = CallTimeLimitPolicy.MIN_RING_TIMEOUT_SECONDS,
                maxValue = CallTimeLimitPolicy.MAX_RING_TIMEOUT_SECONDS,
                onValueChange = { seconds -> viewModel.setOutgoingRingTimeoutSeconds(seconds) },
            )
        }
        if ((limit.enabled || limit.ringTimeout) && SpeakerAccess.supported && !callControl) CallControlAccess()
        GradientDivider()
        LockScreenCallControls(viewModel, notificationsGranted, onEnableNotifications, snackbar)
        GradientDivider()
        SettingsLinkRow(
            title = stringResource(R.string.settings_pin),
            value = stringResource(if (pinSet == true) R.string.settings_pin_on else R.string.settings_pin_desc),
            icon = Icons.Default.Lock,
            modifier = Modifier.testTag(SETTINGS_PIN_ROW_TAG),
            stackValue = true,
            onClick = { showPin = true },
        )
        GradientDivider()
        KeepInstalledToggle(viewModel)
        GradientDivider()
        FeatureGuideRow { showGuide = true }
        CardSnackbarHost(snackbar)
    }
    if (showGuide) FeatureGuideSheet(onDismiss = { showGuide = false })

    if (showPin) {
        SettingsPinSetupSheet(
            pinSet = pinSet == true,
            onSave = { pin ->
                viewModel.setSettingsPin(pin)
                snackbarScope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(pinSavedMessage)
                }
            },
            onRemove = {
                viewModel.removeSettingsPin { removed ->
                    snackbarScope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        val result = snackbar.showSnackbar(pinRemovedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
                        if (result == SnackbarResult.ActionPerformed) viewModel.restoreSettingsPin(removed)
                    }
                }
            },
            onDismiss = { showPin = false },
        )
    }

    if (showTrustedPerson) {
        TrustedPersonSheet(
            current = limit.trustedPerson,
            title = stringResource(R.string.settings_trusted_person),
            description = stringResource(R.string.trusted_person_desc),
            onSave = viewModel::setTrustedPerson,
            onRemove = {
                val removed = limit.trustedPerson
                viewModel.setTrustedPerson(null)
                snackbarScope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val result = snackbar.showSnackbar(removedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
                    if (result == SnackbarResult.ActionPerformed && removed != null) viewModel.setTrustedPerson(removed)
                }
            },
            onDismiss = { showTrustedPerson = false },
        )
    }
}

/**
 * Keep CallShield on the phone (#53): a device admin with no policies, so
 * Android won't force stop or uninstall the app until it's turned off. Turning
 * it on goes through Android's own confirm screen; turning it off asks for the
 * Settings PIN when one is set.
 */
@Composable
private fun KeepInstalledToggle(viewModel: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var active by remember(context) { mutableStateOf(CallShieldDeviceAdmin.isActive(context)) }
    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) active = CallShieldDeviceAdmin.isActive(context)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val pinGuard = rememberSettingsPinGuard(viewModel)
    val confirm =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            active = CallShieldDeviceAdmin.isActive(context)
        }
    SettingsToggle(
        title = stringResource(R.string.settings_keep_installed),
        subtitle = stringResource(R.string.settings_keep_installed_desc),
        icon = Icons.Default.AdminPanelSettings,
        checked = active,
        toggleTag = KEEP_INSTALLED_TOGGLE_TAG,
    ) { on ->
        if (on) {
            try {
                confirm.launch(CallShieldDeviceAdmin.requestIntent(context))
            } catch (e: ActivityNotFoundException) {
                Log.w("CaregiverSettings", "No device admin screen on this phone", e)
                Toast.makeText(context, R.string.link_no_activity, Toast.LENGTH_SHORT).show()
            }
        } else {
            pinGuard {
                CallShieldDeviceAdmin.turnOff(context)
                // Android drops the admin after its disabled broadcast, so asking
                // isAdminActive right away can still say yes.
                active = false
            }
        }
    }
}

/**
 * Call control: the in-call service Speaker on answer uses, which also sees
 * when a placed call is answered. Its grant has no screen on the phone, so the
 * row copies the one command that grants it.
 */
@Composable
private fun CallControlAccess() {
    val context = LocalContext.current
    val command = SpeakerAccess.adbCommand(context.packageName)
    val title = stringResource(R.string.settings_call_control_access)
    val copied = stringResource(R.string.settings_senior_speaker_copied)
    Column(Modifier.fillMaxWidth().testTag(CALL_CONTROL_ACCESS_TAG)) {
        PermissionAccessRow(
            title = title,
            icon = Icons.Default.Usb,
            ready = false,
            readyLabel = stringResource(R.string.settings_access_ready),
            actionLabel = stringResource(R.string.settings_senior_speaker_copy),
            onAction = { context.copyToClipboard(title, command, copied) },
        )
        Text(
            stringResource(R.string.settings_senior_speaker_access_note, command),
            style = MaterialTheme.typography.labelSmall,
            color = CatPeach,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
    }
}

internal fun hasCallTimeLimitPermissions(context: Context): Boolean = CALL_TIME_LIMIT_PERMISSIONS.all { CallShieldPermissions.isPermissionGranted(context, it) }

internal fun trustedPersonSummary(person: CallTimeLimitPolicy.TrustedPerson): String = if (person.name.isBlank()) person.number else "${person.name}, ${person.number}"

/** "Not in contacts" or "All calls". */
@Composable
private fun CallTimeLimitScopeChooser(
    selected: CallTimeLimitPolicy.Scope,
    onSelect: (CallTimeLimitPolicy.Scope) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(stringResource(R.string.settings_call_time_limit_applies_to), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CallTimeLimitPolicy.Scope.entries.forEach { scope ->
                val label =
                    when (scope) {
                        CallTimeLimitPolicy.Scope.NOT_IN_CONTACTS -> R.string.settings_call_time_limit_scope_unknown
                        CallTimeLimitPolicy.Scope.ALL_CALLS -> R.string.settings_call_time_limit_scope_all
                    }
                FilterChip(
                    selected = selected == scope,
                    onClick = { onSelect(scope) },
                    label = { Text(stringResource(label), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.weight(1f).singleChoiceChip(),
                    colors =
                        FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CatGreen.copy(alpha = 0.18f),
                            selectedLabelColor = CatText,
                        ),
                )
            }
        }
        if (selected == CallTimeLimitPolicy.Scope.NOT_IN_CONTACTS) {
            Text(
                stringResource(R.string.settings_call_time_limit_scope_unknown_desc),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
            )
        }
    }
}

/** Something the limit can't do yet, and the tap that fixes it. */
@Composable
internal fun CaregiverNote(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .background(CatPeach.copy(alpha = 0.10f), RoundedCornerShape(ShapeMd))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, contentDescription = null, tint = CatPeach, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = CatText)
    }
}

/**
 * Picks the trusted person, or an emergency contact for the lock screen (#80),
 * from the system contact picker, which hands back just the one row picked, so CallShield needs no Contacts access for it, or
 * takes a typed name and number. A number [refusal] has a line for can't be
 * saved, and the line shows under it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrustedPersonSheet(
    current: CallTimeLimitPolicy.TrustedPerson?,
    title: String,
    description: String,
    onSave: (CallTimeLimitPolicy.TrustedPerson) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    refusal: (String) -> String? = { null },
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by rememberSaveable { mutableStateOf(current?.name.orEmpty()) }
    var number by rememberSaveable { mutableStateOf(current?.number.orEmpty()) }
    val person = CallTimeLimitPolicy.trustedPerson(name, number)
    val refused = person?.let { refusal(it.number) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
            val picked = result.data?.data?.let { readPickedPhone(context, it) }
            if (picked == null) {
                Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show()
            } else {
                name = picked.name
                number = picked.number
            }
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier =
                Modifier
                    .underSheetDragHandle()
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = CatText,
                fontWeight = FontWeight.SemiBold,
            )
            Text(description, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
            PremiumActionButton(
                label = stringResource(R.string.trusted_person_pick),
                icon = Icons.Default.Contacts,
                color = CatBlue,
                onClick = {
                    try {
                        picker.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.link_no_activity, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                outlined = true,
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(CallTimeLimitPolicy.MAX_NAME_LENGTH) },
                label = { Text(stringResource(R.string.trusted_person_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(TRUSTED_PERSON_NAME_TAG),
            )
            OutlinedTextField(
                value = number,
                onValueChange = { number = it.take(CallTimeLimitPolicy.MAX_NUMBER_LENGTH) },
                label = { Text(stringResource(R.string.dialog_phone_number)) },
                singleLine = true,
                isError = refused != null,
                supportingText = refused?.let { line -> { Text(line) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth().testTag(TRUSTED_PERSON_NUMBER_TAG),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (current != null) {
                    PremiumActionButton(
                        label = stringResource(R.string.keyword_preset_remove),
                        icon = Icons.Default.PersonRemove,
                        color = CatRed,
                        onClick = {
                            onRemove()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                        outlined = true,
                    )
                } else {
                    PremiumActionButton(
                        label = stringResource(R.string.dialog_cancel),
                        icon = Icons.Default.Close,
                        color = CatSubtext,
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        outlined = true,
                    )
                }
                PremiumActionButton(
                    label = stringResource(R.string.settings_save),
                    icon = Icons.Default.Check,
                    color = CatGreen,
                    onClick = {
                        person?.let(onSave)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = person != null && refused == null,
                )
            }
        }
    }
}

/**
 * Sets a new Settings PIN, typed twice, or removes the one in place. The PIN
 * is kept in memory only while typed; the repository stores a salted hash.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsPinSetupSheet(
    pinSet: Boolean,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pin by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val mismatch = repeat.length >= pin.length && repeat.isNotEmpty() && repeat != pin
    val ready = SettingsPin.isValid(pin) && repeat == pin
    val mismatchText = if (mismatch) stringResource(R.string.settings_pin_mismatch) else null

    fun digits(typed: String) = typed.filter { it in '0'..'9' }.take(SettingsPin.MAX_LENGTH)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
        properties = SecureSheetProperties,
    ) {
        Column(
            modifier =
                Modifier
                    .underSheetDragHandle()
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.settings_pin),
                style = MaterialTheme.typography.titleMedium,
                color = CatText,
                fontWeight = FontWeight.SemiBold,
            )
            Text(stringResource(R.string.settings_pin_desc), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
            OutlinedTextField(
                value = pin,
                onValueChange = { pin = digits(it) },
                label = { Text(stringResource(R.string.settings_pin_new)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().noAutofill().testTag(SETTINGS_PIN_NEW_TAG),
            )
            OutlinedTextField(
                value = repeat,
                onValueChange = { repeat = digits(it) },
                label = { Text(stringResource(R.string.settings_pin_repeat)) },
                singleLine = true,
                isError = mismatch,
                supportingText = mismatchText?.let { msg -> { Text(msg) } },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().noAutofill().testTag(SETTINGS_PIN_REPEAT_TAG),
            )
            Text(stringResource(R.string.settings_pin_forgotten), style = MaterialTheme.typography.bodySmall, color = CatPeach)
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (pinSet) {
                    PremiumActionButton(
                        label = stringResource(R.string.keyword_preset_remove),
                        icon = Icons.Default.LockOpen,
                        color = CatRed,
                        onClick = {
                            onRemove()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f).testTag(SETTINGS_PIN_REMOVE_TAG),
                        outlined = true,
                    )
                } else {
                    PremiumActionButton(
                        label = stringResource(R.string.dialog_cancel),
                        icon = Icons.Default.Close,
                        color = CatSubtext,
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        outlined = true,
                    )
                }
                PremiumActionButton(
                    label = stringResource(R.string.settings_save),
                    icon = Icons.Default.Check,
                    color = CatGreen,
                    onClick = {
                        onSave(pin)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f).testTag(SETTINGS_PIN_SAVE_TAG),
                    enabled = ready,
                )
            }
        }
    }
}

/**
 * The name and number of the phone row the contact picker returned. The
 * picker grants read access to that one row only; null when it can't be read.
 */
internal fun readPickedPhone(
    context: Context,
    uri: Uri,
): CallTimeLimitPolicy.TrustedPerson? =
    try {
        context.contentResolver
            .query(
                uri,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                CallTimeLimitPolicy.trustedPerson(cursor.getString(0).orEmpty(), cursor.getString(1).orEmpty())
            }
    } catch (e: RuntimeException) {
        Log.w("TrustedPerson", "Couldn't read the picked contact", e)
        null
    }
