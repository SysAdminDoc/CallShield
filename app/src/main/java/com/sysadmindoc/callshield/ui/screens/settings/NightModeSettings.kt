@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.NightHours
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.sysadmindoc.callshield.data.SeniorCareSettings as Aids

private const val PICKER_STEP_MINUTES = 30

/** The phone's own way to write a time: "10:00 PM", or "22:00" on a 24-hour clock. */
internal fun nightTimeLabel(
    minutes: Int,
    use24Hour: Boolean,
    locale: Locale = Locale.getDefault(),
): String =
    LocalTime
        .of(minutes / NightHours.MINUTES_PER_HOUR, minutes % NightHours.MINUTES_PER_HOUR)
        .format(DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a", locale))

/** "Softer at night" (#53): the hours, how loud a ring may be then, and who still rings as usual. */
@Composable
internal fun NightModeControls(
    aids: Aids,
    callLogGranted: Boolean,
    update: ((Aids) -> Aids) -> Unit,
    onGrantCallLog: () -> Unit,
) {
    SettingsToggle(
        stringResource(R.string.settings_senior_night),
        stringResource(R.string.settings_senior_night_desc),
        Icons.Default.NightsStay,
        aids.softerAtNight,
    ) { on -> update { it.copy(softerAtNight = on) } }
    if (!aids.softerAtNight) return
    if (!callLogGranted) {
        SeniorAccessRow(
            title = stringResource(R.string.settings_senior_night_call_log),
            note = stringResource(R.string.settings_senior_night_call_log_note),
            icon = Icons.Default.Contacts,
            onGrant = onGrantCallLog,
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        NightTimePicker(stringResource(R.string.settings_time_start), aids.nightStartMinutes, Modifier.weight(1f)) { minutes ->
            update { it.copy(nightStartMinutes = minutes) }
        }
        NightTimePicker(stringResource(R.string.settings_time_end), aids.nightEndMinutes, Modifier.weight(1f)) { minutes ->
            update { it.copy(nightEndMinutes = minutes) }
        }
    }
    if (aids.nightStartMinutes == aids.nightEndMinutes) {
        Text(
            stringResource(R.string.settings_senior_night_all_day),
            style = MaterialTheme.typography.bodySmall,
            color = CatYellow,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
        )
    }
    SettingsNumberStepper(
        label = stringResource(R.string.settings_senior_night_cap),
        valueText = stringResource(R.string.settings_senior_ringer_floor_value, aids.nightCapPercent),
        value = aids.nightCapPercent,
        minValue = Aids.MIN_NIGHT_CAP_PERCENT,
        maxValue = Aids.MAX_NIGHT_CAP_PERCENT,
        step = Aids.FLOOR_STEP_PERCENT,
    ) { percent -> update { it.copy(nightCapPercent = percent) } }
    SettingsToggle(
        stringResource(R.string.settings_senior_night_trusted),
        stringResource(R.string.settings_senior_night_trusted_desc),
        Icons.Default.VerifiedUser,
        aids.nightTrustedExempt,
    ) { on -> update { it.copy(nightTrustedExempt = on) } }
}

@Composable
private fun NightTimePicker(
    label: String,
    minutes: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val shown = nightTimeLabel(minutes, use24Hour)
    val scroll = rememberScrollState()
    // The list opens at the time that's set, not at midnight.
    LaunchedEffect(expanded, scroll.maxValue) {
        if (expanded && scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue * minutes / NightHours.MINUTES_PER_DAY)
    }
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = CatSubtext)
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = SurfaceBright),
                modifier = Modifier.semantics { contentDescription = "$label, $shown" },
            ) {
                Text(shown, color = CatText)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, scrollState = scroll) {
                for (option in 0 until NightHours.MINUTES_PER_DAY step PICKER_STEP_MINUTES) {
                    DropdownMenuItem(text = { Text(nightTimeLabel(option, use24Hour)) }, onClick = {
                        onSelect(option)
                        expanded = false
                    })
                }
            }
        }
    }
}
