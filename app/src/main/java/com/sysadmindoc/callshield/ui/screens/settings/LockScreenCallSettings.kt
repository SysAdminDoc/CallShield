@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContactPhone
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneDisabled
import androidx.compose.material.icons.filled.PhonelinkLock
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.service.CallPlacer
import com.sysadmindoc.callshield.service.LockScreenCall
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.rememberPermissionRequest
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.launch

internal const val LOCK_SCREEN_CALL_TOGGLE_TAG = "lock_screen_call_toggle"
internal const val LOCK_SCREEN_CALL_PERSON_TAG = "lock_screen_call_person_"

/** No contact row's sheet is open. */
private const val NOBODY = -1

/** Emergency contacts on the lock screen (#80): the switch, who the buttons call, and what's still missing for them. */
@Composable
internal fun LockScreenCallControls(
    viewModel: MainViewModel,
    notificationsGranted: Boolean,
    onEnableNotifications: () -> Unit,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by viewModel.lockScreenCall.collectAsStateWithLifecycle()
    var canCall by remember(context) { mutableStateOf(CallPlacer.canPlace(context)) }
    var hidden by remember(context) { mutableStateOf(lockScreenHidesNotifications(context)) }
    var editing by rememberSaveable { mutableIntStateOf(NOBODY) }
    val scope = rememberCoroutineScope()
    val removedMessage = stringResource(R.string.lock_screen_call_removed)
    val undoLabel = stringResource(R.string.profile_undo)
    val refusal = { number: String -> number.takeIf { LockScreenCall.needsEmergencyButton(context, it) }?.let { LockScreenCall.emergencyNote(context, it) } }
    // Back from Android's settings, the notification may be allowed or its buttons may call by themselves now.
    // MainActivity puts the notification itself up to date.
    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    canCall = CallPlacer.canPlace(context)
                    hidden = lockScreenHidesNotifications(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val requestCall =
        rememberPermissionRequest(R.string.settings_phone_in_app_info) {
            canCall = CallPlacer.canPlace(context)
            LockScreenCall.refresh(context.applicationContext)
        }

    SettingsToggle(
        title = stringResource(R.string.settings_lock_screen_call),
        subtitle = stringResource(R.string.settings_lock_screen_call_desc),
        icon = Icons.Default.PhonelinkLock,
        checked = settings.enabled,
        toggleTag = LOCK_SCREEN_CALL_TOGGLE_TAG,
    ) { on ->
        viewModel.setLockScreenCallEnabled(on)
        if (on && settings.people.isEmpty()) editing = 0
        if (on && !canCall) requestCall(listOf(Manifest.permission.CALL_PHONE))
    }
    if (!settings.enabled) return
    if (!notificationsGranted) {
        CaregiverNote(stringResource(R.string.settings_lock_screen_call_notifications), Icons.Default.NotificationsOff, onEnableNotifications)
    } else if (hidden) {
        CaregiverNote(stringResource(R.string.settings_lock_screen_call_hidden), Icons.Default.NotificationsOff) {
            context.openLockScreenNotifications()
        }
    }
    if (!canCall) {
        CaregiverNote(stringResource(R.string.settings_lock_screen_call_permission), Icons.Default.PhoneDisabled) {
            requestCall(listOf(Manifest.permission.CALL_PHONE))
        }
    }
    listOf(R.string.settings_lock_screen_call_first, R.string.settings_lock_screen_call_second)
        .take((settings.people.size + 1).coerceAtMost(LockScreenCallSettings.MAX_PEOPLE))
        .forEachIndexed { index, title ->
            val person = settings.people.getOrNull(index)
            SettingsLinkRow(
                title = stringResource(title),
                value =
                    person?.let { refusal(it.number) ?: trustedPersonSummary(it) }
                        ?: stringResource(R.string.settings_lock_screen_call_pick),
                icon = if (index == 0) Icons.Default.ContactPhone else Icons.Default.Person,
                modifier = Modifier.testTag(LOCK_SCREEN_CALL_PERSON_TAG + index),
                stackValue = true,
                onClick = { editing = index },
            )
        }
    if (editing == NOBODY) return
    val index = editing
    TrustedPersonSheet(
        current = settings.people.getOrNull(index),
        title = stringResource(if (index == 0) R.string.settings_lock_screen_call_first else R.string.settings_lock_screen_call_second),
        description = stringResource(R.string.settings_lock_screen_call_person_desc),
        onSave = { person -> viewModel.updateLockScreenCall { it.withPerson(index, person) } },
        onRemove = {
            val before = settings.people
            viewModel.updateLockScreenCall { it.withPerson(index, null) }
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val result = snackbar.showSnackbar(removedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) viewModel.updateLockScreenCall { it.copy(people = before) }
            }
        },
        onDismiss = { editing = NOBODY },
        refusal = refusal,
    )
}

/** Whether this phone keeps every notification, or this one, off its lock screen. */
private fun lockScreenHidesNotifications(context: Context): Boolean {
    val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(LockScreenCall.CHANNEL)
    if (channel != null && channel.importance <= NotificationManager.IMPORTANCE_LOW) return true
    return try {
        Settings.Secure.getInt(context.contentResolver, LOCK_SCREEN_NOTIFICATIONS, 1) == 0
    } catch (e: SecurityException) {
        // Not a setting every Android version lets an app read; then the row just stays away.
        Log.i("LockScreenCall", "Android doesn't say whether the lock screen shows notifications", e)
        false
    }
}

private fun Context.openLockScreenNotifications() {
    val blocked =
        getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(LockScreenCall.CHANNEL)
            ?.let { it.importance <= NotificationManager.IMPORTANCE_LOW } == true
    val channelPage =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, LockScreenCall.CHANNEL)
    if (blocked && startActivitySafely(channelPage, onFailure = {})) return
    if (startActivitySafely(Intent(ALL_NOTIFICATION_SETTINGS), onFailure = {})) return
    startActivitySafely(Intent(Settings.ACTION_SETTINGS))
}

/** Settings.Secure's key for "Notifications on lock screen", hidden from the SDK. */
private const val LOCK_SCREEN_NOTIFICATIONS = "lock_screen_show_notifications"

/** Android's own Notifications page, which has the lock screen choice. */
private const val ALL_NOTIFICATION_SETTINGS = "android.settings.NOTIFICATION_SETTINGS"
