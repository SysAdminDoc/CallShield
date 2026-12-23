@file:Suppress("FunctionNaming")

package com.sysadmindoc.callshield.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.OperatorReporting
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SheetDragHandle
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.util.startActivitySafely

internal const val OPERATOR_REPORT_SHEET_TAG = "operator_report_sheet"

/** Whether Report spam on this phone points at the operator instead of sending anything ([OperatorReporting]). */
@Composable
fun rememberReportsToOperator(): Boolean {
    val context = LocalContext.current
    return remember(context) { OperatorReporting.appliesTo(context) }
}

/**
 * How to report a number in India, shown wherever Report spam would have sent
 * one. [blocked] says the tap also blocked the number on this phone, and
 * [onUndo] takes that block back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OperatorReportSheet(
    blocked: Boolean,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
    ) {
        OperatorReportContent(blocked = blocked, onUndo = onUndo, onDismiss = onDismiss)
    }
}

@Composable
internal fun OperatorReportContent(
    blocked: Boolean,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    // Read once per sheet: the button only shows when there's an app to open.
    val openDndApp = remember(context) { OperatorReporting.openAppIntent(context) }
    var undone by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(OPERATOR_REPORT_SHEET_TAG)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.operator_report_title),
            style = MaterialTheme.typography.titleMedium,
            color = CatText,
            fontWeight = FontWeight.SemiBold,
        )
        if (blocked) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(if (undone) R.string.overlay_block_undone else R.string.operator_report_blocked),
                    style = MaterialTheme.typography.bodyMedium,
                    color = CatGreen,
                    modifier = Modifier.weight(1f),
                )
                if (!undone) {
                    TextButton(
                        onClick = {
                            undone = true
                            onUndo()
                        },
                    ) {
                        Text(stringResource(R.string.detail_undo), color = CatBlue, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Text(
            stringResource(R.string.operator_report_body),
            style = MaterialTheme.typography.bodyMedium,
            color = CatText,
        )
        openDndApp?.let { intent ->
            PremiumActionButton(
                label = stringResource(R.string.operator_report_open_app),
                icon = Icons.AutoMirrored.Filled.OpenInNew,
                color = CatBlue,
                onClick = { if (context.startActivitySafely(intent)) onDismiss() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        PremiumActionButton(
            label = stringResource(R.string.meeting_apps_done),
            icon = Icons.Default.Check,
            color = CatGreen,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            outlined = true,
        )
    }
}
