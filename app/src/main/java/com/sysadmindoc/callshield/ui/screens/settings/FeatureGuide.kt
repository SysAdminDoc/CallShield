@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.service.senior.SpeakerAccess
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.SheetDragHandle
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.ui.theme.underSheetDragHandle

internal const val FEATURE_GUIDE_ROW_TAG = "feature_guide_row"
internal const val FEATURE_GUIDE_SHEET_TAG = "feature_guide_sheet"

/**
 * One feature in the guide: what it's for, when it helps and when it gets in
 * the way (#53). [rows] are the labels of the switches for it in the Senior
 * care and Caregiver cards; empty for what's set on a number (private names,
 * the question to ask) or with the blocklists (caller labels).
 */
internal data class GuideEntry(
    @param:StringRes val title: Int,
    @param:StringRes val forWhat: Int,
    @param:StringRes val helps: Int,
    @param:StringRes val inTheWay: Int,
    val rows: List<Int> = emptyList(),
    /** Its switch carries "Needs Android 12 or newer" on older phones, so the guide does too. */
    val needsAndroid12: Boolean = false,
)

/**
 * The guide's entries. Every line says what the code does, with the same
 * numbers the settings use (30 seconds, 5 minutes, 15 minutes, an hour); a
 * feature this version doesn't have gets no entry.
 */
internal object FeatureGuide {
    val entries: List<GuideEntry> =
        listOf(
            GuideEntry(
                R.string.settings_call_time_limit,
                R.string.feature_guide_time_limit_for,
                R.string.feature_guide_time_limit_helps,
                R.string.feature_guide_time_limit_in_the_way,
                rows = listOf(R.string.settings_call_time_limit),
            ),
            GuideEntry(
                R.string.settings_outgoing_ring_timeout,
                R.string.feature_guide_ring_timeout_for,
                R.string.feature_guide_ring_timeout_helps,
                R.string.feature_guide_ring_timeout_in_the_way,
                rows = listOf(R.string.settings_outgoing_ring_timeout),
                needsAndroid12 = true,
            ),
            GuideEntry(
                R.string.settings_senior_speaker_on_answer,
                R.string.feature_guide_speaker_for,
                R.string.feature_guide_speaker_helps,
                R.string.feature_guide_speaker_in_the_way,
                rows = listOf(R.string.settings_senior_speaker_on_answer),
                needsAndroid12 = true,
            ),
            GuideEntry(
                R.string.settings_lock_screen_call,
                R.string.feature_guide_lock_screen_call_for,
                R.string.feature_guide_lock_screen_call_helps,
                R.string.feature_guide_lock_screen_call_in_the_way,
                rows = listOf(R.string.settings_lock_screen_call),
            ),
            GuideEntry(
                R.string.settings_keep_installed,
                R.string.feature_guide_keep_installed_for,
                R.string.feature_guide_keep_installed_helps,
                R.string.feature_guide_keep_installed_in_the_way,
                rows = listOf(R.string.settings_keep_installed),
            ),
            GuideEntry(
                R.string.settings_pin,
                R.string.feature_guide_pin_for,
                R.string.feature_guide_pin_helps,
                R.string.feature_guide_pin_in_the_way,
                rows = listOf(R.string.settings_pin),
            ),
            GuideEntry(
                R.string.feature_guide_private_names_title,
                R.string.feature_guide_private_names_for,
                R.string.feature_guide_private_names_helps,
                R.string.feature_guide_private_names_in_the_way,
            ),
            GuideEntry(
                R.string.trusted_reminder_label,
                R.string.feature_guide_reminder_for,
                R.string.feature_guide_reminder_helps,
                R.string.feature_guide_reminder_in_the_way,
            ),
            GuideEntry(
                R.string.feature_guide_louder_ring_title,
                R.string.feature_guide_louder_ring_for,
                R.string.feature_guide_louder_ring_helps,
                R.string.feature_guide_louder_ring_in_the_way,
                rows = listOf(R.string.settings_senior_ringer_floor, R.string.settings_senior_escalating_ring),
            ),
            GuideEntry(
                R.string.settings_senior_speak_caller,
                R.string.feature_guide_speak_caller_for,
                R.string.feature_guide_speak_caller_helps,
                R.string.feature_guide_speak_caller_in_the_way,
                rows = listOf(R.string.settings_senior_speak_caller),
            ),
            GuideEntry(
                R.string.settings_senior_attention,
                R.string.feature_guide_attention_for,
                R.string.feature_guide_attention_helps,
                R.string.feature_guide_attention_in_the_way,
                rows = listOf(R.string.settings_senior_attention),
            ),
            GuideEntry(
                R.string.settings_senior_strong_vibration,
                R.string.feature_guide_vibration_for,
                R.string.feature_guide_vibration_helps,
                R.string.feature_guide_vibration_in_the_way,
                rows = listOf(R.string.settings_senior_strong_vibration, R.string.settings_senior_vibration_pattern),
            ),
            GuideEntry(
                R.string.feature_guide_flash_title,
                R.string.feature_guide_flash_for,
                R.string.feature_guide_flash_helps,
                R.string.feature_guide_flash_in_the_way,
                rows = listOf(R.string.settings_senior_flash, R.string.settings_senior_pulse_screen),
            ),
            GuideEntry(
                R.string.settings_senior_missed_call_reminders,
                R.string.feature_guide_missed_calls_for,
                R.string.feature_guide_missed_calls_helps,
                R.string.feature_guide_missed_calls_in_the_way,
                rows = listOf(R.string.settings_senior_missed_call_reminders, R.string.settings_senior_vary_reminders, R.string.settings_senior_reminder_card),
            ),
            GuideEntry(
                R.string.feature_guide_sounds_title,
                R.string.feature_guide_sounds_for,
                R.string.feature_guide_sounds_helps,
                R.string.feature_guide_sounds_in_the_way,
                rows = listOf(R.string.settings_senior_sound_gain, R.string.settings_senior_sound_shape),
            ),
            GuideEntry(
                R.string.settings_senior_night,
                R.string.feature_guide_night_for,
                R.string.feature_guide_night_helps,
                R.string.feature_guide_night_in_the_way,
                rows = listOf(R.string.settings_senior_night),
            ),
            GuideEntry(
                R.string.settings_senior_call_volume,
                R.string.feature_guide_call_volume_for,
                R.string.feature_guide_call_volume_helps,
                R.string.feature_guide_call_volume_in_the_way,
                rows = listOf(R.string.settings_senior_call_volume),
            ),
            GuideEntry(
                R.string.settings_external_list_kind_labels,
                R.string.feature_guide_labels_for,
                R.string.feature_guide_labels_helps,
                R.string.feature_guide_labels_in_the_way,
            ),
        )
}

