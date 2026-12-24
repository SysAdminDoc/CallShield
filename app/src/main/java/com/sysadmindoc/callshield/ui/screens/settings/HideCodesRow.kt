@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Password
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.util.startActivitySafely

/**
 * "Hide codes during calls" (#75), with what it still lacks: notification
 * access to see a code arrive, notifications to say one was hidden, and the
 * phone permission to know a phone call is on.
 */
@Composable
internal fun HideCodesRow(
    viewModel: MainViewModel,
    notificationAccessGranted: Boolean,
    notificationsGranted: Boolean,
    onEnableNotifications: () -> Unit,
) {
    val context = LocalContext.current
    val hideCodes by viewModel.hideCodesDuringCalls.collectAsStateWithLifecycle()
    val phoneAccess = CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_PHONE_STATE)
    SettingsToggle(
        stringResource(R.string.settings_hide_codes),
        stringResource(R.string.settings_hide_codes_desc),
        Icons.Default.Password,
        hideCodes,
        toggleTag = SETTINGS_HIDE_CODES_TAG,
        note = if (hideCodes && !phoneAccess) stringResource(R.string.settings_hide_codes_needs_phone) else null,
        onCheckedChange = viewModel::setHideCodesDuringCalls,
    )
    if (hideCodes && !notificationAccessGranted) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_grant_notification_access),
            note = stringResource(R.string.settings_hide_codes_needs_access),
            icon = Icons.Default.NotificationsActive,
        ) { context.startActivitySafely(CallShieldPermissions.notificationAccessIntent(context)) }
    }
    if (hideCodes && !notificationsGranted) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_notifications),
            note = stringResource(R.string.settings_hide_codes_needs_notifications),
            icon = Icons.Default.Notifications,
            onGrant = onEnableNotifications,
        )
    }
}

internal const val SETTINGS_HIDE_CODES_TAG = "settings_hide_codes"
