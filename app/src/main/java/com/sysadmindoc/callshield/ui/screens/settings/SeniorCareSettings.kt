@file:Suppress("TooManyFunctions", "ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PhoneMissed
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.CallPlacer
import com.sysadmindoc.callshield.service.senior.MissedCall
import com.sysadmindoc.callshield.service.senior.ReminderAlert
import com.sysadmindoc.callshield.service.senior.RingerFloor
import com.sysadmindoc.callshield.service.senior.SeniorCaller
import com.sysadmindoc.callshield.service.senior.SeniorCallers
import com.sysadmindoc.callshield.service.senior.SpeakerAccess
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.rememberPermissionRequest
import com.sysadmindoc.callshield.ui.rememberSettingsPinGuard
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.copyToClipboard
import com.sysadmindoc.callshield.util.startActivitySafely
import com.sysadmindoc.callshield.data.SeniorCareSettings as Aids

/**
 * Senior care: aids for someone who misses calls because the phone is too
 * quiet, too far away or hard to see. The master switch turns on a
 * recommended set the first time; each aid has its own switch after that.
 * Access an aid needs shows next to it, only while it's missing.
 */
@Composable
internal fun SeniorCareSettings(
    viewModel: MainViewModel,
    notificationAccessGranted: Boolean,
    notificationsGranted: Boolean,
    onEnableNotifications: () -> Unit,
    // For the call-back hold, which needs the call redirection role (see OutgoingCallHoldToggle).
    redirectionRoleHeld: Boolean = false,
    redirectionRoleAvailable: Boolean = false,
    onRequestRedirectionRole: () -> Unit = {},
) {
    val context = LocalContext.current
    val aids by viewModel.seniorCare.collectAsStateWithLifecycle()
    var access by remember(context) { mutableStateOf(SeniorAccess.read(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) access = SeniorAccess.read(context)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val requestCallerAccess =
        rememberPermissionRequest(R.string.settings_senior_allow_in_app_info) { access = SeniorAccess.read(context) }
    val update: ((Aids) -> Aids) -> Unit = { change -> viewModel.updateSeniorCare(change) }
    // Bringing the Block buttons back asks for the Settings PIN when one is set,
    // whether that's this switch or the master switch while it's on.
    val pinGuard = rememberSettingsPinGuard(viewModel)
    var showGuide by rememberSaveable { mutableStateOf(false) }
    val speech = rememberSpeechPreview()

    SettingsCard(stringResource(R.string.settings_senior_care)) {
        SettingsToggle(
            stringResource(R.string.settings_senior_care_toggle),
            stringResource(R.string.settings_senior_care_toggle_desc),
            Icons.Default.Elderly,
            aids.enabled,
        ) { on -> if (!on && aids.hidesBlockButtons) pinGuard { viewModel.setSeniorCare(false) } else viewModel.setSeniorCare(on) }
        if (!aids.enabled) {
            // #53: the guide is there before anything's turned on, to help decide.
            RingTimeRow()
            FeatureGuideRow { showGuide = true }
            return@SettingsCard
        }
        Text(
            stringResource(R.string.settings_senior_dnd_note),
            style = MaterialTheme.typography.labelSmall,
            color = CatSubtext,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
        )
        GradientDivider()
        RingerFloorControls(aids, access, update, onGrant = { context.openSeniorAccess(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) })
        EscalatingRingControls(aids, update)
        SettingsToggle(
            stringResource(R.string.settings_senior_speak_caller),
            stringResource(R.string.settings_senior_speak_caller_desc),
            Icons.Default.RecordVoiceOver,
            aids.speakCaller,
        ) { on -> update { it.copy(speakCaller = on) } }
        if (aids.speakCaller) {
            SpeechHearButton(speech, aids, R.string.settings_senior_hear_caller) { context, name ->
                SeniorCallers.announcement(context, SeniorCaller.Named(name))
            }
        }
        AttentionSoundControls(aids, viewModel, update)
        StrongVibrationControls(aids, update)
        SettingsToggle(
            stringResource(R.string.settings_senior_flash),
            stringResource(R.string.settings_senior_flash_desc),
            Icons.Default.FlashlightOn,
            aids.flashAlerts,
        ) { on -> update { it.copy(flashAlerts = on) } }
        SettingsToggle(
            stringResource(R.string.settings_senior_pulse_screen),
            stringResource(R.string.settings_senior_pulse_screen_desc),
            Icons.Default.BorderOuter,
            aids.pulseScreen,
        ) { on -> update { it.copy(pulseScreen = on) } }
        if (aids.pulseScreen && !access.overlay) {
            SeniorAccessRow(
                title = stringResource(R.string.settings_senior_overlay_access),
                note = stringResource(R.string.settings_senior_pulse_overlay_note),
                icon = Icons.Default.Layers,
            ) { context.openOverlayAccess() }
        }
        // #53: the blink and the pulse are once a second (TorchBlinker, ScreenPulse), under
        // the rate photosensitivity guidance warns about, but some people react to any
        // flashing light. The line sits under both switches.
        Text(
            stringResource(R.string.settings_senior_flash_safety),
            style = MaterialTheme.typography.labelSmall,
            color = CatSubtext,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
        )
        SpeakerControls(aids, access, update)
        CallVolumeControls(aids, update)
        SettingsToggle(
            stringResource(R.string.settings_senior_hide_block_buttons),
            stringResource(R.string.settings_senior_hide_block_buttons_desc),
            Icons.Default.VisibilityOff,
            aids.hideBlockButtons,
        ) { on -> if (on) update { it.copy(hideBlockButtons = true) } else pinGuard { update { it.copy(hideBlockButtons = false) } } }
        // The same switch as under Safety: a missed scam call is easy to call back from Recents.
        OutgoingCallHoldToggle(
            viewModel,
            redirectionRoleHeld,
            redirectionRoleAvailable,
            onRequestRedirectionRole,
            description = stringResource(R.string.settings_senior_outgoing_hold_desc),
            toggleTag = null,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android's own screen and camera flash for notifications, which came
            // with Android 14; older phones don't have it, so the row stays away.
            SettingsLinkRow(
                title = stringResource(R.string.settings_senior_flash_notifications),
                value = stringResource(R.string.settings_senior_flash_notifications_where),
                icon = Icons.Default.Accessibility,
                stackValue = true,
            ) { context.openFlashNotifications() }
        }
        GradientDivider()
        ReminderControls(
            aids = aids,
            access = access,
            notificationsGranted = notificationsGranted,
            viewModel = viewModel,
            speech = speech,
            update = update,
            onEnableNotifications = onEnableNotifications,
            onAccessChanged = { access = SeniorAccess.read(context) },
        )
        if (aids.actsOnRing && !notificationAccessGranted) {
            SeniorAccessRow(
                title = stringResource(R.string.settings_grant_notification_access),
                note = stringResource(R.string.settings_senior_notification_access_note),
                icon = Icons.Default.NotificationsActive,
            ) { context.startActivitySafely(CallShieldPermissions.notificationAccessIntent(context)) }
        }
        if ((aids.speakCaller || aids.missedCallReminders || aids.speakerOnAnswer) && !access.callerDetails) {
            SeniorAccessRow(
                title = stringResource(R.string.settings_senior_caller_access),
                note = stringResource(R.string.settings_senior_caller_access_note),
                icon = Icons.Default.Contacts,
            ) { requestCallerAccess(SeniorAccess.CALLER_PERMISSIONS) }
        }
        if (aids.actsOnRing || aids.remindMissedCalls) {
            GradientDivider()
            SoundTuningControls(aids, update)
        }
        if (aids.announceCaller || (aids.speakReminder && aids.reminderRecording.isEmpty())) {
            SpeechEngineControls(aids, update)
        }
        GradientDivider()
        NightModeControls(
            aids = aids,
            callLogGranted = access.callLog,
            update = update,
            onGrantCallLog = { requestCallerAccess(listOf(Manifest.permission.READ_CALL_LOG)) },
        )
        GradientDivider()
        RingTimeRow()
        FeatureGuideRow { showGuide = true }
    }
    if (showGuide) FeatureGuideSheet(onDismiss = { showGuide = false })
}

@Composable
private fun RingerFloorControls(
    aids: Aids,
    access: SeniorAccess,
    update: ((Aids) -> Aids) -> Unit,
    onGrant: () -> Unit,
) {
    SettingsToggle(
        stringResource(R.string.settings_senior_ringer_floor),
        stringResource(R.string.settings_senior_ringer_floor_desc),
        Icons.AutoMirrored.Filled.VolumeUp,
        aids.ringerFloor,
    ) { on -> update { it.copy(ringerFloor = on) } }
    if (!aids.ringerFloor) return
    SettingsNumberStepper(
        label = stringResource(R.string.settings_senior_ringer_floor_level),
        valueText = stringResource(R.string.settings_senior_ringer_floor_value, aids.ringerFloorPercent),
        value = aids.ringerFloorPercent,
        minValue = Aids.MIN_FLOOR_PERCENT,
        maxValue = Aids.MAX_FLOOR_PERCENT,
        step = Aids.FLOOR_STEP_PERCENT,
    ) { percent -> update { it.copy(ringerFloorPercent = percent) } }
    if (!access.policy) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_senior_dnd_access),
            note = stringResource(R.string.settings_senior_dnd_access_note),
            icon = Icons.Default.DoNotDisturbOn,
            onGrant = onGrant,
        )
    }
    if (access.ringerRefused) {
        Text(
            stringResource(R.string.settings_senior_ringer_refused),
            style = MaterialTheme.typography.labelSmall,
            color = CatPeach,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
    }
}

@Composable
private fun EscalatingRingControls(
    aids: Aids,
    update: ((Aids) -> Aids) -> Unit,
) {
    SettingsToggle(
        stringResource(R.string.settings_senior_escalating_ring),
        stringResource(R.string.settings_senior_escalating_ring_desc),
        Icons.Default.NotificationsActive,
        aids.escalatingRing,
    ) { on -> update { it.copy(escalatingRing = on) } }
    if (!aids.escalatingRing) return
    SettingsNumberStepper(
        label = stringResource(R.string.settings_senior_escalate_after),
        valueText =
            pluralStringResource(R.plurals.settings_senior_escalate_after_value, aids.escalateAfterSeconds, aids.escalateAfterSeconds),
        value = aids.escalateAfterSeconds,
        minValue = Aids.MIN_ESCALATE_AFTER_SECONDS,
        maxValue = Aids.MAX_ESCALATE_AFTER_SECONDS,
        step = Aids.ESCALATE_STEP_SECONDS,
    ) { seconds -> update { it.copy(escalateAfterSeconds = seconds) } }
}

@Composable
private fun ReminderControls(
    aids: Aids,
    access: SeniorAccess,
    notificationsGranted: Boolean,
    viewModel: MainViewModel,
    speech: SpeechPreviewState,
    update: ((Aids) -> Aids) -> Unit,
    onEnableNotifications: () -> Unit,
    onAccessChanged: () -> Unit,
) {
    val context = LocalContext.current
    SettingsToggle(
        stringResource(R.string.settings_senior_missed_call_reminders),
        stringResource(R.string.settings_senior_missed_call_reminders_desc),
        Icons.AutoMirrored.Filled.PhoneMissed,
        aids.missedCallReminders,
    ) { on -> update { it.copy(missedCallReminders = on) } }
    if (!aids.missedCallReminders) return
    SettingsChoiceChips(
        label = stringResource(R.string.settings_senior_reminder_every),
        options =
            Aids.REMINDER_MINUTE_CHOICES.map { minutes ->
                minutes to pluralStringResource(R.plurals.settings_senior_reminder_minutes, minutes, minutes)
            },
        selected = aids.reminderMinutes,
    ) { minutes -> update { it.copy(reminderMinutes = minutes) } }
    Spacer(Modifier.height(4.dp))
    SettingsToggle(
        stringResource(R.string.settings_senior_vary_reminders),
        stringResource(R.string.settings_senior_vary_reminders_desc),
        Icons.Default.Shuffle,
        aids.varyReminders,
    ) { on -> update { it.copy(varyReminders = on) } }
    SettingsToggle(
        stringResource(R.string.settings_senior_spoken_reminder),
        stringResource(R.string.settings_senior_spoken_reminder_desc),
        Icons.Default.RecordVoiceOver,
        aids.spokenReminder,
        note = if (aids.reminderRecording.isEmpty()) null else stringResource(R.string.settings_senior_spoken_reminder_recording),
    ) { on -> update { it.copy(spokenReminder = on) } }
    // A recording takes the words' place, and has its own Play button.
    if (aids.spokenReminder && aids.reminderRecording.isEmpty()) {
        SpeechHearButton(speech, aids, R.string.settings_senior_hear_reminder) { context, name ->
            // A few minutes back, so the preview says how long ago too (#78).
            val now = System.currentTimeMillis()
            ReminderAlert.spokenText(context, listOf(MissedCall(number = "", name = name, missedAt = now - PREVIEW_MISSED_AGO_MS)), now)
        }
    }
    ReminderRecordingControls(aids, viewModel)
    ReminderCardControls(aids, access, update, onAccessChanged)
    SettingsToggle(
        stringResource(R.string.settings_senior_recents_end_reminders),
        stringResource(R.string.settings_senior_recents_end_reminders_desc),
        Icons.Default.History,
        aids.recentsEndReminders,
    ) { on -> update { it.copy(recentsEndReminders = on) } }
    if (!notificationsGranted) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_notifications),
            note = stringResource(R.string.settings_senior_notifications_note),
            icon = Icons.Default.Notifications,
            onGrant = onEnableNotifications,
        )
    }
    if (!access.exactAlarms && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_senior_exact_alarms),
            note = stringResource(R.string.settings_senior_exact_alarms_note),
            icon = Icons.Default.Alarm,
        ) {
            context.startActivitySafely(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
            )
        }
    }
}

