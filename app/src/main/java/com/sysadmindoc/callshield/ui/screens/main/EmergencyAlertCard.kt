@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.main

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.EmergencyAlertLog
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Level
import com.sysadmindoc.callshield.service.EmergencyAlertStatus
import com.sysadmindoc.callshield.ui.emergencyAlertWords
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import com.sysadmindoc.callshield.ui.theme.PremiumIconTile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val EMERGENCY_ALERT_CARD_TAG = "emergency_alert_card"
private const val LOOK_AGAIN_MS = 30_000L
private const val QUOTE_LINES = 3

/** What the emergency texts say right now (#81). [refreshKey] changes each time Home comes back. */
@Composable
internal fun EmergencyAlertStatusCard(refreshKey: Int) {
    val context = LocalContext.current
    val changes by EmergencyAlertStatus.changes.collectAsStateWithLifecycle()
    val view by produceState<EmergencyAlertLog.View?>(null, refreshKey, changes) {
        value = withContext(Dispatchers.IO) { EmergencyAlertStatus.view(context) }
        // For a text that came while CallShield was stopped.
        withContext(Dispatchers.IO) { EmergencyAlertStatus.catchUp(context) }
        while (true) {
            value = withContext(Dispatchers.IO) { EmergencyAlertStatus.view(context) }
            delay(LOOK_AGAIN_MS)
        }
    }
    val seesTexts = remember(refreshKey) { context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED }
    view?.let { EmergencyAlertCard(it, seesTexts) }
}

/**
 * Each state has its own shape, color and words, so none of them alone has to
 * be told apart. Without [seesTexts] it never says that there are none.
 */
@Composable
internal fun EmergencyAlertCard(
    view: EmergencyAlertLog.View,
    seesTexts: Boolean = true,
) {
    val (icon, color) = look(view.level)
    val words = emergencyAlertWords(LocalContext.current, view)
    val blind = !seesTexts && view.level == Level.NONE
    PremiumCard(
        modifier = Modifier.fillMaxWidth().testTag(EMERGENCY_ALERT_CARD_TAG).semantics(mergeDescendants = true) {},
        accentColor = color.takeIf { view.level != Level.NONE },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PremiumIconTile(icon = icon, color = color, size = 52.dp, iconSize = 34.dp, showContainer = true)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (blind) stringResource(R.string.emergency_alert_cannot_see) else words.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = CatText)
                if (!blind) Text(words.body, style = MaterialTheme.typography.bodyMedium, color = CatText)
                words.others?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = CatText) }
                words.quote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CatSubtext, maxLines = QUOTE_LINES, overflow = TextOverflow.Ellipsis) }
                Text(
                    stringResource(if (seesTexts) R.string.emergency_alert_limits else R.string.emergency_alert_needs_sms),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
        }
    }
}

@Composable
private fun look(level: Level): Pair<ImageVector, Color> =
    when (level) {
        Level.TAKE_COVER -> Icons.Default.Report to CatRed
        Level.CAUTION -> Icons.Default.Warning to CatYellow
        Level.NOT_CONFIRMED -> Icons.AutoMirrored.Filled.Help to CatMauve
        Level.CALLED_OFF -> Icons.Default.MarkEmailRead to CatBlue
        Level.NONE -> Icons.Default.RadioButtonUnchecked to CatSubtext
    }