/** The row in the Senior care and Caregiver cards that opens the guide. */
@Composable
internal fun FeatureGuideRow(onOpen: () -> Unit) {
    SettingsLinkRow(
        title = stringResource(R.string.feature_guide_title),
        value = stringResource(R.string.feature_guide_row_desc),
        icon = Icons.Default.Lightbulb,
        modifier = Modifier.testTag(FEATURE_GUIDE_ROW_TAG),
        stackValue = true,
        onClick = onOpen,
    )
}

/** "When these help, and when they get in the way": plain text, one entry per feature. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeatureGuideSheet(
    onDismiss: () -> Unit,
    android12: Boolean = SpeakerAccess.supported,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier =
                Modifier
                    .underSheetDragHandle()
                    .fillMaxWidth()
                    .testTag(FEATURE_GUIDE_SHEET_TAG)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.feature_guide_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = CatText,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(stringResource(R.string.feature_guide_intro), style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
            }
            FeatureGuide.entries.forEach { entry -> GuideItem(entry, android12) }
        }
    }
}

@Composable
private fun GuideItem(
    entry: GuideEntry,
    android12: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(entry.title),
            style = MaterialTheme.typography.titleMedium,
            color = CatText,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        GuideLine(R.string.feature_guide_for, entry.forWhat)
        GuideLine(R.string.feature_guide_helps, entry.helps)
        GuideLine(R.string.feature_guide_in_the_way, entry.inTheWay)
        if (entry.needsAndroid12 && !android12) {
            Text(
                stringResource(R.string.settings_senior_speaker_needs_android_12),
                style = MaterialTheme.typography.bodyMedium,
                color = CatPeach,
            )
        }
    }
}

@Composable
private fun GuideLine(
    @StringRes label: Int,
    @StringRes text: Int,
) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = CatSubtext)
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge, color = CatText)
    }
}
