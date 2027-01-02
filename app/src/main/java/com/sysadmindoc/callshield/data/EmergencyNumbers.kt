package com.sysadmindoc.callshield.data

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log

/** Emergency numbers where the phone is: CallShield's own short list first, then Android's for the SIM and the network. */
internal object EmergencyNumbers {
    /** [ifUnknown] is the answer when Android can't say. */
    fun isEmergency(
        context: Context,
        number: String,
        ifUnknown: Boolean = false,
    ): Boolean {
        if (number.isBlank()) return false
        if (EmergencyNumberFloor.isProtected(number)) return true
        return try {
            context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true
        } catch (e: RuntimeException) {
            Log.w("EmergencyNumbers", "Couldn't ask whether a number is an emergency number", e)
            ifUnknown
        }
    }
}
