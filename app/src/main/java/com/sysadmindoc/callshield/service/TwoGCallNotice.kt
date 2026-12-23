package com.sysadmindoc.callshield.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.sysadmindoc.callshield.data.SpamRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * "Tell me when a call is on 2G" (#68). Once a call is connected, which for
 * an incoming call is after call screening has answered, it reads the voice
 * network type of the SIM the call is on, a few times in the first seconds,
 * and posts one quiet notice when that's GSM, GPRS, EDGE or CDMA 1x. No
 * listener stays registered and nothing reads location. Off by default.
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

    /** When the network is looked at again after the first look, each counted from the one before. */
    @VisibleForTesting
    internal val LATER_LOOKS_MS = listOf(3_000L, 5_000L)

    private val switchedOn: suspend (Context) -> Boolean = { context ->
        SpamRepository.getInstance(context).readPrefsSnapshot()[SpamRepository.KEY_TWO_G_CALL_NOTICE] == true
    }

    // Test seams, put back by reset().
    @VisibleForTesting
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @VisibleForTesting
    internal var readEnabled: suspend (Context) -> Boolean = switchedOn

    @VisibleForTesting
    internal var readNetworkTypes: (Context) -> List<Int> = ::callNetworkTypes

    @VisibleForTesting
    internal var post: (Context) -> Boolean = NotificationHelper::showTwoGCall

    /** Whether [networkType], a TelephonyManager.NETWORK_TYPE_ value, is a 2G voice network. */
    fun isTwoG(networkType: Int): Boolean = networkType in TWO_G_TYPES

    /**
     * A PHONE_STATE change from the receiver. Only off hook leads anywhere:
     * ringing comes before the call is answered, idle after it's over. For a
     * placed call off hook is when it's dialed, and a phone without VoLTE drops
     * to 2G or 3G a moment later, so the network is looked at again. The
     * receiver is let go after the first look, or later broadcasts would wait.
     */
    fun onPhoneState(
        context: Context,
        state: String?,
        goAsync: () -> BroadcastReceiver.PendingResult?,
    ) {
        if (state != TelephonyManager.EXTRA_STATE_OFFHOOK) return
        val app = context.applicationContext
        val pending = goAsync()
        val firstLook = AtomicReference(pending)
        scope.launch {
            try {
                checkCall(app) { firstLook.getAndSet(null)?.finish() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't check the call's network", e)
            } finally {
                firstLook.getAndSet(null)?.finish()
            }
        }
    }

    /**
     * Reads the switch, then the call's network only when it's on, up to
     * [LATER_LOOKS_MS] later. True when the notice went up. [looked] runs after
     * the first look.
     */
    suspend fun checkCall(
        context: Context,
        looked: () -> Unit = {},
    ): Boolean {
        if (!readEnabled(context)) return false
        if (onTwoG(context)) return post(context)
        looked()
        for (wait in LATER_LOOKS_MS) {
            delay(wait)
            if (onTwoG(context)) return post(context)
        }
        return false
    }

    private fun onTwoG(context: Context): Boolean = readNetworkTypes(context).any(::isTwoG)

    @VisibleForTesting
    internal fun reset() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        readEnabled = switchedOn
        readNetworkTypes = ::callNetworkTypes
        post = NotificationHelper::showTwoGCall
    }

    /**
     * The voice network type of each SIM with a call up; none without the phone
     * permission. Android 11 and older can't say which SIM a call is on, and the
     * default one may sit on 2G while the call runs on the other, so there every
     * SIM with service has to be on 2G before any of them counts.
     */
    private fun callNetworkTypes(context: Context): List<Int> {
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return emptyList()
        return try {
            val lines = lines(context, telephony)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                lines.filter(::inCall).map { it.voiceNetworkType }
            } else if (inCall(telephony)) {
                val types = lines.map { it.voiceNetworkType }.filter { it != TelephonyManager.NETWORK_TYPE_UNKNOWN }
                if (types.all(::isTwoG)) types else emptyList()
            } else {
                emptyList()
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "No access to the network type", e)
            emptyList()
        }
    }

    /** One manager per active SIM, so a call on the second one isn't judged by the first. */
    @SuppressLint("MissingPermission") // callNetworkTypes checked it.
    private fun lines(
        context: Context,
        telephony: TelephonyManager,
    ): List<TelephonyManager> {
        val sims = context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
        return sims.map { telephony.createForSubscriptionId(it.subscriptionId) }.ifEmpty { listOf(telephony) }
    }

    @SuppressLint("MissingPermission") // callNetworkTypes checked it.
    @Suppress("DEPRECATION")
    private fun inCall(line: TelephonyManager): Boolean {
        val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) line.callStateForSubscription else line.callState
        return state == TelephonyManager.CALL_STATE_OFFHOOK
    }
}
