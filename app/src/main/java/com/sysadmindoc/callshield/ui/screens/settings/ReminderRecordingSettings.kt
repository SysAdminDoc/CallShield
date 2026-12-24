@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.content.ActivityNotFoundException
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.service.senior.ReminderAlert
import com.sysadmindoc.callshield.ui.CardSnackbarHost
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.rememberCardUndo
import com.sysadmindoc.callshield.ui.screens.main.MediaButton
import com.sysadmindoc.callshield.ui.screens.main.hasSoundRecorder
import com.sysadmindoc.callshield.ui.screens.main.recordSoundIntent
import com.sysadmindoc.callshield.ui.screens.main.recordedSound
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.data.SeniorCareSettings as Aids

/**
 * A missed-call reminder in a voice the person knows (#65): a sound file, or
 * what the phone's own recorder app hands back, as a trusted number's ring
 * sound is set. Play plays it as a reminder would, once, as loud and as long.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReminderRecordingControls(
    aids: Aids,
    viewModel: MainViewModel,
) {
    val context = LocalContext.current
    val title = stringResource(R.string.settings_senior_reminder_recording)
    val removed = stringResource(R.string.settings_senior_reminder_recording_removed)
    val recorderAvailable = remember(context) { hasSoundRecorder(context) }
    val recording = aids.reminderRecording
    val preview = rememberSoundPreview()
    val undo = rememberCardUndo()
    LaunchedEffect(recording) { preview.stop() }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.setReminderRecording(uri)
        }
    val recorder =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val recorded = recordedSound(result)
            if (recorded != null) {
                viewModel.setReminderRecording(recorded)
            } else {
                Toast.makeText(context, R.string.settings_senior_reminder_recording_none, Toast.LENGTH_LONG).show()
            }
        }
    Column(
        modifier = Modifier.settingsSearchRow(title).fillMaxWidth().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.settings_senior_reminder_recording_desc), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            MediaButton(Icons.Default.MusicNote, stringResource(R.string.trusted_ring_pick)) { picker.launch(arrayOf("audio/*")) }
            if (recorderAvailable) {
                MediaButton(Icons.Default.Mic, stringResource(R.string.trusted_ring_record)) {
                    try {
                        recorder.launch(recordSoundIntent())
                    } catch (e: ActivityNotFoundException) {
                        Log.w("ReminderRecording", "The recorder app went away", e)
                        Toast.makeText(context, R.string.trusted_ring_record_hint, Toast.LENGTH_LONG).show()
                    }
                }
            }
            if (recording.isNotEmpty()) {
                val playing = preview.playing == recording
                MediaButton(
                    icon = if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
                    label = stringResource(if (playing) R.string.trusted_ring_stop else R.string.trusted_ring_play),
                ) { preview.toggle(recording, aids.soundTuning, ReminderAlert.MAX_RECORDING_MS) }
                MediaButton(Icons.Default.Delete, stringResource(R.string.trusted_ring_remove), CatRed) {
                    preview.stop()
                    viewModel.removeReminderRecording { undo.offer(removed, it) }
                }
            }
        }
        if (!recorderAvailable) {
            Text(stringResource(R.string.trusted_ring_record_hint), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
        }
        CardSnackbarHost(undo.host)
    }
}