/** The missed calls as a large card (#78), with the access it needs and the one that lets Call back call right away. */
@Composable
private fun ReminderCardControls(
    aids: Aids,
    access: SeniorAccess,
    update: ((Aids) -> Aids) -> Unit,
    onAccessChanged: () -> Unit,
) {
    val context = LocalContext.current
    val requestCall = rememberPermissionRequest(R.string.settings_phone_in_app_info) { onAccessChanged() }
    SettingsToggle(
        stringResource(R.string.settings_senior_reminder_card),
        stringResource(R.string.settings_senior_reminder_card_desc),
        Icons.Default.ContactPhone,
        aids.reminderCard,
    ) { on -> update { it.copy(reminderCard = on) } }
    if (!aids.reminderCard) return
    if (!access.overlay) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_senior_overlay_access),
            note = stringResource(R.string.settings_senior_card_overlay_note),
            icon = Icons.Default.Layers,
        ) { context.openOverlayAccess() }
    }
    if (!access.placeCalls) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_senior_card_call_access),
            note = stringResource(R.string.settings_senior_card_call_note),
            icon = Icons.Default.Call,
        ) { requestCall(listOf(Manifest.permission.CALL_PHONE)) }
    }
}

/** How long ago the call in "Hear a reminder" was missed. */
private const val PREVIEW_MISSED_AGO_MS = 5 * 60_000L

