package com.sysadmindoc.callshield.ui.screens.settings

import android.content.pm.PackageManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.MessengerApp
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatOverlay
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SheetDragHandle
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One catalog app in the sheet, as this phone names it. */
internal data class MessengerSwitchUi(
    val app: MessengerApp,
    val label: String,
    val installed: Boolean,
)

/** Every catalog app, installed or not, with the label PackageManager gives it. */
internal fun messengerSwitches(packageManager: PackageManager): List<MessengerSwitchUi> =
    MessengerApp.entries.map { app ->
        try {
            val info = packageManager.getApplicationInfo(app.packageName, 0)
            MessengerSwitchUi(app, packageManager.getApplicationLabel(info).toString().ifBlank { app.stableName }, installed = true)
        } catch (_: PackageManager.NameNotFoundException) {
            MessengerSwitchUi(app, app.stableName, installed = false)
        }
    }

/**
 * Messenger call buttons (#57): a switch per app. An app that isn't
 * installed reads off and can't be switched, as in the source sheets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("FunctionNaming", "ktlint:standard:function-naming")
internal fun MessengerCallsSheet(
    switchedOff: Set<String>,
    onToggle: (packageName: String, enabled: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val apps by produceState(initialValue = emptyList<MessengerSwitchUi>()) {
        value = withContext(Dispatchers.IO) { messengerSwitches(context.packageManager) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.settings_messenger_calls),
                style = MaterialTheme.typography.titleMedium,
                color = CatText,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.settings_messenger_calls_sheet_desc),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
            )
            apps.forEach { item ->
                MessengerSwitchRow(
                    item = item,
                    enabled = item.app.packageName !in switchedOff,
                    onToggle = { onToggle(item.app.packageName, it) },
                )
            }
            PremiumActionButton(
                label = stringResource(R.string.notification_screening_done),
                icon = Icons.Default.Check,
                color = CatGreen,
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming", "ktlint:standard:function-naming")
private fun MessengerSwitchRow(
    item: MessengerSwitchUi,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    // Not installed: off and locked, since there's no button to show.
    val active = item.installed && enabled
    val stateColor = if (active) CatGreen else CatOverlay
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = stateColor.copy(alpha = if (item.installed) 0.06f else 0.03f),
        border = BorderStroke(1.dp, stateColor.copy(alpha = if (item.installed) 0.18f else 0.10f)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = active,
                        enabled = item.installed,
                        role = Role.Switch,
                        onValueChange = onToggle,
                    ).testTag(MESSENGER_SWITCH_TAG_PREFIX + item.app.packageName)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    item.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (item.installed) CatText else CatSubtext,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(if (item.installed) R.string.notification_screening_installed else R.string.notification_screening_not_installed),
                    style = MaterialTheme.typography.labelSmall,
                    color = CatSubtext,
                )
            }
            Switch(
                checked = active,
                onCheckedChange = null,
                enabled = item.installed,
                colors = SwitchDefaults.colors(checkedTrackColor = CatGreen),
            )
        }
    }
}

internal const val MESSENGER_SWITCH_TAG_PREFIX = "messenger_switch_"
