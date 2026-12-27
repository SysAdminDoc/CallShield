package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import android.speech.tts.TextToSpeech
import android.util.Log
import com.sysadmindoc.callshield.R

/** A speech engine installed on the phone: its package and the name it goes by. */
internal data class SpeechEngine(
    val packageName: String,
    val label: String,
)

/**
 * The speech engines on the phone, found the way Android's own speech
 * settings find them (#76). The manifest's queries entry lets Android 11 and
 * up show them to CallShield.
 */
internal object SpeechEngines {
    private const val TAG = "SpeechEngines"

    @Suppress("DEPRECATION")
    fun installed(context: Context): List<SpeechEngine> {
        val packages = context.packageManager
        val found =
            try {
                packages.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't list the speech engines", e)
                emptyList()
            }
        return found
            .mapNotNull { it.serviceInfo }
            .distinctBy { it.packageName }
            .map { service -> SpeechEngine(service.packageName, service.loadLabel(packages).toString().ifBlank { service.packageName }) }
            .sortedBy { it.label.lowercase() }
    }
}

/**
 * The name the Hear it buttons put in the sentence. The latest named caller in
 * the call log says it in the script it's written in, which is where a speech
 * engine trips (#76: Cyrillic names next to English words); a stand-in name
 * covers a phone that hasn't granted the call log.
 */
internal object SpeechSample {
    private const val TAG = "SpeechSample"

    fun callerName(context: Context): String = latestNamedCaller(context) ?: context.getString(R.string.settings_senior_speech_sample_name)

    private fun latestNamedCaller(context: Context): String? {
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            context.contentResolver
                .query(
                    CallLog.Calls.CONTENT_URI,
                    arrayOf(CallLog.Calls.CACHED_NAME),
                    "${CallLog.Calls.CACHED_NAME} != ''",
                    null,
                    "${CallLog.Calls.DATE} DESC",
                )?.use { rows -> if (rows.moveToFirst()) rows.getString(0)?.trim()?.ifEmpty { null } else null }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't read the call log", e)
            null
        }
    }
}