/**
 * Speaker on answer. Its grant has no screen on the phone, so the access row
 * copies the one command that grants it instead of opening Settings.
 */
@Composable
private fun SpeakerControls(
    aids: Aids,
    access: SeniorAccess,
    update: ((Aids) -> Aids) -> Unit,
) {
    val context = LocalContext.current
    SettingsToggle(
        stringResource(R.string.settings_senior_speaker_on_answer),
        stringResource(R.string.settings_senior_speaker_on_answer_desc),
        Icons.Default.SpeakerPhone,
        aids.speakerOnAnswer,
        note = if (SpeakerAccess.supported) null else stringResource(R.string.settings_senior_speaker_needs_android_12),
    ) { on -> update { it.copy(speakerOnAnswer = on) } }
    if (!aids.speakerOnAnswer || !SpeakerAccess.supported || access.speaker) return
    val command = SpeakerAccess.adbCommand(context.packageName)
    val title = stringResource(R.string.settings_senior_speaker_access)
    val copied = stringResource(R.string.settings_senior_speaker_copied)
    SeniorAccessRow(
        title = title,
        note = stringResource(R.string.settings_senior_speaker_access_note, command),
        icon = Icons.Default.Usb,
        actionLabel = stringResource(R.string.settings_senior_speaker_copy),
    ) { context.copyToClipboard(title, command, copied) }
}

