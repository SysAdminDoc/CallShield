package com.sysadmindoc.callshield.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.sysadmindoc.callshield.data.SpamRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * "Tell me when a call is on 2G" (#68). Once a call is connected, which for
 * an incoming call is after call screening has answered, it reads the voice
 * network type once and posts a quiet notice when that's GSM, GPRS, EDGE or
 * CDMA 1x. No listener stays registered and nothing reads location. Off by
 * default.
 */
internal object TwoGCallNotice {
    private const val TAG = "TwoGCallNotice"

    private val TWO_G_TYPES =
        setOf(
            TelephonyManager.NETWORK_TYPE_GSM,
            TelephonyManager.NETWORK_TYPE_GPRS,
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT,
        )

    private val switchedOn: suspend (Context) -> Boolean = { context ->
        SpamRepository.getInstance(context).readPrefsSnapshot()[SpamRepository.KEY_TWO_G_CALL_NOTICE] == true
    }

    // Test seams, put back by reset().
    @VisibleForTesting
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @VisibleForTesting
    internal var readEnabled: suspend (Context) -> Boolean = switchedOn

    @VisibleForTesting
    internal var readNetworkType: (Context) -> Int? = ::voiceNetworkType

    @VisibleForTesting
    internal var post: (Context) -> Boolean = NotificationHelper::showTwoGCall

    /** Whether [networkType], a TelephonyManager.NETWORK_TYPE_ value, is a 2G voice network. */
    fun isTwoG(networkType: Int): Boolean = networkType in TWO_G_TYPES

    /**
     * A PHONE_STATE change from the receiver. Only off hook (a call connected)
     * leads anywhere: ringing comes before the call is answered, idle after
     * it's over.
     */
    fun onPhoneState(
        context: Context,
        state: String?,
        goAsync: () -> BroadcastReceiver.PendingResult?,
    ) {
        if (state != TelephonyManager.EXTRA_STATE_OFFHOOK) return
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                checkCall(app)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't check the call's network", e)
            } finally {
                pending?.finish()
            }
        }
    }

    /** Reads the switch, then the network type only when it's on. True when the notice went up. */
    suspend fun checkCall(context: Context): Boolean {
        if (!readEnabled(context)) return false
        val type = readNetworkType(context) ?: return false
        return isTwoG(type) && post(context)
    }

    @VisibleForTesting
    internal fun reset() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        readEnabled = switchedOn
        readNetworkType = ::voiceNetworkType
        post = NotificationHelper::showTwoGCall
    }

    /** The voice network type, or null without the phone permission. */
    private fun voiceNetworkType(context: Context): Int? {
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return null
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return null
        return try {
            telephony.voiceNetworkType
        } catch (e: SecurityException) {
            Log.w(TAG, "No access to the network type", e)
            null
        }
    }
}
