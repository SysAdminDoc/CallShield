package com.sysadmindoc.callshield.ui.screens.main

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.FileShareIntent
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.data.TrustedReminder
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.ui.CardUndo
import com.sysadmindoc.callshield.ui.UndoableRemoval
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal const val TRUSTED_REMINDER_FIELD_TAG = "trusted_reminder_field"
internal const val TRUSTED_RECORD_TAG = "trusted_ring_record"
internal const val TRUSTED_PICK_SOUND_TAG = "trusted_ring_pick"
internal const val TRUSTED_RECORD_HINT_TAG = "trusted_ring_record_hint"

/**
 * What the editor's photo and ring sound buttons do (#60). Each one acts at
 * once, apart from Save, and says how it went in a toast. A removal hands
 * back its Undo instead, which the editor shows.
 */
internal class TrustedMediaActions(
    val setPhoto: (id: Long, uri: Uri, cleanup: () -> Unit) -> Unit = { _, _, cleanup -> cleanup() },
    val removePhoto: (id: Long, onRemoved: (UndoableRemoval) -> Unit) -> Unit = { _, _ -> },
    val setRing: (id: Long, uri: Uri) -> Unit = { _, _ -> },
    val removeRing: (id: Long, onRemoved: (UndoableRemoval) -> Unit) -> Unit = { _, _ -> },
    val saveRingCopy: (name: String, target: Uri) -> Unit = { _, _ -> },
    /** Runs an action that replaces or removes what the entry has; it may ask for the Settings PIN first. */
    val guard: (action: () -> Unit) -> Unit = { it() },
)

/** The intent that asks a sound recorder app for a recording. */
internal fun recordSoundIntent(): Intent = Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)

/**
 * Whether a sound recorder app answers [recordSoundIntent]. Many phones have
 * none (the S25 tested for this ships without one); the manifest's queries
 * entry lets Android 11 and up show us one that's installed.
 */
@Suppress("DEPRECATION")
internal fun hasSoundRecorder(context: Context): Boolean =
    try {
        context.packageManager.queryIntentActivities(recordSoundIntent(), 0).isNotEmpty()
    } catch (e: RuntimeException) {
        Log.w("TrustedMediaEditor", "Couldn't look for a recorder app", e)
        false
    }

/** The recording a recorder app handed back, or null when it was cancelled or sent nothing. */
internal fun recordedSound(result: ActivityResult): Uri? = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }

/** The question-to-ask field (#53), capped the way the repository stores it. */
@Composable
internal fun TrustedReminderField(
    reminder: String,
    onReminderChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = reminder,
        onValueChange = { onReminderChange(it.replace('\n', ' ').take(TrustedReminder.MAX_LENGTH)) },
        label = { Text(stringResource(R.string.trusted_reminder_label)) },
        supportingText = { Text(stringResource(R.string.trusted_reminder_supporting), color = CatSubtext) },
        singleLine = true,
        modifier = Modifier.testTag(TRUSTED_REMINDER_FIELD_TAG),
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CatGreen,
                cursorColor = CatGreen,
            ),
    )
}

/** A trusted number's private photo, round, or [fallback] when it has none or it won't load. */
@Composable
internal fun TrustedPhotoAvatar(
    photoFile: String,
    size: Dp,
    fallback: @Composable () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    var bitmap by remember(photoFile) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(context, photoFile) {
        bitmap =
            if (photoFile.isBlank()) {
                null
            } else {
                withContext(Dispatchers.IO) { TrustedMedia.loadPhoto(context, photoFile)?.asImageBitmap() }
            }
    }
    val shown = bitmap
    if (shown == null) {
        fallback()
    } else {
        Image(
            bitmap = shown,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(CircleShape),
        )
    }
}

/** Add, take or remove the photo shown when this number calls. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrustedPhotoSection(
    entry: WhitelistEntry,
    actions: TrustedMediaActions,
    undo: CardUndo,
) {
    val context = LocalContext.current
    val removed = stringResource(R.string.trusted_photo_removed)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) actions.setPhoto(entry.id, uri) {}
        }
    // Saved, since Android may close this screen for memory while the camera is open.
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    // Adding the first photo takes nothing away.
    val change: (() -> Unit) -> Unit = { if (entry.photoFile.isNotBlank()) actions.guard(it) else it() }
    val camera =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val shot = cameraFile?.let(::File)
            cameraFile = null
            if (shot == null) return@rememberLauncherForActivityResult
            if (result.resultCode == Activity.RESULT_OK && shot.length() > 0L) {
                actions.setPhoto(entry.id, Uri.fromFile(shot)) { shot.delete() }
            } else {
                shot.delete()
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.trusted_photo_title), fontWeight = FontWeight.SemiBold, color = CatText)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TrustedPhotoAvatar(entry.photoFile, 56.dp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MediaButton(Icons.Default.Image, stringResource(R.string.trusted_photo_pick)) {
                    change { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                }
                MediaButton(Icons.Default.PhotoCamera, stringResource(R.string.trusted_photo_camera)) {
                    change {
                        takePhotoInto(context)?.let { (file, request) ->
                            cameraFile = file.path
                            try {
                                camera.launch(request)
                            } catch (e: ActivityNotFoundException) {
                                Log.w("TrustedMediaEditor", "No camera app", e)
                                cameraFile = null
                                file.delete()
                                Toast.makeText(context, R.string.trusted_camera_missing, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                if (entry.photoFile.isNotBlank()) {
                    MediaButton(Icons.Default.Delete, stringResource(R.string.trusted_photo_remove), CatRed) {
                        change { actions.removePhoto(entry.id) { undo.offer(removed, it) } }
                    }
                }
            }
        }
    }
}

/**
 * The camera app's request: it writes the photo to a file of ours through
 * the FileProvider, granted in the ClipData so every camera app gets it.
 * Not gated on resolveActivity (package visibility hides camera apps); a
 * phone with none gets a toast when the launch fails.
 */
