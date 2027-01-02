@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CrisisAlert
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SheetDragHandle
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.util.SettingsPages
import com.sysadmindoc.callshield.util.startActivitySafely

/**
 * Mobile network security (#68): what 2G costs and where a phone turns it
 * off, the phone's network settings, and the notice for a call on 2G.
 * Cell tower tracking isn't here: it would need the location permission.
 */
@Composable
internal fun MobileNetworkRows(viewModel: MainViewModel) {
    val context = LocalContext.current
    val twoGNotice by viewModel.twoGCallNotice.collectAsStateWithLifecycle()
    var showHelp by rememberSaveable { mutableStateOf(false) }
    SettingsLinkRow(
        title = stringResource(R.string.settings_mobile_network),
        value = stringResource(R.string.settings_mobile_network_desc),
        icon = Icons.Default.CellTower,
        stackValue = true,
        modifier = Modifier.testTag(SETTINGS_MOBILE_NETWORK_TAG),
        onClick = { showHelp = true },
    )
    GradientDivider()
    // The notice reads the network type through the phone permission, which PHONE_STATE needs too.
    val phoneAccess = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    SettingsToggle(
        stringResource(R.string.settings_two_g_call_notice),
        stringResource(R.string.settings_two_g_call_notice_desc),
        Icons.Default.NetworkCheck,
        twoGNotice,
        toggleTag = SETTINGS_TWO_G_CALL_NOTICE_TAG,
        note = if (twoGNotice && !phoneAccess) stringResource(R.string.settings_two_g_call_notice_needs_phone) else null,
        onCheckedChange = viewModel::setTwoGCallNotice,
    )
    if (showHelp) {
        val target = remember { SettingsPages.firstThatOpens(context.packageManager, SettingsPages.MOBILE_NETWORK) }
        SettingsHelpSheet(
            title = stringResource(R.string.settings_mobile_network),
            paragraphs =
                listOf(
                    stringResource(R.string.mobile_network_2g_body),
                    stringResource(R.string.mobile_network_allow_2g),
                    stringResource(R.string.mobile_network_android_16),
                ),
            buttonLabel = stringResource(R.string.mobile_network_open_settings),
            target = target,
            buttonTag = MOBILE_NETWORK_OPEN_TAG,
            onDismiss = { showHelp = false },
        )
    }
}

/**
 * Which apps can read the call log and texts (#62): where Android lists
 * them, in Pixel's and Samsung's words. CallShield doesn't look at other
 * apps' permissions itself.
 */
@Composable
internal fun CallLogAccessRow() {
    val context = LocalContext.current
    var showHelp by rememberSaveable { mutableStateOf(false) }
    SettingsLinkRow(
        title = stringResource(R.string.settings_call_log_access),
        value = stringResource(R.string.settings_call_log_access_desc),
        icon = Icons.Default.PrivacyTip,
        stackValue = true,
        modifier = Modifier.testTag(SETTINGS_CALL_LOG_ACCESS_TAG),
        onClick = { showHelp = true },
    )
    if (showHelp) {
        val target = remember { SettingsPages.firstThatOpens(context.packageManager, SettingsPages.PRIVACY) }
        SettingsHelpSheet(
            title = stringResource(R.string.settings_call_log_access),
            paragraphs =
                listOf(
                    stringResource(R.string.call_log_access_intro),
                    stringResource(R.string.call_log_access_step_pixel),
                    stringResource(R.string.call_log_access_step_samsung),
                ),
            buttonLabel = stringResource(R.string.call_log_access_open),
            target = target,
            buttonTag = CALL_LOG_ACCESS_OPEN_TAG,
            onDismiss = { showHelp = false },
        )
    }
}

/** Whether the emergency texts on this phone say an alert is on (#81). */
@Composable
internal fun EmergencyAlertRow(viewModel: MainViewModel) {
    val context = LocalContext.current
    val on by viewModel.emergencyAlertStatus.collectAsStateWithLifecycle()
    val seesTexts = context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
    SettingsToggle(
        stringResource(R.string.settings_emergency_alert_status),
        stringResource(R.string.settings_emergency_alert_status_desc),
        Icons.Default.CrisisAlert,
        on,
        toggleTag = SETTINGS_EMERGENCY_ALERT_STATUS_TAG,
        note = if (on && !seesTexts) stringResource(R.string.emergency_alert_needs_sms) else null,
        onCheckedChange = viewModel::setEmergencyAlertStatus,
    )
}

/** A help sheet: what to know, and a button to the Android page where it's done when the phone has one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHelpSheet(
    title: String,
    paragraphs: List<String>,
    buttonLabel: String,
    target: Intent?,
    buttonTag: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            // Large text or a long translation can outgrow the sheet, so it scrolls to its buttons.
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = CatText, fontWeight = FontWeight.SemiBold)
            paragraphs.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = CatSubtext) }
            target?.let { intent ->
                PremiumActionButton(
                    label = buttonLabel,
                    icon = Icons.Default.Settings,
                    color = CatBlue,
                    onClick = { context.startActivitySafely(intent) },
                    modifier = Modifier.fillMaxWidth().testTag(buttonTag),
                )
            }
            PremiumActionButton(
                label = stringResource(R.string.notification_screening_done),
                icon = Icons.Default.Check,
                color = CatGreen,
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                outlined = true,
            )
        }
    }
}

internal const val SETTINGS_MOBILE_NETWORK_TAG = "settings_mobile_network"
internal const val SETTINGS_TWO_G_CALL_NOTICE_TAG = "settings_two_g_call_notice"
internal const val MOBILE_NETWORK_OPEN_TAG = "mobile_network_open_settings"
internal const val SETTINGS_CALL_LOG_ACCESS_TAG = "settings_call_log_access"
internal const val SETTINGS_EMERGENCY_ALERT_STATUS_TAG = "settings_emergency_alert_status"
internal const val CALL_LOG_ACCESS_OPEN_TAG = "call_log_access_open_settings"
