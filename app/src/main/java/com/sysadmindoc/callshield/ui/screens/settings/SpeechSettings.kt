@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SoundTuning
import com.sysadmindoc.callshield.service.senior.SpeechEngine
import com.sysadmindoc.callshield.service.senior.SpeechEngines
import com.sysadmindoc.callshield.service.senior.SpeechSample
import com.sysadmindoc.callshield.service.senior.TtsSpeaker
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sysadmindoc.callshield.data.SeniorCareSettings as Aids

/**
 * What the speech Hear it buttons share (#76): one sentence at a time, said
 * the way a call or a reminder says it, with the engine and the sound tuning
 * as they're set now and on the ring stream.
 */
internal class SpeechPreviewState(
    private val context: Context,
    private val tell: (Int) -> Unit,
) {
    var playing by mutableStateOf<String?>(null)
        private set
    private var speaker: TtsSpeaker? = null

    fun say(
        id: String,
        text: String,
        tuning: SoundTuning,
        engine: String,
    ) {
        stop()
        if (context.getSystemService(AudioManager::class.java)?.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            tell(R.string.settings_senior_attention_ringer_off)
            return
        }
        val voice = TtsSpeaker(context, tuning, engine = engine)
        speaker = voice
        playing = id
        voice.speak(text) {
            if (speaker === voice) {
                val failed = voice.failed
                stop()
                if (failed) tell(R.string.settings_senior_speech_failed)
            }
        }
    }

    fun stop() {
        speaker?.release()
        speaker = null
        playing = null
    }
}

@Composable
internal fun rememberSpeechPreview(): SpeechPreviewState {
    val context = LocalContext.current
    val preview =
        remember(context) {
            SpeechPreviewState(context.applicationContext) { message ->
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    // A call that comes in takes the screen, and the speech with it.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { preview.stop() }
    DisposableEffect(preview) { onDispose { preview.stop() } }
    return preview
}

/** Says [sentence] with a real caller's name in it, or stops it when it's playing. */
@Composable
internal fun SpeechHearButton(
    preview: SpeechPreviewState,
    aids: Aids,
    @StringRes what: Int,
    sentence: (Context, String) -> String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = stringResource(what)
    val playing = preview.playing == id
    // Says which sample it plays, then Stop while it plays, as the visible text does.
    val description = if (playing) stringResource(R.string.settings_senior_sound_stop) else id
    TextButton(
        onClick = {
            if (playing) {
                preview.stop()
            } else {
                scope.launch {
                    val name = withContext(Dispatchers.IO) { SpeechSample.callerName(context.applicationContext) }
                    preview.say(id, sentence(context, name), aids.soundTuning, aids.speechEngine)
                }
            }
        },
        modifier = Modifier.semantics { contentDescription = description },
    ) {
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

/**
 * Which speech engine says the caller and the reminder (#76), for a phone
 * whose default engine is a heavy one for reading books, and a way to the
 * phone's own speech settings for voices and languages.
 */
@Composable
internal fun SpeechEngineControls(
    aids: Aids,
    update: ((Aids) -> Aids) -> Unit,
) {
    val context = LocalContext.current
    // Asking the package manager and loading each label is slow on some phones: not on the main thread.
    // Until the list is in, no chips: Default would show as picked for a moment.
    val loaded by produceState<List<SpeechEngine>?>(null, context) {
        value = withContext(Dispatchers.IO) { SpeechEngines.installed(context.applicationContext) }
    }
    loaded?.let { engines ->
        val picked = engines.indexOfFirst { it.packageName == aids.speechEngine }
        SettingsChoiceChips(
            label = stringResource(R.string.settings_senior_speech_engine),
            options = listOf(-1 to stringResource(R.string.settings_senior_speech_engine_default)) + engines.mapIndexed { i, engine -> i to engine.label },
            selected = picked,
        ) { choice -> update { it.copy(speechEngine = engines.getOrNull(choice)?.packageName.orEmpty()) } }
    }
    SettingsLinkRow(
        title = stringResource(R.string.settings_senior_speech_settings),
        value = stringResource(R.string.settings_senior_speech_settings_where),
        icon = Icons.Default.RecordVoiceOver,
        stackValue = true,
    ) { context.startActivitySafely(Intent(TTS_SETTINGS)) }
}

/** Android's own Text-to-speech screen, where voices are added and the default engine is picked. */
private const val TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"
