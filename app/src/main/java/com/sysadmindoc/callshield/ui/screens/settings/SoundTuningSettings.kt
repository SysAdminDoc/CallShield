@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AttentionSound
import com.sysadmindoc.callshield.data.SoundShape
import com.sysadmindoc.callshield.data.SoundTuning
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import kotlin.math.roundToInt
import com.sysadmindoc.callshield.data.SeniorCareSettings as Aids

/**
 * How loud CallShield's own sounds play next to the ringtone, and which
 * pitches stand out (#53), with a button that plays one the way it's set now.
 */
@Composable
internal fun SoundTuningControls(
    aids: Aids,
    update: ((Aids) -> Aids) -> Unit,
) {
    GainSlider(aids.soundGainDb) { gain -> update { it.copy(soundGainDb = gain) } }
    SettingsChoiceChips(
        label = stringResource(R.string.settings_senior_sound_shape),
        options = SoundShape.entries.map { it.ordinal to stringResource(it.label) },
        selected = aids.soundShape.ordinal,
    ) { choice -> update { it.copy(soundShape = SoundShape.entries[choice]) } }
    if (aids.soundShape != SoundShape.AS_RECORDED) {
        Text(
            stringResource(R.string.settings_senior_sound_shape_note),
            style = MaterialTheme.typography.labelSmall,
            color = CatSubtext,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
        )
    }
    val preview = rememberSoundPreview()
    val sound = aids.attentionPicks.firstOrNull() ?: AttentionSound.TWIN_BELL.id
    val playing = preview.playing == sound
    TextButton(onClick = { preview.toggle(sound, aids.soundTuning) }) {
        Icon(
            if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
            contentDescription = null,
            tint = CatBlue,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(stringResource(if (playing) R.string.settings_senior_sound_stop else R.string.settings_senior_sound_hear), color = CatBlue)
    }
}

/** The setting changes when the finger lifts, so a drag doesn't write every step it passes. */
@Composable
private fun GainSlider(
    gainDb: Int,
    onChange: (Int) -> Unit,
) {
    val label = stringResource(R.string.settings_senior_sound_gain)
    var shown by remember(gainDb) { mutableIntStateOf(gainDb) }
    val value = stringResource(R.string.settings_senior_sound_gain_value, if (shown > 0) "+$shown" else shown.toString())
    Column(modifier = Modifier.settingsSearchRow(label).fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = CatSubtext)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = CatText)
        Text(stringResource(R.string.settings_senior_sound_gain_desc), style = MaterialTheme.typography.labelSmall, color = CatSubtext)
        Slider(
            value = shown.toFloat(),
            onValueChange = { shown = it.roundToInt() },
            onValueChangeFinished = { onChange(shown) },
            valueRange = SoundTuning.MIN_GAIN_DB.toFloat()..SoundTuning.MAX_GAIN_DB.toFloat(),
            // One stop at each dB between the ends.
            steps = SoundTuning.MAX_GAIN_DB - SoundTuning.MIN_GAIN_DB - 1,
            colors =
                SliderDefaults.colors(
                    thumbColor = CatGreen,
                    activeTrackColor = CatGreen,
                    activeTickColor = CatGreen,
                    inactiveTrackColor = SurfaceBright,
                    inactiveTickColor = SurfaceBright,
                ),
            modifier =
                Modifier.semantics {
                    contentDescription = label
                    stateDescription = value
                },
        )
    }
}
