package com.sysadmindoc.callshield.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import android.util.Log
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.service.senior.SeniorCare

/**
 * Forwards protected PHONE_STATE broadcasts to the pending answer-and-hang-up sequence, to
 * a microphone mute still to undo, which can outlive the process that set it, to the call
 * time limit, to senior care, which works on a ringing call and looks for a missed one
 * after it ends, to the call timing log behind Recent's ring times, to the notice for a
 * call on 2G, and to the memory of the last emergency call.
 */
class AnswerHangUpReceiver : BroadcastReceiver() {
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
        trackCallTimeLimit(context, intent)
        try {
            SeniorCare.onPhoneState(
                context = context,
                state = intent.getStringExtra(TelephonyManager.EXTRA_STATE),
                number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
                hasNumber = intent.hasExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
                goAsync = ::goAsync,
            )
        } catch (e: RuntimeException) {
            Log.w("AnswerHangUpReceiver", "Senior care couldn't follow the call", e)
        }
        recordCallTiming(context, intent)
        try {
            // Off hook only, so an incoming call's network is read after screening answered.
            TwoGCallNotice.onPhoneState(context, intent.getStringExtra(TelephonyManager.EXTRA_STATE), ::goAsync)
        } catch (e: RuntimeException) {
            Log.w("TwoGCallNotice", "Couldn't check the call's network", e)
        }
        AnswerHangUpController.configure(context)
        if (!AnswerHangUpController.wantsPhoneState()) return
        AnswerHangUpController.onPhoneState(
            state = intent.getStringExtra(TelephonyManager.EXTRA_STATE),
            incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
            hasIncomingNumber = intent.hasExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
        )
    }

    /** The call time limit counts from these broadcasts too; a failure there never stops the hang-up above. */
    @Suppress("DEPRECATION")
    private fun trackCallTimeLimit(
        context: Context,
        intent: Intent,
    ) {
        val started =
            try {
                CallTimeLimit.onPhoneState(
                    context.applicationContext,
                    state = intent.getStringExtra(TelephonyManager.EXTRA_STATE),
                    number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
                )
            } catch (e: RuntimeException) {
                Log.w("CallTimeLimit", "Couldn't record the call state", e)
                false
            }
        if (started) {
            val appContext = context.applicationContext
            CallTimeLimitReceiver.runAsync(goAsync()) { CallTimeLimit.arm(appContext) }
        }
    }

    /** Notes when the call rang, went off hook and ended; it holds the broadcast only if nothing above did. */
    @Suppress("DEPRECATION")
    private fun recordCallTiming(
        context: Context,
        intent: Intent,
    ) {
        try {
            CallTimingLog.onPhoneState(
                context,
                state = intent.getStringExtra(TelephonyManager.EXTRA_STATE),
                number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
                goAsync = ::goAsync,
            )
        } catch (e: RuntimeException) {
            Log.w("CallTimingLog", "Couldn't note the call state", e)
        }
    }
}
