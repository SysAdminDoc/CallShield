package com.sysadmindoc.callshield.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.sysadmindoc.callshield.data.EmergencyCallMemory

/**
 * Hands the phone state to the memory of the last emergency call. It works
 * before the first unlock after a restart too, when someone can call 911 from
 * the lock screen and the operator calls back hidden. Everything else that
 * follows a call waits for the unlock, in [AnswerHangUpReceiver].
 */
class EmergencyCallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        EmergencyCallMemory.onPhoneState(
            context,
            state = intent.getStringExtra(TelephonyManager.EXTRA_STATE),
            number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
        )
    }
}