/** A missing piece of access, with what it's for and a button to grant it. */
@Composable
internal fun SeniorAccessRow(
    title: String,
    note: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    actionLabel: String = stringResource(R.string.settings_access_grant),
    onGrant: () -> Unit,
) {
    PermissionAccessRow(
        title = title,
        icon = icon,
        ready = false,
        readyLabel = stringResource(R.string.settings_access_ready),
        actionLabel = actionLabel,
        onAction = onGrant,
    )
    Text(
        note,
        style = MaterialTheme.typography.labelSmall,
        color = CatPeach,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
}

/**
 * #60: the call volume put back up when it drops under a level mid-call. Not a
 * key interception: the volume is only read and set again.
 */
@Composable
private fun CallVolumeControls(
    aids: Aids,
    update: ((Aids) -> Aids) -> Unit,
) {
    SettingsToggle(
        stringResource(R.string.settings_senior_call_volume),
        stringResource(R.string.settings_senior_call_volume_desc),
        Icons.Default.PhoneInTalk,
        aids.callVolumeFloor,
    ) { on -> update { it.copy(callVolumeFloor = on) } }
    if (!aids.callVolumeFloor) return
    SettingsNumberStepper(
        label = stringResource(R.string.settings_senior_call_volume_level),
        valueText = stringResource(R.string.settings_senior_ringer_floor_value, aids.callVolumePercent),
        value = aids.callVolumePercent,
        minValue = Aids.MIN_FLOOR_PERCENT,
        maxValue = Aids.MAX_FLOOR_PERCENT,
        step = Aids.FLOOR_STEP_PERCENT,
    ) { percent -> update { it.copy(callVolumePercent = percent) } }
}

private fun Context.openSeniorAccess(action: String) {
    startActivitySafely(Intent(action))
}

private fun Context.openOverlayAccess() {
    startActivitySafely(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
}

/**
 * #58: Android's own flash notifications page. Android 16 opens it by an action
 * of its own (FlashNotificationsActivity in AOSP Settings, with no constant in
 * the SDK); Android 14 and 15 keep it inside Accessibility with no action that
 * reaches it, so there Accessibility opens with a toast that says what to look for.
 */
private fun Context.openFlashNotifications() {
    if (startActivitySafely(Intent(ACTION_FLASH_NOTIFICATIONS_SETTINGS), onFailure = {})) return
    if (startActivitySafely(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) {
        Toast.makeText(this, getString(R.string.settings_senior_flash_notifications_find), Toast.LENGTH_LONG).show()
    }
}

private const val ACTION_FLASH_NOTIFICATIONS_SETTINGS = "android.settings.FLASH_NOTIFICATIONS_SETTINGS"

/** The access senior care's aids lean on, read again each time Settings comes back to the front. */
private data class SeniorAccess(
    val policy: Boolean,
    val exactAlarms: Boolean,
    val callerDetails: Boolean,
    val callLog: Boolean,
    val speaker: Boolean,
    val overlay: Boolean,
    val placeCalls: Boolean,
    /** Android turned down the ringer floor's last change. */
    val ringerRefused: Boolean,
) {
    companion object {
        val CALLER_PERMISSIONS = listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)

        fun read(context: Context): SeniorAccess =
            SeniorAccess(
                policy = context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true,
                exactAlarms =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true,
                callerDetails = CALLER_PERMISSIONS.all { CallShieldPermissions.isPermissionGranted(context, it) },
                callLog = CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CALL_LOG),
                speaker = SpeakerAccess.granted(context),
                overlay = Settings.canDrawOverlays(context),
                placeCalls = CallPlacer.canPlace(context),
                ringerRefused = RingerFloor.lastChangeRefused(context),
            )
    }
}
