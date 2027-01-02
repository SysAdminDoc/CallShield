package com.sysadmindoc.callshield.data

import android.content.Context
import android.telephony.TelephonyManager

/**
 * When this phone last called an emergency number. Android keeps emergency
 * calls out of the call log unless the carrier turns that on, so CallShield
 * notes the time itself, as the phone state or the in-call service reports
 * the call. Only the time is kept, never the number, in storage that's open
 * before the first unlock after a restart.
 */
internal object EmergencyCallMemory {
    private const val PREFS = "emergency_call"
    private const val KEY_AT = "at"
    private const val MILLIS_PER_MINUTE = 60_000L

    /** A call that rang first was answered here, not placed, whatever number it shows. */
    @Volatile
    private var rang = false

    /** A PHONE_STATE broadcast. The one for a call being placed carries the number dialed. */
    fun onPhoneState(
        context: Context,
        state: String?,
        number: String?,
    ) {
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> rang = true
            TelephonyManager.EXTRA_STATE_IDLE -> rang = false
            TelephonyManager.EXTRA_STATE_OFFHOOK -> if (!rang && number != null) onPlaced(context, number)
        }
    }

    /** A call to [number] is going out. */
    fun onPlaced(
        context: Context,
        number: String,
    ) {
        if (EmergencyNumbers.isEmergency(context, number)) note(context, System.currentTimeMillis())
    }

    internal fun note(
        context: Context,
        at: Long,
    ) = prefs(context).edit().putLong(KEY_AT, at).apply()

    /** Whether the last emergency call went out less than [windowMinutes] before [now]. */
    fun isWithin(
        context: Context,
        windowMinutes: Int,
        now: Long,
    ): Boolean {
        val at = prefs(context).getLong(KEY_AT, 0L)
        return at > 0L && now - at in 0L until windowMinutes.coerceAtLeast(1) * MILLIS_PER_MINUTE
    }

    internal fun clear(context: Context) {
        rang = false
        prefs(context).edit().clear().apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
