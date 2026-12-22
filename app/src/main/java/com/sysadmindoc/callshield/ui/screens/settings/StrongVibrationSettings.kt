@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.VibrationPattern
import com.sysadmindoc.callshield.service.senior.StrongVibration
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.data.SeniorCareSettings as Aids

/** The strong vibration and its rhythm (#53), with a button that plays the rhythm once. */
@Composable
internal fun StrongVibrationControls(
    aids: Aids,
    update: ((Aids) -> Aids) -> Unit,
) {
    SettingsToggle(
        stringResource(R.string.settings_senior_strong_vibration),
        stringResource(R.string.settings_senior_strong_vibration_desc),
        Icons.Default.Vibration,
        aids.strongVibration,
    ) { on -> update { it.copy(strongVibration = on) } }
    if (!aids.strongVibration) return
    val context = LocalContext.current
    SettingsChoiceChips(
        label = stringResource(R.string.settings_senior_vibration_pattern),
        options = VibrationPattern.entries.map { it.ordinal to stringResource(it.label) },
        selected = aids.vibrationPattern.ordinal,
    ) { choice -> update { it.copy(vibrationPattern = VibrationPattern.entries[choice]) } }
    TextButton(
        onClick = {
            if (!StrongVibration(context, aids.vibrationPattern).tryOnce()) {
                Toast.makeText(context, R.string.settings_senior_vibration_silent, Toast.LENGTH_LONG).show()
            }
        },
    ) {
        Icon(Icons.Default.Vibration, contentDescription = null, tint = CatBlue, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.settings_senior_vibration_try), color = CatBlue)
    }
}
