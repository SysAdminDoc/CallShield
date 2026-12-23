package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.EmergencyNumberFloor
import com.sysadmindoc.callshield.data.NightHours
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import kotlinx.coroutines.CancellationException

/**
 * Which calls "Softer at night" (#53) holds down. An emergency number, any call
 * in the hours after an emergency call from this phone (that may be the
 * dispatcher calling back), and with the switch on a number on the allow list
 * all ring as they do by day. So does every call it can't be sure about: when a
 * lookup fails, being too loud beats a call that matters going unheard.
 */
internal object NightRules {
    private const val TAG = "NightRules"

    /**
     * Whether a night ring can be told apart at all. Without call log access
     * Android never says who's calling, and an emergency call made earlier can't
     * be seen either, so nothing gets turned down.
     */
    fun canAsk(context: Context): Boolean = CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CALL_LOG)

    /** Whether a phone call from [number] ("" when the caller hid it), or a reminder of one, has to stay soft now. */
    suspend fun softensCall(
        context: Context,
        settings: SeniorCareSettings,
        number: String,
    ): Boolean =
        softens(context, settings) {
            isEmergencyNumber(context, number) || (settings.nightTrustedExempt && SeniorCallers.readTrustedEntry(context, number) != null)
        }

    /** The same for a WhatsApp, Telegram or Signal call, which shows only a name. */
    suspend fun softensAppCall(
        context: Context,
        settings: SeniorCareSettings,
        name: String,
    ): Boolean = softens(context, settings) { settings.nightTrustedExempt && SeniorCallers.trustedByName(context, name) }

    private suspend fun softens(
        context: Context,
        settings: SeniorCareSettings,
        exempt: suspend () -> Boolean,
    ): Boolean {
        if (settings.nightCapAt(NightHours.now()) == null || !canAsk(context)) return false
        return try {
            !afterEmergencyCall(context) && !exempt()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't tell whether a night call is exempt", e)
            false
        }
    }

    /** The window the Emergency callback setting keeps, whether or not that setting is on. */
    private suspend fun afterEmergencyCall(context: Context): Boolean {
        val window =
            SpamRepository.getInstance(context).readPrefsSnapshot()[SpamRepository.KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES]
                ?: CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES
        return CallbackDetector.hasRecentEmergencyCall(context, window)
    }

    private fun isEmergencyNumber(
        context: Context,
        number: String,
    ): Boolean =
        number.isNotBlank() &&
            (
                EmergencyNumberFloor.isProtected(number) ||
                    context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true
            )
}
