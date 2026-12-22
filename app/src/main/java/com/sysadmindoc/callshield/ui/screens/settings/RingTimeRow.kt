@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Voicemail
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
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.PhoneSubscriptionHelper
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SheetDragHandle
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.util.startActivitySafely

/**
 * The call forwarding codes every GSM carrier shares (3GPP TS 22.030). Voicemail
 * and a carrier's assistant are both a forward the network makes when nobody
 * answers, so these are what decide how long the phone rings. Turning a forward
 * off keeps its number on the network, so [RESTORE] brings it back.
 */
internal object RingTimeCodes {
    /** Asks where calls nobody answers go, and after how many seconds. Changes nothing. */
    const val CHECK = "*#61#"

    /** Turns off the forwards for no answer, busy and out of reach, keeping their numbers. */
    const val STOP = "#004#"

    /** Turns those forwards back on with the numbers the network kept. */
    const val RESTORE = "*004#"

    /** 30 seconds is the most the standard allows; 11 is voice calls. */
    private const val LONGEST_RING = "*11*30#"
    private const val FORWARD_ON_NO_ANSWER = "**61*"
    private val SEPARATORS = Regex("[\\s().-]")
    private val FULL_NUMBER = Regex("\\+?[0-9]{7,15}")

    /** Null for a short code such as *86: a forward needs the voicemail's full number. */
    fun longestRing(voicemailNumber: String?): String? {
        val number = voicemailNumber?.replace(SEPARATORS, "") ?: return null
        return if (FULL_NUMBER.matches(number)) FORWARD_ON_NO_ANSWER + number + LONGEST_RING else null
    }

    /** The phone app with [code] typed in. The user presses call, so it needs no permission. */
    fun dial(code: String): Intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", code, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * How long a call rings and who picks up after that (#65). Android gives an
 * installed app no way to record a caller, so CallShield can't be the answering
 * machine; it can hand over the carrier's own switches and point to the phone's.
 */
@Composable
internal fun RingTimeRow() {
    var showHelp by rememberSaveable { mutableStateOf(false) }
    SettingsLinkRow(
        title = stringResource(R.string.settings_ring_time),
        value = stringResource(R.string.settings_ring_time_desc),
        icon = Icons.Default.Voicemail,
        stackValue = true,
        modifier = Modifier.testTag(SETTINGS_RING_TIME_TAG),
        onClick = { showHelp = true },
    )
    if (showHelp) RingTimeSheet(onDismiss = { showHelp = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RingTimeSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val longestRing = remember(context) { RingTimeCodes.longestRing(onlySimVoicemailNumber(context)) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.settings_ring_time),
                style = MaterialTheme.typography.titleMedium,
                color = CatText,
                fontWeight = FontWeight.SemiBold,
            )
            SheetText(stringResource(R.string.ring_time_intro))
            CodeButton(stringResource(R.string.ring_time_check), RingTimeCodes.CHECK, RING_TIME_CHECK_TAG)
            longestRing?.let { code ->
                SheetText(stringResource(R.string.ring_time_longest_body))
                CodeButton(stringResource(R.string.ring_time_longest), code, RING_TIME_LONGEST_TAG)
            }
            SheetText(stringResource(R.string.ring_time_stop_body))
            CodeButton(stringResource(R.string.ring_time_stop), RingTimeCodes.STOP, RING_TIME_STOP_TAG)
            CodeButton(stringResource(R.string.ring_time_restore), RingTimeCodes.RESTORE, RING_TIME_RESTORE_TAG)
            SheetText(stringResource(R.string.ring_time_carriers))
            SheetText(stringResource(R.string.ring_time_on_phone))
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

@Composable
private fun SheetText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
}

@Composable
private fun CodeButton(
    label: String,
    code: String,
    tag: String,
) {
    val context = LocalContext.current
    PremiumActionButton(
        label = label,
        icon = Icons.Default.Dialpad,
        color = CatBlue,
        onClick = { context.startActivitySafely(RingTimeCodes.dial(code)) },
        modifier = Modifier.fillMaxWidth().testTag(tag),
        outlined = true,
    )
}

/**
 * The voicemail number when the phone has one SIM. With two, the phone app may
 * send the code to the other SIM, which would forward its calls to the wrong
 * voicemail, so the button that needs the number stays away.
 */
@SuppressLint("MissingPermission")
private fun onlySimVoicemailNumber(context: Context): String? {
    if (PhoneSubscriptionHelper.activeSubscriptions(context).size != 1) return null
    return try {
        context.getSystemService(TelephonyManager::class.java)?.voiceMailNumber
    } catch (_: SecurityException) {
        null
    }
}

internal const val SETTINGS_RING_TIME_TAG = "settings_ring_time"
internal const val RING_TIME_CHECK_TAG = "ring_time_check"
internal const val RING_TIME_LONGEST_TAG = "ring_time_longest"
internal const val RING_TIME_STOP_TAG = "ring_time_stop"
internal const val RING_TIME_RESTORE_TAG = "ring_time_restore"
