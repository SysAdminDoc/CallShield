@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AttentionRotation
import com.sysadmindoc.callshield.data.AttentionSound
import com.sysadmindoc.callshield.data.OwnSound
import com.sysadmindoc.callshield.data.SoundTuning
import com.sysadmindoc.callshield.service.senior.AttentionPreview
import com.sysadmindoc.callshield.service.senior.RingClip
import com.sysadmindoc.callshield.ui.CardSnackbarHost
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.rememberCardUndo
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.util.startActivitySafely
import java.time.LocalDate
import com.sysadmindoc.callshield.data.SeniorCareSettings as Aids

/**
 * The attention sound (#53): which sounds take turns with the spoken name, and
 * when they change. Each row plays its sound as loud as a call would, and a
 * built-in one can be saved to the phone's own ringtones, since Android gives
 * no app a way to swap the ringtone while a call rings.
 */
@Composable
internal fun AttentionSoundControls(
    aids: Aids,
    viewModel: MainViewModel,
    update: ((Aids) -> Aids) -> Unit,
) {
    SettingsToggle(
        stringResource(R.string.settings_senior_attention),
        stringResource(R.string.settings_senior_attention_desc),
        Icons.Default.Campaign,
        aids.attentionSound,
    ) { on -> update { it.copy(attentionSound = on) } }
    if (!aids.attentionSound) return
    val context = LocalContext.current
    val preview = rememberSoundPreview()
    val undo = rememberCardUndo()
    val removed = stringResource(R.string.settings_senior_attention_own_removed)
    val openSounds: () -> Unit = { context.startActivitySafely(Intent(Settings.ACTION_SOUND_SETTINGS)) }
    AttentionNote(stringResource(R.string.settings_senior_attention_pick_note))
    AttentionSound.entries.forEach { sound ->
        val label = stringResource(sound.label)
        SoundRow(
            label = label,
            picked = sound.id in aids.attentionSounds,
            onPick = { on -> update { it.copy(attentionSounds = if (on) it.attentionSounds + sound.id else it.attentionSounds - sound.id) } },
            playing = preview.playing == sound.id,
            onPlay = { preview.toggle(sound.id, aids.soundTuning) },
        ) {
            SoundButton(Icons.Default.SaveAlt, stringResource(R.string.settings_senior_attention_save_ringtone, label), CatBlue) {
                viewModel.saveAttentionRingtone(sound, openSounds)
            }
        }
    }
    aids.ownSounds.forEach { own ->
        SoundRow(
            label = own.name,
            picked = own.picked,
            onPick = { on -> update { it.pickOwn(own.file, on) } },
            playing = preview.playing == own.file,
            onPlay = { preview.toggle(own.file, aids.soundTuning) },
        ) {
            SoundButton(Icons.Default.Delete, stringResource(R.string.settings_senior_attention_own_remove, own.name), CatRed) {
                preview.stop()
                viewModel.removeAttentionSound(own.file) { undo.offer(removed, it) }
            }
        }
    }
    CardSnackbarHost(undo.host)
    OwnSoundPicker(aids.ownSounds.size < OwnSound.MAX_SOUNDS, viewModel)
    if (aids.ownSounds.isNotEmpty()) AttentionNote(stringResource(R.string.settings_senior_attention_own_local))
    if (aids.attentionPicks.isEmpty()) {
        Text(
            stringResource(R.string.settings_senior_attention_none),
            style = MaterialTheme.typography.labelSmall,
            color = CatPeach,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
        )
    }
    if (aids.attentionPicks.size < 2) return
    SettingsChoiceChips(
        label = stringResource(R.string.settings_senior_attention_rotation),
        options =
            listOf(
                AttentionRotation.SAME.ordinal to stringResource(R.string.settings_senior_attention_same),
                AttentionRotation.EACH_CALL.ordinal to stringResource(R.string.settings_senior_attention_each_call),
                AttentionRotation.WEEK.ordinal to stringResource(R.string.settings_senior_attention_week),
                AttentionRotation.TWO_WEEKS.ordinal to stringResource(R.string.settings_senior_attention_two_weeks),
            ),
        selected = aids.attentionRotation.ordinal,
    ) { choice ->
        // The turns count from the day they're picked.
        val today = LocalDate.now().toEpochDay().toInt()
        update { it.copy(attentionRotation = AttentionRotation.entries[choice], attentionSince = today) }
    }
    if (aids.attentionRotation == AttentionRotation.SAME) AttentionNote(stringResource(R.string.settings_senior_attention_same_note))
}

private fun Aids.pickOwn(
    file: String,
    picked: Boolean,
): Aids = copy(ownSounds = ownSounds.map { if (it.file == file) it.copy(picked = picked) else it })

@Composable
private fun OwnSoundPicker(
    room: Boolean,
    viewModel: MainViewModel,
) {
    if (!room) {
        AttentionNote(stringResource(R.string.settings_senior_attention_own_full))
        return
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.addAttentionSound(uri)
        }
    TextButton(onClick = { picker.launch(arrayOf("audio/*")) }) {
        Icon(Icons.Default.MusicNote, contentDescription = null, tint = CatBlue, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.settings_senior_attention_own_add), color = CatBlue)
    }
}

/** A sound to pick, with its Play button and one more action. */
@Composable
private fun SoundRow(
    label: String,
    picked: Boolean,
    onPick: (Boolean) -> Unit,
    playing: Boolean,
    onPlay: () -> Unit,
    action: @Composable () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .toggleable(value = picked, role = Role.Checkbox, onValueChange = onPick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = picked,
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(checkedColor = CatGreen),
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Text(label, style = MaterialTheme.typography.bodyMedium, color = CatText)
        }
        SoundButton(
            icon = if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
            label = stringResource(if (playing) R.string.settings_senior_attention_stop else R.string.settings_senior_attention_play, label),
            tint = CatBlue,
            onClick = onPlay,
        )
        action()
    }
}

@Composable
private fun SoundButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, tint = tint) }
}

@Composable
private fun AttentionNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = CatSubtext,
        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
    )
}

/** What the Play buttons share: which sound plays now, and starting or stopping it. */
internal class SoundPreviewState(
    private val player: AttentionPreview,
    private val tell: (Int) -> Unit,
) {
    var playing by mutableStateOf<String?>(null)
        private set

    fun toggle(
        id: String,
        tuning: SoundTuning,
        maxPlayMs: Long = RingClip.MAX_PLAY_MS,
    ) {
        if (playing == id) {
            stop()
            return
        }
        playing = null
        val started =
            player.play(id, tuning, maxPlayMs) { played ->
                playing = null
                if (!played) tell(R.string.trusted_ring_unreadable)
            }
        when (started) {
            AttentionPreview.Start.PLAYING -> playing = id
            AttentionPreview.Start.RINGER_OFF -> tell(R.string.settings_senior_attention_ringer_off)
            AttentionPreview.Start.UNREADABLE -> tell(R.string.trusted_ring_unreadable)
        }
    }

    fun stop() {
        player.stop()
        playing = null
    }
}

@Composable
internal fun rememberSoundPreview(): SoundPreviewState {
    val context = LocalContext.current
    val preview =
        remember(context) {
            SoundPreviewState(AttentionPreview(context.applicationContext)) { message ->
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    // A call that comes in takes the screen, and the sound with it.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { preview.stop() }
    DisposableEffect(preview) { onDispose { preview.stop() } }
    return preview
}