private fun takePhotoInto(context: Context): Pair<File, Intent>? =
    try {
        val file = TrustedMedia.newCameraFile(context)
        val uri = FileShareIntent.uriForFile(context, file)
        file to
            Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                clipData = ClipData.newRawUri("", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
    } catch (e: IOException) {
        Log.w("TrustedMediaEditor", "No file for the camera", e)
        Toast.makeText(context, R.string.action_failed, Toast.LENGTH_LONG).show()
        null
    } catch (e: IllegalArgumentException) {
        Log.w("TrustedMediaEditor", "No file for the camera", e)
        Toast.makeText(context, R.string.action_failed, Toast.LENGTH_LONG).show()
        null
    }

/** Pick, record, play, remove or save a copy of the sound this number rings with. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrustedRingSection(
    entry: WhitelistEntry,
    actions: TrustedMediaActions,
    recorderAvailable: Boolean,
    undo: CardUndo,
) {
    val context = LocalContext.current
    val removed = stringResource(R.string.trusted_ring_removed)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) actions.setRing(entry.id, uri)
        }
    val recorder =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val recorded = recordedSound(result)
            if (recorded != null) {
                actions.setRing(entry.id, recorded)
            } else {
                Toast.makeText(context, R.string.trusted_ring_nothing_recorded, Toast.LENGTH_LONG).show()
            }
        }
    val ring = entry.ringFile
    // Adding the first sound takes nothing away.
    val change: (() -> Unit) -> Unit = { if (ring.isNotBlank()) actions.guard(it) else it() }
    val saver =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/*")) { target ->
            if (target != null && ring.isNotBlank()) actions.saveRingCopy(ring, target)
        }
    val preview = remember { RingPreview(context.applicationContext) }
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(preview) { onDispose { preview.release() } }
    LaunchedEffect(ring) {
        preview.stop()
        playing = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.trusted_ring_title), fontWeight = FontWeight.SemiBold, color = CatText)
        Text(stringResource(R.string.trusted_ring_about), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            MediaButton(Icons.Default.MusicNote, stringResource(R.string.trusted_ring_pick), modifier = Modifier.testTag(TRUSTED_PICK_SOUND_TAG)) {
                change { picker.launch(arrayOf("audio/*")) }
            }
            if (recorderAvailable) {
                MediaButton(Icons.Default.Mic, stringResource(R.string.trusted_ring_record), modifier = Modifier.testTag(TRUSTED_RECORD_TAG)) {
                    change {
                        try {
                            recorder.launch(recordSoundIntent())
                        } catch (e: ActivityNotFoundException) {
                            Log.w("TrustedMediaEditor", "The recorder app went away", e)
                            Toast.makeText(context, R.string.trusted_ring_record_hint, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            if (ring.isNotBlank()) {
                if (playing) {
                    MediaButton(Icons.Default.Stop, stringResource(R.string.trusted_ring_stop)) {
                        preview.stop()
                        playing = false
                    }
                } else {
                    MediaButton(Icons.Default.PlayArrow, stringResource(R.string.trusted_ring_play)) {
                        playing = preview.play(ring) { playing = false }
                        if (!playing) Toast.makeText(context, R.string.trusted_ring_unreadable, Toast.LENGTH_LONG).show()
                    }
                }
                val copyFileName = stringResource(R.string.trusted_ring_copy_name, TrustedMedia.ringExtension(ring))
                MediaButton(Icons.Default.Save, stringResource(R.string.trusted_ring_save_copy)) {
                    saver.launch(copyFileName)
                }
                MediaButton(Icons.Default.Delete, stringResource(R.string.trusted_ring_remove), CatRed) {
                    preview.stop()
                    playing = false
                    change { actions.removeRing(entry.id) { undo.offer(removed, it) } }
                }
            }
        }
        if (!recorderAvailable) {
            Text(
                stringResource(R.string.trusted_ring_record_hint),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                modifier = Modifier.testTag(TRUSTED_RECORD_HINT_TAG),
            )
        }
    }
}

@Composable
internal fun MediaButton(
    icon: ImageVector,
    label: String,
    color: androidx.compose.ui.graphics.Color = CatBlue,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, modifier = modifier) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(" $label", color = color)
    }
}

/**
 * Plays a ring sound at media volume, over and over until Stop, so the user
 * hears it without a call ringing. One sound at a time; released with the editor.
 */
private class RingPreview(
    private val context: Context,
) {
    private var player: MediaPlayer? = null

    fun play(
        name: String,
        onStopped: () -> Unit,
    ): Boolean {
        stop()
        val file = TrustedMedia.file(context, name) ?: return false
        val media = MediaPlayer()
        return try {
            media.setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            media.setDataSource(file.path)
            media.isLooping = true
            media.setOnErrorListener { _, _, _ ->
                stop()
                onStopped()
                true
            }
            media.prepare()
            media.start()
            player = media
            true
        } catch (e: IOException) {
            Log.w("TrustedMediaEditor", "The ring sound won't play", e)
            media.release()
            false
        } catch (e: RuntimeException) {
            Log.w("TrustedMediaEditor", "The ring sound won't play", e)
            media.release()
            false
        }
    }

    fun stop() {
        val media = player ?: return
        player = null
        try {
            media.stop()
        } catch (e: IllegalStateException) {
            Log.w("TrustedMediaEditor", "The preview had already stopped", e)
        }
        media.release()
    }

    fun release() = stop()
}
